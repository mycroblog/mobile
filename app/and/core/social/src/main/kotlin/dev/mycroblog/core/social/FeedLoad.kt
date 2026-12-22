package dev.mycroblog.core.social

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.TimelineLoad
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** What a screen shows of the requests for one feed: its newest page and its next older one are told apart. */
class FeedLoad internal constructor(private val scope: CoroutineScope) {
    /** The newest page is on its way. */
    var loading by mutableStateOf(false)
        private set

    /** It is, because the reader pulled for it. */
    var refreshing by mutableStateOf(false)
        private set
    var loadingOlder by mutableStateOf(false)
        private set
    var failure by mutableStateOf<TimelineFailure?>(null)
        private set
    var olderFailure by mutableStateOf<TimelineFailure?>(null)
        private set

    /** Whether the newest page came since this screen opened. */
    internal var current = false
        private set
    private var job: Job? = null

    internal fun refresh(pulled: Boolean, request: suspend () -> TimelineLoad) {
        cancel()
        loading = true
        refreshing = pulled
        failure = null
        olderFailure = null
        run(request) { result ->
            failure = result
            current = result == null
        }
    }

    internal fun older(request: suspend () -> TimelineLoad) {
        if (loading || loadingOlder) return
        loadingOlder = true
        olderFailure = null
        run(request) { olderFailure = it }
    }

    internal fun cancel() {
        job?.cancel()
        settle()
    }

    private fun settle() {
        loading = false
        refreshing = false
        loadingOlder = false
    }

    private fun run(request: suspend () -> TimelineLoad, done: (TimelineFailure?) -> Unit) {
        job = scope.launch {
            // A cancelled request ends here, and leaves the state to the one that replaced it.
            val result = request()
            settle()
            done((result as? TimelineLoad.Failed)?.failure)
        }
    }
}
