package dev.mycroblog.feature.profile.impl

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.model.AppealResult
import dev.mycroblog.core.model.Moderation
import dev.mycroblog.core.model.ModerationDecision
import dev.mycroblog.core.model.ModerationFailure
import dev.mycroblog.core.model.ModerationPage
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.RefusalDraft
import dev.mycroblog.core.model.TimelineFailure
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The decisions on one account. The requests outlive a rotation. */
@HiltViewModel
class ModerationViewModel @Inject constructor(private val service: Moderation) : ViewModel() {
    internal var page by mutableStateOf<ModerationPage?>(null)
        private set
    internal var loading by mutableStateOf(false)
        private set
    internal var refreshing by mutableStateOf(false)
        private set
    internal var loadingOlder by mutableStateOf(false)
        private set
    internal var failure by mutableStateOf<TimelineFailure?>(null)
        private set
    internal var olderFailure by mutableStateOf<TimelineFailure?>(null)
        private set

    /** The appeal that is being sent, or the check of one. */
    internal var working by mutableStateOf(false)
        private set
    internal var appealFailure by mutableStateOf<TimelineFailure?>(null)
        private set

    /** The decision whose appeal the server has taken. */
    internal var appealed by mutableStateOf<String?>(null)
        private set
    internal var refusal by mutableStateOf<RefusalDraft?>(null)
        private set
    internal var refusalResult by mutableStateOf<AppealResult?>(null)
        private set

    private var context: ReaderContext? = null
    private var watching: Job? = null
    private var saving: Job? = null
    private var token: Pair<Any, String>? = null

    internal fun open(context: ReaderContext) {
        if (this.context == context) return
        this.context = context
        page = null
        watching?.cancel()
        watching = viewModelScope.launch { service.history(context).collect { page = it } }
        refresh(context, pulled = false)
        viewModelScope.launch { refusal = service.refusalDraft(context) ?: RefusalDraft() }
    }

    internal fun refresh(context: ReaderContext, pulled: Boolean = true) {
        if (loading) return
        loading = true
        refreshing = pulled
        failure = null
        olderFailure = null
        attempt({ failure = it }) { service.loadHistory(context) }.invokeOnCompletion {
            loading = false
            refreshing = false
        }
    }

    internal fun loadOlder(context: ReaderContext) {
        if (page == null || loading || loadingOlder) return
        loadingOlder = true
        olderFailure = null
        attempt({ olderFailure = it }) { service.loadHistory(context, older = true) }.invokeOnCompletion {
            loadingOlder =
                false
        }
    }

    internal fun appeal(context: ReaderContext, decision: ModerationDecision, reason: String) = work {
        appealed = service.appeal(context, decision.id, reason, tokenFor(decision.id to reason)).id
    }

    internal fun edit(context: ReaderContext, draft: RefusalDraft) {
        if (draft.decision != refusal?.decision) {
            refusalResult = null
            appealFailure = null
        }
        refusal = draft
        saving?.cancel()
        saving = viewModelScope.launch {
            delay(SAVE_MILLIS)
            service.keepRefusalDraft(context, draft)
        }
    }

    internal fun check(context: ReaderContext) = work {
        refusalResult = service.current(context, checkNotNull(refusal).decision.trim())
    }

    internal fun sendRefusal(context: ReaderContext) = work {
        val draft = checkNotNull(refusal)
        refusalResult =
            service.appealRefusal(context, draft.decision.trim(), draft.post, draft.comment, tokenFor(draft))
        saving?.cancel()
        service.keepRefusalDraft(context, null)
    }

    internal fun closeAppeal() {
        appealed = null
        appealFailure = null
    }

    /** What was entered for a refused post is dropped with its form. */
    internal fun closeRefusal(context: ReaderContext) {
        appealFailure = null
        refusalResult = null
        refusal = RefusalDraft()
        saving?.cancel()
        viewModelScope.launch { service.keepRefusalDraft(context, null) }
    }

    /** The same appeal sent again is the same to the server, whose answer may have been lost. */
    private fun tokenFor(content: Any): String {
        val current = token?.takeIf { it.first == content } ?: (content to UUID.randomUUID().toString())
        token = current
        return current.second
    }

    private fun work(block: suspend () -> Unit) {
        if (working) return
        working = true
        appealFailure = null
        attempt({ appealFailure = it }, block).invokeOnCompletion { working = false }
    }

    private fun attempt(failed: (TimelineFailure) -> Unit, block: suspend () -> Unit) = viewModelScope.launch {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed((e as? ModerationFailure)?.failure ?: TimelineFailure.Unexpected)
        }
    }
}

private const val SAVE_MILLIS = 500L
