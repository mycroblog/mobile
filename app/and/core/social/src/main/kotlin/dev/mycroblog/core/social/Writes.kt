package dev.mycroblog.core.social

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.mycroblog.core.model.Accounts
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.TimelineLoad
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** A change that the server did not take, of the account of [context], and how to send it [again]. */
class FailedWrite(val context: ReaderContext, val target: Any, val failure: TimelineFailure, val again: (() -> Unit)?)

/**
 * The changes readers asked for. Those of one target are sent one after another, in their order, and those of others
 * beside them. They belong to the app and not to a screen: one that has started ends on its own, or with the sign-out
 * of its account. It is used on the main thread.
 */
@Singleton
class Writes @Inject constructor(accounts: Accounts) {
    private class Write(val change: Any, val send: suspend () -> TimelineLoad, done: (TimelineFailure?) -> Unit) {
        val listeners = mutableListOf(done)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val queues = mutableStateMapOf<Pair<ReaderContext, Any>, List<Write>>()
    private val jobs = mutableMapOf<Pair<ReaderContext, Any>, Job>()

    /** The failures that no screen tells, until the reader has seen them. */
    var failures by mutableStateOf(emptyList<FailedWrite>())
        private set

    init {
        scope.launch {
            accounts.accounts.collect { signedIn ->
                val live = signedIn.map { it.context }
                fun gone(context: ReaderContext) = context.accountId != null && context !in live
                for (target in jobs.keys.filter { gone(it.first) }) {
                    jobs.remove(target)?.cancel()
                    queues.remove(target)
                }
                failures = failures.filterNot { gone(it.context) }
            }
        }
    }

    /** Whether a change of [target] is on its way. */
    fun sending(context: ReaderContext, target: Any): Boolean = context to target in queues

    /**
     * Makes [change] of [target] by [send], after those already on their way, and tells [done] why it failed, or null.
     * The same change as the last one on its way is that one.
     */
    fun send(
        context: ReaderContext,
        target: Any,
        change: Any,
        send: suspend () -> TimelineLoad,
        done: (TimelineFailure?) -> Unit = {},
    ) {
        val key = context to target
        forget { it.context == context && it.target == target }
        val waiting = queues[key].orEmpty()
        val last = waiting.lastOrNull()
        if (last?.change == change) {
            last.listeners += done
            return
        }
        queues[key] = waiting + Write(change, send, done)
        if (waiting.isNotEmpty()) return
        // It is known before it runs, so that a sign-out finds it.
        val job = scope.launch(start = CoroutineStart.LAZY) { drain(key) }
        jobs[key] = job
        job.start()
    }

    private suspend fun drain(key: Pair<ReaderContext, Any>) {
        while (true) {
            val write = queues[key]?.firstOrNull() ?: return
            val failure = try {
                (write.send() as? TimelineLoad.Failed)?.failure
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                TimelineFailure.Unexpected
            }
            val left = queues[key].orEmpty().drop(1)
            if (left.isEmpty()) {
                queues.remove(key)
                jobs.remove(key)
            } else {
                queues[key] = left
            }
            write.listeners.forEach { it(failure) }
            if (left.isEmpty()) return
        }
    }

    /** Has the app say, on whatever screen the reader is, that a change of [target] failed. */
    fun tell(context: ReaderContext, target: Any, failure: TimelineFailure, again: (() -> Unit)?) {
        failures = failures.filterNot { it.context == context && it.target == target } +
            FailedWrite(context, target, failure, again)
    }

    fun told(failure: FailedWrite) = forget { it === failure }

    private fun forget(which: (FailedWrite) -> Boolean) {
        if (failures.any(which)) failures = failures.filterNot(which)
    }
}
