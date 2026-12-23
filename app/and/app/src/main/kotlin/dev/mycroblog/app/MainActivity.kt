package dev.mycroblog.app

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.browser.auth.AuthTabIntent
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dagger.hilt.android.AndroidEntryPoint
import dev.mycroblog.app.navigation.MycroblogRoot
import dev.mycroblog.app.navigation.RootViewModel
import dev.mycroblog.core.data.SignInRepository
import dev.mycroblog.core.designsystem.MycroblogTheme
import dev.mycroblog.core.model.ServerAddress
import dev.mycroblog.core.model.SignInFailure
import dev.mycroblog.core.social.EmojiLibrary
import dev.mycroblog.core.social.PrepareEmoji
import javax.inject.Inject
import kotlinx.coroutines.launch

/**
 * The main activity of the app (ADR-0010 §1). It opens a server's sign-in page in the Auth Tab (ADR-0004 §2), whose
 * result comes back to the launcher it registers at every creation, so that a sign-in whose process ended while the
 * browser was open still completes. A browser without the Auth Tab opens a Custom Tab instead, and the server's
 * redirect then comes as an App Link to this activity. Each sign-in asks for ephemeral browsing, as iOS's sign-in
 * session is ephemeral; a browser without it shares its cookies with the sign-in page.
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject
    lateinit var signIn: SignInRepository

    @Inject lateinit var push: PushNotifications

    @Inject lateinit var reads: PushReads

    @Inject lateinit var emoji: EmojiLibrary

    private val root by viewModels<RootViewModel>()
    private val requestPush = mutableStateOf<(() -> Unit)?>(null)
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        updateNotifications()
    }

    override fun onResume() {
        super.onResume()
        updateNotifications()
    }

    private fun updateNotifications() {
        push.synchronize()
        requestPush.value = if (push.configured && !push.enabled) ::enableNotifications else null
    }

    private fun enableNotifications() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            (
                !getPreferences(MODE_PRIVATE).getBoolean("askedForNotifications", false) ||
                    shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)
                )
        ) {
            getPreferences(MODE_PRIVATE).edit { putBoolean("askedForNotifications", true) }
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName),
            )
        }
    }

    private val authTab = AuthTabIntent.registerActivityResultLauncher(this) { result ->
        when (result.resultCode) {
            AuthTabIntent.RESULT_OK -> result.resultUri?.let { complete(it.toString()) }

            // A Custom Tab of the fallback answers this when it closes, and its redirect may still come as an App Link,
            // so the sign-in started is kept.
            AuthTabIntent.RESULT_CANCELED -> signIn.fail(SignInFailure.Cancelled)

            else -> signIn.fail(SignInFailure.NoBrowser)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // A recreated activity is handed the intent it was first started with, which was handled then.
        if (savedInstanceState == null) handleLink(intent)
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { reads.follow() } }
        val uriHandler = CustomTabsUriHandler(this)
        setContent {
            PrepareEmoji(emoji)
            MycroblogTheme {
                CompositionLocalProvider(LocalUriHandler provides uriHandler) {
                    MycroblogRoot(onSignIn = ::startSignIn, requestPush = requestPush.value, viewModel = root)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleLink(intent)
    }

    /** Opens the sign-in page of the server at [address], unless a sign-in is under way. */
    private fun startSignIn(address: ServerAddress) {
        lifecycleScope.launch {
            val url = signIn.start(address)?.toUri() ?: return@launch
            val browser = CustomTabsClient.getPackageName(this@MainActivity, null)
            if (browser == null) {
                signIn.fail(SignInFailure.NoBrowser)
                return@launch
            }
            val redirect = signIn.redirectUri
            try {
                signInTab(browser).launch(authTab, url, redirect.host, redirect.path)
            } catch (_: ActivityNotFoundException) {
                signIn.fail(SignInFailure.NoBrowser)
            }
        }
    }

    /** Only the registered HTTPS callback can complete OAuth. Custom links require an explicit choice. */
    private fun handleLink(intent: Intent?) {
        val data = intent?.takeIf { it.action == Intent.ACTION_VIEW }?.dataString ?: return
        if (data.startsWith("mycroblog:")) {
            root.reviewLogin(data)
        } else if (signIn.isRedirect(data)) {
            root.dismissLogin()
            complete(data)
        }
    }

    private fun complete(redirect: String) {
        signIn.completeInBackground(redirect)
    }
}

/**
 * The tab of a sign-in, in [browser]. Without a browser named, Android gives the page to the server's PWA when it is
 * installed, which cannot return the redirect to the app.
 *
 * Ephemeral, where the browser supports it: the sign-in page shares no cookies with the browser, so that adding another
 * account of the same server signs in afresh rather than as the one signed in there.
 */
internal fun signInTab(browser: String): AuthTabIntent =
    AuthTabIntent.Builder().setEphemeralBrowsingEnabled(true).build().apply { intent.setPackage(browser) }

/** Opens the links of posts (mentions, hashtags, URLs) in a Custom Tab, the in-app browser. */
private class CustomTabsUriHandler(private val context: Context) : UriHandler {
    override fun openUri(uri: String) {
        try {
            CustomTabsIntent.Builder().build().launchUrl(context, uri.toUri())
        } catch (_: ActivityNotFoundException) {
            // No browser is installed: the link cannot be opened, and the post stays as it is.
        }
    }
}
