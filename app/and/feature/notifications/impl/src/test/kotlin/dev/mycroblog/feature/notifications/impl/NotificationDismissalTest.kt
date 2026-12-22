package dev.mycroblog.feature.notifications.impl

import dev.mycroblog.core.model.Accounts
import dev.mycroblog.core.model.CommunityAction
import dev.mycroblog.core.model.NotificationChange
import dev.mycroblog.core.model.NotificationDetails
import dev.mycroblog.core.model.NotificationItem
import dev.mycroblog.core.model.Notifications
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SignedInAccount
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.Socials
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.TimelineLoad
import dev.mycroblog.core.social.Writes
import java.lang.reflect.Proxy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    private val answers = mutableMapOf<String, CompletableDeferred<TimelineLoad>>()
    private val socials = object : Socials by unused() {
        override suspend fun manage(context: ReaderContext, feed: SocialFeed, action: CommunityAction, key: String) =
            answers.getOrPut((action as CommunityAction.Decide).id) { CompletableDeferred() }.await()
    }

    private lateinit var writes: Writes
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
        writes = Writes(
            object : Accounts by unused() {
                override val accounts =
                    flowOf(listOf(SignedInAccount("https://example.social", "me", "me", "Me", null)))
            },
        )
        model = NotificationsViewModel(source, socials, writes)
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
        val failed = writes.failures.single()
        assertEquals(TimelineFailure.NoAnswer, failed.failure)
        answer = NotificationChange()
        writes.told(failed)
        failed.again?.invoke()
        assertEquals(listOf(listOf("a", "b"), listOf("b")), sent)
        assertTrue(writes.failures.isEmpty())
    }

    @Test
    fun aDecisionWaitsForNoOtherOne() {
        val first = group("a").single().copy(type = "reply_request", details = NotificationDetails(interactionId = "1"))
        val second = first.copy(id = "b", details = NotificationDetails(interactionId = "2"))
        model.decide(context, first, true)
        assertTrue(model.deciding(context, first))
        assertFalse(model.deciding(context, second))
        model.decide(context, second, false)
        assertEquals(setOf("1", "2"), answers.keys)
        answers.getValue("2").complete(TimelineLoad.Failed(TimelineFailure.NoAnswer))
        assertEquals("2", writes.failures.single().target)
        assertTrue(model.deciding(context, first))
    }
}
