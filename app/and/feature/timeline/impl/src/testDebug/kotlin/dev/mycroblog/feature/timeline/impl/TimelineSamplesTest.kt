package dev.mycroblog.feature.timeline.impl

import dev.mycroblog.core.model.TimelineFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TimelineSamplesTest {
    private val samples = TimelineSamples().values.toList()

    @Test
    fun theSamplesReachEachScreenWithNoServer() {
        assertTrue(samples.any { it.initialLoading })
        assertTrue(samples.any { it.empty })
        assertTrue(samples.any { it.posts.isEmpty() && it.refreshFailure == TimelineFailure.NoAnswer })
        assertTrue(samples.any { it.posts.isNotEmpty() && it.loaded })
    }

    @Test
    fun theSamePostCanBeInspectedWithAndWithoutItsWarning() {
        val pages = samples.filter { it.posts.isNotEmpty() }
        val post = pages.first().posts.first { it.contentHidden && it.mediaHidden && it.media.isNotEmpty() }
        assertTrue(pages.any { post in it.posts && post.id !in it.openContent && post.id !in it.shownMedia })
        assertTrue(pages.any { post in it.posts && post.id in it.openContent && post.id in it.shownMedia })
        for (page in pages) {
            assertEquals(page.posts.size, page.posts.distinctBy { it.id }.size)
            assertTrue(page.posts.all { it.author.avatar == null && it.media.all { media -> media.preview == null } })
        }
    }
}
