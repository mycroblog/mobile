package dev.mycroblog.feature.settings.impl

import android.app.Application
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import dev.mycroblog.core.designsystem.DeviceDisplay
import dev.mycroblog.core.designsystem.MycroblogTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The choice of the compact layout of the lists of posts, among the display settings of this device (#246). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h1600dp-mdpi")
class DisplaySettingsTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val sample = context.getString(R.string.tools_text_size_sample)

    private val compactRow = SemanticsMatcher("is a compact row") {
        it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("compact-post-") == true
    }

    /** The settings on a screen of their own, as each start of the app makes it. */
    private fun onScreen(read: () -> Unit) = Robolectric.buildActivity(ComponentActivity::class.java).use { screen ->
        screen.setup().get().setContent { MycroblogTheme { DisplaySettings() } }
        read()
    }

    private fun choice() = compose.onNodeWithTag("compact-posts")

    private fun assertSample(compact: Boolean) {
        compose.onNodeWithText(sample).assertIsDisplayed()
        compose.onAllNodes(compactRow).assertCountEquals(if (compact) 1 else 0)
    }

    @Test
    fun theChoiceStandsBesideTheTextSizeAndIsOff() = onScreen {
        choice().assertIsDisplayed().assertIsOff()
        choice().assertTextContains(context.getString(R.string.tools_compact_posts))
        choice().assertTextContains(context.getString(R.string.tools_compact_posts_hint))
        val size = compose.onNodeWithText(context.getString(R.string.tools_text_size)).fetchSemanticsNode().boundsInRoot
        val sampled = compose.onNodeWithText(sample).fetchSemanticsNode().boundsInRoot
        val at = choice().fetchSemanticsNode().boundsInRoot
        assertTrue(size.bottom <= at.top && at.bottom <= sampled.top)
        assertSample(compact = false)
        assertFalse(DeviceDisplay(context).compactPosts)
    }

    @Test
    fun aChoiceIsKeptAndTheSampleFollowsItAtOnce() {
        onScreen {
            choice().performClick()
            choice().assertIsOn()
            assertSample(compact = true)
        }
        assertTrue(DeviceDisplay(context).compactPosts)
        // The app starts again.
        onScreen {
            choice().assertIsOn()
            assertSample(compact = true)
            choice().performClick()
            choice().assertIsOff()
            assertSample(compact = false)
        }
        assertFalse(DeviceDisplay(context).compactPosts)
        onScreen {
            choice().assertIsOff()
            assertSample(compact = false)
        }
    }
}
