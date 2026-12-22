package dev.mycroblog.feature.notifications.impl

import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.NotificationDetails
import dev.mycroblog.core.model.NotificationItem
import dev.mycroblog.core.model.PostCounts
import dev.mycroblog.core.model.PostRecord
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.model.TimelinePost
import dev.mycroblog.feature.events.api.EventKey
import dev.mycroblog.feature.profile.api.AccountProfileKey
import dev.mycroblog.feature.profile.api.ProfileFeedKey
import dev.mycroblog.feature.timeline.api.ComposeKey
import dev.mycroblog.feature.timeline.api.ThreadKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationGroupsTest {
    private val reader = ReaderContext("https://example.social", "me")
    private val actor = Account("actor", emptyList(), "@actor", null, emptyList(), null)
    private val record = PostRecord(
        "post", "actor", null, 0, null, null, emptyList(), false, emptyList(), 0, false,
        PostCounts(0, 0, 0), emptyList(),
    )
    private val post = TimelinePost("post", null, actor, record)
    private fun item(id: String, type: String) = NotificationItem(id, type, 0, false, actor.copy(id = id), post)

    @Test
    fun groupingKeepsNewestFirstAndMarksOnlyUnreadMembersOfThatKindAndPost() {
        val rows = listOf(
            item("a", "boost"),
            item("b", "mention"),
            item("c", "favourite"),
            item("d", "boost").copy(read = true),
            item("e", "boost"),
            item("f", "status"),
            item("g", "quote"),
            item("h", "boost").copy(post = post.copy(post = record.copy(id = "other"))),
        )
        val all = groupNotifications(rows, false)
        assertEquals(listOf("a", "b", "c", "f", "g", "h"), all.map { it.latest.id })
        // One unread member is enough.
        assertEquals(listOf(false, true, false), all.first().items.map { it.read })
        assertFalse(all.first().read)
        assertTrue(groupNotifications(rows.map { it.copy(read = true) }, false).all { it.read })
        assertEquals(2, all.first().otherActors)
        assertEquals(listOf("b", "f", "g"), groupNotifications(rows, true).map { it.latest.id })
    }

    @Test
    fun aGroupStaysTheSameWhenSomeoneJoinsIt() {
        val before = groupNotifications(listOf(item("b", "favourite"), item("a", "mention")), false)
        val after = groupNotifications(
            listOf(item("d", "boost"), item("c", "favourite"), item("b", "favourite"), item("a", "mention")),
            false,
        )
        assertEquals(before.map { it.key }, after.drop(1).map { it.key })
        assertEquals(after.size, after.map { it.key }.distinct().size)
    }

    @Test
    fun destinationsPreferTheActualSubjectOverTheActor() {
        assertEquals(ThreadKey(reader, "post"), item("1", "mention").destination(reader))
        assertEquals(EventKey("event"), item("2", "event_changed").copy(eventId = "event").destination(reader))
        assertEquals(ProfileFeedKey(SocialKind.INTERACTION_REQUESTS), item("3", "reply_request").destination(reader))
        assertEquals(
            AccountProfileKey("new"),
            item("4", "account_moved").copy(details = NotificationDetails(movedTo = "new")).destination(reader),
        )
        assertEquals(
            ComposeKey(reader.origin, "me", serverDraftId = "draft"),
            item(
                "5",
                "scheduled_status_failed",
            ).copy(details = NotificationDetails(draftId = "draft")).destination(reader),
        )
    }
}
