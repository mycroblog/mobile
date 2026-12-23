package dev.mycroblog.core.designsystem

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertLeftPositionInRootIsEqualTo
import androidx.compose.ui.test.assertTopPositionInRootIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.mycroblog.core.designsystem.post.MediaGrid
import dev.mycroblog.core.model.Media
import dev.mycroblog.core.model.MediaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w1280dp-h800dp-mdpi")
class ReadingTest {
    @get:Rule
    val compose = createComposeRule()

    private var width by mutableStateOf(1240.dp)
    private lateinit var state: LazyListState

    @Composable
    private fun Rows() = Box(Modifier.width(width).height(700.dp)) {
        state = rememberLazyListState()
        ReadingList(Modifier.fillMaxSize().testTag("list"), state, PaddingValues(top = 8.dp)) {
            items(100) { Box(Modifier.fillMaxWidth().height(100.dp).testTag("row $it")) }
        }
    }

    private fun column(tag: String, left: Dp, width: Dp) {
        compose.onNodeWithTag(tag).assertLeftPositionInRootIsEqualTo(left).assertWidthIsEqualTo(width)
    }

    @Test
    fun rowsRunInAColumnInTheMiddleAndFillANarrowWindow() {
        compose.setContent { Rows() }
        column("row 0", 300.dp, 640.dp)
        compose.onNodeWithTag("row 0").assertTopPositionInRootIsEqualTo(8.dp)
        width = 400.dp
        column("row 0", 0.dp, 400.dp)
        width = 840.dp
        column("row 0", 100.dp, 640.dp)
    }

    @Test
    fun aWindowOfAnotherSizeKeepsThePlace() {
        compose.setContent { Rows() }
        compose.runOnIdle { state.requestScrollToItem(40, 7) }
        for (next in listOf(400.dp, 1240.dp)) {
            width = next
            compose.runOnIdle {
                assertEquals(40 to 7, state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset)
            }
        }
    }

    @Test
    fun theRoomBesideTheColumnScrollsTheList() {
        compose.setContent { Rows() }
        compose.onNodeWithTag("list").performTouchInput {
            down(Offset(40f, 600f))
            repeat(5) { moveBy(Offset(0f, -100f)) }
            up()
        }
        compose.runOnIdle { assertTrue(state.firstVisibleItemIndex > 0) }
    }

    @Test
    fun aScrollingPageRunsInTheSameColumn() {
        compose.setContent {
            Box(Modifier.width(1240.dp).verticalScroll(rememberScrollState())) {
                Box(Modifier.readingColumn().height(50.dp).testTag("page"))
            }
        }
        column("page", 300.dp, 640.dp)
    }

    @Test
    fun theFloatingButtonStandsNextToTheColumnWhereItFits() {
        compose.setContent {
            Box(Modifier.width(width)) {
                Scaffold(
                    floatingActionButton = { Box(Modifier.besideReading().size(120.dp, 56.dp).testTag("button")) },
                ) { Box(Modifier.padding(it).fillMaxSize()) }
            }
        }
        column("button", (300 + 640 + 16).dp, 120.dp)
        width = 700.dp
        column("button", (700 - 16 - 120).dp, 120.dp)
    }

    @Test
    fun aPortraitIsAsWideAsTheColumnAndNoHigherThanAWindow() {
        val portrait = Media(MediaType.IMAGE, description = null, preview = null, blurhash = null, aspectRatio = 0.5f)
        compose.setContent {
            Box(Modifier.width(width).testTag("media")) {
                MediaGrid(listOf(portrait), sensitive = false, covered = false, onToggle = {})
            }
        }
        width = 600.dp
        compose.onNodeWithTag("media").assertHeightIsEqualTo(512.dp)
        width = 360.dp
        compose.onNodeWithTag("media").assertHeightIsEqualTo(480.dp)
    }
}
