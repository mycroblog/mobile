package dev.mycroblog.feature.timeline.impl

import dev.mycroblog.core.model.TimelineFailure
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every state in which a reader near the end waits for older posts leads to a request, once it can. */
class OlderPagesTest {
    private val pages = OlderPages()
    private val ready = PublicTimelineUiState(loaded = true, hasOlder = true)

    @Test
    fun aPageIsDueWheneverOneCanBeLoadedNearTheEnd() {
        assertTrue(pages.due(ready, nearEnd = true))
        assertFalse(pages.due(ready, nearEnd = false))
        assertFalse(pages.due(ready.copy(hasOlder = false), nearEnd = true))
    }

    @Test
    fun aPageIsDueAgainAfterEachThingThatHeldItUp() {
        assertFalse(pages.due(ready.copy(loadingOlder = true), nearEnd = true))
        assertFalse(pages.due(ready.copy(rateLimited = true), nearEnd = true))
        assertFalse(pages.due(ready.copy(olderFailure = TimelineFailure.NoAnswer), nearEnd = true))
        assertTrue(pages.due(ready, nearEnd = true))
    }

    @Test
    fun aShortPageThatLeavesTheReaderNearTheEndIsFollowedByAnother() {
        pages.loading(visible = 3)
        assertTrue(pages.due(ready, nearEnd = true))
    }

    @Test
    fun pagesInOtherLanguagesStopUntilTheReaderAsksForMore() {
        repeat(OlderPages.LIMIT) {
            assertTrue(pages.due(ready, nearEnd = true))
            pages.loading(visible = 0)
        }
        pages.loading(visible = 0)
        assertTrue(pages.stopped)
        assertFalse(pages.due(ready, nearEnd = true))
        pages.resume()
        assertTrue(pages.due(ready, nearEnd = true))
    }

    @Test
    fun aPageThatAddsPostsStartsTheCountAgain() {
        repeat(OlderPages.LIMIT) { pages.loading(visible = 0) }
        pages.loading(visible = 1)
        assertFalse(pages.stopped)
    }
}
