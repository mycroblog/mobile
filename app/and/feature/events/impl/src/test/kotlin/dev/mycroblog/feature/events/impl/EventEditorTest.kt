package dev.mycroblog.feature.events.impl

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import dev.mycroblog.core.model.Accounts
import dev.mycroblog.core.model.EventChange
import dev.mycroblog.core.model.EventDate
import dev.mycroblog.core.model.EventFeed
import dev.mycroblog.core.model.EventInfo
import dev.mycroblog.core.model.EventPage
import dev.mycroblog.core.model.EventPlaces
import dev.mycroblog.core.model.EventResult
import dev.mycroblog.core.model.EventSection
import dev.mycroblog.core.model.EventSettings
import dev.mycroblog.core.model.Events
import dev.mycroblog.core.model.PostOutbox
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ShownContext
import dev.mycroblog.core.model.SignedInAccount
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.TimelineLoad
import dev.mycroblog.core.social.Writes
import java.lang.reflect.Proxy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EventEditorTest {
    private val context = ReaderContext("https://my.example", "me")
    private val settings = EventSettings(
        "Party", "", "Asia/Tokyo", 0, "public", "approved", "coorganizers", "manual", EventPlaces(),
    )
    private val event = EventInfo(
        "party", settings, EventDate(1, 2), "scheduled", 0, true, false, false, false, null, true, true, emptyList(),
        null, null, null, null,
    )
    private val server = Server()

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private val writes by lazy {
        Writes(
            object : Accounts {
                override val accounts = flowOf(listOf(SignedInAccount(context.origin, "me", "me", "Me", null)))
                override val shown = emptyFlow<ShownContext>()
                override suspend fun show(account: SignedInAccount) = Unit
                override suspend fun showGuest(context: ReaderContext) = Unit
                override suspend fun signOut(account: SignedInAccount) = Unit
            },
        )
    }

    private fun editor(id: String?, state: SavedStateHandle = SavedStateHandle()) =
        EventEditorViewModel(context, id, server, state, writes)

    @Test
    fun aFormWhoseScreenClosedIsStillSentAndTheAppTellsThatItFailed() {
        server.holds(event)
        val waiting = CompletableDeferred<Unit>()
        server.sending = waiting::await
        server.outcome = TimelineLoad.Failed(TimelineFailure.NoAnswer)
        val model = editor("party")
        ViewModelStore().apply { put("screen", model) }.also {
            model.save(settings.copy(title = "Big party"), null)
            it.clear()
        }
        assertTrue(writes.failures.isEmpty())
        waiting.complete(Unit)
        assertEquals(TimelineFailure.NoAnswer, writes.failures.single().failure)
        server.outcome = TimelineLoad.Loaded
        writes.failures.single().again?.invoke()
        assertEquals(1, server.changes.map { it.second }.distinct().size)
        assertTrue(writes.failures.isEmpty())
    }

    @Test
    fun theEventsAreStillThereWhenTheListComesBack() = runTest {
        val feed = EventFeed(EventSection.LIST)
        val model = EventViewModel(context, server, unusedOutbox, writes)
        assertNull(model.observe(feed).value)
        server.holds(event)
        server.stored.value = EventPage(loaded = true, events = listOf(event))
        val shown = launch(Dispatchers.Main) { model.observe(feed).collect {} }
        runCurrent()
        shown.cancel()
        advanceTimeBy(60_000)
        assertEquals(listOf(event), model.observe(feed).value?.events)
    }

    @Test
    fun theFormWaitsForTheEventAsTheServerHasIt() {
        server.stored.value = EventPage(loaded = true, events = listOf(event))
        val waiting = CompletableDeferred<Unit>()
        server.answer = {
            waiting.await()
            server.stored.value = EventPage(loaded = true, events = listOf(event.copy(going = 3)))
            TimelineLoad.Loaded
        }
        val model = editor("party")
        assertNull(model.base)
        waiting.complete(Unit)
        assertEquals(3, model.base?.going)
    }

    @Test
    fun aFailedReadIsToldAndCanBeRepeated() {
        server.answer = { TimelineLoad.Failed(TimelineFailure.NoAnswer) }
        val model = editor("party")
        assertNull(model.base)
        assertEquals(TimelineFailure.NoAnswer, model.load.failure)
        server.holds(event)
        model.read()
        assertEquals(event, model.base)
    }

    @Test
    fun aChangeElsewhereIsOfferedAndDoesNotMoveWhatTheFormStartedFrom() {
        server.holds(event)
        val state = SavedStateHandle()
        val model = editor("party", state)
        val other = event.copy(settings = settings.copy(capacity = 20))
        server.holds(other)
        model.check()
        assertEquals(other, model.newer)
        assertEquals(event, model.base)
        model.save(settings.copy(title = "Big party"), null)
        assertEquals(event, (server.changes.single().first as EventChange.Edit).original)

        // The form comes back after the process ended with the same start.
        assertEquals(event, editor("party", state).base)
        val form = model.form
        model.reload()
        assertEquals(other, model.base)
        assertNull(model.newer)
        assertNotEquals(form, model.form)
    }

    @Test
    fun moreAnswersAreNoChangeOfTheForm() {
        server.holds(event)
        val model = editor("party")
        server.holds(event.copy(going = 9))
        model.check()
        assertNull(model.newer)
    }

    @Test
    fun sendingTheSameEventAgainKeepsItsKeyAlsoAfterTheProcessEnded() {
        server.outcome = TimelineLoad.Failed(TimelineFailure.NoAnswer)
        val state = SavedStateHandle()
        val dates = listOf(EventDate(1, 2))
        val model = editor(null, state)
        model.create(settings, dates, false)
        assertFalse(model.submission.sending)
        assertEquals(TimelineFailure.NoAnswer, model.submission.failure)
        model.create(settings, dates, false)
        editor(null, state).create(settings, dates, false)
        model.create(settings.copy(title = "Other"), dates, false)
        val keys = server.changes.map { it.second }
        assertEquals(1, keys.take(3).distinct().size)
        assertNotEquals(keys[2], keys[3])
        server.outcome = TimelineLoad.Loaded
        model.create(settings, dates, false)
        assertEquals("created", model.submission.saved)
        model.create(settings, dates, false)
        assertEquals(5, server.changes.size)
        assertTrue(model.submission.failure == null)
    }

    private val unusedOutbox = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(PostOutbox::class.java)) {
            _,
            _,
            _,
        ->
        error("Not expected")
    } as PostOutbox

    private class Server : Events {
        val stored = MutableStateFlow(EventPage())
        var answer: suspend () -> TimelineLoad = { TimelineLoad.Loaded }
        var outcome: TimelineLoad = TimelineLoad.Loaded
        var sending: suspend () -> Unit = {}
        val changes = mutableListOf<Pair<EventChange, String>>()

        fun holds(event: EventInfo) {
            answer = {
                stored.value = EventPage(loaded = true, events = listOf(event))
                TimelineLoad.Loaded
            }
        }

        override fun observe(context: ReaderContext, feed: EventFeed) = stored
        override suspend fun load(context: ReaderContext, feed: EventFeed, older: Boolean) = answer()
        override suspend fun change(
            context: ReaderContext,
            id: String?,
            change: EventChange,
            key: String,
        ): EventResult {
            changes += change to key
            sending()
            return EventResult(outcome, id ?: "created")
        }

        override suspend fun calendar(context: ReaderContext, id: String): String? = null
    }
}
