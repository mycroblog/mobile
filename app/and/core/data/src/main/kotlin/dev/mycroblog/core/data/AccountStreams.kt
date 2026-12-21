package dev.mycroblog.core.data

import dev.mycroblog.core.model.HomeTimeline
import dev.mycroblog.core.model.ReaderContext
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch

/**
 * Home and notifications use the same authenticated endpoint. One connection per active reader, closed when the
 * last subscriber leaves. Each subscriber catches up on join and reconnect before consuming its first event.
 */
internal class AccountStreams(private val client: suspend (ReaderContext) -> HttpClient) {
    // Observing cached social rows never opens a socket. The root already follows this account.
    val socialEvents = MutableSharedFlow<Pair<ReaderContext, StreamEvent?>>()
    private val active = mutableMapOf<ReaderContext, Connection>()

    private inner class Connection(context: ReaderContext) {
        var subscribers = 0
        val events = MutableSharedFlow<StreamEvent?>()

        @Volatile
        var connected = false

        val job = CoroutineScope(Dispatchers.IO).launch(start = CoroutineStart.LAZY) {
            readTimelineStream(
                client = { client(context) },
                timeline = HomeTimeline,
                onOpen = {
                    connected = true
                    events.emit(null)
                    socialEvents.emit(context to null)
                },
                onNotOffered = {},
                onEvent = { event ->
                    events.emit(event)
                    if (event.kind in socialEventNames) socialEvents.emit(context to event)
                },
            )
        }
    }

    suspend fun collect(context: ReaderContext, onOpen: suspend () -> Unit, onEvent: suspend (StreamEvent) -> Unit) {
        val connection = synchronized(active) {
            active.getOrPut(context) { Connection(context) }.also { it.subscribers++ }
        }
        try {
            connection.events.onSubscription {
                if (!connection.job.start() && connection.connected) emit(null)
            }.collect { event ->
                if (event == null) {
                    onOpen()
                } else {
                    try {
                        onEvent(event)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // A malformed event or failed write leaves a gap for this consumer only.
                        onOpen()
                    }
                }
            }
        } finally {
            synchronized(active) {
                if (--connection.subscribers == 0) {
                    active.remove(context)
                    connection.job.cancel()
                }
            }
        }
    }
}
