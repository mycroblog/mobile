package dev.mycroblog.core.data

import dev.mycroblog.core.model.ReaderContext
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.writeStringUtf8
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

class AccountStreamsTest {
    @Test
    fun leavingHomeKeepsNotificationsOnTheSameStream() = runBlocking<Unit> {
        val body = ByteChannel()
        val engine = MockEngine {
            respond(body, headers = headersOf(HttpHeaders.ContentType, "text/event-stream"))
        }
        val context = ReaderContext("https://example.social", "account")
        val stream = AccountStreams { apiClient(engine, it.origin) }
        val seen = Channel<String>(Channel.UNLIMITED)
        fun listen(name: String) = launch {
            stream.collect(context, { seen.send("open $name") }, { seen.send("$name ${it.kind}") })
        }
        try {
            withTimeout(5_000) {
                val social = launch(start = CoroutineStart.UNDISPATCHED) {
                    stream.socialEvents.collect { (account, event) ->
                        assertEquals(context, account)
                        seen.send("feed ${event?.kind}")
                    }
                }
                val home = listen("home")
                // Opening the stream tells the feeds as well, in no order with its own subscriber.
                assertEquals(setOf("open home", "feed null"), setOf(seen.receive(), seen.receive()))
                val notifications = listen("badge")
                assertEquals("open badge", seen.receive())
                home.cancelAndJoin()
                body.writeStringUtf8("event: notification\ndata: {}\n\nevent: notifications_read\ndata: {}\n\n")
                body.flush()
                assertEquals("badge notification", seen.receive())
                assertEquals("badge notifications_read", seen.receive())
                for (name in listOf(
                    "notification_requests",
                    "conversation",
                    "list_update",
                    "announcement",
                    "announcement_removed",
                )) {
                    body.writeStringUtf8("event: $name\ndata: {}\n\n")
                    body.flush()
                    assertEquals(setOf("badge $name", "feed $name"), setOf(seen.receive(), seen.receive()))
                }
                social.cancelAndJoin()
                notifications.cancelAndJoin()
                assertEquals(1, engine.requestHistory.size)
            }
        } finally {
            body.flushAndClose()
            engine.close()
        }
    }
}
