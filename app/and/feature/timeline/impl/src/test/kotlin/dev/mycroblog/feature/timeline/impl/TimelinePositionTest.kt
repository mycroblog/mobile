package dev.mycroblog.feature.timeline.impl

import dev.mycroblog.core.model.TimelinePosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TimelinePositionTest {
    @Test
    fun returningToNewestWinsOverALateDatabaseRead() {
        val newest = PublicTimelineUiState().positionResolved()
        assertEquals(newest, newest.positionLoaded(TimelinePosition("old", 119)))
        assertTrue(newest.positionReady)
        assertNull(newest.restore)
    }

    @Test
    fun storedOffsetIsRestoredOnlyOnTheFirstVisit() {
        val saved = TimelinePosition("seen", 62)
        val pending = PublicTimelineUiState().positionLoaded(saved)
        assertEquals(saved, pending.restore)
        assertFalse(pending.positionReady)
        val restored = pending.positionResolved()
        assertNull(restored.positionLoaded(saved).restore)
        assertEquals(restored, PublicTimelineUiState().positionLoaded(null))
    }
}
