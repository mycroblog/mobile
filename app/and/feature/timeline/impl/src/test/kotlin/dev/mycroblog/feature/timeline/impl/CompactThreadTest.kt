package dev.mycroblog.feature.timeline.impl

import android.app.Application
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import dev.mycroblog.core.designsystem.MenuAction
import dev.mycroblog.core.designsystem.RowDialogHost
import dev.mycroblog.core.designsystem.post.PostMark
import dev.mycroblog.core.designsystem.post.PostSwipe
import dev.mycroblog.core.designsystem.post.RowAction
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.PostContentParser
import dev.mycroblog.core.model.PostCounts
import dev.mycroblog.core.model.PostRecord
import dev.mycroblog.core.model.ThreadPost
import dev.mycroblog.core.model.ThreadRole
import dev.mycroblog.core.model.TimelinePost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A thread under the compact layout: the posts around the opened one are compact, and the opened one is not (#246). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h1200dp-mdpi")
class CompactThreadTest {
    @get:Rule val compose = createComposeRule()

    private val author = Account("author", emptyList(), "@author", null, emptyList(), null)
    private val trailing = listOf("reply", "boost", "favourite", "react")
    private val leading = listOf("quote", "bookmark", "share")
    private val around = listOf("before", "after", "deeper")

    /** What the posts did, as `<what> <post>`. */
    private val done = mutableListOf<String>()
    private var compact by mutableStateOf(true)
    private var signedIn by mutableStateOf(true)
    private var replies by mutableStateOf(listOf("after", "deeper"))

    private fun post(id: String, role: ThreadRole, depth: Int) = ThreadPost(
        TimelinePost(
            id,
            null,
            author,
            PostRecord(
                id, "author", null, 0, null, null, PostContentParser.parsePlainText("post $id", emptyList()),
                false, emptyList(), 0, false, PostCounts(5, 6, 7), emptyList(),
            ),
        ),
        role,
        depth,
    )

    private fun thread() = ThreadUiState(
        "opened",
        listOf(post("before", ThreadRole.ANCESTOR, 0), post("opened", ThreadRole.FOCUS, 0)) +
            replies.mapIndexed { index, id -> post(id, ThreadRole.DESCENDANT, 1 + index % 2) },
        loaded = true,
    )

    private fun swipe(id: String): PostSwipe {
        fun action(key: String) = RowAction(key, "$key $id", Icons.Outlined.StarBorder) { done += "$key $id" }
        return PostSwipe(
            trailing.map(::action),
            leading.map(::action),
            hasMenu = true,
            menu = { listOf(listOf(MenuAction("Mute") { done += "mute $id" })) },
            marks = listOf(PostMark.BOOSTED),
        )
    }

    private fun show() = compose.setContent {
        MaterialTheme {
            RowDialogHost {
                ThreadScreen(
                    thread(),
                    {},
                    {},
                    {},
                    { done += "open $it" },
                    { _, _ -> },
                    {},
                    pending = { Text("what waits of $it") },
                    inlineActions = if (signedIn) ({ post, _ -> Text("actions of ${post.id}") }) else null,
                    compact = compact,
                    swipe = if (signedIn) ({ post, _ -> swipe(post.id) }) else null,
                )
            }
        }
    }

    private fun tagged(prefix: String) = SemanticsMatcher("has a tag that starts with $prefix") {
        it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(prefix) == true
    }

    private val counts = hasContentDescription("5 replies, 6 boosts, 7 favourites")

    /** What a screen reader and a long press are offered on a post. */
    private val offersActions = SemanticsMatcher("offers the actions of a post") {
        it.config.contains(SemanticsActions.CustomActions) || it.config.contains(SemanticsActions.OnLongClick)
    }

    private fun row(id: String) = compose.onNodeWithTag("compact-post-$id")

    private fun strip(): List<String> = compose.onAllNodes(tagged("swipe-")).fetchSemanticsNodes()
        .sortedBy { it.boundsInRoot.left }
        .map { it.config[SemanticsProperties.TestTag].removePrefix("swipe-") }

    private fun assertClosed() = compose.onAllNodes(tagged("swipe-")).assertCountEquals(0)

    @Test
    fun withTheLayoutOffTheThreadIsAsBefore() {
        compact = false
        show()
        compose.onAllNodes(tagged("compact-post-")).assertCountEquals(0)
        compose.onAllNodes(tagged("mark-"), useUnmergedTree = true).assertCountEquals(0)
        compose.onAllNodes(offersActions).assertCountEquals(0)
        for (id in around + "opened") compose.onNodeWithText("actions of $id").assertIsDisplayed()
        compose.onNodeWithText("post after").performTouchInput { longClick() }
        compose.onAllNodes(isPopup()).assertCountEquals(0)
        assertClosed()

        // A reader who is signed out reads the counts in the place of the actions.
        signedIn = false
        compose.onAllNodes(counts).assertCountEquals(4)
        compose.onAllNodes(tagged("compact-post-")).assertCountEquals(0)
    }

    @Test
    fun thePostsAroundTheOpenedOneAreCompactAndTheOpenedOneKeepsItsLayout() {
        show()
        for (id in around) {
            row(id).assertIsDisplayed()
            compose.onNodeWithTag("mark-boosted-$id", useUnmergedTree = true).assertExists()
            compose.onNodeWithText("what waits of $id").assertIsDisplayed()
        }
        row("opened").assertDoesNotExist()
        compose.onNodeWithTag("mark-boosted-opened", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("actions of opened").assertIsDisplayed()
        compose.onNodeWithText("what waits of opened").assertIsDisplayed()
        compose.onAllNodes(offersActions and hasAnyAncestor(tagged("compact-post-")).not()).assertCountEquals(0)
        compose.onNodeWithText("post opened").performTouchInput { swipeLeft() }
        assertClosed()
        compose.onNodeWithText("post opened").performTouchInput { longClick() }
        compose.onAllNodes(isPopup()).assertCountEquals(0)

        // Without the actions, the counts stay with the opened post alone.
        signedIn = false
        for (id in around) row(id).assertIsDisplayed()
        compose.onAllNodes(counts).assertCountEquals(1)
        compose.onAllNodes(counts and hasAnyAncestor(tagged("compact-post-"))).assertCountEquals(0)
    }

    @Test
    fun aSwipeOnAPostAroundTheOpenedOneRevealsItsActions() {
        show()
        for (id in around) {
            row(id).performTouchInput { swipeLeft() }
            assertEquals(trailing.map { "$it-$id" }, strip())
            row(id).performTouchInput { swipeRight() }
            assertEquals((leading + "more").map { "$it-$id" }, strip())
        }
        compose.runOnIdle { assertEquals(emptyList<String>(), done) }
        compose.onNodeWithTag("swipe-bookmark-deeper").performClick()
        assertClosed()
        row("before").performTouchInput { swipeRight() }
        compose.onNodeWithTag("swipe-more-before").performClick()
        compose.onNodeWithText("Mute").assertIsDisplayed().performClick()
        compose.onNodeWithText("post after").performTouchInput { longClick() }
        compose.onNodeWithText("Mute").assertIsDisplayed().performClick()
        assertClosed()
        compose.runOnIdle { assertEquals(listOf("bookmark deeper", "mute before", "mute after"), done) }
    }

    @Test
    fun aTapOnTheOpenedPostClosesTheRevealedOne() {
        show()
        row("after").performTouchInput { swipeLeft() }
        assertEquals(trailing.map { "$it-after" }, strip())
        compose.onNodeWithText("post opened").performTouchInput { click() }
        assertClosed()
    }

    @Test
    fun aTapOnAnotherPostClosesTheRevealedOneAndDoesNotOpenIt() {
        show()
        row("after").performTouchInput { swipeLeft() }
        compose.onNodeWithText("post before").performClick()
        assertClosed()
        compose.runOnIdle { assertEquals(emptyList<String>(), done) }
        compose.onNodeWithText("post before").performClick()
        compose.runOnIdle { assertEquals(listOf("open before"), done) }
    }

    /** Where the opened post stands, or above the window once it left it. */
    private fun openedAt(): Float = compose.onAllNodes(hasText("post opened")).fetchSemanticsNodes()
        .firstOrNull()?.boundsInRoot?.top ?: Float.NEGATIVE_INFINITY

    private fun dragUp(text: String) = compose.onNodeWithText(text).performTouchInput {
        down(center)
        repeat(5) { moveBy(Offset(0f, -30.dp.toPx())) }
        up()
    }

    @Test
    fun aScrollOfTheThreadThatStartsOnTheOpenedPostClosesTheRevealedOne() {
        replies = List(40) { "reply $it" }
        show()
        row("reply 0").performTouchInput { swipeLeft() }
        assertEquals(trailing.map { "$it-reply 0" }, strip())
        val before = openedAt()
        dragUp("post opened")
        assertTrue(openedAt() < before)
        assertClosed()
    }

    @Test
    fun aVerticalDragThatStartsOnACompactPostScrollsTheThread() {
        replies = List(40) { "reply $it" }
        show()
        val before = openedAt()
        dragUp("post reply 0")
        assertTrue(openedAt() < before)
        assertClosed()
        compose.runOnIdle { assertEquals(emptyList<String>(), done) }
    }

    @Test
    fun signedOutACompactPostHasNoSwipeAndNoMenu() {
        signedIn = false
        show()
        for (id in around) {
            row(id).performTouchInput { swipeLeft() }
            assertClosed()
            row(id).performTouchInput { swipeRight() }
            assertClosed()
            compose.onNodeWithText("post $id").performTouchInput { longClick() }
            compose.onAllNodes(isPopup()).assertCountEquals(0)
        }
        compose.onAllNodes(offersActions).assertCountEquals(0)
        compose.onAllNodes(tagged("mark-"), useUnmergedTree = true).assertCountEquals(0)
        done.clear()
        compose.onNodeWithText("post after").performClick()
        compose.runOnIdle { assertEquals(listOf("open after"), done) }
    }
}
