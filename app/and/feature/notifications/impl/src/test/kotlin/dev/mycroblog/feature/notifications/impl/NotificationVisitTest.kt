package dev.mycroblog.feature.notifications.impl

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.mycroblog.core.model.Accounts
import dev.mycroblog.core.model.NotificationChange
import dev.mycroblog.core.model.NotificationItem
import dev.mycroblog.core.model.NotificationRequests
import dev.mycroblog.core.model.Notifications
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SignedInAccount
import dev.mycroblog.core.model.Socials
import dev.mycroblog.core.model.StoredNotifications
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.TimelineLoad
import dev.mycroblog.core.social.Writes
import java.lang.reflect.Proxy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Looking at the list reads it, and its marks stay until the reader leaves. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class NotificationVisitTest {
    @get:Rule
    val compose = createComposeRule()

    private val context = ReaderContext("https://example.social", "me")
    private val items = MutableStateFlow(emptyList<NotificationItem>())
    private val state = MutableStateFlow(StoredNotifications(loaded = true))
    private val through = mutableListOf<String>()
    private val alone = mutableListOf<List<String>>()
    private var offline = false

    private var shown by mutableStateOf(true)
    private var onTop by mutableStateOf(true)
    private var passes by mutableStateOf(false)
    private var mentions by mutableStateOf(false)
    private lateinit var model: NotificationsViewModel
    private lateinit var lifecycle: LifecycleRegistry
    private val owner = object : LifecycleOwner {
        override val lifecycle get() = this@NotificationVisitTest.lifecycle
    }

    private inline fun <reified T : Any> unused(): T = T::class.java.cast(
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
            error("${method.name} is not expected")
        },
    )!!

    private val source = object : Notifications by unused() {
        override fun items(context: ReaderContext) = items
        override fun state(context: ReaderContext) = state
        override fun requests(context: ReaderContext) = flowOf(NotificationRequests())
        override suspend fun refreshRequests(context: ReaderContext) = Unit
        override suspend fun refresh(context: ReaderContext) = answer()
        override suspend fun markThrough(context: ReaderContext, id: String) = answer().also { through += id }
        override suspend fun markRead(context: ReaderContext, ids: List<String>): NotificationChange {
            alone += ids
            return if (offline) NotificationChange(ids.toSet(), TimelineFailure.NoAnswer) else NotificationChange()
        }

        private fun answer() = if (offline) TimelineLoad.Failed(TimelineFailure.NoAnswer) else TimelineLoad.Loaded
    }

    private fun item(id: String, type: String = "follow", read: Boolean = false) =
        NotificationItem(id, type, 0, read, account = null, post = null)

    private fun list(vararg listed: NotificationItem, unread: Int = listed.count { !it.read }) {
        items.value = listed.toList()
        state.value = StoredNotifications(loaded = true, unreadCount = unread)
        compose.waitForIdle()
    }

    private fun move(state: Lifecycle.State) {
        compose.runOnUiThread { lifecycle.currentState = state }
        compose.waitForIdle()
    }

    @Before
    fun open() {
        val writes = Writes(
            object : Accounts by unused() {
                override val accounts =
                    flowOf(listOf(SignedInAccount("https://example.social", "me", "me", "Me", null)))
            },
        )
        model = NotificationsViewModel(source, unused<Socials>(), writes)
        compose.runOnUiThread { lifecycle = LifecycleRegistry(owner) }
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                if (shown) {
                    ReadsWhileVisited(context, model, onTop, passes)
                    LooksAt(context, model, mentions)
                }
            }
        }
    }

    @Test
    fun whatWasUnreadKeepsItsMarkUntilTheListIsLeft() {
        list(item("2"), item("1"), item("0", read = true))
        move(Lifecycle.State.RESUMED)
        assertEquals(listOf("2"), through)
        list(item("2", read = true), item("1", read = true), item("0", read = true))
        assertEquals(setOf("2", "1"), model.marked)

        list(item("3"), item("2", read = true))
        assertEquals(listOf("2", "3"), through)

        // In the background nothing is read, and the visit goes on.
        list(item("3", read = true))
        move(Lifecycle.State.CREATED)
        list(item("4"), item("3", read = true))
        assertEquals(listOf("2", "3"), through)
        move(Lifecycle.State.RESUMED)
        assertEquals(listOf("2", "3", "4"), through)
        assertEquals(setOf("1", "2", "3", "4"), model.marked)

        list(item("4", read = true))
        shown = false
        compose.waitForIdle()
        assertTrue(model.marked.isEmpty())
        list(item("5"), item("4", read = true))
        assertEquals(listOf("2", "3", "4"), through)
    }

    @Test
    fun whatIsNotLoadedIsReadToo() {
        list(item("1", read = true), unread = 7)
        move(Lifecycle.State.RESUMED)
        assertEquals(listOf("1"), through)
    }

    @Test
    fun aListBehindABackGestureIsNotReadYet() {
        list(item("1"))
        move(Lifecycle.State.STARTED)
        assertTrue(through.isEmpty())
        move(Lifecycle.State.RESUMED)
        assertEquals(listOf("1"), through)
    }

    @Test
    fun anAlertOnItsWayToItsNotificationReadsNothingElse() {
        list(item("1", read = true))
        move(Lifecycle.State.RESUMED)
        passes = true
        compose.waitForIdle()
        list(item("2"), item("1", read = true))
        // The notification opens over the list.
        onTop = false
        passes = false
        compose.waitForIdle()
        assertTrue(through.isEmpty())
        // Back on the list.
        onTop = true
        compose.waitForIdle()
        assertEquals(listOf("2"), through)
    }

    @Test
    fun underMentionsOnlyTheMentionsAreRead() {
        mentions = true
        list(item("3"), item("2", "mention"), item("1", "quote", read = true))
        move(Lifecycle.State.RESUMED)
        assertEquals(listOf(listOf("2")), alone)
        assertTrue(through.isEmpty())
        mentions = false
        compose.waitForIdle()
        assertEquals(listOf("3"), through)
    }

    @Test
    fun whatTheServerDidNotTakeWaitsForTheNextLoad() {
        offline = true
        mentions = true
        list(item("1", "mention"))
        move(Lifecycle.State.RESUMED)
        list(item("1", "mention", read = true))
        list(item("1", "mention"))
        assertEquals(1, alone.size)
        compose.runOnUiThread { model.load(context) }
        compose.waitForIdle()
        assertEquals(1, alone.size)
        offline = false
        compose.runOnUiThread { model.load(context) }
        compose.waitForIdle()
        assertEquals(2, alone.size)
    }
}
