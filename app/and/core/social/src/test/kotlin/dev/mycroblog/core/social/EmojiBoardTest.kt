package dev.mycroblog.core.social

import android.app.Application
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import dev.mycroblog.core.model.PickerEmoji
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h800dp")
class EmojiBoardTest {
    @get:Rule
    val compose = createComposeRule()

    private val chosen = mutableListOf<String>()
    private val habits = PickerHabits()
    private val source = PickerSource { ownEmoji(40) }

    private fun show(habits: PickerHabits = this.habits) {
        val library = library(source, habits)
        compose.setContent {
            MaterialTheme {
                EmojiBoard(
                    rememberEmojiCatalog(PICKER_READER, library),
                    Color.White,
                    Modifier.size(400.dp, 600.dp),
                ) { _, code -> chosen += code }
            }
        }
        compose.waitUntil(WAIT) { compose.onAllNodesWithTag("emoji-grid").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun waitForText(text: String) =
        compose.waitUntil(WAIT) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun category(name: String) = compose.onNodeWithTag("emoji-category-$name")

    @Test
    fun `a category jumps to its heading and is marked, and so is the one that a scroll reaches`() {
        show()
        waitForText("Set 0")
        category("FREQUENT").assertIsSelected()

        category("FLAGS").performScrollTo().performClick()
        compose.onNodeWithText("Flags").assertIsDisplayed()
        category("FLAGS").assertIsSelected()

        category("FOOD").performScrollTo().performClick()
        compose.onNodeWithText("Food and drink").assertIsDisplayed()
        category("FOOD").assertIsSelected()

        // The 17 rows of food are 816 dp high.
        listOf("FOOD", "TRAVEL").forEach { reached ->
            compose.onNodeWithTag("emoji-grid").performTouchInput {
                swipe(bottomCenter, bottomCenter.copy(y = bottom - 440.dp.toPx()), 4_000)
            }
            compose.waitForIdle()
            category(reached).assertIsSelected()
        }
    }

    @Test
    fun `the usual reactions are there before any was chosen`() {
        show()
        compose.onNodeWithTag("quick-reaction-👍").performClick()
        compose.runOnIdle { assertEquals(listOf("👍"), chosen) }
    }

    @Test
    fun `what was used most mixes the server's own with the others`() {
        show(PickerHabits(listOf(":own_3:", "🎉")))
        waitForText("Set 0")
        compose.onNodeWithTag("quick-reaction-:own_3:").performClick()
        compose.onNodeWithTag("quick-reaction-🎉").performClick()
        // The usual ones fill the row behind them.
        compose.onNodeWithTag("quick-reaction-🥰").assertExists()
        compose.onNodeWithTag("quick-reaction-😭").assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf(":own_3:", "🎉"), chosen) }
    }

    @Test
    fun `a long press offers the tones of an emoji for once`() {
        show()
        compose.onNodeWithTag("quick-reaction-👍").performTouchInput { longClick() }
        compose.onNodeWithTag("tone-0").assertIsSelected()
        compose.onNodeWithTag("tone-5").performClick()
        compose.runOnIdle {
            assertEquals(listOf("👍🏿"), chosen)
            assertEquals(0, habits.tone.value)
        }
        compose.onNodeWithTag("quick-reaction-🎉").performTouchInput { longClick() }
        compose.onNodeWithTag("tone-0").assertDoesNotExist()
    }

    @Test
    fun `one choice of a tone is for every emoji that has them`() {
        show()
        compose.onNodeWithContentDescription("Choose a skin tone").performClick()
        compose.onNodeWithTag("tone-3").performClick()
        compose.waitUntil(WAIT) { habits.tone.value == 3 }
        compose.waitForIdle()
        compose.onNodeWithTag("quick-reaction-👍").performClick()
        compose.onNodeWithTag("quick-reaction-🎉").performClick()
        compose.runOnIdle { assertEquals(listOf("👍🏽", "🎉"), chosen) }
    }

    @Test
    fun `a search holds only what it finds, and rests the categories`() {
        show()
        waitForText("Set 0")
        compose.onNodeWithTag("emoji-search").performTextInput("own_1")
        compose.waitUntil(WAIT) { compose.onAllNodesWithTag("emoji-found").fetchSemanticsNodes().isNotEmpty() }
        category("FREQUENT").assertIsNotEnabled()
        compose.onNodeWithTag("emoji-grid").assertDoesNotExist()
        compose.onNodeWithContentDescription(":own_1:").performClick()
        compose.runOnIdle { assertEquals(listOf(":own_1:"), chosen) }
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithContentDescription("11 emoji found").assertExists()

        compose.onNodeWithTag("emoji-search").performTextReplacement("zebra crossing")
        waitForText("No emoji for “zebra crossing”")
        compose.onNodeWithTag("emoji-search").performTextReplacement("")
        compose.onNodeWithTag("emoji-grid").assertExists()
    }

    @Test
    fun `the server's own come in above without moving what is in view`() {
        val answer = CompletableDeferred<List<PickerEmoji>>()
        source.emoji = { answer.await() }
        show()
        category("SERVER").assertDoesNotExist()
        category("FOOD").performScrollTo().performClick()
        val before = compose.onNodeWithContentDescription("grapes").fetchSemanticsNode().boundsInRoot
        answer.complete(ownEmoji(2000))
        compose.waitUntil(WAIT) {
            compose.onAllNodesWithTag("emoji-category-SERVER").fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        assertEquals(before, compose.onNodeWithContentDescription("grapes").fetchSemanticsNode().boundsInRoot)
        category("FOOD").assertIsSelected()
    }

    @Test
    fun `a failure of the server is one line with a retry, and the rest is there`() {
        source.emoji = { throw IOException("offline") }
        show()
        waitForText("Could not load the server’s emoji")
        compose.onNodeWithTag("quick-reaction-🔥").performClick()
        compose.runOnIdle { assertEquals(listOf("🔥"), chosen) }
        source.emoji = { ownEmoji(3) }
        compose.onNodeWithText("Retry").performClick()
        waitForText("Set 0")
        compose.onNodeWithText("Could not load the server’s emoji").assertDoesNotExist()
    }

    @Test
    fun `a server without emoji has no category`() {
        source.emoji = { emptyList() }
        show()
        category("SMILEYS").assertExists()
        category("SERVER").assertDoesNotExist()
    }

    @Test
    fun `the directory holds the server's own alone, found by category too`() {
        val library = library(source, habits)
        compose.setContent {
            MaterialTheme {
                ServerBoard(rememberEmojiCatalog(PICKER_READER, library), Modifier.size(400.dp, 600.dp)) { _, code ->
                    chosen += code
                }
            }
        }
        waitForText("Set 0")
        compose.onNodeWithTag("quick-reaction-👍").assertDoesNotExist()
        compose.onNodeWithTag("emoji-search").performTextInput("set 3")
        compose.waitUntil(WAIT) { compose.onAllNodesWithTag("emoji-found").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription(":own_4:").assertDoesNotExist()
        compose.onNodeWithContentDescription(":own_33:").performClick()
        compose.runOnIdle { assertEquals(listOf(":own_33:"), chosen) }
    }

    @Test
    fun `choosing closes, inserts and counts the emoji without its tone`() {
        habits.tone.value = 2
        val library = library(source, habits)
        val events = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                EmojiDialog(rememberEmojiCatalog(PICKER_READER, library), { events += "closed" }) { events += it }
            }
        }
        compose.waitUntil(WAIT) {
            compose.onAllNodesWithTag("quick-reaction-🙏").fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        compose.onNodeWithTag("quick-reaction-🙏").performClick()
        compose.runOnIdle { assertEquals(listOf("closed", "🙏🏼"), events) }
        compose.waitUntil(WAIT) { habits.used.isCompleted }
        assertEquals("🙏", habits.used.getCompleted())
    }
}

private const val WAIT = 20_000L
