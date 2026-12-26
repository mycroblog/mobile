package dev.mycroblog.feature.settings.impl

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import dev.mycroblog.core.model.SignedInAccount
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AccountRowTest {
    @get:Rule val compose = createComposeRule()

    private var unread by mutableIntStateOf(0)

    private fun assertBadge(label: String, count: Int) = compose
        .onAllNodesWithContentDescription(label, substring = true, useUnmergedTree = true).assertCountEquals(count)

    @Test
    fun anAccountTellsHowManyOfItsNotificationsAreUnread() {
        compose.setContent {
            MaterialTheme {
                AccountRow(
                    SignedInAccount("https://example.social", "me", "me", "Me", null),
                    shown = false,
                    unread = unread,
                    onClick = {},
                    onSignOut = {},
                )
            }
        }
        assertBadge("unread notification", 0)
        unread = 1
        assertBadge("1 unread notification", 1)
        unread = 120
        assertBadge("120 unread notifications", 1)
    }
}
