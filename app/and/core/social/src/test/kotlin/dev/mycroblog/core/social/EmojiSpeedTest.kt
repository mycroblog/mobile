package dev.mycroblog.core.social

import android.app.Application
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import dev.mycroblog.core.model.EmojiCategory
import dev.mycroblog.core.model.EmojiIndex
import dev.mycroblog.core.model.searchEmoji
import kotlin.time.measureTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What a picker does with all emoji of Unicode and 5,000 of the server's: nothing that grows with their number. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h800dp")
class EmojiSpeedTest {
    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val drawn = Drawn()

    private val counted = CountedPictures()
    private val habits = PickerHabits()

    /** 400 by 600 dp: 8 cells in a row of 48 dp, and at most 11 rows in view under the search and the categories. */
    private fun show() {
        val library = library(PickerSource { ownEmoji(5_000) }, habits, counted.pictures)
        runBlocking {
            library.prepare("en")
            library.server(PICKER_READER)
        }
        drawn.reset()
        compose.setContent {
            MaterialTheme {
                EmojiBoard(
                    rememberEmojiCatalog(PICKER_READER, library),
                    Color.White,
                    Modifier.size(400.dp, 600.dp),
                ) { _, _ -> }
            }
        }
        compose.waitUntil(WAIT) { compose.onAllNodesWithTag("emoji-grid").fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
    }

    private fun cells() = drawn.count("EmojiCell").also { println("EmojiCell composed: $it") }

    @Test
    fun `opening and a jump to the last group compose what is in view`() {
        show()
        assertTrue(cells() in 60..SCREEN)
        drawn.reset()
        compose.onNodeWithTag("emoji-category-FLAGS").performScrollTo().performClick()
        compose.waitForIdle()
        assertTrue(cells() in 60..SCREEN)
        assertTrue(drawn.count("CategoryButton").also { println("CategoryButton composed: $it") } <= 4)
    }

    @Test
    fun `a scroll composes the cells that come in, and only them`() {
        show()
        compose.onNodeWithTag("emoji-category-SMILEYS").performScrollTo().performClick()
        compose.waitForIdle()
        drawn.reset()
        compose.onNodeWithTag("emoji-grid").performTouchInput {
            // Four rows, slowly enough to end without a fling.
            swipe(center, center.copy(y = center.y - 4 * CELL.toPx() - viewConfiguration.touchSlop), 2_000)
        }
        compose.waitForIdle()
        // The rows that came in and the one composed ahead.
        assertTrue(cells() <= 6 * ROW)
        assertEquals(0, drawn.count("CategoryButton"))
        assertEquals(0, drawn.count("EmojiSections"))
    }

    @Test
    fun `another tone composes no emoji without tones`() {
        show()
        compose.onNodeWithTag("emoji-category-SMILEYS").performScrollTo().performClick()
        compose.waitForIdle()
        drawn.reset()
        habits.tone.value = 4
        compose.waitForIdle()
        assertEquals(0, cells())
    }

    @Test
    fun `a fling past the server's own asks for few of their images`() {
        show()
        compose.onNodeWithTag("emoji-category-SERVER").performClick()
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        val before = counted.fetched.get()
        drawn.reset()
        repeat(6) { compose.onNodeWithTag("emoji-grid").performTouchInput { swipeUp(durationMillis = 60) } }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        val passed = cells()
        val asked = counted.fetched.get() - before
        println("Images asked for in view: $before, in a fling past $passed cells: $asked")
        assertTrue(passed > 400)
        assertTrue(asked < passed / 4)
    }

    @Test
    fun `the index is built once, and each key searches it in no time`() {
        val library = library(PickerSource { ownEmoji(5_000) }, habits, counted.pictures)
        lateinit var indexes: List<EmojiIndex>
        val built = measureTime {
            indexes = runBlocking { listOf(library.server(PICKER_READER).index, library.unicode("ja").index) }
        }
        val typed = listOf("a", "al", "ali", "alias4", "ネ", "ネコ", "own_49", "笑", "smile")
        repeat(20) { typed.forEach { searchEmoji(indexes, it) } }
        val times = typed.map { measureTime { searchEmoji(indexes, it) } }
        println("Built in $built, searched in ${typed.zip(times)}")
        assertTrue(built.inWholeMilliseconds < 5_000)
        assertTrue(times.max().inWholeMilliseconds < 200)
        assertEquals(EmojiCategory.entries.size - 2, runBlocking { library.unicode("ja").sections.size })
    }
}

private const val ROW = 8
private const val SCREEN = 14 * ROW
private const val WAIT = 20_000L
