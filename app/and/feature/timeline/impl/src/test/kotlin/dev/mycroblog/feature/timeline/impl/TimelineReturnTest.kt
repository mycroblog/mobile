package dev.mycroblog.feature.timeline.impl

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import dev.mycroblog.core.designsystem.LocalReaderOptions
import dev.mycroblog.core.designsystem.MenuAction
import dev.mycroblog.core.designsystem.OverflowMenu
import dev.mycroblog.core.designsystem.RowDialogHost
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.Accounts
import dev.mycroblog.core.model.DisplayOptions
import dev.mycroblog.core.model.PostContentParser
import dev.mycroblog.core.model.PostCounts
import dev.mycroblog.core.model.PostRecord
import dev.mycroblog.core.model.PostState
import dev.mycroblog.core.model.PublicTimeline
import dev.mycroblog.core.model.Reader
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ServerAddress
import dev.mycroblog.core.model.ShownContext
import dev.mycroblog.core.model.SignedInAccount
import dev.mycroblog.core.model.StoredTimeline
import dev.mycroblog.core.model.ThreadPost
import dev.mycroblog.core.model.ThreadRole
import dev.mycroblog.core.model.Timeline
import dev.mycroblog.core.model.TimelineLoad
import dev.mycroblog.core.model.TimelineLoader
import dev.mycroblog.core.model.TimelinePosition
import dev.mycroblog.core.model.TimelinePost
import dev.mycroblog.core.model.TimelineStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Where a timeline stands when its reader comes back to it, from another screen or after the process ended. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class TimelineReturnTest {
    @get:Rule(order = 0)
    val drawn = Drawn()

    @get:Rule(order = 1)
    val compose = createComposeRule()

    private val author = Account("author", emptyList(), "@author", null, emptyList(), null)
    private val store = Store()
    private var shown by mutableStateOf(true)
    private var menu by mutableStateOf(false)
    private var options by mutableStateOf(DisplayOptions())
    private var onRefresh: suspend () -> Unit = {}

    private fun posts(range: IntProgression) = range.map { number ->
        val record = PostRecord(
            "$number", "author", null, 0, null, null,
            PostContentParser.parsePlainText(
                "post number $number",
                emptyList(),
            ),
            false, emptyList(), 0,
            false, PostCounts(0, 0, 0), emptyList(),
        )
        TimelinePost("$number", null, author, record)
    }

    private fun open() {
        val shownContext = ShownContext.Anonymous(
            Reader(checkNotNull(ServerAddress.parse("my.example")), listOf(PublicTimeline.LOCAL)),
        )
        val accounts = object : Accounts {
            override val accounts = flowOf(emptyList<SignedInAccount>())
            override val shown = flowOf<ShownContext>(shownContext)
            override suspend fun show(account: SignedInAccount) = Unit
            override suspend fun showGuest(context: ReaderContext) = Unit
            override suspend fun signOut(account: SignedInAccount) = Unit
        }
        val loader = object : TimelineLoader {
            override suspend fun stream(
                context: ReaderContext,
                timeline: Timeline,
                onRefresh: (TimelineLoad) -> Unit,
            ) = awaitCancellation()

            override suspend fun refresh(context: ReaderContext, timeline: Timeline): TimelineLoad {
                onRefresh()
                return TimelineLoad.Loaded
            }

            override suspend fun loadOlder(context: ReaderContext, timeline: Timeline) = awaitCancellation()
            override suspend fun reload(context: ReaderContext, timeline: Timeline) = awaitCancellation()
        }
        // The entry of the back stack keeps the model while another screen covers it.
        val model = LocalTimelineViewModel(accounts, store, loader)
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalReaderOptions provides options) {
                    val entries = rememberSaveableStateHolder()
                    if (shown) {
                        entries.SaveableStateProvider("home") {
                            RowDialogHost {
                                PublicTimelineRoute("Local", model, null, {}, {}, {})
                                if (menu) OverflowMenu(listOf(MenuAction("Entry") {}))
                            }
                        }
                    }
                }
            }
        }
    }

    private fun leaveAndComeBack(meanwhile: () -> Unit = {}) {
        shown = false
        compose.waitForIdle()
        meanwhile()
        shown = true
        compose.waitForIdle()
    }

    private fun scrollTo(index: Int) = compose.onNode(hasScrollToIndexAction()).performScrollToIndex(index)
    private fun post(number: Int) = compose.onNodeWithText("post number $number")

    @Test
    fun theListStaysWhereItWasLeft() {
        store.posts.tryEmit(posts(100 downTo 1))
        open()
        scrollTo(40)
        post(60).assertIsDisplayed()
        leaveAndComeBack()
        post(60).assertIsDisplayed()
    }

    @Test
    fun thePositionIsRestoredAlsoWhenThePostsComeLast() {
        store.position = TimelinePosition("50", 0)
        open()
        compose.mainClock.advanceTimeBy(5_000)
        assertTrue(store.saved.isEmpty())
        // The server stored nothing yet, then the posts come.
        store.posts.tryEmit(emptyList())
        compose.mainClock.advanceTimeBy(5_000)
        assertTrue(store.saved.isEmpty())
        store.posts.tryEmit(posts(100 downTo 1))
        compose.waitForIdle()
        post(50).assertIsDisplayed()
        compose.mainClock.advanceTimeBy(5_000)
        assertEquals(setOf("50"), store.saved.map { it.anchorId }.toSet())
    }

    @Test
    fun newPostsDoNotMoveTheListUnderAnOpenMenu() {
        store.posts.tryEmit(posts(100 downTo 1))
        open()
        store.posts.tryEmit(posts(101 downTo 1))
        compose.waitForIdle()
        post(101).assertIsDisplayed()
        menu = true
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Entry").assertIsDisplayed()
        store.posts.tryEmit(posts(120 downTo 1))
        compose.waitForIdle()
        post(120).assertIsNotDisplayed()
        post(101).assertIsDisplayed()
        compose.onNodeWithText("Entry").assertIsDisplayed()
    }

    @Test
    fun thePostsHeldBackStaySoOnComingBack() {
        options = DisplayOptions(autoInsert = false)
        store.posts.tryEmit(posts(100 downTo 1))
        open()
        post(100).assertIsDisplayed()
        store.posts.tryEmit(posts(103 downTo 1))
        compose.waitForIdle()
        compose.onNodeWithText("3 new posts").assertIsDisplayed()
        leaveAndComeBack()
        compose.onNodeWithText("3 new posts").assertIsDisplayed()
        post(100).assertIsDisplayed()
        post(103).assertDoesNotExist()
        compose.onNodeWithText("3 new posts").assertIsDisplayed()
    }

    private fun pull() {
        compose.onNode(hasScrollToIndexAction()).performTouchInput { swipeDown() }
        compose.waitForIdle()
    }

    private fun newPosts() = compose.onNodeWithText("new post", substring = true)

    @Test
    fun theButtonGoesAwayWhenTheReaderScrollsToTheNewestPost() {
        store.posts.tryEmit(posts(100 downTo 1))
        open()
        scrollTo(40)
        store.posts.tryEmit(posts(103 downTo 1))
        compose.waitForIdle()
        compose.onNodeWithText("3 new posts").assertIsDisplayed()
        scrollTo(1)
        compose.onNodeWithText("3 new posts").assertIsDisplayed()
        // The list comes to rest within the newest post, a little below its top.
        compose.onNode(hasScrollToIndexAction()).performTouchInput {
            swipeDown(startY = centerY, endY = centerY + 60f, durationMillis = 1_000)
        }
        compose.waitForIdle()
        post(103).assertExists().assertIsNotDisplayed()
        newPosts().assertDoesNotExist()
    }

    @Test
    fun aPullShowsThePostsHeldBackAndThoseItReads() {
        options = DisplayOptions(autoInsert = false)
        store.posts.tryEmit(posts(100 downTo 1))
        open()
        store.posts.tryEmit(posts(103 downTo 1))
        compose.waitForIdle()
        compose.onNodeWithText("3 new posts").assertIsDisplayed()
        onRefresh = { store.posts.emit(posts(105 downTo 1)) }
        pull()
        post(105).assertIsDisplayed()
        newPosts().assertDoesNotExist()
        store.posts.tryEmit(posts(106 downTo 1))
        compose.waitForIdle()
        compose.onNodeWithText("1 new post").assertIsDisplayed()
        post(106).assertDoesNotExist()
    }

    @Test
    fun aReaderWhoScrollsDownDuringARefreshStaysThere() {
        options = DisplayOptions(autoInsert = false)
        store.posts.tryEmit(posts(100 downTo 1))
        open()
        val answer = CompletableDeferred<Unit>()
        onRefresh = { answer.await() }
        pull()
        scrollTo(40)
        post(60).assertIsDisplayed()
        store.posts.tryEmit(posts(103 downTo 1))
        answer.complete(Unit)
        compose.waitForIdle()
        post(60).assertIsDisplayed()
        compose.onNodeWithText("3 new posts").assertIsDisplayed()
    }

    @Test
    fun aChangeOfOnePostDrawsOnlyItsRow() {
        store.posts.tryEmit(posts(3 downTo 1))
        open()
        post(3).assertIsDisplayed()
        assertEquals(3, drawn.count("FeedPost"))
        drawn.reset()
        val changed = posts(3 downTo 1).map {
            if (it.id == "2") it.copy(post = it.post.copy(counts = PostCounts(5, 0, 0))) else it
        }
        store.posts.tryEmit(changed)
        compose.waitForIdle()
        assertEquals(1, drawn.count("FeedPost"))
    }

    @Test
    fun aChangeOfOnePostDrawsOnlyItsRowOfAThread() {
        fun thread(text: String) = ThreadUiState(
            "3",
            posts = posts(3 downTo 1).mapIndexed { index, post ->
                val changed = if (index == 1) {
                    post.copy(post = post.post.copy(content = PostContentParser.parsePlainText(text, emptyList())))
                } else {
                    post
                }
                ThreadPost(changed, if (index == 0) ThreadRole.FOCUS else ThreadRole.DESCENDANT, index)
            },
            loaded = true,
        )
        var state by mutableStateOf(thread("before"))
        compose.setContent {
            MaterialTheme { RowDialogHost { ThreadScreen(state, {}, {}, {}, {}, { _, _ -> }, {}) } }
        }
        compose.onNodeWithText("before").assertIsDisplayed()
        drawn.reset()
        state = thread("after")
        compose.onNodeWithText("after").assertIsDisplayed()
        assertEquals(1, drawn.count("ThreadItem"))
    }

    private class Store : TimelineStore {
        val posts = MutableSharedFlow<List<TimelinePost>>(replay = 1)
        var position: TimelinePosition? = null
        val saved = mutableListOf<TimelinePosition>()

        override fun posts(context: ReaderContext, timeline: Timeline): Flow<List<TimelinePost>> = posts
        override fun state(context: ReaderContext, timeline: Timeline) =
            MutableStateFlow(StoredTimeline(loaded = true, hasOlder = true))

        override suspend fun position(context: ReaderContext, timeline: Timeline) = position
        override suspend fun savePosition(context: ReaderContext, timeline: Timeline, position: TimelinePosition?) {
            saved += checkNotNull(position)
        }

        override fun postStates(context: ReaderContext) = flowOf(emptyMap<String, PostState>())
        override suspend fun setPostState(context: ReaderContext, postId: String, state: PostState) = Unit
    }
}
