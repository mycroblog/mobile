package dev.mycroblog.feature.notifications.impl

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import dev.mycroblog.core.designsystem.RowDialogHost
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.Accounts
import dev.mycroblog.core.model.FollowedResult
import dev.mycroblog.core.model.NotificationItem
import dev.mycroblog.core.model.NotificationRequests
import dev.mycroblog.core.model.Notifications
import dev.mycroblog.core.model.PendingAction
import dev.mycroblog.core.model.PostCounts
import dev.mycroblog.core.model.PostRecord
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SignedInAccount
import dev.mycroblog.core.model.SocialActions
import dev.mycroblog.core.model.Socials
import dev.mycroblog.core.model.StoredNotifications
import dev.mycroblog.core.model.TextRun
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.TimelineLoad
import dev.mycroblog.core.model.TimelinePost
import dev.mycroblog.core.model.TimelineStore
import dev.mycroblog.core.social.SocialViewModel
import dev.mycroblog.core.social.Writes
import java.lang.reflect.Proxy
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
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
    @get:Rule(order = 0)
    val drawn = Drawn()

    @get:Rule(order = 1)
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
        override fun requests(context: ReaderContext) = waiting
        override suspend fun refreshRequests(context: ReaderContext) = Unit
    }

    private val waiting = MutableStateFlow(NotificationRequests())
    private val asked = mutableListOf<List<String>>()
    private var following = FollowedResult(emptyMap())
    private val socials = object : Socials by unused() {
        override suspend fun followed(context: ReaderContext, ids: List<String>) = following.also { asked += ids }
    }
    private val actions = object : SocialActions by unused() {
        override fun pending(context: ReaderContext) = flowOf(emptyList<PendingAction>())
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
        val social = SocialViewModel(socials, actions, writes, unused<TimelineStore>())
        val model = NotificationsViewModel(source, socials, writes)
        compose.setContent {
            MaterialTheme {
                val entries = rememberSaveableStateHolder()
                if (shown) {
                    entries.SaveableStateProvider("notifications") {
                        RowDialogHost { NotificationsScreen(context, model, null, null, {}, {}, social) {} }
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

    private fun favourite(number: Int): NotificationItem {
        val record = PostRecord(
            "post", "me", null, 0, null, null, emptyList(), false, emptyList(), 0, false, PostCounts(0, 0, 0),
            emptyList(),
        )
        val post = TimelinePost("post", null, person(0).copy(id = "me"), record)
        return NotificationItem("$number", "favourite", 0, true, person(number), post)
    }

    @Test
    fun theMenuOfAGroupStaysOpenWhenSomeoneJoinsIt() {
        items.tryEmit(listOf(favourite(1)))
        // The last one is of the screen.
        compose.onAllNodesWithContentDescription("More options")[0].performClick()
        compose.onNodeWithText("Dismiss").assertExists()
        items.tryEmit(listOf(favourite(2), favourite(1)))
        row(2).assertExists()
        compose.onNodeWithText("Dismiss").assertExists()
    }

    @Test
    fun followingBackIsOfferedOnlyForPeopleWhoAreNotFollowed() {
        following = FollowedResult(mapOf("1" to true, "2" to false))
        items.tryEmit(listOf(2, 1).map { accepted(it).copy(type = "follow") })
        compose.onNodeWithText("Follow back").assertIsDisplayed()
        compose.onNodeWithText("Following").assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf(listOf("2", "1")), asked) }
    }

    @Test
    fun followingBackIsNotOfferedWhileItIsUnknownWhetherTheyAreFollowed() {
        following = FollowedResult(emptyMap(), TimelineFailure.NoAnswer)
        items.tryEmit(listOf(accepted(1).copy(type = "follow")))
        compose.onNodeWithText("Follow back").assertDoesNotExist()
        following = FollowedResult(mapOf("1" to true))
        compose.onNodeWithText("Try again").performClick()
        compose.onNodeWithText("Following").assertIsDisplayed()
        compose.onNodeWithText("Try again").assertDoesNotExist()
    }

    @Test
    fun theListFollowsNewOnesUnlessSomethingIsOpenOverIt() = followsUnlessBusy()

    @Test
    fun theListFollowsNewOnesUnlessSomethingIsOpenOverItAlsoBelowWhatWaits() {
        waiting.value = NotificationRequests(held = 2)
        items.tryEmit(listOf(accepted(1).copy(type = "follow_request")))
        row(1).assertIsDisplayed()
        followsUnlessBusy()
    }

    private fun followsUnlessBusy() {
        items.tryEmit((100 downTo 2).map(::accepted) + favourite(1))
        row(100).assertIsDisplayed()
        items.tryEmit((120 downTo 2).map(::accepted) + favourite(1))
        row(120).assertIsDisplayed()
        items.tryEmit(listOf(favourite(121)) + (120 downTo 2).map(::accepted))
        row(121).assertIsDisplayed()
        compose.onAllNodesWithContentDescription("More options")[0].performClick()
        compose.onNodeWithText("Dismiss").assertExists()
        items.tryEmit((160 downTo 122).map(::accepted) + favourite(121) + (120 downTo 2).map(::accepted))
        row(121).assertIsDisplayed()
        row(160).assertIsNotDisplayed()
    }

    @Test
    fun aChangeOfOneNotificationDrawsOnlyItsRow() {
        items.tryEmit((3 downTo 1).map(::accepted))
        row(3).assertIsDisplayed()
        drawn.reset()
        items.tryEmit((3 downTo 1).map { accepted(it).copy(read = it != 2) })
        compose.waitForIdle()
        assertEquals(1, drawn.count("NotificationRow"))
    }

    @Test
    fun aListThatWasNotReadYetDoesNotSayThatItIsEmpty() {
        val none = "No notifications"
        compose.onNodeWithText(none, substring = true).assertDoesNotExist()
        items.tryEmit(emptyList())
        compose.onNodeWithText(none, substring = true).assertIsDisplayed()
    }
}
