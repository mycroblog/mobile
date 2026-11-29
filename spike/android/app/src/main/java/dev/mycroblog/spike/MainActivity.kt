// Spike #2: sign in to a local my with a CIMD client_id and a claimed https redirect (Auth Tab). Throwaway code.
package dev.mycroblog.spike

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Base64
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.browser.auth.AuthTabIntent
import androidx.browser.customtabs.CustomTabsClient
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.UUID
import kotlin.concurrent.thread

private const val CLIENT_ID = "https://mobile.mycroblog.dev/oauth/client-metadata.json"
private const val REDIRECT_HOST = "mobile.mycroblog.dev"
private const val REDIRECT_PATH = "/oauth/callback"
private const val REDIRECT_URI = "https://$REDIRECT_HOST$REDIRECT_PATH"

class MainActivity : ComponentActivity() {
    private lateinit var log: TextView
    private lateinit var server: EditText
    private val prefs by lazy { getSharedPreferences("spike", MODE_PRIVATE) }

    private val launcher = AuthTabIntent.registerActivityResultLauncher(this) { result ->
        val name = when (result.resultCode) {
            AuthTabIntent.RESULT_OK -> "OK"
            AuthTabIntent.RESULT_CANCELED -> "CANCELED"
            AuthTabIntent.RESULT_VERIFICATION_FAILED -> "VERIFICATION_FAILED"
            AuthTabIntent.RESULT_VERIFICATION_TIMED_OUT -> "VERIFICATION_TIMED_OUT"
            else -> result.resultCode.toString()
        }
        note("auth tab result: $name")
        result.resultUri?.let { arrived(it, "Auth Tab") }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        server = EditText(this).apply { setText(prefs.getString("server", "https://spike-my.mycroblog.dev:8791")) }
        log = TextView(this).apply { textSize = 11f; text = prefs.getString("log", "") }
        val button = Button(this).apply { text = "Sign in"; setOnClickListener { signIn() } }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 96, 32, 32)
            addView(server); addView(button); addView(log)
        }
        setContentView(ScrollView(this).apply { addView(column) })
        handle(intent, "launch intent")
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent, "new intent")
    }

    private fun handle(intent: Intent?, via: String) {
        if (intent?.action == Intent.ACTION_VIEW) intent.data?.let { arrived(it, "App Link ($via)") }
    }

    private fun note(s: String) {
        val line = "${SimpleDateFormat("HH:mm:ss").format(Date())} $s\n"
        val all = (prefs.getString("log", "") ?: "") + line
        prefs.edit().putString("log", all).apply()
        runOnUiThread { log.text = all }
    }

    private fun b64(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

    private fun signIn() {
        val base = server.text.toString().trimEnd('/')
        val verifier = b64(ByteArray(32).also { SecureRandom().nextBytes(it) })
        val challenge = b64(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        val state = UUID.randomUUID().toString()
        prefs.edit().putString("server", base).putString("verifier", verifier).putString("state", state).apply()
        val uri = Uri.parse("$base/oauth/authorize").buildUpon()
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("client_id", CLIENT_ID)
            .appendQueryParameter("redirect_uri", REDIRECT_URI)
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("state", state)
            .build()
        val browser = CustomTabsClient.getPackageName(this, null)
        val authTab = browser != null && CustomTabsClient.isAuthTabSupported(this, browser)
        note("start: browser=$browser authTab=$authTab")
        AuthTabIntent.Builder().build().launch(launcher, uri, REDIRECT_HOST, REDIRECT_PATH)
    }

    private fun arrived(uri: Uri, via: String) {
        note("callback via $via: ${uri.toString().take(120)}")
        uri.getQueryParameter("error")?.let { return note("error: $it ${uri.getQueryParameter("error_description") ?: ""}") }
        val code = uri.getQueryParameter("code") ?: return note("no code")
        if (uri.getQueryParameter("state") != prefs.getString("state", null)) return note("state mismatch")
        note("iss: ${uri.getQueryParameter("iss")}")
        thread { exchange(code) }
    }

    private fun exchange(code: String) {
        val base = prefs.getString("server", "")!!
        val verifier = prefs.getString("verifier", "")!!
        fun e(s: String) = URLEncoder.encode(s, "UTF-8")
        val body = "grant_type=authorization_code&client_id=${e(CLIENT_ID)}&code=${e(code)}" +
            "&redirect_uri=${e(REDIRECT_URI)}&code_verifier=${e(verifier)}"
        try {
            val c = URL("$base/oauth/token").openConnection() as HttpURLConnection
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            c.outputStream.use { it.write(body.toByteArray()) }
            val status = c.responseCode
            val text = (if (status < 400) c.inputStream else c.errorStream).bufferedReader().readText()
            if (status == 200 && text.contains("access_token")) {
                note("token OK: ${Regex("\"scope\":\"([^\"]*)\"").find(text)?.groupValues?.get(1)}, refresh: ${text.contains("refresh_token")}")
            } else {
                note("token $status: ${text.take(300)}")
            }
        } catch (t: Throwable) {
            note("token request failed: $t")
        }
    }
}
