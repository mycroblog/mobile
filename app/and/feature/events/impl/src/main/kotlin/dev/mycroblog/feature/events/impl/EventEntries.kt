package dev.mycroblog.feature.events.impl

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.designsystem.AccountAccess
import dev.mycroblog.core.designsystem.AccountRequired
import dev.mycroblog.core.designsystem.NavigateUpButton
import dev.mycroblog.core.model.EventChange
import dev.mycroblog.core.model.EventFeed
import dev.mycroblog.core.model.EventInfo
import dev.mycroblog.core.model.EventMember
import dev.mycroblog.core.model.EventPage
import dev.mycroblog.core.model.EventSection
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.social.SocialError
import dev.mycroblog.feature.events.api.EventAttendeesKey
import dev.mycroblog.feature.events.api.EventBoardKey
import dev.mycroblog.feature.events.api.EventDatesKey
import dev.mycroblog.feature.events.api.EventEditorKey
import dev.mycroblog.feature.events.api.EventInvitationsKey
import dev.mycroblog.feature.events.api.EventKey
import dev.mycroblog.feature.events.api.EventPostKey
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
    fun screen(destination: NavKey, title: Int, feed: EventFeed, content: @Composable EventScreen.() -> Unit) {
        val up = navigateUp(destination)
        if (context == null) {
            AccountRequired(stringResource(title), access(), onUp = up)
            return
        }
        key(context.key, destination) {
            val model = hiltViewModel<EventViewModel>(key = context.key)
            val creating = destination is EventEditorKey && destination.id == null
            val detail = feed.eventId?.let { EventFeed(EventSection.DETAILS, it) } ?: feed
            val page by remember(feed) { model.events.observe(context, feed) }.collectAsStateWithLifecycle(EventPage())
            val info = if (feed == detail) {
                page
            } else {
                val current by remember(detail) {
                    model.events.observe(context, detail)
                }.collectAsStateWithLifecycle(EventPage())
                current
            }
            val state = EventScreen(context, feed, model, page, info.events.firstOrNull(), info.people, navigate)
            LaunchedEffect(feed) { if (!creating) state.refresh() }
            LaunchedEffect(model.saved) {
                val id = model.saved ?: return@LaunchedEffect
                up?.invoke()
                if (creating) navigate(EventKey(id))
            }
            EventFrame(title, up, state, creating) { state.content() }
        }
    }
    entry<EventsKey> { key ->
        var mine by rememberSaveable { mutableStateOf(false) }
        screen(
            key,
            R.string.event_events,
            EventFeed(
                EventSection.LIST,
                organizer = context?.accountId?.takeIf {
                    mine
                },
            ),
        ) {
            EventList(mine) { mine = it }
        }
    }
    entry<EventKey> { key ->
        screen(key, R.string.event_event, EventFeed(EventSection.DETAILS, key.id)) { event?.let { Details(it) } }
    }
    entry<EventEditorKey> { key ->
        val title = if (key.id == null) R.string.event_create else R.string.event_edit
        screen(key, title, EventFeed(EventSection.DETAILS, key.id)) {
            if (key.id == null || event != null) Editor(event)
        }
    }
    entry<EventAttendeesKey> { key ->
        screen(key, R.string.event_attendees, EventFeed(EventSection.ATTENDEES, key.id)) { event?.let { Members(it) } }
    }
    entry<EventInvitationsKey> { key ->
        screen(key, R.string.event_invitations, EventFeed(EventSection.INVITATIONS, key.id)) {
            event?.let { Members(it) }
        }
    }
    entry<EventDatesKey> { key ->
        screen(key, R.string.event_dates, EventFeed(EventSection.DATES, key.id)) { event?.let { Candidates(it) } }
    }
    entry<EventVotesKey> { key ->
        var vote by rememberSaveable { mutableStateOf<String?>(null) }
        screen(key, R.string.event_ballots, EventFeed(EventSection.VOTES, key.id, key.candidateId, vote = vote)) {
            event?.let { Members(it) { answer -> vote = answer } }
        }
    }
    entry<EventRemindersKey> { key ->
        screen(key, R.string.event_reminders, EventFeed(EventSection.REMINDERS)) {
            page.reminders?.let { Reminders(it) }
        }
    }
    entry<EventBoardKey> { key ->
        screen(key, R.string.event_board, EventFeed(EventSection.BOARD, key.id)) { event?.let { Board(it) } }
    }
    entry<EventPostKey> { key ->
        screen(
            key,
            if (key.replyId ==
                null
            ) {
                R.string.event_post
            } else {
                R.string.event_reply
            },
            EventFeed(EventSection.DETAILS, key.id),
        ) {
            event?.let { Composer(it, key.replyId) }
        }
    }
}

internal class EventScreen(
    val reader: ReaderContext,
    val feed: EventFeed,
    val model: EventViewModel,
    val page: EventPage,
    val event: EventInfo?,
    val hosts: List<EventMember>,
    val navigate: (NavKey) -> Unit,
) {
    val ready get() = !model.loading && !model.writing
    fun refresh() = model.load(reader, feed)
    fun change(action: EventChange) = model.change(reader, feed, action)

    @Composable fun More() {
        if (page.more) {
            TextButton(enabled = ready, onClick = {
                model.load(reader, feed, true)
            }) { Text(stringResource(R.string.event_more)) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EventFrame(
    title: Int,
    up: (() -> Unit)?,
    screen: EventScreen,
    creating: Boolean,
    body: @Composable () -> Unit,
) {
    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text(stringResource(title)) },
                    navigationIcon = { if (up != null) NavigateUpButton(onClick = up) },
                    actions = {
                        if (!creating) {
                            TextButton(enabled = screen.ready, onClick = screen::refresh) {
                                Text(stringResource(R.string.event_refresh))
                            }
                        }
                    },
                )
                if (!screen.ready) LinearProgressIndicator(Modifier.fillMaxWidth())
                SocialError(screen.model.failure)
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().imePadding().padding(horizontal = 16.dp)) {
            body()
        }
    }
}

@Composable
internal fun Form(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        content()
    }
}

@Composable
internal fun Label(label: Int) = Text(stringResource(label), style = MaterialTheme.typography.titleMedium)

@Composable
internal fun Field(label: Int, value: String, multi: Boolean = false, edit: (String) -> Unit) =
    OutlinedTextField(value, edit, Modifier.fillMaxWidth(), label = {
        Text(stringResource(label))
    }, singleLine = !multi, minLines = if (multi) 3 else 1)

@Composable
internal fun Toggle(label: Int, selected: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) {
    FilterChip(selected, { change(!selected) }, label = { Text(stringResource(label)) }, enabled = enabled)
}

@Composable
internal fun Option(label: Int, enabled: Boolean = true, click: () -> Unit) {
    TextButton(enabled = enabled, onClick = click) { Text(stringResource(label)) }
}

@Composable
internal fun Submit(label: Int, enabled: Boolean = true, click: () -> Unit) {
    Button(enabled = enabled, onClick = click) { Text(stringResource(label)) }
}

@Composable
internal fun Choices(
    label: Int,
    options: Map<String, Int>,
    value: String?,
    enabled: Boolean = true,
    select: (String) -> Unit,
) {
    Label(label)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((key, name) in options) Toggle(name, key == value, enabled) { select(key) }
    }
}

internal val votes = mapOf("yes" to R.string.event_yes, "maybe" to R.string.event_maybe, "no" to R.string.event_no)
internal val answers = mapOf(
    "going" to R.string.event_going,
    "maybe" to R.string.event_maybe,
    "declined" to R.string.event_declined,
)
internal val visibility = mapOf(
    "public" to R.string.event_public_event,
    "followers" to R.string.event_followers,
    "following" to R.string.event_following,
    "mutuals" to R.string.event_mutuals,
    "invited" to R.string.event_invited,
)
internal val writers = mapOf(
    "organizer" to R.string.event_organizer,
    "coorganizers" to R.string.event_coorganizers,
    "readers" to R.string.event_readers,
)
