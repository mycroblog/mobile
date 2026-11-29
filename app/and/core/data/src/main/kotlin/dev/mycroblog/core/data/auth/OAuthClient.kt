package dev.mycroblog.core.data.auth

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.forms.submitForm
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import io.ktor.http.parameters
import java.io.IOException
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * Who this app is to a server's OAuth (ADR-0004 §1): its [clientId], the [redirectUri] the server answers to, and the
 * [scope] it asks for. [Default] is the official app's, a Client ID Metadata Document on the project's site; a test
 * gives a client it registered with the server's dynamic registration.
 */
data class OAuthConfig(val clientId: String, val redirectUri: String, val scope: String = DEFAULT_SCOPE) {
    companion object {
        const val DEFAULT_SCOPE = "read write follow push"

        /** The official app: the documents served from `mobile.mycroblog.dev` (ADR-0004 §4). */
        val Default = OAuthConfig(
            clientId = "https://mobile.mycroblog.dev/oauth/client-metadata.json",
            redirectUri = "https://mobile.mycroblog.dev/oauth/callback",
        )
    }
}

/** An access token and its refresh token, and when the access token expires, in milliseconds since the epoch. */
@Serializable
data class Tokens(val accessToken: String, val refreshToken: String, val expiresAtMillis: Long)

/** The answer of the token endpoint. */
sealed interface TokenResult {
    /** The server issued [tokens]. */
    data class Issued(val tokens: Tokens) : TokenResult

    /**
     * The grant is not valid (`invalid_grant`): the code was used or expired, or the refresh token expired or was
     * revoked, which revoked its whole family. Only signing in again gets new tokens.
     */
    data object InvalidGrant : TokenResult

    /** No answer came; the grant may still be good, and the same refresh token may be sent again. */
    data object NoAnswer : TokenResult

    /** The server refused for another reason: its OAuth [error] code and [description], when it gave them. */
    data class Refused(val error: String?, val description: String?) : TokenResult
}

/** A PKCE pair (RFC 7636): the secret [verifier] and its S256 [challenge]. */
class Pkce private constructor(val verifier: String, val challenge: String) {
    companion object {
        private const val VERIFIER_BYTES = 32

        fun generate(): Pkce {
            val verifier = randomToken(VERIFIER_BYTES)
            val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
            return Pkce(verifier, Base64.getUrlEncoder().withoutPadding().encodeToString(digest))
        }
    }
}

/** A random, URL-safe string of [bytes] random bytes, for a PKCE verifier or an OAuth `state`. */
internal fun randomToken(bytes: Int): String {
    val random = ByteArray(bytes).also { SecureRandom().nextBytes(it) }
    return Base64.getUrlEncoder().withoutPadding().encodeToString(random)
}

/**
 * The OAuth endpoints of a server (`../my/docs/developers/authentication.md`), for the client [config]: the URL of its
 * authorization page, and the token and revocation endpoints. They are outside the client API's document, so they
 * are written here. [now] is the clock, for when an access token expires.
 */
class OAuthClient(
    private val engine: HttpClientEngine,
    val config: OAuthConfig,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** The authorization page of the server at [origin], for a sign-in with [pkce] and [state]. */
    fun authorizeUrl(origin: String, pkce: Pkce, state: String): String {
        val query = listOf(
            "response_type" to "code",
            "client_id" to config.clientId,
            "redirect_uri" to config.redirectUri,
            "scope" to config.scope,
            "code_challenge" to pkce.challenge,
            "code_challenge_method" to "S256",
            "state" to state,
        ).joinToString("&") { (name, value) -> "$name=${encode(value)}" }
        return "$origin/oauth/authorize?$query"
    }

    /** Exchanges the authorization [code] that the server at [origin] gave for tokens. */
    suspend fun exchangeCode(origin: String, code: String, verifier: String): TokenResult = token(origin) {
        append("grant_type", "authorization_code")
        append("code", code)
        append("redirect_uri", config.redirectUri)
        append("code_verifier", verifier)
    }

    /**
     * Gets a new access token and a new refresh token for [refreshToken], which then stops working. A refresh whose
     * answer never came may be sent again with the same [refreshToken]: the server answers it with the same pair.
     */
    suspend fun refresh(origin: String, refreshToken: String): TokenResult = token(origin) {
        append("grant_type", "refresh_token")
        append("refresh_token", refreshToken)
    }

    /**
     * Revokes [token] and its whole family at the server at [origin] (RFC 7009); with my, this ends the account's push
     * subscription too. True when the server answered, whatever it answered: a token it does not know is revoked
     * already. False when no answer came, so that the revocation is sent again later.
     */
    suspend fun revoke(origin: String, token: String): Boolean = try {
        client().use {
            it.submitForm(
                "$origin/oauth/revoke",
                parameters {
                    append("token", token)
                    append("client_id", config.clientId)
                },
            )
        }
        true
    } catch (e: CancellationException) {
        throw e
    } catch (_: IOException) {
        false
    }

    private suspend fun token(origin: String, grant: io.ktor.http.ParametersBuilder.() -> Unit): TokenResult = try {
        val sent = now()
        client().use { client ->
            val response = client.submitForm(
                "$origin/oauth/token",
                parameters {
                    grant()
                    append("client_id", config.clientId)
                },
            )
            val body = response.bodyAsText()
            if (response.status.isSuccess()) {
                val answer = TokenJson.decodeFromString(TokenAnswer.serializer(), body)
                TokenResult.Issued(
                    Tokens(answer.accessToken, answer.refreshToken, sent + answer.expiresIn * MILLIS),
                )
            } else {
                val error = runCatching { TokenJson.decodeFromString(ErrorAnswer.serializer(), body) }.getOrNull()
                if (error?.error == "invalid_grant") {
                    TokenResult.InvalidGrant
                } else {
                    TokenResult.Refused(error?.error, error?.description)
                }
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: IOException) {
        TokenResult.NoAnswer
    } catch (_: SerializationException) {
        TokenResult.Refused(error = null, description = null)
    } catch (_: IllegalArgumentException) {
        TokenResult.Refused(error = null, description = null)
    }

    private fun client() = HttpClient(engine) {
        expectSuccess = false
        install(HttpTimeout) {
            connectTimeoutMillis = TIMEOUT_MILLIS
            requestTimeoutMillis = TIMEOUT_MILLIS
        }
    }

    @Serializable
    private class TokenAnswer(
        @SerialName("access_token") val accessToken: String,
        @SerialName("refresh_token") val refreshToken: String,
        @SerialName("expires_in") val expiresIn: Long,
    )

    @Serializable
    private class ErrorAnswer(
        val error: String? = null,
        @SerialName("error_description") val description: String? = null,
    )

    private companion object {
        const val TIMEOUT_MILLIS = 15_000L
        const val MILLIS = 1000L
        val TokenJson = Json { ignoreUnknownKeys = true }

        fun encode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
    }
}
