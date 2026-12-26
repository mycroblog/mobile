package dev.mycroblog.core.designsystem

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import dev.mycroblog.core.model.SignedInAccount
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SwitchAccountTest {
    @get:Rule val compose = createComposeRule()

    private var elsewhere by mutableStateOf(false)
    private val actions = ReaderActions(
        SignedInAccount("https://example.social", "me", "me", "Me", null),
        switchAccount = {},
        compose = {},
        quote = {},
        profile = {},
        hashtag = {},
        voice = {},
        reselected = emptyFlow(),
        unreadElsewhere = { elsewhere },
    )

    private fun assertMarked(marked: Boolean) {
        compose.onAllNodesWithTag("unread-elsewhere", useUnmergedTree = true).assertCountEquals(if (marked) 1 else 0)
        val label = "Switch account, @me@example.social"
        compose.onNodeWithTag("switch-account").assertContentDescriptionEquals(
            if (marked) "$label, Unread notifications on another account" else label,
        )
    }

    @Test
    fun theButtonTellsOfUnreadNotificationsOnAnotherAccountWhileThereAreAny() {
        compose.setContent {
            MaterialTheme { CompositionLocalProvider(LocalReaderActions provides actions) { ReaderControls() } }
        }
        assertMarked(false)
        elsewhere = true
        assertMarked(true)
        elsewhere = false
        assertMarked(false)
    }
}
