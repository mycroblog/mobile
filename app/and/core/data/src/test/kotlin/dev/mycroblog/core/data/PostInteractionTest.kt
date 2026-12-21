package dev.mycroblog.core.data

import dev.mycroblog.core.api.ApiJson
import dev.mycroblog.core.api.models.CustomEmoji
import dev.mycroblog.core.api.models.FilterResult
import dev.mycroblog.core.api.models.MatchedKeywordFilter
import dev.mycroblog.core.api.models.QuoteState
import dev.mycroblog.core.api.models.Status
import dev.mycroblog.core.api.models.StatusQuote
import dev.mycroblog.core.api.models.StatusReaction
import dev.mycroblog.core.api.models.Visibility
import dev.mycroblog.core.model.ActionKind
import dev.mycroblog.core.model.PostDraft
import dev.mycroblog.core.model.PostRecord
import dev.mycroblog.core.model.PostVisibility
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.narrowTo
import java.net.URI
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PostInteractionTest {
    private val original = ApiJson.decodeFromString<Status>(Fixtures.read("thread/status.json"))
    private val json = storeJson()
    private val outer = original.copy(id = UUID.randomUUID())

    @Test
    fun reactionsKeepOrderCountsImageAndCurrentAccountAcrossBoostAndCache() {
        val image = URI("https://example.org/still.png")
        val local = CustomEmoji("cat", URI("https://example.org/cat.gif"), image)
        val reactions = listOf(
            StatusReaction("👍", count = 5),
            StatusReaction("cat", "cat", emoji = local, count = 3, me = true),
            StatusReaction("cat@elsewhere", "cat", "elsewhere", local, 2),
            StatusReaction("disabled", "disabled", count = 1),
        )
        val boosted = outer.copy(boost = original.copy(reactions = reactions)).toTimelinePost().post
        val post = json.decodeFromString<PostRecord>(json.encodeToString(boosted))
        assertEquals(listOf(5, 3, 2, 1), post.reactions.map { it.count })
        assertEquals("cat", post.reaction)
        assertEquals(image.toString(), post.reactions[1].emoji?.staticUrl)
        assertEquals(ActionKind.REACT, post.reactions.first().action(post.id)?.kind)
        assertEquals(ActionKind.UNREACT, post.reactions[1].action(post.id)?.kind)
        assertEquals("cat", post.reactions[1].copy(me = false).action(post.id)?.text)
        assertNull(post.reactions[2].action(post.id))
        assertNull(post.reactions[3].action(post.id))
        val old = original.copy(reactions = emptyList()).toTimelinePost().post
        assertTrue(json.decodeFromString<PostRecord>(json.encodeToString(old)).reactions.isEmpty())
    }

    @Test
    fun onlyDisclosableQuotesCarryTheSourceAndTheyNeverNest() {
        val inner = original.copy(
            content = "<p>excerpt</p>",
            quote = StatusQuote(QuoteState.ACCEPTED, original.copy(content = "<p>do not retain</p>")),
        )
        for (state in QuoteState.entries) {
            val post = outer.copy(quote = StatusQuote(state, inner)).toTimelinePost().post
            val preview = checkNotNull(post.quote)
            when (state) {
                QuoteState.ACCEPTED, QuoteState.LEGACY -> {
                    assertEquals(original.id.toString(), preview.id)
                    assertEquals("excerpt", preview.text)
                    assertFalse(preview.hidden)
                }

                QuoteState.MUTED_ACCOUNT, QuoteState.BLOCKED_DOMAIN -> assertTrue(preview.hidden)

                else -> {
                    assertNull(preview.author)
                    assertNull(post.quotedPostId)
                    assertTrue(preview.text.isEmpty())
                }
            }
            assertFalse(json.encodeToString(post).contains("do not retain"))
            assertFalse(post.hasUnshownContent)
        }
    }

    @Test
    fun blockedAuthorsAndDirectPostsDoNotLeakAndWarningsStartClosed() {
        fun preview(source: Status) = checkNotNull(
            outer.copy(quote = StatusQuote(QuoteState.ACCEPTED, source)).toTimelinePost().post.quote,
        )
        assertNull(preview(original.copy(visibility = Visibility.DIRECT)).author)
        assertNull(preview(original.copy(account = original.account.copy(unavailable = true))).id)
        val filter = FilterResult(MatchedKeywordFilter(original.id, "Sports"), listOf("goal"))
        assertTrue(preview(original.copy(filtered = listOf(filter))).hidden)
        assertTrue(preview(original.copy(spoilerText = "spoiler")).hidden)
        assertTrue(preview(original.copy(sensitive = true)).hidden)
    }

    @Test
    fun privateSourcesAndDefaultsNeverExpandSilently() {
        val post = original.toTimelinePost().post.copy(visibility = PostVisibility.PRIVATE, allowsQuote = true)
        assertTrue(post.canQuote(post.accountId))
        assertFalse(post.canQuote(null))
        assertFalse(post.canQuote("other"))
        assertFalse(post.copy(eventId = "board").canQuote(post.accountId))
        assertFalse(post.copy(visibility = PostVisibility.DIRECT).canQuote(post.accountId))
        assertFalse(post.copy(allowsQuote = false).canQuote(post.accountId))
        val local = PostDraft(
            quotedStatusId = post.id,
            visibility = PostVisibility.PRIVATE,
            quoteVisibility = PostVisibility.UNLISTED,
            quoteRemote = false,
        )
        assertTrue(local.validQuote)
        assertFalse(local.copy(quoteRemote = null).validQuote)
        assertFalse(local.copy(visibility = PostVisibility.LOCAL).validQuote)
        val remote = local.copy(quoteRemote = true)
        assertEquals(listOf(PostVisibility.UNLISTED), remote.quoteAudiences)
        assertFalse(remote.validQuote)
        assertTrue(remote.copy(visibility = PostVisibility.UNLISTED).validQuote)
        assertEquals(PostVisibility.PRIVATE, PostVisibility.LOCAL.narrowTo(PostVisibility.UNLISTED))
        assertEquals(PostVisibility.PRIVATE, PostVisibility.PRIVATE.narrowTo(PostVisibility.PUBLIC))
    }

    @Test
    fun deletedSourceWithoutItsOwnRecordInvalidatesOnlyTheAffectedAccount() = runBlocking {
        val database = inMemoryStore()
        try {
            val dao = database.timelines()
            val first = ReaderContext("https://example.org", "a")
            val second = ReaderContext(first.origin, "b")
            val post = outer.copy(quote = StatusQuote(QuoteState.ACCEPTED, original)).toTimelinePost().post
            dao.upsertPosts(listOf(post.toEntity(first), post.toEntity(second)))
            dao.removePost(first.key, original.id.toString())
            assertTrue(dao.hasPost(first.key, post.id))
            assertTrue(dao.quotingPosts(first.key).isEmpty())
            assertEquals(post.id, dao.quotingPosts(second.key).single().id)
            dao.expireQuotes(second.key, null, original.account.id.toString())
            assertTrue(dao.quotingPosts(second.key).isEmpty())
        } finally {
            database.close()
        }
    }
}
