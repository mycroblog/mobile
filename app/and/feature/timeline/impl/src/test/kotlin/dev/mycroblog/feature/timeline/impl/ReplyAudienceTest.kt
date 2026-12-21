package dev.mycroblog.feature.timeline.impl

import dev.mycroblog.core.model.PostVisibility
import org.junit.Assert.assertEquals
import org.junit.Test

class ReplyAudienceTest {
    @Test
    fun directRepliesMentionOnlyOtherParticipantsOnceIncludingWhenReplyingToSelf() {
        val mentions = mapOf("me" to "@alice", "other" to "@bob", "third" to "@cat@remote")
        val expected = listOf("@bob", "@cat@remote")
        assertEquals(expected, directRecipients("me", "me", "@alice", mentions))
        assertEquals(expected, directRecipients("me", "other", "@bob", mentions))
    }

    @Test
    fun aReplyMayNarrowTheOriginalAudience() {
        val followers = listOf(PostVisibility.PRIVATE, PostVisibility.DIRECT)
        assertEquals(PostVisibility.entries, replyAudiences(PostVisibility.PUBLIC))
        assertEquals(listOf(PostVisibility.LOCAL) + followers, replyAudiences(PostVisibility.LOCAL))
        assertEquals(listOf(PostVisibility.UNLISTED) + followers, replyAudiences(PostVisibility.UNLISTED))
        assertEquals(followers, replyAudiences(PostVisibility.PRIVATE))
        assertEquals(listOf(PostVisibility.DIRECT), replyAudiences(PostVisibility.DIRECT))
    }
}
