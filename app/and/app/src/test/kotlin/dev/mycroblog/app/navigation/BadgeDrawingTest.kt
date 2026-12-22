package dev.mycroblog.app.navigation

import android.app.Application
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A number on a badge is read by its icon, and by nothing around it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class BadgeDrawingTest {
    @get:Rule(order = 0)
    val drawn = Drawn()

    @get:Rule(order = 1)
    val compose = createComposeRule()

    @Test
    fun anotherNumberDrawsOnlyTheBadge() {
        val news = mutableIntStateOf(1)
        var around = 0
        compose.setContent {
            MaterialTheme {
                around++
                Row {
                    val unread = mapOf(TopLevelDestination.NOTIFICATIONS to news)
                    DestinationIcon(TopLevelDestination.HOME, false, unread)
                    DestinationIcon(TopLevelDestination.NOTIFICATIONS, false, unread)
                }
            }
        }
        compose.onNodeWithContentDescription("1 unread", substring = true, useUnmergedTree = true).assertExists()
        drawn.reset()
        val before = around
        news.intValue = 2
        compose.onNodeWithContentDescription("2 unread", substring = true, useUnmergedTree = true).assertExists()
        assertEquals(1, drawn.count("BadgedIcon"))
        assertEquals(0, drawn.count("DestinationIcon"))
        assertEquals(before, around)
    }
}
