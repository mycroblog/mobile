package dev.mycroblog.feature.timeline.impl

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.test.core.app.ApplicationProvider
import dev.mycroblog.core.designsystem.DeviceDisplay
import dev.mycroblog.core.designsystem.LocalDeviceDisplay
import dev.mycroblog.core.designsystem.RowDialogHost
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.Accounts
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
import dev.mycroblog.core.model.Timeline
import dev.mycroblog.core.model.TimelineLoad
import dev.mycroblog.core.model.TimelineLoader
import dev.mycroblog.core.model.TimelinePosition
import dev.mycroblog.core.model.TimelinePost
import dev.mycroblog.core.model.TimelineStore
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A timeline of a reader who is signed out, under the choice of the compact layout (#246). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h800dp-mdpi")
class CompactTimelineTest {
    @get:Rule val compose = createComposeRule()

    private val display = DeviceDisplay(ApplicationProvider.getApplicationContext())
    private val opened = mutableListOf<String>()
    private val counts = hasContentDescription("5 replies, 6 boosts, 7 favourites")

    private val posts = (3 downTo 1).map { number ->
        val content = PostContentParser.parsePlainText("post number $number", emptyList())
        val record = PostRecord(
            "$number", "author", null, 0, null, null, content, false, emptyList(), 0, false, PostCounts(5, 6, 7),
            emptyList(),
        )
        TimelinePost("$number", null, Account("author", emptyList(), "@author", null, emptyList(), null), record)
    }

    private val accounts = object : Accounts {
        override val accounts = flowOf(emptyList<SignedInAccount>())
        private val reader = Reader(checkNotNull(ServerAddress.parse("my.example")), listOf(PublicTimeline.LOCAL))
        override val shown = flowOf<ShownContext>(ShownContext.Anonymous(reader))

        override suspend fun show(account: SignedInAccount) = Unit
        override suspend fun showGuest(context: ReaderContext) = Unit
        override suspend fun signOut(account: SignedInAccount) = Unit
    }

    private val loader = object : TimelineLoader {
        override suspend fun stream(context: ReaderContext, timeline: Timeline, onRefresh: (TimelineLoad) -> Unit) =
            awaitCancellation()

        override suspend fun refresh(context: ReaderContext, timeline: Timeline) = TimelineLoad.Loaded
        override suspend fun loadOlder(context: ReaderContext, timeline: Timeline) = awaitCancellation()
        override suspend fun reload(context: ReaderContext, timeline: Timeline) = awaitCancellation()
    }

    private val store = object : TimelineStore {
        override fun posts(context: ReaderContext, timeline: Timeline) = flowOf(posts)
        override fun state(context: ReaderContext, timeline: Timeline) =
            MutableStateFlow(StoredTimeline(loaded = true, hasOlder = false))

        override suspend fun position(context: ReaderContext, timeline: Timeline): TimelinePosition? = null
        override suspend fun savePosition(context: ReaderContext, timeline: Timeline, position: TimelinePosition?) =
            Unit

        override fun postStates(context: ReaderContext) = flowOf(emptyMap<String, PostState>())
        override suspend fun setPostState(context: ReaderContext, postId: String, state: PostState) = Unit
    }

    @Before
    fun open() {
        val model = LocalTimelineViewModel(accounts, store, loader)
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalDeviceDisplay provides display) {
                    RowDialogHost { PublicTimelineRoute("Local", model, null, { opened += it.postId }, {}, {}) }
                }
            }
        }
    }

    private fun tagged(prefix: String) = SemanticsMatcher("has a tag that starts with $prefix") {
        it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(prefix) == true
    }

    /** What a screen reader and a long press are offered on a post. */
    private val offersActions = SemanticsMatcher("offers the actions of a post") {
        it.config.contains(SemanticsActions.CustomActions) || it.config.contains(SemanticsActions.OnLongClick)
    }

    private fun assertAsBefore() {
        compose.onAllNodes(tagged("compact-post-")).assertCountEquals(0)
        compose.onAllNodes(counts).assertCountEquals(3)
        for (number in 1..3) compose.onNodeWithText("post number $number").assertIsDisplayed()
    }

    private fun assertCompact() {
        for (number in 1..3) compose.onNodeWithTag("compact-post-$number").assertIsDisplayed()
        compose.onAllNodes(counts).assertCountEquals(0)
        for (number in 1..3) compose.onNodeWithText("post number $number").assertIsDisplayed()
    }

    @Test
    fun withTheSettingOffTheRowsAreAsBefore() {
        assertAsBefore()
        compose.onAllNodes(offersActions).assertCountEquals(0)
        compose.onNodeWithText("post number 2").performTouchInput { longClick() }
        compose.onAllNodes(isPopup()).assertCountEquals(0)
        opened.clear()
        compose.onNodeWithText("post number 2").performClick()
        compose.runOnIdle { assertEquals(listOf("2"), opened) }
    }

    @Test
    fun aChangeOfTheSettingShowsInTheOpenTimelineAtOnce() {
        assertAsBefore()
        compose.runOnIdle { display.chooseCompactPosts(true) }
        assertCompact()
        compose.runOnIdle { display.chooseCompactPosts(false) }
        assertAsBefore()
    }

    @Test
    fun signedOutACompactRowHasNoSwipeAndNoMenu() {
        compose.runOnIdle { display.chooseCompactPosts(true) }
        assertCompact()
        val row = compose.onNodeWithTag("compact-post-2")
        row.performTouchInput { swipeLeft() }
        compose.onAllNodes(tagged("swipe-")).assertCountEquals(0)
        row.performTouchInput { swipeRight() }
        compose.onAllNodes(tagged("swipe-")).assertCountEquals(0)
        compose.onNodeWithText("post number 2").performTouchInput { longClick() }
        compose.onAllNodes(isPopup()).assertCountEquals(0)
        compose.onAllNodes(offersActions).assertCountEquals(0)
        compose.onAllNodes(tagged("mark-"), useUnmergedTree = true).assertCountEquals(0)
        opened.clear()
        compose.onNodeWithText("post number 2").performClick()
        compose.runOnIdle { assertEquals(listOf("2"), opened) }
    }
}
