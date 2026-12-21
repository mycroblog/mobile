package dev.mycroblog.feature.timeline.impl

import dev.mycroblog.core.model.DraftMedia
import dev.mycroblog.core.model.PostDraft
import dev.mycroblog.core.model.PostVisibility
import dev.mycroblog.core.model.PostingDefaults
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposerToolsTest {
    private val origin = "https://social.example"

    @Test
    fun shareTargetsAreBoundToTheChosenOriginAndRepliesTakePriority() {
        val url = "$origin/share?quoteId=first&replyUri=https%3A%2F%2Fthere.example%2Fp&visibility=private" +
            "&title=A&text=old&text=A+post&url=https%3A%2F%2Fexample.org"
        val share = checkNotNull(parseShareLink(origin, url))
        assertTrue(share.reply)
        assertEquals("https://there.example/p", share.uri)
        assertNull(share.id)
        assertEquals(PostVisibility.PRIVATE, share.visibility)
        assertEquals("A post\nhttps://example.org", share.text)
        assertNull(parseShareLink("https://another.example", url))
        assertNull(parseShareLink(origin, "$origin@evil.example/share?replyId=id"))
        assertNull(parseShareLink(origin, "$origin/share?text=%"))
        assertNull(parseShareLink(origin, "Look at $url"))
    }

    @Test
    fun renoteIsAQuoteAndAnUnknownAudienceIsIgnored() {
        val link = checkNotNull(parseShareLink(origin, "$origin/share?renoteId=abc&visibility=unknown&title=Hello"))
        assertEquals("Hello", link.text)
        assertFalse(link.reply)
        assertEquals("abc", link.id)
        assertNull(link.visibility)
    }

    @Test
    fun recipientTokensIncludeRemoteDomainsButSkipEmailAndDuplicates() {
        assertEquals(
            listOf("@alice", "@bob@remote.example"),
            directHandles("@alice @bob@remote.example, @alice hello mail@example.org"),
        )
    }

    @Test
    fun unicodeLimitsDescriptionsAndScheduleWindow() {
        val defaults = PostingDefaults(requireDescriptions = true, minMinutes = 3, maxDays = 1, maxCharacters = 4)
        val draft = PostDraft("🍙!", "CW", media = listOf(DraftMedia("id", "image/png")))
        assertEquals(0, defaults.remaining(draft))
        assertTrue(defaults.requiresAlt(draft))
        assertFalse(defaults.requiresAlt(draft.copy(media = draft.media.map { it.copy(description = "Rice ball") })))
        assertFalse(defaults.canSchedule(179999, 0))
        assertTrue(defaults.canSchedule(180000, 0))
        assertTrue(defaults.canSchedule(86400000, 0))
        assertFalse(defaults.canSchedule(86400001, 0))
    }
}
