package dev.mycroblog.core.data

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.http.parameters
import java.io.IOException
import kotlin.random.Random
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * The local my as a person reaches it in a browser, without one: its HTML sign-in and consent screens, driven over
 * HTTP, so that a test gets an authorization code for an authorize URL the app makes.
 *
 * my rate-limits sign-ins and registrations by client IP and sign-ins by account. Every request of a run, the app's
 * too ([engine]), comes from one random private IP, which the local my takes from X-Forwarded-For as it is sent from
 * this machine; and each person signs in at most once per run ([Person]), then approves as many authorizations as
 * the tests need in that session. The Android tests sign in layla and ren of my's seed.
 */
object HeadlessMy {
    private val clientIp = "10.${Random.nextInt(256)}.${Random.nextInt(256)}.${Random.nextInt(1, 255)}"

    /**
     * An engine for the app's classes whose requests come from this run's client IP, and fail with no answer while
     * [offline].
     */
    fun engine(offline: () -> Boolean = { false }): HttpClientEngine = OkHttp.create {
        addInterceptor { chain ->
            if (offline()) throw IOException("offline: the test cut the app off from ${chain.request().url}")
            chain.proceed(chain.request().newBuilder().header("X-Forwarded-For", clientIp).build())
        }
    }

    private val http = HttpClient(engine()) {
        followRedirects = false
        expectSuccess = false
    }

    val layla by lazy { Person("layla") }
    val ren by lazy { Person("ren") }

    /** The status of `GET /api/v1/accounts/verify_credentials` with [accessToken], and its answer. */
    suspend fun verifyCredentials(accessToken: String, origin: String = LocalMy.url): Pair<Int, JsonObject?> {
        val response = http.get("$origin/api/v1/accounts/verify_credentials") { bearerAuth(accessToken) }
        val body = response.bodyAsText()
        return response.status.value to if (response.status.value == 200) json(body) else null
    }

    /** Simulate a second client while the app reads its Home stream. */
    suspend fun changePost(
        token: String,
        id: String? = null,
        text: String? = null,
        visibility: String = "unlisted",
        poll: List<String>? = null,
    ): String {
        val path = if (id == null) "/statuses" else "/statuses/$id"
        val response = http.request("${LocalMy.url}/api/v1$path") {
            method = when {
                id == null -> HttpMethod.Post
                text == null -> HttpMethod.Delete
                else -> HttpMethod.Put
            }
            bearerAuth(token)
            if (text != null) {
                contentType(ContentType.Application.Json)
                setBody(
                    buildJsonObject {
                        put("text", text)
                        if (id == null) put("visibility", visibility)
                        if (poll != null) {
                            put(
                                "poll",
                                buildJsonObject {
                                    put("options", JsonArray(poll.map { JsonPrimitive(it) }))
                                    put("expires_in", 600)
                                },
                            )
                        }
                    }.toString(),
                )
            }
        }
        val expected = when {
            id == null -> 201
            text == null -> 204
            else -> 200
        }
        val body = response.bodyAsText()
        check(response.status.value == expected) {
            "Changing a test post returned ${response.status}, expected $expected"
        }
        return id ?: json(body).getValue("id").jsonPrimitive.content
    }

    /** The second person interacts with another account on the demo server. */
    suspend fun interact(token: String, path: String, remove: Boolean = false) {
        val response = http.request("${LocalMy.url}/api/v1/$path") {
            method = if (remove) HttpMethod.Delete else HttpMethod.Post
            bearerAuth(token)
        }
        response.bodyAsText()
        check(response.status.value == 200) { "$path returned ${response.status}" }
    }

    /** Revokes [token] of the client [clientId] at my's revocation endpoint, as another device of the person may. */
    suspend fun revoke(token: String, clientId: String) {
        val response = http.submitForm(
            "${LocalMy.url}/oauth/revoke",
            parameters {
                append("token", token)
                append("client_id", clientId)
            },
        )
        check(response.status.value == 200) {
            "my answered ${response.status} to the revocation: ${response.bodyAsText()}"
        }
    }

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    /** A person of my's seed, signed in to my's HTML screens once, in a session of their own. */
    class Person(val username: String) {
        private val cookies = mutableMapOf<String, String>()
        private var signedIn = false

        private suspend fun send(response: HttpResponse): HttpResponse {
            for (cookie in response.headers.getAll(HttpHeaders.SetCookie).orEmpty()) {
                val pair = cookie.substringBefore(';')
                val at = pair.indexOf('=')
                if (at > 0) cookies[pair.substring(0, at)] = pair.substring(at + 1)
            }
            return response
        }

        private suspend fun get(url: String): HttpResponse = send(
            http.get(if (url.startsWith("/")) "${LocalMy.url}$url" else url) { cookie() },
        )

        private suspend fun post(path: String, fields: Map<String, String>): HttpResponse = send(
            http.submitForm(
                "${LocalMy.url}$path",
                parameters { fields.forEach { (name, value) -> append(name, value) } },
            ) {
                cookie()
                header(HttpHeaders.Origin, LocalMy.url)
                header("Sec-Fetch-Site", "same-origin")
            },
        )

        private fun io.ktor.client.request.HttpRequestBuilder.cookie() {
            if (cookies.isNotEmpty()) {
                header(HttpHeaders.Cookie, cookies.entries.joinToString("; ") { "${it.key}=${it.value}" })
            }
        }

        private fun location(response: HttpResponse, what: String): String {
            val location = response.headers[HttpHeaders.Location]
            check(response.status.value == 303 && location != null) {
                "expected a 303 from $what, got ${response.status}"
            }
            return location
        }

        /** The data of my's HTML auth screen of [response]. */
        private suspend fun screen(response: HttpResponse): JsonObject {
            val html = response.bodyAsText()
            val data = Regex("""<script type="application/json" id="auth">([\s\S]*?)</script>""").find(html)
                ?: error(
                    "no auth data in the ${response.status} answer of ${response.call.request.url}: ${html.take(400)}",
                )
            return json(data.groupValues[1])
        }

        private fun JsonObject.text(name: String): String = getValue(name).jsonPrimitive.content

        /**
         * Opens [authorizeUrl] as the person's browser would, signs in the first time, approves the consent screen,
         * and answers the redirect my sends back, with its `code`, `state` and `iss`.
         */
        suspend fun approve(authorizeUrl: String): Url {
            var answer = get(authorizeUrl)
            while (answer.status.value == 303) {
                val next = location(answer, authorizeUrl)
                if (!next.contains("/auth/sign_in")) {
                    answer = get(next)
                    continue
                }
                check(!signedIn) { "$username was asked to sign in twice in one run" }
                val signIn = screen(get(next))
                val signedInAnswer = post(
                    "/auth/sign_in",
                    mapOf(
                        "csrf_token" to signIn.text("csrfToken"),
                        "return_to" to signIn.text("returnTo"),
                        "email" to "$username@demo.test",
                        "password" to "demo-password-$username",
                    ),
                )
                signedIn = true
                answer = get(location(signedInAnswer, "the sign-in of $username"))
            }
            val consentScreen = screen(answer)
            check(consentScreen.text("screen") == "authorize") { "expected the consent screen, got $consentScreen" }
            val consent = consentScreen.getValue("consent").jsonObject
            val approved = post(
                "/oauth/authorize",
                mapOf(
                    "csrf_token" to consentScreen.text("csrfToken"),
                    "client_id" to consent.text("clientId"),
                    "redirect_uri" to consent.text("redirectUri"),
                    "scope" to consent.text("scope"),
                    "state" to consent.text("state"),
                    "code_challenge" to consent.text("codeChallenge"),
                    "code_challenge_method" to consent.text("codeChallengeMethod"),
                    "response_type" to consent.text("responseType"),
                    "decision" to "approve",
                ),
            )
            return Url(location(approved, "the consent of $username"))
        }
    }
}
