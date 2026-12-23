package dev.mycroblog.core.data

import android.os.LocaleList
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import dev.mycroblog.core.api.client.AccountsClient
import dev.mycroblog.core.api.client.ApiConfiguration
import dev.mycroblog.core.api.client.InstanceClient
import dev.mycroblog.core.api.client.NetworkError
import dev.mycroblog.core.api.client.NetworkResult
import dev.mycroblog.core.api.client.PreferencesClient
import dev.mycroblog.core.api.models.CredentialAccount
import dev.mycroblog.core.api.models.Instance
import dev.mycroblog.core.api.models.InstanceEventCreators
import dev.mycroblog.core.api.models.InstanceVoiceRoomStarters
import dev.mycroblog.core.api.models.LinkCardSize
import dev.mycroblog.core.api.models.Permission
import dev.mycroblog.core.api.models.Preferences as ApiPreferences
import dev.mycroblog.core.api.problem
import dev.mycroblog.core.data.auth.AccountSession
import dev.mycroblog.core.data.auth.OAuthClient
import dev.mycroblog.core.data.auth.RevocationScheduler
import dev.mycroblog.core.data.auth.TokenResult
import dev.mycroblog.core.data.auth.TokenVault
import dev.mycroblog.core.data.auth.Tokens
import dev.mycroblog.core.data.store.StoreDatabase
import dev.mycroblog.core.model.AccountRights
import dev.mycroblog.core.model.Accounts
import dev.mycroblog.core.model.DisplayOptions
import dev.mycroblog.core.model.EmojiUse
import dev.mycroblog.core.model.NavigationOrder
import dev.mycroblog.core.model.PostingDefaults
import dev.mycroblog.core.model.PublicTimeline
import dev.mycroblog.core.model.Reader
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ShownContext
import dev.mycroblog.core.model.SignInFailure
import dev.mycroblog.core.model.SignInResult
import dev.mycroblog.core.model.SignedInAccount
import dev.mycroblog.core.model.newPostLanguage
import dev.mycroblog.core.model.offeredSignedInTimelines
import dev.mycroblog.core.model.used
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.http.HttpHeaders
import java.io.IOException
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The accounts the user signed in to, on any servers (ADR-0004 §3, ADR-0007 §3), in the order they were added. Each
 * has its own context, so that its records never mix with another's, and its own [AccountSession], which holds its
 * tokens and refreshes them. Their secrets are in [vault]; what the app shows of them is in [preferences].
 *
 * It also remembers which account is shown, a state of the screens only: the data layer never reads it (ADR-0007 §3).
 */
@Singleton
class AccountRepository @Inject constructor(
    private val engine: HttpClientEngine,
    @param:AccountPreferences private val preferences: DataStore<Preferences>,
    private val vault: TokenVault,
    private val oauth: OAuthClient,
    private val database: StoreDatabase,
    private val readers: ReaderRepository,
    private val revocations: RevocationScheduler,
    private val outbox: OutboxStorage? = null,
    private val push: PushStore? = null,
) : Accounts {
    internal val accountStreams = AccountStreams { contextClient(engine, this, it) }
    private val now: () -> Long = System::currentTimeMillis

    /** The first language that the person prefers. Locale.getDefault() is one that the app has texts for. */
    internal var deviceLocale: () -> Locale = { LocaleList.getDefault()[0] }
    private val sessions = mutableMapOf<String, AccountSession>()
    private val sessionsLock = Mutex()
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** The accounts, in the order they were added. */
    override val accounts: Flow<List<SignedInAccount>> = preferences.data
        .map { it.accounts() }
        .distinctUntilChanged()

    /**
     * The chosen account or guest server, falling back to the first remaining account after sign-out.
     */
    override val shown: Flow<ShownContext> = combine(preferences.data, readers.reader) { stored, reader ->
        val accounts = stored.accounts()
        val shownKey = stored[SHOWN]
        resolveSelection(accounts, reader, shownKey)
    }.distinctUntilChanged()

    override suspend fun showGuest(context: ReaderContext) {
        require(context.accountId == null)
        if (readers.reader.first()?.context == context) preferences.edit { it[SHOWN] = context.key }
    }

    /** Shows [account], as when the user switches to it. One that must sign in again asks for it again. */
    override suspend fun show(account: SignedInAccount) {
        preferences.edit { it[SHOWN] = account.context.key }
        if (account.needsSignIn) update(account.context) { it.copy(signInAsked = false) }
    }

    /** The reader was told that the account of [context] must sign in again. */
    suspend fun signInAsked(context: ReaderContext) = update(context) { it.copy(signInAsked = true) }

    /** What each account last chose for how posts are shown, by the key of its context. */
    val displays: Flow<Map<String, DisplayOptions>> = preferences.data
        .map { stored ->
            stored.accounts().mapNotNull { account ->
                val key = account.context.key
                stored[displayKey(key)]?.let(::displayOptions)?.let { key to it }
            }.toMap()
        }
        .distinctUntilChanged()

    internal suspend fun cacheDisplay(context: ReaderContext, options: DisplayOptions) {
        preferences.edit { prefs ->
            if (prefs.accounts().any { it.context == context }) {
                prefs[displayKey(context.key)] = StoreJson.encodeToString(options)
            }
        }
    }

    /**
     * Adds the account that [tokens] act as, on the server at [origin]: it reads the account with them, keeps them, and
     * shows it. Signing in to an account already added replaces its tokens, so that one that had to sign in again
     * works again. Signing in to the server the reader reads without an account replaces the reader's context.
     *
     * When the account cannot be read, the tokens are held until [resumeSignIn] or [abandonSignIn].
     */
    suspend fun addAccount(origin: String, tokens: Tokens): SignInResult {
        val credential = when (val result = verify(origin, tokens.accessToken)) {
            is NetworkResult.Success -> result.data

            is NetworkResult.Failure -> {
                val cause = result.error.toSignInFailure()
                return SignInResult.Failed(hold(origin, tokens, cause))
            }
        }
        val instance = instance(origin)
        val account = try {
            withContext(NonCancellable) { save(credential, tokens, instance, origin) }
        } catch (_: IOException) {
            oauth.revoke(origin, tokens.refreshToken)
            vault.delete(HELD_PREFIX + origin)
            return SignInResult.Failed(SignInFailure.NotSaved)
        }
        vault.delete(HELD_PREFIX + origin)
        try {
            if (readers.forget(origin)) database.timelines().deleteContext(ReaderContext(origin).key)
        } catch (_: IOException) {
            // The server stays in the list of the switcher, to read without the account.
        }
        push?.schedule()
        return SignInResult.SignedIn(account)
    }

    /** Keeps [tokens] and lists [signedIn] as the shown account; a list that cannot be saved leaves things as before. */
    private suspend fun save(
        credential: CredentialAccount,
        tokens: Tokens,
        instance: Instance?,
        origin: String,
    ): SignedInAccount {
        var account = credential.toAccount(origin)
        val key = account.context.key
        val replaced = vault.read(key)
        vault.write(key, tokens)
        try {
            preferences.edit { prefs ->
                val accounts = prefs.accounts()
                val index = accounts.indexOfFirst { it.context.key == key }
                val previous = accounts.getOrNull(index)
                account = account.copy(
                    timelines = instance?.offeredTimelines() ?: previous?.timelines.orEmpty(),
                    navigation = instance?.serverNavigation(signedIn = true) ?: previous?.navigation,
                    navigationOrder = previous?.navigationOrder,
                    rights = instance?.let { credential.rights(it) } ?: previous?.rights,
                )
                prefs.setAccounts(
                    if (index < 0) accounts + account else accounts.toMutableList().also { it[index] = account },
                )
                prefs[SHOWN] = key
            }
        } catch (e: IOException) {
            if (replaced == null) vault.delete(key) else vault.write(key, replaced)
            throw e
        }
        return account
    }

    /** Holds the [tokens] of a sign-in whose account could not be read, also across the end of the process. */
    private suspend fun hold(origin: String, tokens: Tokens, cause: SignInFailure): SignInFailure = try {
        vault.write(HELD_PREFIX + origin, tokens)
        SignInFailure.AccountUnread(origin.host(), cause)
    } catch (_: IOException) {
        oauth.revoke(origin, tokens.refreshToken)
        SignInFailure.NotSaved
    }

    /** The origin of a sign-in whose account is still to be read. */
    internal suspend fun heldSignIn(): String? =
        vault.names().firstOrNull { it.startsWith(HELD_PREFIX) }?.removePrefix(HELD_PREFIX)

    /** Reads the account of the sign-in to [origin] that is held, and adds it. */
    internal suspend fun resumeSignIn(origin: String): SignInResult {
        val tokens = vault.read(HELD_PREFIX + origin) ?: return SignInResult.Failed(SignInFailure.Mismatch)
        // The access token lives an hour; the reader may take longer to try again.
        val current = if (tokens.expiresAtMillis > now()) {
            tokens
        } else {
            when (val result = oauth.refresh(origin, tokens.refreshToken)) {
                is TokenResult.Issued -> result.tokens

                TokenResult.InvalidGrant -> {
                    vault.delete(HELD_PREFIX + origin)
                    return SignInResult.Failed(SignInFailure.Refused(null))
                }

                TokenResult.NoAnswer -> return SignInResult.Failed(hold(origin, tokens, SignInFailure.NoAnswer))

                is TokenResult.Refused ->
                    return SignInResult.Failed(hold(origin, tokens, SignInFailure.Refused(result.description)))
            }
        }
        return addAccount(origin, current)
    }

    /** Gives up every sign-in held, and revokes its tokens, now or once the server can be reached. */
    internal suspend fun abandonSignIns() {
        for (name in vault.names().filter { it.startsWith(HELD_PREFIX) }) {
            val origin = name.removePrefix(HELD_PREFIX)
            val tokens = vault.read(name)
            if (tokens != null && !oauth.revoke(origin, tokens.refreshToken)) {
                try {
                    vault.write(REVOKE_PREFIX + origin + KEY_SEPARATOR, tokens)
                    revocations.schedule()
                } catch (_: IOException) {
                    // The grant then ends by itself, unused.
                }
            }
            vault.delete(name)
        }
    }

    /** The session of the account of [context], or null when no account of it is signed in. */
    suspend fun session(context: ReaderContext): AccountSession? {
        if (context.accountId == null) return null
        if (accounts.first().none { it.context.key == context.key }) return null
        return sessionsLock.withLock {
            sessions.getOrPut(context.key) {
                AccountSession(context, vault, oauth, onExpired = { markNeedsSignIn(context) }, now = now)
            }
        }
    }

    /**
     * Signs [account] out (ADR-0007 §6): it is no longer shown or listed, its tokens and every record of its context
     * are dropped, and its tokens are revoked at the server. When the server cannot be reached, the revocation is kept
     * and sent later, and the rest goes ahead.
     *
     * Once called, the sign-out finishes even when the caller is cancelled, as when the screen that asked for it is
     * dropped because its account left: it runs in this repository's own scope, and the caller only waits for it.
     *
     * Throws an [IOException] when the device's storage refuses to record it; the account then stays signed in.
     */
    override suspend fun signOut(account: SignedInAccount) {
        background.async { finishSignOut(account.context.key) }.await()
    }

    /** Finish an in-flight write before sign-out clears the context. Later events must not recreate it. */
    internal suspend fun writeIfSignedIn(context: ReaderContext, write: suspend () -> Unit) {
        sessionsLock.withLock {
            if (accounts.first().any { it.context == context && !it.needsSignIn }) whole(write)
        }
    }

    private suspend fun finishSignOut(key: String) {
        val tokens = vault.read(key)
        if (tokens != null) vault.write(REVOKE_PREFIX + key, tokens)
        try {
            preferences.edit { prefs ->
                prefs.setAccounts(prefs.accounts().filterNot { it.context.key == key })
                prefs.remove(stringPreferencesKey("posting:$key"))
                prefs.remove(emojiKey(key))
                prefs.remove(displayKey(key))
                if (prefs[SHOWN] == key) prefs.remove(SHOWN)
            }
        } catch (e: IOException) {
            vault.delete(REVOKE_PREFIX + key)
            throw e
        }
        revocations.schedule()
        vault.delete(key)
        sessionsLock.withLock { sessions.remove(key) }
        database.timelines().deleteContext(key)
        outbox?.signOut(key)
        try {
            push?.signOut(key)
        } catch (_: IOException) {
            // The next synchronization drops the subscriptions of accounts that left.
            push?.schedule()
        }
        if (!sendPendingRevocations()) revocations.schedule()
    }

    /**
     * Sends the revocations kept by [signOut] when the server could not be reached. True when none is left to send.
     */
    suspend fun sendPendingRevocations(): Boolean {
        var left = false
        for (name in vault.names().filter { it.startsWith(REVOKE_PREFIX) }) {
            val tokens = vault.read(name)
            val origin = name.removePrefix(REVOKE_PREFIX).substringBefore(KEY_SEPARATOR)
            if (tokens == null || oauth.revoke(origin, tokens.refreshToken)) vault.delete(name) else left = true
        }
        return !left
    }

    /**
     * Reads again what the app shows of every account: its server's instance, its own name and picture, and how it
     * chose to show posts. All at once, so that a server that does not answer holds up only its own accounts. True
     * when everything was read.
     */
    suspend fun refresh(): Boolean = supervisorScope {
        val list = accounts.first()
        val instances = list.map { it.origin }.distinct().associateWith { async { instance(it) } }
        list.flatMap { account ->
            listOf(
                async { store { refreshInstance(account.context, instances.getValue(account.origin).await()) } },
                async {
                    account.needsSignIn ||
                        store { refreshOwn(account.context, instances.getValue(account.origin).await()) }
                },
                async { account.needsSignIn || store { refreshDisplay(account.context) } },
            )
        }.awaitAll().all { it }
    }

    /** Whether [refresh] read and stored its part; the device's storage may refuse. */
    private suspend fun store(refresh: suspend () -> Boolean): Boolean = try {
        refresh()
    } catch (_: IOException) {
        false
    }

    private suspend fun refreshInstance(context: ReaderContext, instance: Instance?): Boolean {
        if (instance == null) return false
        update(context) {
            it.copy(
                timelines = instance.offeredTimelines(),
                navigation = instance.serverNavigation(signedIn = true),
            )
        }
        return true
    }

    private suspend fun refreshOwn(context: ReaderContext, instance: Instance?): Boolean {
        val result = contextClient(engine, this, context).use { AccountsClient(it).verifyAccountCredentials() }
        if (result !is NetworkResult.Success) return false
        showOwn(context, result.data)
        if (instance != null) update(context) { it.copy(rights = result.data.rights(instance)) }
        return true
    }

    private suspend fun refreshDisplay(context: ReaderContext): Boolean {
        val result = contextClient(engine, this, context).use { PreferencesClient(it).getPreferences() }
        if (result is NetworkResult.Success) cacheDisplay(context, result.data.displayOptions())
        return result is NetworkResult.Success
    }

    /** Shows the name and picture of [own] wherever the app shows the account of [context]. */
    internal suspend fun showOwn(context: ReaderContext, own: CredentialAccount) {
        val account = own.toAccount(context.origin)
        update(context) {
            it.copy(username = account.username, displayName = account.displayName, avatar = account.avatar)
        }
    }

    /** Stops offering [timeline] to the account of [context], as when it answered 404. */
    suspend fun hide(context: ReaderContext, timeline: PublicTimeline) {
        update(context) { it.copy(timelines = it.timelines - timeline) }
    }

    private suspend fun markNeedsSignIn(context: ReaderContext) {
        if (accounts.first().none { it.context == context && !it.needsSignIn }) return
        update(context) { it.copy(needsSignIn = true, signInAsked = false) }
        push?.signOut(context.key)
    }

    internal suspend fun update(context: ReaderContext, change: (SignedInAccount) -> SignedInAccount) {
        preferences.edit { prefs ->
            val accounts = prefs.accounts()
            val changed = accounts.map { if (it.context.key == context.key) change(it) else it }
            if (changed != accounts) prefs.setAccounts(changed)
        }
    }

    private suspend fun verify(origin: String, accessToken: String): NetworkResult<CredentialAccount> {
        val bearer = ApiConfiguration(customHeaders = mapOf(HttpHeaders.Authorization to "Bearer $accessToken"))
        return apiClient(engine, origin).use { AccountsClient(it).verifyAccountCredentials(bearer) }
    }

    internal suspend fun posting(context: ReaderContext): PostingDefaults? {
        val data = preferences.data.first()[stringPreferencesKey("posting:${context.key}")] ?: return null
        return StoreJson.decodeFromString(data)
    }

    /** The language of a new post, unless one is [chosen] for it. */
    internal suspend fun newPostLanguage(context: ReaderContext, chosen: String? = null): String =
        (posting(context) ?: PostingDefaults()).newPostLanguage(deviceLocale(), chosen)

    internal suspend fun muteServer(context: ReaderContext, domain: String) {
        writeIfSignedIn(context) { database.timelines().setMutedServer(mutedServer(context, domain)) }
    }

    internal suspend fun unmuteServer(context: ReaderContext, domain: String) {
        writeIfSignedIn(context) { database.timelines().forgetMutedServer(context.key, domain, Long.MAX_VALUE) }
    }

    internal suspend fun refreshUnread(context: ReaderContext, client: HttpClient) {
        client.refreshUnread(context, database.timelines(), this)
    }

    internal suspend fun cachePosting(context: ReaderContext, defaults: PostingDefaults) {
        preferences.edit { prefs ->
            if (prefs.accounts().any { it.context == context }) {
                prefs[stringPreferencesKey("posting:${context.key}")] = StoreJson.encodeToString(defaults)
            }
        }
    }

    internal suspend fun emojiUses(context: ReaderContext): List<EmojiUse> = preferences.data.first().emojiUses(context)

    internal suspend fun useEmoji(context: ReaderContext, code: String, now: Long) {
        preferences.edit { prefs ->
            if (prefs.accounts().any { it.context == context }) {
                prefs[emojiKey(context.key)] = StoreJson.encodeToString(prefs.emojiUses(context).used(code, now))
            }
        }
    }

    private fun Preferences.emojiUses(context: ReaderContext): List<EmojiUse> {
        val stored = this[emojiKey(context.key)] ?: return emptyList()
        return StoreJson.decodeFromString(stored)
    }

    suspend fun saveNavigation(context: ReaderContext, order: NavigationOrder?) {
        update(context) { it.copy(navigationOrder = order) }
    }

    private suspend fun instance(origin: String): Instance? {
        val result = apiClient(engine, origin).use { InstanceClient(it).getInstance() }
        return (result as? NetworkResult.Success)?.data
    }

    private fun Instance.offeredTimelines() = offeredSignedInTimelines(
        local = timelines.local.toModel(),
        federated = timelines.federated.toModel(),
        singleUser = singleUser,
    )

    private fun Preferences.accounts(): List<SignedInAccount> = StoredAccounts.read(this[ACCOUNTS]).accounts

    /** Replaces the list. What this version could not read of the stored one is kept, never written over. */
    private fun MutablePreferences.setAccounts(accounts: List<SignedInAccount>) {
        val json = this[ACCOUNTS]
        val stored = StoredAccounts.read(json)
        if (!stored.readable && json != null) this[UNREADABLE] = this[UNREADABLE].orEmpty() + json
        this[ACCOUNTS] = stored.replacedBy(accounts)
    }

    private fun displayOptions(json: String): DisplayOptions? = try {
        StoreJson.decodeFromString<DisplayOptions>(json)
    } catch (_: IllegalArgumentException) {
        null
    }

    private companion object {
        val ACCOUNTS = stringPreferencesKey("accounts")
        val SHOWN = stringPreferencesKey("shown_account")

        /** The stored lists of accounts that could not be read at all, as they were. */
        val UNREADABLE = stringSetPreferencesKey("accounts_unreadable")
        val StoreJson = storeJson()

        /** The vault's name of the tokens of a signed-out account whose revocation is still to be sent. */
        const val REVOKE_PREFIX = "revoke:"
        const val KEY_SEPARATOR = '#'

        /** The vault's name of the tokens of a sign-in whose account could not be read yet. */
        const val HELD_PREFIX = "held:"

        fun displayKey(context: String) = stringPreferencesKey("display:$context")
        fun emojiKey(context: String) = stringPreferencesKey("emoji:$context")
    }
}

/** The host of an origin, with its port when it has one. */
internal fun String.host(): String = substringAfter("://")

private fun CredentialAccount.toAccount(origin: String) = SignedInAccount(
    origin = origin,
    id = id.toString(),
    username = username,
    displayName = displayName.ifEmpty { username },
    avatar = (avatar?.animated?.small ?: avatar?.small)?.url?.toString(),
)

private fun CredentialAccount.rights(instance: Instance) = AccountRights(
    createsEvents = instance.eventCreators == InstanceEventCreators.EVERYONE ||
        Permission.CREATE_EVENTS in permissions,
    startsRooms = instance.voiceEnabled && (
        instance.voiceRoomStarters == InstanceVoiceRoomStarters.EVERYONE ||
            Permission.START_VOICE_ROOMS in permissions
        ),
)

private fun NetworkError.toSignInFailure(): SignInFailure = when (this) {
    is NetworkError.Http -> SignInFailure.Refused(problem()?.title)
    is NetworkError.Serialization -> SignInFailure.Refused(null)
    is NetworkError.Network, is NetworkError.Unknown -> SignInFailure.NoAnswer
}

/** How the reader chose on the server to show posts. What follows a browser there follows the device here. */
internal fun ApiPreferences.displayOptions() = DisplayOptions(
    language = locale.takeUnless { localeFollowsBrowser },
    zone = timeZone.takeUnless { timeZoneFollowsBrowser },
    autoInsert = timelineAutoInsert,
    smallCards = linkCardSize == LinkCardSize.SMALL,
    languages = timelineLanguages,
)

/**
 * A write that has begun ends, also when the screen that asked for it is gone: the database would undo a cancelled one,
 * and the journal would go on saying that it was written.
 */
private suspend fun whole(write: suspend () -> Unit) {
    currentCoroutineContext().ensureActive()
    withContext(NonCancellable) { write() }
}

internal suspend fun AccountRepository?.writeForContext(context: ReaderContext, write: suspend () -> Unit) {
    if (this == null || context.accountId == null) whole(write) else writeIfSignedIn(context, write)
}

internal fun resolveSelection(accounts: List<SignedInAccount>, reader: Reader?, key: String?): ShownContext {
    if (reader != null && reader.context.key == key) return ShownContext.Anonymous(reader)
    val account = accounts.firstOrNull { it.context.key == key } ?: accounts.firstOrNull()
    return when {
        account != null -> ShownContext.SignedIn(account)
        reader != null -> ShownContext.Anonymous(reader)
        else -> ShownContext.None
    }
}
