package dev.mycroblog.core.social

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.TimelineLoad
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class WriteFailuresTest {
    @get:Rule
    val compose = createComposeRule()

    private val context = ReaderContext("https://example.social", "me")

    @Test
    fun eachFailureIsShownInTurnAndCanBeSentAgain() {
        val writes = Writes(SignedIn(context))
        val again = mutableListOf<String>()
        compose.setContent { MaterialTheme { WriteFailures(writes) } }
        compose.runOnIdle {
            for (name in listOf("first", "second")) {
                val failure = TimelineFailure.Problem(name)
                writes.tell(context, name, failure) {
                    writes.send(context, name, name, { TimelineLoad.Loaded.also { again += name } })
                }
            }
        }
        compose.onNodeWithText("first").assertExists()
        compose.onNodeWithText("Retry").performClick()
        compose.onNodeWithText("second").assertExists()
        compose.runOnIdle {
            assertEquals(listOf("first"), again)
            assertEquals(listOf<Any>("second"), writes.failures.map { it.target })
        }
    }
}
