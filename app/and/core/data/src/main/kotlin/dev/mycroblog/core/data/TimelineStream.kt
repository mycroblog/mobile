package dev.mycroblog.core.data

import dev.mycroblog.core.model.HomeTimeline
import dev.mycroblog.core.model.PublicTimeline
import dev.mycroblog.core.model.Timeline
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.timeout
import io.ktor.client.request.accept
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readLineStrict
import kotlin.random.Random
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/** For an unknown event [name] retains its wire name. The sync chooses which events affect the store. */
internal data class StreamEvent(val kind: String, val data: String, val name: String = kind)

internal val socialEventNames = setOf(
    "list_update",
    "conversation",
    "announcement",
    "announcement_removed",
    "notification_requests",
)

/** One parser per connection. Only a blank line dispatches data; no event ID is retained (ADR-0003 §3). */
internal class StreamParser {
    private var firstLine = true
    private var name = ""
    private val data = StringBuilder()

    fun line(raw: String): StreamEvent? {
        val line = if (firstLine) raw.removePrefix("\uFEFF") else raw
        firstLine = false
        if (line.isEmpty()) {
            val event = name.ifEmpty { "message" }
            name = ""
            if (data.isEmpty()) return null
            val value = data.dropLast(1).toString()
            data.clear()
            val kind = when (event) {
                "update", "status_update", "delete", "notification", "notifications_read",
                in socialEventNames,
                -> event

                else -> "unknown"
            }
            return StreamEvent(kind, value, event)
        }
        val value = line.substringAfter(':', "").removePrefix(" ")
        when (line.substringBefore(':')) {
            "" -> if (value == "heartbeat") return StreamEvent("heartbeat", "")

            "event" -> name = value

            "data" -> {
                require(data.length + value.length < MAX_EVENT_SIZE)
                data.append(value).append('\n')
            }
        }
        return null
    }
}

private const val HEARTBEAT_MILLIS = 60_000L
private const val MAX_EVENT_SIZE = 4 * 1024 * 1024

internal fun streamHeartbeatExpired(elapsedMillis: Long): Boolean = elapsedMillis >= HEARTBEAT_MILLIS

internal fun streamRetryMillis(status: Int, retryAfter: String?, attempt: Int, nowMillis: Long): Long {
    val backoff = 1000L shl attempt.coerceIn(0, 5)
    val minimum = when (status) {
        429, 503 -> retryAfter?.let { retryAtMillis(it, nowMillis) }?.minus(nowMillis) ?: 0L
        else -> 0L
    }
    return maxOf(minimum, backoff) + Random.nextLong(backoff / 2)
}

/** A stream that still sends ordinary events but no heartbeat must also be disconnected. */
private suspend fun readEvents(channel: ByteReadChannel, onEvent: suspend (StreamEvent) -> Unit) {
    val parser = StreamParser()
    var heartbeat = TimeSource.Monotonic.markNow()
    while (true) {
        val elapsed = heartbeat.elapsedNow().inWholeMilliseconds
        if (streamHeartbeatExpired(elapsed)) return
        val line = withTimeoutOrNull(HEARTBEAT_MILLIS - elapsed) {
            channel.readLineStrict(MAX_EVENT_SIZE.toLong())
        } ?: return
        val event = parser.line(line) ?: continue
        if (event.kind == "heartbeat") heartbeat = TimeSource.Monotonic.markNow()
        onEvent(event)
    }
}

/**
 * Read each response only while the caller needs it. A reopened stream replays nothing, so [onOpen] catches up
 * before applying its first event. Even a blocked stream must not prevent the initial REST load.
 */
internal suspend fun readTimelineStream(
    client: suspend () -> HttpClient,
    timeline: Timeline,
    onOpen: suspend () -> Unit,
    onNotOffered: suspend () -> Unit,
    onEvent: suspend (StreamEvent) -> Unit,
) {
    val path = when (timeline) {
        HomeTimeline -> "/api/v1/streaming"
        is PublicTimeline -> "/api/v1/streaming/timelines/${timeline.apiName}"
    }
    readAccountStream(client, path, onOpen, {
        if (timeline is PublicTimeline) onNotOffered()
    }, onEvent = onEvent)
}

internal suspend fun readAccountStream(
    client: suspend () -> HttpClient,
    path: String,
    onOpen: suspend () -> Unit,
    onNotOffered: suspend () -> Unit,
    onLost: suspend () -> Unit = {},
    onEvent: suspend (StreamEvent) -> Unit,
) {
    var attempt = 0
    var first = true
    while (true) {
        currentCoroutineContext().ensureActive()
        var status = 0
        var retryAfter: String? = null
        try {
            client().use { http ->
                http.prepareGet(path) {
                    accept(ContentType.Text.EventStream)
                    timeout {
                        requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
                        socketTimeoutMillis = HEARTBEAT_MILLIS
                    }
                }.execute { response ->
                    status = response.status.value
                    retryAfter = response.headers[HttpHeaders.RetryAfter]
                    if (status == 200 && response.headers[HttpHeaders.ContentType]
                            ?.substringBefore(';')?.trim()?.equals("text/event-stream", ignoreCase = true) == true
                    ) {
                        first = false
                        onOpen()
                        readEvents(response.bodyAsChannel()) { event ->
                            if (event.kind == "heartbeat") attempt = 0
                            onEvent(event)
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A dropped connection, malformed frame or failed write leaves a gap. The next open fills it.
            currentCoroutineContext().ensureActive()
        }
        if (status == 404) {
            onNotOffered()
            return
        }
        if (first) {
            first = false
            onOpen()
        }
        if (status in 400..499 && status != 429) return
        onLost()
        delay(streamRetryMillis(status, retryAfter, attempt++, System.currentTimeMillis()))
    }
}
