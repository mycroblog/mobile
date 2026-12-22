package dev.mycroblog.app.navigation

import android.app.Activity
import android.app.Application
import dev.mycroblog.app.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31, 35], application = Application::class)
class LauncherIconsTest {
    private val activity = Robolectric.setupActivity(Activity::class.java)
    private val icons = LauncherIcons(activity)

    @Test
    fun theTaskIsNamedByTheActivityBeforeItsLauncherEntryIsDisabled() {
        assertEquals(AppIcon.DEFAULT, icons.current())
        icons.select(AppIcon.SAKURA)
        assertEquals(AppIcon.SAKURA, icons.current())
        val started = shadowOf(activity).nextStartedActivity
        assertEquals(MainActivity::class.java.name, started.component?.className)
        assertNull(started.action)

        icons.select(AppIcon.SAKURA)
        assertNull(shadowOf(activity).nextStartedActivity)
        icons.select(AppIcon.DEFAULT)
        assertEquals(AppIcon.DEFAULT, icons.current())
    }
}
