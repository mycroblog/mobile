package dev.mycroblog.feature.notifications.impl

import dev.mycroblog.core.model.NotificationChange
import dev.mycroblog.core.model.NotificationItem
import dev.mycroblog.core.model.Notifications
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.Socials
import dev.mycroblog.core.model.TimelineFailure
import java.lang.reflect.Proxy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** A dismissed notification leaves the list at once, and the server hears of it when it cannot be taken back. */
@OptIn(ExperimentalCoroutinesApi::class)
class NotificationDismissalTest {
    private val context = ReaderContext("https://example.social", "me")
    private val sent = mutableListOf<List<String>>()
    private var answer = NotificationChange()

    private val source = object : Notifications by unused() {
        override suspend fun dismiss(context: ReaderContext, ids: List<String>) = answer.also { sent += ids }
    }

    private lateinit var model: NotificationsViewModel

    private inline fun <reified T : Any> unused(): T = T::class.java.cast(
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
            error("${method.name} is not expected")
        },
    )!!

    private fun group(vararg ids: String) =
        ids.map { NotificationItem(it, "favourite", 0, false, account = null, post = null) }

    @Before
    fun open() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        model = NotificationsViewModel(source, unused<Socials>())
    }

    @After
    fun close() = Dispatchers.resetMain()

    @Test
    fun aDismissalTakenBackIsNeverSent() {
        model.dismiss(context, group("a", "b"))
        assertEquals(setOf("a", "b"), model.hidden)
        model.undoDismissal()
        model.sendDismissal(context)
        assertTrue(model.hidden.isEmpty())
        assertTrue(sent.isEmpty())
    }

    @Test
    fun theNextDismissalSendsTheOneBeforeIt() {
        model.dismiss(context, group("a"))
        model.dismiss(context, group("b"))
        assertEquals(listOf(listOf("a")), sent)
        assertEquals(listOf("b"), model.dismissing)
    }

    @Test
    fun onlyWhatTheServerDidNotTakeComesBackAndIsSentAgain() {
        answer = NotificationChange(setOf("b"), TimelineFailure.NoAnswer)
        model.dismiss(context, group("a", "b"))
        model.sendDismissal(context)
        assertTrue(model.hidden.isEmpty())
        val failed = checkNotNull(model.failedChange)
        assertEquals(TimelineFailure.NoAnswer, failed.failure)
        answer = NotificationChange()
        model.forgetFailure()
        failed.again()
        assertEquals(listOf(listOf("a", "b"), listOf("b")), sent)
        assertNull(model.failedChange)
    }
}
