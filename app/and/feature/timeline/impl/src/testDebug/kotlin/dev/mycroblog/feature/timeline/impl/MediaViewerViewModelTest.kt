package dev.mycroblog.feature.timeline.impl

import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ThreadStore
import dev.mycroblog.feature.timeline.api.MediaViewerKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Test

/** A preview post can be opened in a specific account's viewer without the app, a database or an HTTP client. */
@OptIn(ExperimentalCoroutinesApi::class)
class MediaViewerViewModelTest {
    @Test
    fun theViewerReadsThePostInTheContextOfItsKey() {
        val sample = TimelineSamples().values.first { it.shownMedia.isNotEmpty() }
        val post = sample.posts.first { it.id in sample.shownMedia }
        val key = MediaViewerKey("https://my.example", post.id, index = 0, accountId = "alice")
        val store = object : ThreadStore {
            override fun post(context: ReaderContext, postId: String) =
                flowOf(post.takeIf { context == key.context && postId == it.id })

            override fun thread(context: ReaderContext, postId: String) = error("Unexpected thread lookup")
        }

        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            val viewer = MediaViewerViewModel(key, store)
            assertEquals(MediaViewerUiState(initialIndex = 0, post = post, read = true), viewer.uiState.value)
        } finally {
            Dispatchers.resetMain()
        }
    }
}
