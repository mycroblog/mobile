package dev.mycroblog.core.social

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialKind
import kotlinx.coroutines.flow.combine

/**
 * Reads the conversation whose newest message is among [posts], which the screen shows, also when that message arrives
 * later. A screen that the reader does not look at reads nothing, and a request that failed is made again on return.
 */
@Composable
fun OpenConversation(context: ReaderContext, posts: Set<String>, model: SocialViewModel) {
    val shown by rememberUpdatedState(posts)
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(context, model, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val read = mutableSetOf<String>()
            combine(
                model.observe(context, SocialFeed(SocialKind.MESSAGES)),
                snapshotFlow { shown },
            ) { page, posts -> page?.messages.orEmpty().filter { it.unread && it.post.id in posts } }
                .collect { unread ->
                    for (message in unread) {
                        if (read.add(message.post.id)) model.readConversation(context, message.id, message.post.id)
                    }
                }
        }
    }
}
