package dev.mycroblog.core.social

import android.app.Application
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import dev.mycroblog.core.designsystem.MenuAction
import dev.mycroblog.core.designsystem.OverflowMenu
import dev.mycroblog.core.designsystem.RowDialog
import dev.mycroblog.core.designsystem.RowDialogHost
import dev.mycroblog.core.designsystem.RowDialogs
import dev.mycroblog.core.designsystem.rowDialogKind
import dev.mycroblog.core.designsystem.rowDialogs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What a row opened stays over its screen, whatever becomes of the row. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RowDialogsTest {
    @get:Rule
    val compose = createComposeRule()

    private val report = rowDialogKind<String>("report")
    private val delete = rowDialogKind<String>("delete")
    private var posts by mutableStateOf(listOf("a", "b"))
    private val sent = mutableListOf<String>()
    private lateinit var dialogs: RowDialogs

    @Composable
    private fun Screen() = MaterialTheme {
        RowDialogHost {
            dialogs = rowDialogs()
            RowDialog(report) { id, close -> Report(id, close) }
            RowDialog(delete, loaded = true, { id -> id.takeIf { it in posts } }) { id, _ -> Text("Delete $id?") }
            LazyColumn { items(posts, key = { it }) { Row(it) } }
        }
    }

    @Composable
    private fun Report(id: String, close: () -> Unit) {
        var text by rememberSaveable { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = close,
            text = { OutlinedTextField(text, { text = it }) },
            confirmButton = {
                TextButton(onClick = {
                    close()
                    sent += "$id: $text"
                }) { Text("Send") }
            },
        )
    }

    @Composable
    private fun Row(id: String) {
        val actions = listOf(
            MenuAction("Report $id") { dialogs.open(report, id) },
            MenuAction("Delete $id") { dialogs.open(delete, id) },
        )
        OverflowMenu(actions, label = "More $id") { open ->
            TextButton(open) { Text("More $id") }
        }
    }

    private fun write() {
        compose.onNodeWithText("More a").performClick()
        compose.runOnIdle { assertTrue(dialogs.busy) }
        compose.onNodeWithText("Report a").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("spam")
        compose.runOnIdle { assertTrue(dialogs.busy) }
    }

    private fun send() {
        compose.onNodeWithText("Send").performClick()
        compose.runOnIdle {
            assertEquals(listOf("a: spam"), sent)
            assertFalse(dialogs.busy)
        }
    }

    @Test
    fun aHalfWrittenReportStaysWhenItsPostLeavesTheList() {
        compose.setContent { Screen() }
        write()
        posts = listOf("b")
        compose.onNodeWithText("More a").assertDoesNotExist()
        compose.onNodeWithText("spam").assertIsDisplayed()
        send()
    }

    @Test
    fun aHalfWrittenReportStaysWhenTheScreenIsMadeAgain() {
        val screen = StateRestorationTester(compose)
        screen.setContent { Screen() }
        write()
        screen.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("spam").assertIsDisplayed()
        send()
    }

    @Test
    fun aHalfWrittenReportStaysWhenTheScreenIsMadeAgainWithoutItsPost() {
        val screen = StateRestorationTester(compose)
        screen.setContent { Screen() }
        write()
        posts = listOf("b")
        screen.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("More a").assertDoesNotExist()
        compose.onNodeWithText("spam").assertIsDisplayed()
        send()
    }

    @Test
    fun aQuestionAboutAnEntryThatIsGoneAsksNothing() {
        compose.setContent { Screen() }
        compose.onNodeWithText("More a").performClick()
        compose.onNodeWithText("Delete a").performClick()
        compose.onNodeWithText("Delete a?").assertIsDisplayed()
        posts = listOf("b")
        compose.onNodeWithText("Delete a?").assertDoesNotExist()
        compose.runOnIdle { assertFalse(dialogs.busy) }
    }
}
