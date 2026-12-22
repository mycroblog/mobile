package dev.mycroblog.core.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import dev.mycroblog.core.data.auth.OAuthClient
import dev.mycroblog.core.data.auth.Pkce
import dev.mycroblog.core.data.auth.TokenResult
import dev.mycroblog.core.data.auth.randomToken
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ServerAddress
import dev.mycroblog.core.model.SignInFailure
import dev.mycroblog.core.model.SignInResult
import dev.mycroblog.core.model.SignInSource
import dev.mycroblog.core.model.SignInStatus
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Signing in with OAuth (ADR-0004): [start] makes the authorization URL to open in the browser, and [complete] takes
 * the redirect it answers with, checks it, exchanges its code and adds the account. What [start] made (the server,
 * the `state` and the PKCE verifier) is kept in [preferences], so that a sign-in whose app process ended while the
 * browser was open still completes.
 */
@Singleton
class SignInRepository @Inject constructor(
    private val oauth: OAuthClient,
    private val accounts: AccountRepository,
    @param:SignInPreferences private val preferences: DataStore<Preferences>,
) : SignInSource {
    private val state = MutableStateFlow<SignInStatus>(SignInStatus.Idle)
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val exchanges = AtomicInteger()

    /** Where signing in is. */
    override val status: StateFlow<SignInStatus> = state.asStateFlow()

    /** The redirect URI the server answers to, for the browser to hand back to the app. */
    val redirectUri: URI
        get() = URI(oauth.config.redirectUri)

    /**
     * Starts a sign-in to the server at [address]: the URL of its authorization page, to open in the browser. Null
     * while another one is under way, whose answer a second one would refuse, or when it could not be recorded.
     */
    suspend fun start(address: ServerAddress): String? {
        val begun = SignInStatus.InProgress(address.origin)
        while (true) {
            val current = state.value
            if (current is SignInStatus.InProgress) return null
            if (state.compareAndSet(current, begun)) break
        }
        val pkce = Pkce.generate()
        val token = randomToken(STATE_BYTES)
        try {
            preferences.edit {
                it[ORIGIN] = address.origin
                it[STATE] = token
                it[VERIFIER] = pkce.verifier
            }
        } catch (e: CancellationException) {
            state.compareAndSet(begun, SignInStatus.Idle)
            throw e
        } catch (_: IOException) {
            fail(SignInFailure.NotSaved)
            return null
        }
        return oauth.authorizeUrl(address.origin, pkce, token)
    }

    /**
     * Completes the sign-in with the [redirect] the server answered with: it checks its `state` and its issuer (RFC
     * 9207), exchanges its code, and adds the account. A redirect for no sign-in under way is refused.
     */
    suspend fun complete(redirect: String): SignInResult = exchanging { completeChecked(redirect) }

    /** Reads the account again of a sign-in that ended with [SignInFailure.AccountUnread]. */
    fun retryAccount() {
        background.launch {
            val origin = accounts.heldSignIn() ?: return@launch
            state.value = SignInStatus.InProgress(origin)
            exchanging { accounts.resumeSignIn(origin) }
        }
    }

    /** Gives up a sign-in that ended with [SignInFailure.AccountUnread]: the server forgets it too. */
    fun abandonAccount() {
        state.value = SignInStatus.Idle
        background.launch { accounts.abandonSignIns() }
    }

    /** Offers again a sign-in whose account was still to be read when the process ended. */
    suspend fun restore() {
        val origin = accounts.heldSignIn() ?: return
        val unread = SignInFailure.AccountUnread(origin.host(), SignInFailure.NoAnswer)
        state.compareAndSet(SignInStatus.Idle, SignInStatus.Finished(SignInResult.Failed(unread)))
    }

    /** Runs [work], the part of a sign-in after the browser, and says how it ended. The browser closing says nothing. */
    private suspend fun exchanging(work: suspend () -> SignInResult): SignInResult {
        exchanges.incrementAndGet()
        val result = try {
            work()
        } catch (_: IOException) {
            failed(SignInFailure.NotSaved)
        } finally {
            exchanges.decrementAndGet()
        }
        state.value = SignInStatus.Finished(result)
        return result
    }

    /**
     * Completes the sign-in with [redirect] as [complete] does, in the background of the process, so that it finishes
     * even when the screen that received the redirect goes away: the code can be exchanged only once.
     */
    fun completeInBackground(redirect: String) {
        background.launch { complete(redirect) }
    }

    /** The sign-in ended without a redirect, for [failure], as when the user closed the browser. */
    fun fail(failure: SignInFailure) {
        if (exchanges.get() == 0) state.value = SignInStatus.Finished(SignInResult.Failed(failure))
    }

    /** The screens showed how the last sign-in ended, [shown]. One that ended since is still to be shown. */
    fun acknowledge(shown: SignInStatus.Finished) {
        state.compareAndSet(shown, SignInStatus.Idle)
    }

    /** Whether [uri] is a redirect of a sign-in: the redirect URI, with its query. */
    fun isRedirect(uri: String): Boolean {
        val parsed = parse(uri) ?: return false
        val expected = redirectUri
        return parsed.scheme == expected.scheme && parsed.host == expected.host && parsed.path == expected.path
    }

    private suspend fun completeChecked(redirect: String): SignInResult {
        val uri = parse(redirect) ?: return failed(SignInFailure.Mismatch)
        val query = uri.rawQuery.orEmpty().split('&').filter { it.isNotEmpty() }.associate {
            val (name, value) = if ('=' in it) it.substringBefore('=') to it.substringAfter('=') else it to ""
            decode(name) to decode(value)
        }
        val pending = preferences.data.first()
        val origin = pending[ORIGIN] ?: return failed(SignInFailure.Mismatch)
        if (query["state"] == null || query["state"] != pending[STATE]) return failed(SignInFailure.Mismatch)
        state.value = SignInStatus.InProgress(origin)
        // The redirect is for this sign-in: what it was started with is no longer needed, whatever comes next.
        val verifier = pending[VERIFIER]
        preferences.edit { it.clear() }
        query["error"]?.let { error ->
            return failed(
                if (error ==
                    "access_denied"
                ) {
                    SignInFailure.Denied
                } else {
                    SignInFailure.Refused(query["error_description"])
                },
            )
        }
        if (query["iss"] != origin) return failed(SignInFailure.Mismatch)
        val code = query["code"] ?: return failed(SignInFailure.Mismatch)
        verifier ?: return failed(SignInFailure.Mismatch)
        return when (val tokens = oauth.exchangeCode(origin, code, verifier)) {
            is TokenResult.Issued -> accounts.addAccount(origin, tokens.tokens)
            TokenResult.NoAnswer -> failed(SignInFailure.NoAnswer)
            TokenResult.InvalidGrant -> failed(SignInFailure.Refused(null))
            is TokenResult.Refused -> failed(SignInFailure.Refused(tokens.description))
        }
    }

    private fun failed(failure: SignInFailure) = SignInResult.Failed(failure)

    private companion object {
        const val STATE_BYTES = 16
        val ORIGIN = stringPreferencesKey("origin")
        val STATE = stringPreferencesKey("state")
        val VERIFIER = stringPreferencesKey("verifier")

        fun parse(uri: String): URI? = try {
            URI(uri)
        } catch (_: URISyntaxException) {
            null
        }

        fun decode(value: String): String = URLDecoder.decode(value, "UTF-8")
    }
}
