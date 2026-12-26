package dev.mycroblog.core.designsystem

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertLeftPositionInRootIsEqualTo
import androidx.compose.ui.test.assertTopPositionInRootIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import dev.mycroblog.core.designsystem.post.MediaGrid
import dev.mycroblog.core.model.Media
import dev.mycroblog.core.model.MediaType
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The size of the pictures of a post is a choice of the device (#262): without it they are drawn as before. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w480dp-h1200dp-mdpi")
class PictureSizeTest {
    @get:Rule val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val display = DeviceDisplay(context)
    private val opened = mutableListOf<Int>()
    private var types by mutableStateOf(emptyList<MediaType>())
    private var sensitive by mutableStateOf(false)
    private var covered by mutableStateOf(false)

    /** The media of a post 412 dp wide: four tiles of 100 dp with three gaps of 4 dp. */
    private fun show(vararg shown: MediaType) {
        types = shown.toList()
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalDeviceDisplay provides display) {
                    Box(Modifier.width(412.dp).testTag("media")) {
                        val media = types.mapIndexed { index, type ->
                            Media(type, "number $index", preview = null, blurhash = null, aspectRatio = null)
                        }
                        MediaGrid(media, sensitive, covered, { covered = !covered }, { opened += it })
                    }
                }
            }
        }
    }

    private fun medium(index: Int) = compose.onNodeWithContentDescription("number $index", substring = true)

    @Test
    fun theChoiceIsKeptAndPicturesAreLargeWithoutOne() {
        assertEquals(PictureSize.LARGE, DeviceDisplay(context).pictureSize)
        display.choose(PictureSize.SMALL)
        assertEquals(PictureSize.SMALL, DeviceDisplay(context).pictureSize)
    }

    @Test
    fun theChoiceShowsAtOnceAsEqualTilesInOneRowThatOpenTheirOwnPicture() {
        show(MediaType.IMAGE)
        medium(0).assertWidthIsEqualTo(412.dp)
        display.choose(PictureSize.SMALL)
        for (count in 1..4) {
            types = listOf(MediaType.IMAGE, MediaType.VIDEO, MediaType.GIFV, MediaType.IMAGE).take(count)
            repeat(count) {
                medium(it).assertWidthIsEqualTo(100.dp).assertHeightIsEqualTo(75.dp)
                    .assertTopPositionInRootIsEqualTo(0.dp).assertLeftPositionInRootIsEqualTo((104 * it).dp)
            }
        }
        repeat(4) { medium(it).performClick() }
        compose.runOnIdle { assertEquals(listOf(0, 1, 2, 3), opened) }
        display.choose(PictureSize.LARGE)
        medium(0).assertWidthIsEqualTo(204.dp)
    }

    @Test
    fun aSoundStaysLargeAndOpensByItsPlaceInThePost() {
        display.choose(PictureSize.SMALL)
        show(MediaType.AUDIO, MediaType.IMAGE)
        medium(0).assertWidthIsEqualTo(412.dp).performClick()
        medium(1).assertWidthIsEqualTo(100.dp).performClick()
        compose.runOnIdle { assertEquals(listOf(0, 1), opened) }
    }

    @Test
    fun hiddenPicturesAreShownAndHiddenAgainBelowTheTiles() {
        sensitive = true
        covered = true
        display.choose(PictureSize.SMALL)
        show(MediaType.IMAGE)
        val hide = context.getString(R.string.post_hide_media)
        compose.onAllNodesWithText(hide).assertCountEquals(0)
        val hidden = context.resources.getQuantityString(R.plurals.post_media_hidden, 1, 1)
        compose.onNodeWithContentDescription(hidden).performSemanticsAction(SemanticsActions.OnClick)
        medium(0).assertTopPositionInRootIsEqualTo(0.dp).performClick()
        compose.onNodeWithText(hide).performClick()
        compose.onNodeWithContentDescription(hidden).assertExists()
        compose.runOnIdle { assertEquals(listOf(0), opened) }
    }
}
