package dev.mycroblog.core.designsystem

import android.app.Application
import android.content.Context
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The choice of the compact layout of the lists of posts: kept per device, and shown at once (#246). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CompactPostsSettingTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    class Screen : DisplayActivity() {
        val seen = mutableListOf<Boolean>()
        lateinit var display: DeviceDisplay

        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            setContent {
                MycroblogTheme {
                    display = checkNotNull(LocalDeviceDisplay.current)
                    val compact = compactPosts
                    SideEffect { seen += compact }
                }
            }
        }
    }

    @Test
    fun thePresentLayoutIsTheDefault() {
        assertFalse(DeviceDisplay(context).compactPosts)
        Robolectric.buildActivity(Screen::class.java).use { controller ->
            val screen = controller.setup().get()
            compose.waitForIdle()
            assertEquals(listOf(false), screen.seen.distinct())
        }
    }

    @Test
    fun theChoiceSurvivesARestart() {
        DeviceDisplay(context).chooseCompactPosts(true)
        assertTrue(DeviceDisplay(context).compactPosts)
        Robolectric.buildActivity(Screen::class.java).use { controller ->
            val screen = controller.setup().get()
            compose.waitForIdle()
            assertEquals(listOf(true), screen.seen.distinct())
        }
        DeviceDisplay(context).chooseCompactPosts(false)
        assertFalse(DeviceDisplay(context).compactPosts)
    }

    @Test
    fun aChoiceShowsAtOnceOnTheScreenThatIsOpen() {
        Robolectric.buildActivity(Screen::class.java).use { controller ->
            val display = controller.setup().get().display
            for (choice in listOf(true, false, true)) {
                display.chooseCompactPosts(choice)
                compose.waitForIdle()
                assertEquals(choice, controller.get().seen.last())
            }
        }
    }
}
