package dev.mycroblog.feature.notifications.impl

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.Accounts
import dev.mycroblog.core.model.NotificationItem
import dev.mycroblog.core.model.NotificationRequests
import dev.mycroblog.core.model.Notifications
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SignedInAccount
import dev.mycroblog.core.model.SocialActions
import dev.mycroblog.core.model.Socials
import dev.mycroblog.core.model.StoredNotifications
import dev.mycroblog.core.model.TextRun
import dev.mycroblog.core.model.TimelineLoad
import dev.mycroblog.core.social.SocialViewModel
import dev.mycroblog.core.social.Writes
import java.lang.reflect.Proxy
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What stays as it is in the list of notifications while its reader is away or new ones arrive. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class NotificationsListTest {
    @get:Rule
    val compose = createComposeRule()

    private val context = ReaderContext("https://example.social", "me")
    private val items = MutableSharedFlow<List<NotificationItem>>(replay = 1)
    private var shown by mutableStateOf(true)

    private inline fun <reified T : Any> unused(): T = T::class.java.cast(
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
            error("${method.name} is not expected")
        },
    )!!

    private val source = object : Notifications by unused() {
        override fun items(context: ReaderContext) = items
        override fun state(context: ReaderContext) = flowOf(StoredNotifications(loaded = true))
        override suspend fun refresh(context: ReaderContext) = TimelineLoad.Loaded
        override suspend fun requests(context: ReaderContext, previous: NotificationRequests) = previous
    }

    private fun person(number: Int) =
        Account("$number", listOf(TextRun("Person $number.")), "@p$number", null, emptyList(), null)
    private fun accepted(number: Int) = NotificationItem("$number", "follow_accepted", 0, true, person(number), null)
    private fun row(number: Int) = compose.onNodeWithText("Person $number.", substring = true)

    @Before
    fun open() {
        val writes = Writes(
            object : Accounts by unused() {
                override val accounts = flowOf(emptyList<SignedInAccount>())
            },
        )
        val social = SocialViewModel(unused<Socials>(), unused<SocialActions>(), writes)
        val model = NotificationsViewModel(source, unused(), writes)
        compose.setContent {
            MaterialTheme {
                val entries = rememberSaveableStateHolder()
                if (shown) {
                    entries.SaveableStateProvider("notifications") {
                        NotificationsScreen(context, model, null, null, {}, {}, social) {}
                    }
                }
            }
        }
    }

    @Test
    fun theListStaysWhereItWasLeft() {
        items.tryEmit((100 downTo 1).map(::accepted))
        // The first entry is what waits for a decision.
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(51)
        row(50).assertIsDisplayed()
        shown = false
        compose.waitForIdle()
        items.tryEmit((101 downTo 1).map(::accepted))
        shown = true
        row(50).assertIsDisplayed()
    }

    @Test
    fun aListThatWasNotReadYetDoesNotSayThatItIsEmpty() {
        val none = "No notifications"
        compose.onNodeWithText(none, substring = true).assertDoesNotExist()
        items.tryEmit(emptyList())
        compose.onNodeWithText(none, substring = true).assertIsDisplayed()
    }
}
