package dev.mycroblog.core.data

import dev.mycroblog.core.api.RetryAfterRecorder
import dev.mycroblog.core.api.installApi
import dev.mycroblog.core.api.recordRetryAfter
import dev.mycroblog.core.data.auth.AccountSession
import dev.mycroblog.core.data.auth.RefreshResult
import dev.mycroblog.core.model.ReaderContext
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpSend
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.plugin
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import java.io.IOException

/**
 * A client of the shared [engine] for the server at [origin], for the generated clients; closing it leaves the engine
 * open. With [retryAfter], it records the `Retry-After` of a 429.
 */
internal fun apiClient(
    engine: HttpClientEngine,
    origin: String,
    retryAfter: RetryAfterRecorder? = null,
    redirects: Boolean = true,
) = HttpClient(engine) {
    followRedirects = redirects
    installApi(origin)
    install(HttpTimeout) {
        connectTimeoutMillis = CONNECT_TIMEOUT_MILLIS
        requestTimeoutMillis = REQUEST_TIMEOUT_MILLIS
    }
    retryAfter?.let { recordRetryAfter(it) }
}

/**
 * A client of the shared [engine] for the account of [session]: each request carries its access token, refreshed
 * first when it has expired, and a request the server answers with 401 is sent once more after a refresh. Without a
 * token, public reads can continue. A write must wait for the account's credentials.
 */
internal fun authorizedClient(
    engine: HttpClientEngine,
    session: AccountSession,
    retryAfter: RetryAfterRecorder? = null,
): HttpClient {
    val client = apiClient(engine, session.context.origin, retryAfter)
    client.plugin(HttpSend).intercept { request ->
        val token = session.validAccessToken()
        if (token == null && request.method != HttpMethod.Get) throw IOException("No access token available")
        if (token != null) request.headers[HttpHeaders.Authorization] = "Bearer $token"
        val call = execute(request)
        if (token == null || call.response.status != HttpStatusCode.Unauthorized) return@intercept call
        val fresh = session.refresh(token) as? RefreshResult.Refreshed ?: return@intercept call
        request.headers[HttpHeaders.Authorization] = "Bearer ${fresh.accessToken}"
        execute(request)
    }
    return client
}

/**
 * A client of the shared [engine] for [context]: with its account's tokens when it is an account's ([accounts]), and
 * without for a reader who has not signed in, or an account that signed out since.
 */
internal suspend fun contextClient(
    engine: HttpClientEngine,
    accounts: AccountRepository?,
    context: ReaderContext,
    retryAfter: RetryAfterRecorder? = null,
): HttpClient {
    val session = accounts?.session(context)
    return if (session !=
        null
    ) {
        authorizedClient(engine, session, retryAfter)
    } else {
        apiClient(engine, context.origin, retryAfter)
    }
}

private const val CONNECT_TIMEOUT_MILLIS = 10_000L
private const val REQUEST_TIMEOUT_MILLIS = 15_000L
