package dev.mycroblog.app

import android.util.Base64
import dev.mycroblog.core.data.auth.OAuthConfig
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.random.Random
import org.json.JSONObject

/**
 * The local my at [origin] as a person reaches it in a browser, without one: its HTML sign-in and consent screens,
 * driven over HTTP from the test, so that a UI flow gets tokens of the app's own client (OAuthConfig.Default, the
 * client the app refreshes and revokes with) to give the debug sign-in seam.
 *
 * my rate-limits sign-ins by client IP and by account: every request comes from one random private IP, which the
 * local my takes from X-Forwarded-For, and a test signs each person in at most once. The Android UI flows sign in
 * layla and ren of my's seed.
 */
class HeadlessMy(private val origin: String) {
    private val clientIp = "10.${Random.nextInt(256)}.${Random.nextInt(256)}.${Random.nextInt(1, 255)}"
    private val client = OAuthConfig.Default

    /** The tokens my issued, as `/oauth/token` answers them. */
    data class Tokens(val accessToken: String, val refreshToken: String, val expiresIn: Long)

    private class Answer(val status: Int, val location: String?, val cookies: List<String>, val body: String)

    private fun request(
        url: String,
        cookies: Map<String, String> = emptyMap(),
        form: Map<String, String>? = null,
        headers: Map<String, String> = emptyMap(),
    ): Answer {
        val connection = URL(if (url.startsWith("/")) "$origin$url" else url).openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 15_000
        connection.readTimeout = 15_000
        connection.setRequestProperty("X-Forwarded-For", clientIp)
        if (cookies.isNotEmpty()) {
            connection.setRequestProperty("Cookie", cookies.entries.joinToString("; ") { "${it.key}=${it.value}" })
        }
        headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
        try {
            if (form != null) {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                connection.outputStream.use { it.write(encode(form).toByteArray()) }
            }
            val status = connection.responseCode
            val body = (if (status < 400) connection.inputStream else connection.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            val setCookies = connection.headerFields.entries
                .filter { it.key.equals("Set-Cookie", ignoreCase = true) }.flatMap { it.value }
            return Answer(status, connection.getHeaderField("Location"), setCookies, body)
        } catch (e: java.io.IOException) {
            throw AssertionError("the test could not reach $url", e)
        } finally {
            connection.disconnect()
        }
    }

    private fun encode(fields: Map<String, String>): String = fields.entries.joinToString("&") {
        "${URLEncoder.encode(it.key, "UTF-8")}=${URLEncoder.encode(it.value, "UTF-8")}"
    }

    private fun base64Url(bytes: ByteArray): String =
        Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

    /** Signs [username] in once, approves the app's client, and exchanges the code for tokens. */
    fun signIn(username: String): Tokens {
        val cookies = mutableMapOf<String, String>()
        fun keep(answer: Answer): Answer {
            for (cookie in answer.cookies) {
                val pair = cookie.substringBefore(';')
                val at = pair.indexOf('=')
                if (at > 0) cookies[pair.substring(0, at)] = pair.substring(at + 1)
            }
            return answer
        }
        fun location(answer: Answer, what: String): String {
            check(answer.status == 303 && answer.location != null) {
                "expected a 303 from $what, got ${answer.status}: ${answer.body.take(400)}"
            }
            return answer.location!!
        }
        fun screen(answer: Answer): JSONObject {
            val data = Regex("""<script type="application/json" id="auth">([\s\S]*?)</script>""").find(answer.body)
                ?: throw AssertionError("no auth data in the ${answer.status} answer: ${answer.body.take(400)}")
            return JSONObject(data.groupValues[1])
        }
        val sameOrigin = mapOf("Origin" to origin, "Sec-Fetch-Site" to "same-origin")

        val verifier = base64Url(ByteArray(32).also { SecureRandom().nextBytes(it) })
        val challenge = base64Url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        val state = base64Url(ByteArray(16).also { SecureRandom().nextBytes(it) })
        val authorize = "/oauth/authorize?" + encode(
            mapOf(
                "response_type" to "code",
                "client_id" to client.clientId,
                "redirect_uri" to client.redirectUri,
                "code_challenge" to challenge,
                "code_challenge_method" to "S256",
                "scope" to client.scope,
                "state" to state,
            ),
        )
        val signIn = screen(keep(request(location(keep(request(authorize)), authorize), cookies)))
        val signedIn = keep(
            request(
                "/auth/sign_in",
                cookies,
                mapOf(
                    "csrf_token" to signIn.getString("csrfToken"),
                    "return_to" to signIn.optString("returnTo", authorize),
                    "email" to "$username@demo.test",
                    "password" to "demo-password-$username",
                ),
                sameOrigin,
            ),
        )
        val consentScreen = screen(keep(request(location(signedIn, "the sign-in of $username"), cookies)))
        check(consentScreen.getString("screen") == "authorize") { "expected the consent screen, got $consentScreen" }
        val consent = consentScreen.getJSONObject("consent")
        val approved = request(
            "/oauth/authorize",
            cookies,
            mapOf(
                "csrf_token" to consentScreen.getString("csrfToken"),
                "client_id" to consent.getString("clientId"),
                "redirect_uri" to consent.getString("redirectUri"),
                "scope" to consent.getString("scope"),
                "state" to consent.getString("state"),
                "code_challenge" to consent.getString("codeChallenge"),
                "code_challenge_method" to consent.getString("codeChallengeMethod"),
                "response_type" to consent.getString("responseType"),
                "decision" to "approve",
            ),
            sameOrigin,
        )
        val callback = android.net.Uri.parse(location(approved, "the consent of $username"))
        check(callback.getQueryParameter("state") == state) { "the state came back wrong: $callback" }
        val code = callback.getQueryParameter("code") ?: throw AssertionError("no code in $callback")

        val token = request(
            "/oauth/token",
            form = mapOf(
                "grant_type" to "authorization_code",
                "code" to code,
                "redirect_uri" to client.redirectUri,
                "client_id" to client.clientId,
                "code_verifier" to verifier,
            ),
        )
        check(token.status == 200) { "/oauth/token answered ${token.status}: ${token.body}" }
        val tokens = JSONObject(token.body)
        return Tokens(tokens.getString("access_token"), tokens.getString("refresh_token"), tokens.getLong("expires_in"))
    }

    /** Change a post independently of the running app, through the local server. */
    fun changePost(token: String, id: String? = null, text: String? = null): String {
        val path = if (id == null) "/statuses" else "/statuses/$id"
        val connection = URL("$origin/api/v1$path").openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 15_000
        connection.readTimeout = 15_000
        connection.setRequestProperty("Authorization", "Bearer $token")
        connection.setRequestProperty("X-Forwarded-For", clientIp)
        try {
            connection.requestMethod = when {
                id == null -> "POST"
                text == null -> "DELETE"
                else -> "PUT"
            }
            if (text != null) {
                val body = JSONObject().put("text", text)
                if (id == null) body.put("visibility", "unlisted")
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val expected = when {
                id == null -> 201
                text == null -> 204
                else -> 200
            }
            check(connection.responseCode == expected) {
                "Changing a test post returned ${connection.responseCode}, expected $expected"
            }
            return id ?: JSONObject(connection.inputStream.bufferedReader().use { it.readText() }).getString("id")
        } finally {
            connection.disconnect()
        }
    }

    fun hasPhoto(token: String, author: String, marker: String): Boolean {
        val answer = request("/api/v1/timelines/home", headers = mapOf("Authorization" to "Bearer $token"))
        check(answer.status == 200) { "Home returned ${answer.status}" }
        val posts = JSONObject(answer.body).getJSONArray("items")
        return (0 until posts.length()).any { index ->
            val post = posts.getJSONObject(index)
            val content = post.getString("content")
            post.getJSONObject("account").getString("id") == author &&
                "Shared photo $marker" in content && "https://example.org/photo/$marker" in content &&
                post.getJSONArray("media_attachments").getJSONObject(0).getString("type") == "image"
        }
    }

    /** Revokes [token] of the app's client, as when the person ends the app's sign-in on another device. */
    fun revoke(token: String) {
        val answer = request("/oauth/revoke", form = mapOf("token" to token, "client_id" to client.clientId))
        check(answer.status == 200) { "my answered ${answer.status} to the revocation: ${answer.body}" }
    }

    /** The status of `GET /api/v1/accounts/verify_credentials` with [accessToken]. */
    fun verifyCredentials(accessToken: String): Int {
        val connection = URL("$origin/api/v1/accounts/verify_credentials").openConnection() as HttpURLConnection
        connection.setRequestProperty("Authorization", "Bearer $accessToken")
        connection.setRequestProperty("X-Forwarded-For", clientIp)
        connection.connectTimeout = 15_000
        connection.readTimeout = 15_000
        return try {
            connection.responseCode
        } finally {
            connection.disconnect()
        }
    }
}
