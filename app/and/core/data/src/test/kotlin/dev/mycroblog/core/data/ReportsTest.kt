package dev.mycroblog.core.data

import dev.mycroblog.core.api.ApiJson
import dev.mycroblog.core.api.models.FilterResult
import dev.mycroblog.core.api.models.MatchedKeywordFilter
import dev.mycroblog.core.api.models.ReportCategory
import dev.mycroblog.core.api.models.Status
import dev.mycroblog.core.model.PostVisibility
import dev.mycroblog.core.model.ReportDraft
import dev.mycroblog.core.model.ReportReason
import dev.mycroblog.core.model.ReportTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReportsTest {
    private val status = ApiJson.decodeFromString<Status>(Fixtures.read("thread/status.json"))
    private val item = status.toTimelinePost()

    @Test
    fun foldedBoostExposesOnlyTheFilterLabelBeforeOpening() {
        val hit = FilterResult(MatchedKeywordFilter(status.id, "Sports"), listOf("goal"))
        val original = status.copy(spoilerText = "Private warning").toTimelinePost()
        val wrapper = status.copy(filtered = listOf(hit)).toTimelinePost().post.copy(boostId = original.id)
        val boost = checkNotNull(timelinePost(wrapper, item.author, original.post) { original.author })
        assertEquals("Sports", boost.post.filterLabel)
        assertTrue(boost.contentHidden)
        assertNull(original.post.filterLabel)
    }

    @Test
    fun onlyTheAuthorCanBoostFollowersOnlyPosts() {
        val post = item.post.copy(visibility = PostVisibility.PRIVATE)
        assertTrue(post.canBoost(post.accountId))
        assertFalse(post.canBoost("someone else"))
        assertFalse(post.copy(eventId = "board").canBoost(post.accountId))
        assertFalse(post.copy(visibility = PostVisibility.DIRECT).canBoost(post.accountId))
        assertFalse(post.copy(allowsBoost = false).canBoost(post.accountId))
    }

    @Test
    fun remoteViolationCarriesOnlyExplicitlySelectedEvidence() {
        val author = item.author.copy(handle = "@remote@elsewhere.example")
        val draft = ReportDraft(ReportTarget.Person(author, item), ReportReason.VIOLATION)
        assertFalse(draft.valid())
        val request = draft.copy(rules = setOf(status.account.id.toString()), forward = true).request()
        assertEquals(listOf(status.id), request.statusIds)
        assertEquals(listOf(status.account.id), request.ruleIds)
        assertEquals(ReportCategory.VIOLATION, request.category)
        assertTrue(request.forward)
        assertNull(request.comment)
        assertFalse(draft.copy(reason = ReportReason.SPAM, comment = "a".repeat(1001)).valid())
    }

    @Test
    fun localReportsNeverForwardOrAttachPosts() {
        val event = ReportDraft(ReportTarget.Event("organizer", "Event", "id"))
        val room = ReportDraft(ReportTarget.Voice("host", "Voice", "room"))
        assertEquals("id", event.request().eventId)
        assertEquals("room", room.request().voiceRoomId)
        for (draft in listOf(event, room)) {
            assertNull(draft.request().statusIds)
            assertFalse(draft.copy(forward = true).valid())
            assertFalse(draft.copy(posts = setOf(item.id)).valid())
        }
        assertFalse(ReportDraft(ReportTarget.Person(item.author), forward = true).valid())
    }
}
