package dev.mycroblog.feature.messages.impl

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.model.OutgoingPost
import dev.mycroblog.core.model.PostOutbox
import dev.mycroblog.core.model.PostVisibility
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.Socials
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The conversations of an account beside their list: how many are unread, and the messages not sent yet. */
@HiltViewModel
class MessagesViewModel @Inject constructor(private val socials: Socials, private val outbox: PostOutbox) :
    ViewModel() {
    /** Whether the last retry or discard of an unsent message did not work. */
    internal var failed by mutableStateOf(false)
        private set

    fun unread(context: ReaderContext): Flow<Int> = socials.unreadConversations(context)

    /** The root keeps the conversations current, so that the badge follows them on every screen. */
    suspend fun follow(context: ReaderContext) = socials.followConversations(context)

    private val queues = mutableMapOf<ReaderContext, StateFlow<List<OutgoingPost>>>()

    internal fun unsent(context: ReaderContext): StateFlow<List<OutgoingPost>> = queues.getOrPut(context) {
        outbox.observe(context).map { posts -> posts.filter { it.draft.visibility == PostVisibility.DIRECT } }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_MILLIS), emptyList())
    }

    internal fun retry(context: ReaderContext, id: String) = change { outbox.retry(context, id) }

    internal fun discard(context: ReaderContext, id: String) = change { outbox.discard(context, id) }

    private fun change(block: suspend () -> Unit) {
        failed = false
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed = true
            }
        }
    }
}

private const val STOP_MILLIS = 5_000L
