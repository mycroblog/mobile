package dev.mycroblog.app.store

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import java.io.File
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.temporal.TemporalAdjusters
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Answers as the my that tools/shots/record.mjs recorded in shared/fixtures/store. */
object RecordedMy {
    const val ORIGIN = "https://social.example"
    const val MARKER = "/api/v1/notifications/marker"

    private var recording = JsonObject(emptyMap())
    private val running = AtomicInteger()
    private val requests = AtomicInteger()

    /** What the app asked for and the recording does not have: the scenes need it recorded. */
    val missing = ConcurrentLinkedQueue<String>()

    private val answered = ConcurrentHashMap.newKeySet<String>()

    val engine = MockEngine { request -> answer(request) }

    val idle get() = running.get() == 0

    /** How many answers the app has asked for so far. */
    val asked get() = requests.get()

    /** Whether the app asked for [path] and got it. */
    fun answered(path: String) = path in answered

    fun play(language: String) {
        val text = File(System.getProperty("mycroblog.store"), "$language.json").readText()
        recording = Json.parseToJsonElement(timed(text, Instant.now())).jsonObject
        missing.clear()
        answered.clear()
    }

    fun id(name: String) = recording.getValue("ids").jsonObject.getValue(name).jsonPrimitive.content

    private suspend fun MockRequestHandleScope.answer(request: HttpRequestData): HttpResponseData {
        val path = request.url.encodedPath
        // A stream that is open and says nothing: the app reads its first pages once it is.
        if ("/streaming" in path) {
            return respond(ByteChannel(), headers = headersOf(HttpHeaders.ContentType, "text/event-stream"))
        }
        running.incrementAndGet()
        requests.incrementAndGet()
        try {
            val answers = recording.getValue("answers").jsonObject
            // One recorded with a query is only for the requests that have it.
            val answer =
                request.url.encodedQuery.split('&').firstNotNullOfOrNull { answers["$path?$it"] } ?: answers[path]
            // The marker is moved by reading the notifications, and answers as it was.
            val reads = request.method == HttpMethod.Get || path == MARKER
            if (!reads || answer == null) {
                missing += "${request.method.value} ${request.url.encodedPathAndQuery}"
                return respond("", HttpStatusCode.NotFound)
            }
            answered += path
            return respond(answer.toString(), headers = headersOf(HttpHeaders.ContentType, "application/json"))
        } finally {
            running.decrementAndGet()
        }
    }

    /** The recording with its times (`{{-240}}`, `{{saturday 19:00}}`) as they are [now]. */
    private fun timed(text: String, now: Instant): String = TIME.replace(text) { match ->
        val at = match.groupValues[1]
        if (at.startsWith("saturday ")) {
            val day = now.atOffset(ZoneOffset.UTC).toLocalDate().plusDays(1)
                .with(TemporalAdjusters.nextOrSame(DayOfWeek.SATURDAY))
            day.atTime(LocalTime.parse(at.substringAfter(' '))).toInstant(ZoneOffset.UTC).toString()
        } else {
            now.plusSeconds(at.toLong()).toString()
        }
    }

    private val TIME = Regex("""\{\{([^}]+)\}\}""")
}
