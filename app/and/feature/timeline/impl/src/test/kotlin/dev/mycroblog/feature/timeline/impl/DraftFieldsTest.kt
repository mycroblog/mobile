package dev.mycroblog.feature.timeline.impl

import dev.mycroblog.core.model.ArticleDraft
import dev.mycroblog.core.model.DraftMedia
import dev.mycroblog.core.model.EventPoll
import dev.mycroblog.core.model.PostDraft
import dev.mycroblog.core.model.PostVisibility
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DraftFieldsTest {
    @Test
    fun pollsAcceptDistinctChoicesAndExcludeMedia() {
        val media = DraftMedia("image", "image/png")
        val poll = EventPoll(listOf("One", "Two"), 300, multiple = false, hideTotals = true)
        val draft = PostDraft(text = "What do you think?", poll = poll)
        assertTrue(draft.canSend())
        assertFalse(draft.copy(media = listOf(media)).canSend())
        assertFalse(draft.copy(poll = poll.copy(seconds = 299)).canSend())
        assertFalse(draft.copy(poll = poll.copy(options = listOf("A", "A "))).canSend())
        assertTrue(PostDraft(media = listOf(media)).canSend())
    }

    @Test
    fun articlesRequireATitleBodyAndNonDirectAudience() {
        val draft = PostDraft(text = "# Markdown", article = ArticleDraft("News"))
        assertTrue(draft.canSend())
        assertFalse(draft.copy(article = ArticleDraft()).canSend())
        assertFalse(draft.copy(text = "").canSend())
        assertFalse(draft.copy(visibility = PostVisibility.DIRECT).canSend())
    }
}
