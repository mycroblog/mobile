package dev.mycroblog.app.debug

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.lifecycle.lifecycleScope
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import dev.mycroblog.app.MainActivity
import dev.mycroblog.app.PendingPush
import dev.mycroblog.core.data.AccountRepository
import dev.mycroblog.core.data.NotificationRepository
import dev.mycroblog.core.data.PostRepository
import dev.mycroblog.core.data.auth.Tokens
import dev.mycroblog.core.model.SignInResult
import kotlinx.coroutines.launch

/**
 * The test seam of a debug build: it signs in to an account with tokens got without the browser, as a real sign-in
 * stores them after its code exchange (the account is read with them, kept, and shown). Only the debug build has it;
 * the UI-flow tests and the evaluators use it, since CI cannot complete a sign-in in the browser.
 */
object DebugSignIn {
    /** The intent action of [DebugSignInActivity]. */
    const val ACTION = "dev.mycroblog.app.debug.SIGN_IN"

    /** The server's origin, such as `http://localhost:8790`. */
    const val EXTRA_ORIGIN = "origin"
    const val EXTRA_ACCESS_TOKEN = "access_token"
    const val EXTRA_REFRESH_TOKEN = "refresh_token"

    /** Seconds until the access token expires; one hour (my's lifetime) when absent. */
    const val EXTRA_EXPIRES_IN = "expires_in"

    private const val DEFAULT_EXPIRES_IN = 3600L
    private const val MILLIS = 1000L

    /** Signs in to the account of [accessToken] on the server at [origin], from a test in the app's process. */
    suspend fun signIn(
        context: Context,
        origin: String,
        accessToken: String,
        refreshToken: String,
        expiresInSeconds: Long = DEFAULT_EXPIRES_IN,
    ): SignInResult {
        val accounts = EntryPointAccessors.fromApplication(context, Accounts::class.java).accounts()
        val tokens = Tokens(accessToken, refreshToken, System.currentTimeMillis() + expiresInSeconds * MILLIS)
        return accounts.addAccount(origin.trimEnd('/'), tokens)
    }

    internal suspend fun signIn(context: Context, intent: Intent): SignInResult? {
        val origin = intent.getStringExtra(EXTRA_ORIGIN) ?: return null
        val access = intent.getStringExtra(EXTRA_ACCESS_TOKEN) ?: return null
        val refresh = intent.getStringExtra(EXTRA_REFRESH_TOKEN) ?: return null
        val expiresIn = intent.getStringExtra(EXTRA_EXPIRES_IN)?.toLongOrNull()
            ?: intent.getLongExtra(EXTRA_EXPIRES_IN, DEFAULT_EXPIRES_IN)
        return signIn(context, origin, access, refresh, expiresIn)
    }

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Accounts {
        fun accounts(): AccountRepository

        fun posts(): PostRepository
        fun notifications(): NotificationRepository
        fun pendingPush(): PendingPush
    }
}

/**
 * Signs in with [DebugSignIn] from an intent, then opens the app, as from the shell:
 * `adb shell am start -a dev.mycroblog.app.debug.SIGN_IN --es origin http://localhost:8790 --es access_token ...
 * --es refresh_token ...`. Its result code is [Activity.RESULT_OK] when the account was added; the outcome is also
 * logged under the tag `DebugSignIn`.
 */
class DebugSignInActivity : androidx.activity.ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        lifecycleScope.launch {
            val result = DebugSignIn.signIn(applicationContext, intent)
            Log.i(TAG, "sign-in: ${result ?: "missing extras (origin, access_token, refresh_token)"}")
            if (result is SignInResult.SignedIn) {
                setResult(RESULT_OK)
                startActivity(
                    Intent(this@DebugSignInActivity, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                )
            } else {
                setResult(RESULT_CANCELED)
            }
            finish()
        }
    }

    private companion object {
        const val TAG = "DebugSignIn"
    }
}
