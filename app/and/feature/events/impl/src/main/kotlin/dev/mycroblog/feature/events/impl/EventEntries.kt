package dev.mycroblog.feature.events.impl

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.designsystem.AccountAccess
import dev.mycroblog.core.designsystem.AccountRequired
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.feature.events.api.EventAttendeesKey
import dev.mycroblog.feature.events.api.EventBoardKey
import dev.mycroblog.feature.events.api.EventDatesKey
import dev.mycroblog.feature.events.api.EventEditorKey
import dev.mycroblog.feature.events.api.EventInvitationsKey
import dev.mycroblog.feature.events.api.EventKey
import dev.mycroblog.feature.events.api.EventRemindersKey
import dev.mycroblog.feature.events.api.EventVotesKey
import dev.mycroblog.feature.events.api.EventsKey

fun EntryProviderScope<NavKey>.eventsEntries(
    navigateUp: (NavKey) -> (() -> Unit)?,
    access: () -> AccountAccess,
    context: ReaderContext?,
    navigate: (NavKey) -> Unit,
) {
    @Composable
    fun signedIn(key: NavKey, title: Int, content: @Composable (ReaderContext) -> Unit) {
        if (context == null) {
            AccountRequired(stringResource(title), access(), onUp = navigateUp(key))
        } else {
            content(context)
        }
    }

    @Composable
    fun screen(key: NavKey, title: Int, content: @Composable EventScreen.() -> Unit) = signedIn(key, title) { reader ->
        val model = hiltViewModel<EventViewModel, EventViewModel.Factory>(key = reader.key) { it.create(reader) }
        EventScreen(reader, model, navigateUp(key), navigate).content()
    }
    entry<EventsKey> { key -> screen(key, R.string.event_events) { EventList() } }
    entry<EventKey> { key -> screen(key, R.string.event_event) { Details(key.id) } }
    entry<EventAttendeesKey> { key -> screen(key, R.string.event_attendees) { Attendees(key.id) } }
    entry<EventInvitationsKey> { key -> screen(key, R.string.event_invitations) { Invitations(key.id) } }
    entry<EventDatesKey> { key -> screen(key, R.string.event_dates) { Candidates(key.id) } }
    entry<EventVotesKey> { key -> screen(key, R.string.event_ballots) { Ballots(key.id, key.candidateId) } }
    entry<EventBoardKey> { key -> screen(key, R.string.event_board) { Board(key.id) } }
    entry<EventEditorKey> { key ->
        val new = key.id == null
        signedIn(key, if (new) R.string.event_create else R.string.event_edit) { reader ->
            val model = hiltViewModel<EventEditorViewModel, EventEditorViewModel.Factory>(key = reader.key) {
                it.create(reader, key.id)
            }
            val close = navigateUp(key) ?: {}
            val saved = model.submission.saved
            LaunchedEffect(saved) {
                if (saved == null) return@LaunchedEffect
                close()
                if (new) navigate(EventKey(saved))
            }
            EventEditor(model, new, close)
        }
    }
    entry<EventRemindersKey> { key ->
        signedIn(key, R.string.event_reminders) { reader ->
            val model = hiltViewModel<RemindersViewModel, RemindersViewModel.Factory>(key = reader.key) {
                it.create(reader)
            }
            val close = navigateUp(key) ?: {}
            LaunchedEffect(model.submission.saved) { if (model.submission.saved != null) close() }
            Reminders(model, close)
        }
    }
}

/** What every screen about events shares. */
internal class EventScreen(
    val reader: ReaderContext,
    val model: EventViewModel,
    val up: (() -> Unit)?,
    val navigate: (NavKey) -> Unit,
)
