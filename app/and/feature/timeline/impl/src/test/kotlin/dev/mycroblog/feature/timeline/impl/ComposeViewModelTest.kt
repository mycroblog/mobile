package dev.mycroblog.feature.timeline.impl

import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.text.TextRange
import dev.mycroblog.core.model.Accounts
import dev.mycroblog.core.model.ArticleDraft
import dev.mycroblog.core.model.ArticlePreview
import dev.mycroblog.core.model.ComposerSource
import dev.mycroblog.core.model.Delivery
import dev.mycroblog.core.model.DeliveryKind
import dev.mycroblog.core.model.DraftAction
import dev.mycroblog.core.model.DraftConflict
import dev.mycroblog.core.model.DraftMedia
import dev.mycroblog.core.model.DraftPage
import dev.mycroblog.core.model.EventPoll
import dev.mycroblog.core.model.Notifications
import dev.mycroblog.core.model.OutgoingPost
import dev.mycroblog.core.model.PickerEmoji
import dev.mycroblog.core.model.PostDraft
import dev.mycroblog.core.model.PostOutbox
import dev.mycroblog.core.model.PostVisibility
import dev.mycroblog.core.model.PostingDefaults
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ServerDraft
import dev.mycroblog.core.model.ServerDrafts
import dev.mycroblog.core.model.SignedInAccount
import dev.mycroblog.core.model.Socials
import dev.mycroblog.core.model.ThreadStore
import dev.mycroblog.core.model.TimelinePost
import dev.mycroblog.feature.timeline.api.ComposeKey
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The editor against a server that is slow, silent or ahead, with the device's own store always at hand. */
@OptIn(ExperimentalCoroutinesApi::class)
class ComposeViewModelTest {
    private val origin = "https://my.example"
    private val outbox = FakeOutbox()
    private val server = FakeServer()
    private val composer = FakeComposer()

    private fun editing(
        key: ComposeKey = ComposeKey(origin, "me"),
        test: suspend TestScope.(ComposeViewModel) -> Unit,
    ) = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        try {
            val accounts = object : Accounts by unused() {
                override val accounts = flowOf(listOf(SignedInAccount(origin, "me", "me", "Me")))
            }
            test(
                ComposeViewModel(
                    key,
                    outbox,
                    accounts,
                    unused<ThreadStore>(),
                    unused<Notifications>(),
                    server,
                    composer,
                    unused<Socials>(),
                ),
            )
        } finally {
            Dispatchers.resetMain()
        }
    }

    /** Types [text] into the field, which tells the editor as the running app does. */
    private fun ComposeViewModel.type(text: String) {
        body.setTextAndPlaceCursorAtEnd(text)
        Snapshot.sendApplyNotifications()
    }

    @Test
    fun aNewPostOpensBeforeTheServerAnswersAndTakesItsDefaultsLater() = editing { editor ->
        assertEquals(PostVisibility.PRIVATE, editor.draft?.visibility)
        editor.type("Hello")
        composer.answer.complete(PostingDefaults(visibility = PostVisibility.UNLISTED, language = "ja"))
        assertEquals("Hello", editor.draft?.text)
        assertEquals(PostVisibility.UNLISTED, editor.draft?.visibility)
        assertEquals("ja", editor.draft?.language)
    }

    @Test
    fun aBoardPostKeepsItsEventAndItsOwnDraft() = editing(ComposeKey(origin, "me", eventId = "party")) { editor ->
        composer.answer.complete(PostingDefaults(language = "ja", canWriteArticle = true))
        assertTrue(editor.board)
        assertFalse(editor.mayWriteArticle)
        assertEquals("party", editor.draft?.eventId)
        editor.type("Bring cake")
        assertEquals("Bring cake", outbox.drafts["board:party:null"]?.text)
        editor.send()
        assertTrue(editor.closed)
        assertEquals("party", outbox.sent.last().eventId)
    }

    @Test
    fun whatThePersonChoseSurvivesTheDefaults() = editing { editor ->
        editor.edit(checkNotNull(editor.draft).copy(visibility = PostVisibility.DIRECT))
        composer.answer.complete(PostingDefaults(visibility = PostVisibility.PUBLIC, language = "ja"))
        assertEquals(PostVisibility.DIRECT, editor.draft?.visibility)
        assertEquals("ja", editor.draft?.language)
    }

    @Test
    fun anUntouchedEditorClosesAtOnceEvenWhileItLoads() {
        editing { editor ->
            editor.close()
            assertNull(editor.leaving)
            assertTrue(editor.closed)
        }
        server.read = { awaitCancellation() }
        editing(ComposeKey(origin, "me", serverDraftId = "draft")) { editor ->
            assertNull(editor.draft)
            editor.close()
            assertTrue(editor.closed)
        }
    }

    @Test
    fun closingWithTextAsksAndKeepsOrDeletesTheDraft() {
        editing { editor ->
            editor.type("Hello")
            editor.close()
            assertEquals(Leaving.DRAFT, editor.leaving)
            assertFalse(editor.closed)
            editor.leave(keep = true)
            assertTrue(editor.closed)
            assertEquals("Hello", outbox.drafts[null]?.text)
        }
        editing { editor ->
            assertEquals("Hello", editor.body.text.toString())
            editor.close()
            editor.leave(keep = false)
            assertTrue(editor.closed)
            assertNull(outbox.drafts[null])
        }
    }

    @Test
    fun sendingNamesWhatIsMissingAndThenGoesToTheQueue() = editing { editor ->
        editor.send()
        assertEquals(DraftProblem.EMPTY.message, editor.notice)
        assertTrue(outbox.queue.isEmpty())
        editor.type("Hello")
        editor.send()
        assertTrue(editor.closed)
        assertEquals("Hello" to Delivery(), outbox.queue.single())
    }

    @Test
    fun aRequestThatNeverEndsHoldsUpNeitherSendingNorLeaving() = editing { editor ->
        editor.type("Hello")
        outbox.importing = { awaitCancellation() }
        editor.attach(listOf("content://photo"))
        assertTrue(editor.work != null)
        editor.send()
        advanceUntilIdle()
        assertTrue(editor.closed)
        assertEquals(1, outbox.queue.size)
    }

    @Test
    fun anAttachmentCanBeCancelled() = editing { editor ->
        outbox.importing = { awaitCancellation() }
        var finished = false
        editor.attach(listOf("content://photo")) { finished = true }
        editor.cancelWork()
        assertNull(editor.work)
        assertTrue(finished)
        assertNull(editor.notice)
    }

    @Test
    fun attachmentsThatWereReadBeforeAFailureStay() = editing { editor ->
        outbox.importing = { if (it == "bad") throw IOException() else DraftMedia(it, "image/png") }
        editor.attach(listOf("good", "bad"))
        assertEquals(listOf("good"), editor.draft?.media?.map { it.id })
        assertEquals(R.string.compose_attach_error, editor.notice)
    }

    @Test
    fun anArticleIsSavedOnTheServerAfterAPause() = editing { editor ->
        editor.edit(checkNotNull(editor.draft).copy(article = ArticleDraft("Title"), text = "Body"))
        advanceTimeBy(1000)
        assertTrue(server.saved.isEmpty())
        advanceUntilIdle()
        assertTrue(editor.autoSaved)
        assertEquals("stored", editor.draft?.serverDraftId)
        assertEquals("v1", editor.draft?.serverVersion)
        editor.type("Body, longer")
        assertFalse(editor.autoSaved)
        advanceUntilIdle()
        assertEquals("v2", editor.draft?.serverVersion)
        assertEquals("Body, longer", editor.draft?.text)
        assertEquals(listOf(null, "stored"), server.saved.map { it.serverDraftId })
    }

    @Test
    fun aDraftThatChangedElsewhereIsNotOverwritten() = editing { editor ->
        server.failure = DraftConflict()
        editor.edit(checkNotNull(editor.draft).copy(article = ArticleDraft("Title"), text = "Body"))
        advanceUntilIdle()
        assertTrue(editor.conflict)
        editor.send()
        assertEquals(R.string.drafts_conflict, editor.notice)
        assertTrue(outbox.queue.isEmpty())
    }

    @Test
    fun editsOfAServerDraftAreSavedByTheQueueAndNotWhileTyping() {
        val stored =
            ServerDraft("draft", PostDraft("Old", serverVersion = "v1", serverDraftId = "draft"), null, 0, null, null)
        server.read = { stored }
        editing(ComposeKey(origin, "me", serverDraftId = "draft")) { editor ->
            editor.type("New")
            advanceUntilIdle()
            assertTrue(server.saved.isEmpty())
            editor.close()
            assertEquals(Leaving.SERVER_DRAFT, editor.leaving)
            editor.leave(keep = true)
            assertEquals("New" to Delivery(DeliveryKind.SAVE), outbox.queue.single())
        }
    }

    @Test
    fun aPublishedPostIsEditedInTheSameEditor() {
        server.source = PostDraft("Old", visibility = PostVisibility.PUBLIC, editedPostId = "post")
        editing(ComposeKey(origin, "me", editPostId = "post")) { editor ->
            assertTrue(editor.editing)
            assertEquals("Old", editor.body.text.toString())
            editor.type("New")
            editor.close()
            assertEquals(Leaving.CHANGES, editor.leaving)
            editor.stay()
            editor.send()
            assertEquals("New" to Delivery(DeliveryKind.EDIT), outbox.queue.single())
        }
    }

    @Test
    fun aScheduledDraftGoesOutWithItsTime() = editing { editor ->
        val time = System.currentTimeMillis() + 3_600_000
        editor.edit(checkNotNull(editor.draft).copy(text = "Later", scheduledAt = time))
        editor.send()
        assertEquals("Later" to Delivery(DeliveryKind.SCHEDULE, time), outbox.queue.single())
    }

    @Test
    fun aDraftWithoutALanguageShowsThatOfNewPostsAndStaysAsItWas() {
        for (language in listOf("", "und")) {
            val stored = PostDraft("Old", language = language, serverVersion = "v1", serverDraftId = "draft")
            server.read = { ServerDraft("draft", stored, null, 0, null, null) }
            editing(ComposeKey(origin, "me", serverDraftId = "draft")) { editor ->
                assertEquals("en", editor.language)
                composer.answer.complete(PostingDefaults(language = "ja"))
                assertEquals("ja", editor.language)
                assertEquals(stored, editor.draft)
                editor.close()
                assertNull(editor.leaving)
                assertTrue(editor.closed)
            }
            composer.answer = CompletableDeferred()
            outbox.drafts["unsent:1"] = PostDraft("Again", language = language)
            editing(ComposeKey(origin, "me", recoveryId = "unsent:1")) { assertEquals("en", it.language) }
        }
    }

    @Test
    fun aSharedTextStartsWithTheLanguageOfNewPosts() {
        outbox.drafts["share:1"] = PostDraft("Look", incoming = true)
        editing(ComposeKey(origin, "me", shareId = "share:1")) { assertEquals("en", it.draft?.language) }
    }

    @Test
    fun anEditedPostWithoutALanguageKeepsNoneUntilOneIsChosen() {
        for (language in listOf("", "und")) {
            server.source = PostDraft("Old", language = language, editedPostId = "post")
            editing(ComposeKey(origin, "me", editPostId = "post")) { editor ->
                assertNull(editor.language)
                editor.close()
                assertNull(editor.leaving)
                assertTrue(editor.closed)
            }
        }
        editing(ComposeKey(origin, "me", editPostId = "post")) { editor ->
            editor.edit(checkNotNull(editor.draft).copy(language = "fr"))
            assertEquals("fr", editor.language)
            editor.send()
            assertEquals("fr", outbox.sent.single().language)
        }
    }

    @Test
    fun pastedImagesWaitForEachOtherAndKeepWhatIsTypedMeanwhile() = editing { editor ->
        val copied = CompletableDeferred<Unit>()
        outbox.importing = {
            copied.await()
            DraftMedia(it, "image/png")
        }
        editor.paste(listOf("content://1", "content://2"), Any())
        editor.paste(listOf("content://3"), Any())
        editor.type("Look")
        copied.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("content://1", "content://2", "content://3"), editor.draft?.media?.map { it.id })
        assertEquals("Look", editor.draft?.text)
        assertEquals("Look", editor.body.text.toString())
        editor.paste(listOf("content://4", "content://5"), Any())
        advanceUntilIdle()
        assertEquals(4, editor.draft?.media?.size)
        assertEquals(R.string.compose_max, editor.notice)
    }

    @Test
    fun imagesPastedBesideAPollLeaveTheDraftAsItIs() = editing { editor ->
        editor.edit(checkNotNull(editor.draft).copy(poll = EventPoll(listOf("a", "b"), 86400, false, false)))
        val before = editor.draft
        editor.paste(listOf("content://1"), Any())
        advanceUntilIdle()
        assertEquals(before, editor.draft)
        assertEquals(R.string.compose_poll_media, editor.notice)
    }

    @Test
    fun imagesPastedIntoAnArticleGoIntoItsTextAtTheCursor() = editing { editor ->
        editor.edit(checkNotNull(editor.draft).copy(article = ArticleDraft("Title"), text = "AB"))
        editor.body.edit { selection = TextRange(1) }
        editor.paste(listOf("content://1", "content://2"), Any())
        advanceUntilIdle()
        val image = "\n\n![](media:image)\n\n"
        assertEquals("A$image${image}B", editor.draft?.text)
        assertEquals(emptyList<DraftMedia>(), editor.draft?.media)
    }

    private class FakeOutbox : PostOutbox {
        val drafts = mutableMapOf<String?, PostDraft>()
        val sent = mutableListOf<PostDraft>()
        val queue = mutableListOf<Pair<String, Delivery>>()
        var importing: suspend (String) -> DraftMedia = { DraftMedia(it, "image/png") }

        override suspend fun load(context: ReaderContext, draftId: String?) = drafts[draftId]
        override suspend fun save(context: ReaderContext, draftId: String?, draft: PostDraft) {
            drafts[draftId] = draft
        }

        override suspend fun discardDraft(context: ReaderContext, draftId: String?) {
            drafts -= draftId
        }

        override fun file(context: ReaderContext, media: DraftMedia): File? = null
        override suspend fun importMedia(context: ReaderContext, uriString: String) = importing(uriString)
        override suspend fun enqueue(
            context: ReaderContext,
            replyId: String?,
            draft: PostDraft,
            draftId: String?,
            delivery: Delivery,
        ): String {
            drafts -= draftId
            sent += draft
            queue += draft.text to delivery
            return "queued"
        }

        override fun observe(context: ReaderContext): Flow<List<OutgoingPost>> = emptyFlow()
        override suspend fun redraft(context: ReaderContext, replyId: String?, draft: PostDraft) = "redraft"
        override suspend fun retry(context: ReaderContext, id: String) = Unit
        override suspend fun cancel(context: ReaderContext, id: String) = Unit
        override suspend fun discard(context: ReaderContext, id: String) = Unit
    }

    private class FakeServer : ServerDrafts {
        val saved = mutableListOf<PostDraft>()
        var read: suspend () -> ServerDraft = { throw IOException() }
        var source = PostDraft()
        var failure: Exception? = null

        override fun observe(reader: ReaderContext): Flow<DraftPage> = emptyFlow()
        override suspend fun refresh(reader: ReaderContext, older: Boolean) = Unit
        override suspend fun get(reader: ReaderContext, id: String) = read()
        override suspend fun save(reader: ReaderContext, draft: PostDraft, reply: String?, key: String): ServerDraft {
            failure?.let { throw it }
            saved += draft
            return ServerDraft("stored", draft.copy(serverVersion = "v${saved.size}"), reply, 0, null, null)
        }

        override suspend fun act(reader: ReaderContext, id: String, action: DraftAction, key: String) = Unit
        override suspend fun source(reader: ReaderContext, id: String) = source
        override suspend fun preview(reader: ReaderContext, draft: PostDraft): ArticlePreview = throw IOException()
        override suspend fun insertImage(reader: ReaderContext, media: DraftMedia) = "image"
    }

    private class FakeComposer : ComposerSource {
        var answer = CompletableDeferred<PostingDefaults>()

        override suspend fun cached(reader: ReaderContext) = PostingDefaults(language = "en")
        override suspend fun defaults(reader: ReaderContext) = answer.await()
        override suspend fun emoji(reader: ReaderContext): List<PickerEmoji> = emptyList()
        override suspend fun target(reader: ReaderContext, id: String?, uri: String?): TimelinePost? = null
        override suspend fun redraft(reader: ReaderContext, id: String): Pair<String?, PostDraft> = null to PostDraft()
    }

    /** A dependency that the test does not expect to be asked. */
    private inline fun <reified T> unused(): T = Proxy.newProxyInstance(
        T::class.java.classLoader,
        arrayOf(T::class.java),
    ) { _, method, _ -> error("Unexpected ${method.name}") } as T
}
