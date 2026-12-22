package dev.mycroblog.core.data.auth

import dev.mycroblog.core.model.ReaderContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The outcome of [AccountSession.refresh]. */
sealed interface RefreshResult {
    /** The access token to use now: a new one, or one another refresh got first. */
    data class Refreshed(val accessToken: String) : RefreshResult

    /** The refresh token expired or was revoked: the account must sign in again (ADR-0007 §4). */
    data object Expired : RefreshResult

    /** No answer came, or the server refused for another reason; the tokens are kept, to be tried again. */
    data object Failed : RefreshResult
}

/**
 * The tokens of one account (ADR-0007 §3, §4), kept in [vault] as the account's [context] key, and their refresh: one
 * at a time, in the one process every entry point of the Android app runs in. A refresh reads the vault again under
 * the lock and uses a token another refresh got, and keeps the new tokens as soon as they arrive. When the refresh
 * token no longer works or the tokens cannot be read, the tokens are forgotten and [onExpired] marks the account as
 * needing to sign in again.
 */
class AccountSession internal constructor(
    val context: ReaderContext,
    private val vault: TokenVault,
    private val oauth: OAuthClient,
    private val onExpired: suspend () -> Unit,
    private val now: () -> Long,
) {
    private val refreshing = Mutex()

    private val name: String
        get() = context.key

    /** The access token, or null when the account has none (it must sign in again). */
    suspend fun accessToken(): String? = vault.read(name)?.accessToken

    /**
     * An access token that has not expired yet as far as the device's clock knows: the stored one, or a new one when
     * it is about to expire. Null when the account has none, or the refresh failed.
     */
    suspend fun validAccessToken(): String? {
        val tokens = vault.read(name) ?: return (refresh(null) as? RefreshResult.Refreshed)?.accessToken
        if (tokens.expiresAtMillis - EARLY_MILLIS > now()) return tokens.accessToken
        return (refresh(tokens.accessToken) as? RefreshResult.Refreshed)?.accessToken
    }

    /**
     * Refreshes the tokens after the server refused the access token [used] (or it expired). When another refresh
     * replaced [used] in the meantime, its token is used and nothing is sent.
     */
    suspend fun refresh(used: String?): RefreshResult = refreshing.withLock {
        val tokens = vault.read(name) ?: run {
            // The tokens can no longer be read, as when the key of the Keystore is gone.
            withContext(NonCancellable) { onExpired() }
            return@withLock RefreshResult.Expired
        }
        if (used != null && tokens.accessToken != used) return@withLock RefreshResult.Refreshed(tokens.accessToken)
        when (val result = oauth.refresh(context.origin, tokens.refreshToken)) {
            is TokenResult.Issued -> {
                withContext(NonCancellable) { vault.write(name, result.tokens) }
                RefreshResult.Refreshed(result.tokens.accessToken)
            }

            TokenResult.InvalidGrant -> {
                // A screen can disappear while the Keystore IO returns. Finish both local changes
                // under the session lock so the next screen never sees a signed-in account without tokens.
                withContext(NonCancellable) {
                    vault.delete(name)
                    onExpired()
                }
                RefreshResult.Expired
            }

            TokenResult.NoAnswer, is TokenResult.Refused -> RefreshResult.Failed
        }
    }

    private companion object {
        /** How long before its expiry an access token is refreshed, for a clock that runs a little off. */
        const val EARLY_MILLIS = 60_000L
    }
}
