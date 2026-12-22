package dev.mycroblog.core.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import dev.mycroblog.core.api.client.AccountsClient
import dev.mycroblog.core.api.client.ApiConfiguration
import dev.mycroblog.core.api.client.InstanceClient
import dev.mycroblog.core.api.client.NetworkError
import dev.mycroblog.core.api.client.NetworkResult
import dev.mycroblog.core.api.models.CredentialAccount
import dev.mycroblog.core.api.models.Instance
import dev.mycroblog.core.api.models.InstanceEventCreators
import dev.mycroblog.core.api.models.InstanceVoiceRoomStarters
import dev.mycroblog.core.api.models.Permission
import dev.mycroblog.core.api.problem
import dev.mycroblog.core.data.auth.AccountSession
import dev.mycroblog.core.data.auth.OAuthClient
import dev.mycroblog.core.data.auth.RevocationScheduler
import dev.mycroblog.core.data.auth.TokenVault
import dev.mycroblog.core.data.auth.Tokens
import dev.mycroblog.core.data.store.StoreDatabase
import dev.mycroblog.core.model.AccountRights
import dev.mycroblog.core.model.Accounts
import dev.mycroblog.core.model.NavigationOrder
import dev.mycroblog.core.model.PublicTimeline
import dev.mycroblog.core.model.Reader
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ShownContext
import dev.mycroblog.core.model.SignInFailure
import dev.mycroblog.core.model.SignInResult
import dev.mycroblog.core.model.SignedInAccount
import dev.mycroblog.core.model.offeredSignedInTimelines
import io.ktor.client.engine.HttpClientEngine
import io.ktor.http.HttpHeaders
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer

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

    /** Shows [account], as when the user switches to it. */
    override suspend fun show(account: SignedInAccount) {
        preferences.edit { it[SHOWN] = account.context.key }
    }

    /**
     * Adds the account that [tokens] act as, on the server at [origin]: it reads the account with them, keeps them, and
     * shows it. Signing in to an account already added replaces its tokens, so that one that had to sign in again
     * works again. Signing in to the server the reader reads without an account replaces the reader's context.
     */
    suspend fun addAccount(origin: String, tokens: Tokens): SignInResult {
        val credential = when (val result = verify(origin, tokens.accessToken)) {
            is NetworkResult.Success -> result.data
            is NetworkResult.Failure -> return SignInResult.Failed(result.error.toSignInFailure())
        }
        val instance = instance(origin)
        var account = credential.toAccount(origin)
        vault.write(account.context.key, tokens)
        preferences.edit { prefs ->
            val accounts = prefs.accounts()
            val index = accounts.indexOfFirst { it.context.key == account.context.key }
            val previous = accounts.getOrNull(index)
            account = account.copy(
                timelines = instance?.offeredTimelines() ?: previous?.timelines.orEmpty(),
                navigation = instance?.serverNavigation(signedIn = true) ?: previous?.navigation,
                navigationOrder = previous?.navigationOrder,
                rights = instance?.let { credential.rights(it) } ?: previous?.rights,
            )
            prefs.setAccounts(
                if (index <
                    0
                ) {
                    accounts + account
                } else {
                    accounts.toMutableList().also { it[index] = account }
                },
            )
            prefs[SHOWN] = account.context.key
        }
        if (readers.forget(origin)) database.timelines().deleteContext(ReaderContext(origin).key)
        push?.schedule()
        return SignInResult.SignedIn(account)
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
     */
    override suspend fun signOut(account: SignedInAccount) {
        background.async { finishSignOut(account.context.key) }.await()
    }

    /** Finish an in-flight write before sign-out clears the context. Later events must not recreate it. */
    internal suspend fun writeIfSignedIn(context: ReaderContext, write: suspend () -> Unit) {
        sessionsLock.withLock {
            if (accounts.first().any { it.context == context && !it.needsSignIn }) write()
        }
    }

    private suspend fun finishSignOut(key: String) {
        val tokens = vault.read(key)
        if (tokens != null) {
            vault.write(REVOKE_PREFIX + key, tokens)
            revocations.schedule()
        }
        preferences.edit { prefs ->
            prefs.setAccounts(prefs.accounts().filterNot { it.context.key == key })
            prefs.remove(stringPreferencesKey("posting:$key"))
            if (prefs[SHOWN] == key) prefs.remove(SHOWN)
        }
        vault.delete(key)
        sessionsLock.withLock { sessions.remove(key) }
        database.timelines().deleteContext(key)
        outbox?.signOut(key)
        push?.signOut(key)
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

    /** Reads the instance of each account's server again, and remembers the timelines it offers the account. */
    suspend fun refreshInstances() {
        for (account in accounts.first()) {
            val instance = instance(account.origin) ?: continue
            val session = session(account.context)?.takeUnless { account.needsSignIn }
            val credential = session?.let { signedIn ->
                authorizedClient(engine, signedIn).use { AccountsClient(it).verifyAccountCredentials() }
            } as? NetworkResult.Success
            update(account.context) {
                it.copy(
                    rights = credential?.data?.rights(instance) ?: it.rights,
                    timelines = instance.offeredTimelines(),
                    navigation = instance.serverNavigation(signedIn = true),
                )
            }
        }
    }

    /** Stops offering [timeline] to the account of [context], as when it answered 404. */
    suspend fun hide(context: ReaderContext, timeline: PublicTimeline) {
        update(context) { it.copy(timelines = it.timelines - timeline) }
    }

    private suspend fun markNeedsSignIn(context: ReaderContext) {
        update(context) { it.copy(needsSignIn = true) }
        push?.signOut(context.key)
    }

    internal suspend fun update(context: ReaderContext, change: (SignedInAccount) -> SignedInAccount) {
        preferences.edit { prefs ->
            prefs.setAccounts(prefs.accounts().map { if (it.context.key == context.key) change(it) else it })
        }
    }

    private suspend fun verify(origin: String, accessToken: String): NetworkResult<CredentialAccount> {
        val bearer = ApiConfiguration(customHeaders = mapOf(HttpHeaders.Authorization to "Bearer $accessToken"))
        return apiClient(engine, origin).use { AccountsClient(it).verifyAccountCredentials(bearer) }
    }

    internal suspend fun posting(context: ReaderContext): dev.mycroblog.core.model.PostingDefaults? {
        val data = preferences.data.first()[stringPreferencesKey("posting:${context.key}")] ?: return null
        return StoreJson.decodeFromString(data)
    }

    internal suspend fun expireQuotes(context: ReaderContext) {
        writeIfSignedIn(context) { database.timelines().expireQuotes(context.key, null, null) }
    }

    internal suspend fun cachePosting(context: ReaderContext, defaults: dev.mycroblog.core.model.PostingDefaults) {
        preferences.edit { prefs ->
            if (prefs.accounts().any { it.context == context }) {
                prefs[stringPreferencesKey("posting:${context.key}")] = StoreJson.encodeToString(defaults)
            }
        }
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

    private fun Preferences.accounts(): List<SignedInAccount> {
        val json = this[ACCOUNTS] ?: return emptyList()
        return try {
            StoreJson.decodeFromString(AccountList, json)
        } catch (_: SerializationException) {
            emptyList()
        } catch (_: IllegalArgumentException) {
            emptyList()
        }
    }

    private fun androidx.datastore.preferences.core.MutablePreferences.setAccounts(accounts: List<SignedInAccount>) {
        this[ACCOUNTS] = StoreJson.encodeToString(AccountList, accounts)
    }

    private companion object {
        val ACCOUNTS = stringPreferencesKey("accounts")
        val SHOWN = stringPreferencesKey("shown_account")
        val AccountList = ListSerializer(SignedInAccount.serializer())
        val StoreJson = storeJson()

        /** The vault's name of the tokens of a signed-out account whose revocation is still to be sent. */
        const val REVOKE_PREFIX = "revoke:"
        const val KEY_SEPARATOR = '#'
    }
}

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

internal suspend fun AccountRepository?.writeForContext(context: ReaderContext, write: suspend () -> Unit) {
    if (this == null || context.accountId == null) write() else writeIfSignedIn(context, write)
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
