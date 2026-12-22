package dev.mycroblog.core.social

import android.app.Application
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class InlineActionsTest {
    @get:Rule
    val compose = createComposeRule()

    private val taps = mutableListOf<String>()

    /** Two actions that share 200 dp: their icons start at 20 and 120, each 18 dp wide. */
    @Before
    fun show() = compose.setContent {
        MaterialTheme {
            Row(Modifier.padding(20.dp).width(200.dp).testTag("row")) {
                PlacedAction(Icons.Outlined.Repeat, "first") { taps += "first" }
                PlacedAction(Icons.Outlined.StarBorder, "second") { taps += "second" }
            }
        }
    }

    private fun tap(x: Int) = compose.onNodeWithTag("row").performTouchInput { click(Offset(x.dp.toPx(), centerY)) }

    @Test
    fun reactsOnTheIconAndEvenlyAroundIt() {
        listOf(9, -13, 31, 109, 87, 131).forEach(::tap)
        compose.runOnIdle { assertEquals(List(3) { "first" } + List(3) { "second" }, taps) }
    }

    @Test
    fun leavesTheRoomUpToTheNextOneAlone() {
        listOf(40, 60, 80, 140, 170, 195).forEach(::tap)
        compose.runOnIdle { assertEquals(emptyList<String>(), taps) }
    }
}
