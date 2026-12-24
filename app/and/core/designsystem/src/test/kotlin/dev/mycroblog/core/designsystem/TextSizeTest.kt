package dev.mycroblog.core.designsystem

import android.app.Application
import android.content.Context
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.window.Dialog
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class TextSizeTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    class Screen : DisplayActivity() {
        var screenScale = 0f
        var dialogScale = 0f
        lateinit var display: DeviceDisplay

        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            setContent {
                MycroblogTheme {
                    display = checkNotNull(LocalDeviceDisplay.current)
                    val screen = LocalDensity.current.fontScale
                    SideEffect { screenScale = screen }
                    Dialog({}) {
                        val dialog = LocalDensity.current.fontScale
                        SideEffect { dialogScale = dialog }
                        Text("In a dialog")
                    }
                }
            }
        }
    }

    private fun assertScale(expected: Float, screen: Screen) {
        compose.waitForIdle()
        assertEquals(expected, screen.screenScale, 0f)
        assertEquals(expected, screen.dialogScale, 0f)
    }

    @Test
    fun theSystemsSizeIsTheDefault() {
        RuntimeEnvironment.setFontScale(2f)
        assertEquals(TextSize.SYSTEM, DeviceDisplay(context).textSize)
        Robolectric.buildActivity(Screen::class.java).use { assertScale(2f, it.setup().get()) }
    }

    @Test
    fun aKeptSizeReplacesTheSystemsInEveryWindow() {
        RuntimeEnvironment.setFontScale(2f)
        DeviceDisplay(context).choose(TextSize.LARGE)
        assertEquals(TextSize.LARGE, DeviceDisplay(context).textSize)
        Robolectric.buildActivity(Screen::class.java).use { assertScale(1.15f, it.setup().get()) }
    }

    @Test
    fun aChoiceShowsAtOnceAndSystemTakesItBack() {
        Robolectric.buildActivity(Screen::class.java).use { controller ->
            val first = controller.setup().get()
            assertScale(1f, first)
            first.display.choose(TextSize.EXTRA_LARGE)
            compose.waitForIdle()
            val second = controller.get()
            assertNotSame(first, second)
            assertScale(1.3f, second)
            second.display.choose(TextSize.SYSTEM)
            compose.waitForIdle()
            assertScale(1f, controller.get())
        }
    }

    @Test
    fun aSizeChosenInAnotherActivityShowsOnReturn() {
        Robolectric.buildActivity(Screen::class.java).use { controller ->
            assertScale(1f, controller.setup().get())
            controller.pause()
            DeviceDisplay(context).choose(TextSize.SMALL)
            controller.resume()
            compose.waitForIdle()
            assertScale(0.85f, controller.get())
        }
    }
}
