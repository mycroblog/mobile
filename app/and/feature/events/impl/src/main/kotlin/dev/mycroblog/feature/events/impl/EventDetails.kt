package dev.mycroblog.feature.events.impl

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.mycroblog.core.designsystem.rememberTabListState
import dev.mycroblog.core.model.EventChange
import dev.mycroblog.core.model.EventInfo
import dev.mycroblog.core.model.EventSection
import dev.mycroblog.core.model.ReportTarget
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.model.SocialPage
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.TimelineLoad
import dev.mycroblog.core.social.AccountRow
import dev.mycroblog.core.social.ReportButton
import dev.mycroblog.core.social.ShareLink
import dev.mycroblog.core.social.SocialError
import dev.mycroblog.feature.events.api.EventAttendeesKey
import dev.mycroblog.feature.events.api.EventBoardKey
import dev.mycroblog.feature.events.api.EventDatesKey
import dev.mycroblog.feature.events.api.EventEditorKey
import dev.mycroblog.feature.events.api.EventInvitationsKey
import dev.mycroblog.feature.events.api.EventKey
import dev.mycroblog.feature.events.api.EventRemindersKey
import dev.mycroblog.feature.profile.api.AccountProfileKey
import dev.mycroblog.feature.voice.api.VoiceRoomKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun EventScreen.EventList(mine: Boolean, filter: (Boolean) -> Unit) {
    LazyColumn(state = rememberTabListState(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Submit(R.string.event_create) { navigate(EventEditorKey()) }
                Option(R.string.event_reminders) { navigate(EventRemindersKey) }
                Toggle(R.string.event_mine, mine, change = filter)
            }
        }
        itemsIndexed(page.events, key = { _, info -> info.id }) { index, info ->
            Card(onClick = { navigate(EventKey(info.id)) }, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Summary(info)
                    val host = page.people.getOrNull(index)
                    host?.account?.handle?.let { Text(it) }
                }
            }
        }
        item {
            if (page.loaded && page.events.isEmpty() && !page.more) Text(stringResource(R.string.event_empty))
            More()
        }
    }
}

@Composable
private fun Summary(event: EventInfo) {
    Text(event.settings.title, style = MaterialTheme.typography.headlineSmall)
    when (event.state) {
        "unscheduled" -> Label(R.string.event_unscheduled)
        "canceled" -> Text(stringResource(R.string.event_canceled), color = MaterialTheme.colorScheme.error)
    }
    if (event.state != "unscheduled") Text(event.date.label(event.settings.timeZone))
    val capacity = event.settings.capacity.takeIf { it > 0 }?.let { " / $it" }.orEmpty()
    Text(
        listOfNotNull(
            visibility[event.settings.visibility]?.let { stringResource(it) },
            stringResource(R.string.event_going_count, event.going) + capacity,
            if (event.invited) stringResource(R.string.event_invitation) else null,
            answers[event.answer]?.let { stringResource(it) },
        ).joinToString(" · "),
    )
}

@Composable
internal fun EventScreen.Details(info: EventInfo) {
    var cancel by rememberSaveable { mutableStateOf(false) }
    val id = info.id
    val settings = info.settings
    Form {
        Summary(info)
        if (settings.description.isNotBlank()) EventDescription(settings.description)
        info.reason?.let {
            Label(
                when (it) {
                    "moderator" -> R.string.event_canceled_mod
                    "organizer_deleted", "organizer_suspended" -> R.string.event_canceled_account
                    else -> R.string.event_canceled_host
                },
            )
        }
        info.cancellation?.let { Text(it) }
        if (info.state == "scheduled" && info.date.start > System.currentTimeMillis()) {
            Choices(R.string.event_rsvp, answers, info.answer, ready) { change(EventChange.Respond(it)) }
            Text(stringResource(R.string.event_rsvp_note), style = MaterialTheme.typography.bodySmall)
        }
        if (info.approved) Label(R.string.event_approved)
        FlowRow {
            ShareLink("${reader.origin}/events/$id")
            Option(R.string.event_dates) { navigate(EventDatesKey(id)) }
            Option(R.string.event_attendees) { navigate(EventAttendeesKey(id)) }
            if (info.boardReadable) Option(R.string.event_board) { navigate(EventBoardKey(id)) }
            if (info.state != "unscheduled") Calendar(id)
            if (!info.manager) {
                info.organizerId?.let {
                    ReportButton(reader, ReportTarget.Event(it, settings.title, id))
                }
            }
        }
        val place = settings.places
        if (info.hiddenPlaces.isNotEmpty()) Text(stringResource(R.string.event_hidden))
        if (place.venue.isNotEmpty()) {
            Label(R.string.event_venue)
            Text(place.venue)
            Text(place.address)
            if (place.map.isNotEmpty()) Link(stringResource(R.string.event_map), place.map)
        }
        if (place.link.isNotEmpty()) Link(place.linkName, place.link)
        if (place.speakers != null) {
            Label(R.string.event_voice)
            val room = info.voiceRoom
            if (room != null) {
                Submit(R.string.event_open_room) { navigate(VoiceRoomKey(room)) }
            } else {
                Text(
                    stringResource(
                        when (info.unavailable) {
                            "disabled" -> R.string.event_voice_disabled
                            "not_eligible" -> R.string.event_not_eligible
                            "too_many_rooms" -> R.string.event_too_many
                            "hosting_elsewhere" -> R.string.event_hosting_elsewhere
                            else -> R.string.event_no_room
                        },
                    ),
                )
            }
        }
        HorizontalDivider()
        hosts.forEachIndexed { i, person ->
            if (i < 2) Label(if (i == 0) R.string.event_organizer else R.string.event_coorganizers)
            AccountRow(person.account) { navigate(AccountProfileKey(person.account.id)) }
        }
        if (info.manager) {
            FlowRow {
                Option(R.string.event_invitations) { navigate(EventInvitationsKey(id)) }
                if (info.active) {
                    Option(R.string.event_edit) { navigate(EventEditorKey(id)) }
                    if (info.organizer) Option(R.string.event_cancel_event) { cancel = true }
                }
            }
        }
    }
    if (cancel) {
        var reason by rememberSaveable { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { cancel = false },
            title = { Label(R.string.event_cancel_title) },
            text = {
                Column {
                    Text(stringResource(R.string.event_cancel_note))
                    Field(R.string.event_reason, reason, true) {
                        reason =
                            it
                    }
                }
            },
            confirmButton = {
                Option(R.string.event_cancel_event, ready && reason.length <= 500) {
                    cancel = false
                    change(EventChange.Cancel(reason))
                }
            },
            dismissButton = { Option(android.R.string.cancel) { cancel = false } },
        )
    }
}

internal fun eventLinks(text: String) = Regex("""(?i)https?://[^\s<>"“”]+""").findAll(text).mapNotNull {
    val url = it.value.trimEnd { char -> char in ".,;:!?)]}。、！？」" }
    if (validUrl(url)) it.range.first to url else null
}

@Composable
private fun EventDescription(text: String) {
    val handler = LocalUriHandler.current
    var failed by remember(text) { mutableStateOf(false) }
    val styles = TextLinkStyles(style = SpanStyle(color = MaterialTheme.colorScheme.primary))
    Text(
        buildAnnotatedString {
            var offset = 0
            for ((start, url) in eventLinks(text)) {
                append(text.substring(offset, start))
                val link = LinkAnnotation.Clickable(url, styles) {
                    failed =
                        runCatching { handler.openUri(url) }.isFailure
                }
                withLink(link) { append(url) }
                offset = start + url.length
            }
            append(text.substring(offset))
        },
    )
    if (failed) Text(stringResource(R.string.event_link_error))
}

@Composable
private fun Link(title: String, url: String) {
    val handler = LocalUriHandler.current
    var failed by remember { mutableStateOf(false) }
    if (validUrl(url)) {
        OutlinedButton(onClick = { failed = runCatching { handler.openUri(url) }.isFailure }) {
            Text("$title\n$url")
        }
        if (failed) Text(stringResource(R.string.event_link_error))
    }
}

@Composable
private fun EventScreen.Calendar(id: String) {
    val resolver = LocalContext.current.contentResolver
    var saved by remember { mutableStateOf(false) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/calendar")) { uri ->
        if (uri != null) {
            model.write {
                val contents = checkNotNull(model.events.calendar(reader, id))
                withContext(Dispatchers.IO) {
                    checkNotNull(resolver.openOutputStream(uri)).use { it.write(contents.toByteArray()) }
                }
                saved = true
            }
        }
    }
    Option(if (saved) R.string.event_exported else R.string.event_calendar, ready) { export.launch("event-$id.ics") }
}

@Composable
internal fun EventScreen.Members(info: EventInfo, filter: (String?) -> Unit = {}) {
    val invitations = feed.section == EventSection.INVITATIONS
    val ballots = feed.section == EventSection.VOTES
    if (invitations && !info.manager) return
    LazyColumn {
        item {
            Label(
                when {
                    invitations -> R.string.event_invitations
                    ballots -> R.string.event_ballots
                    else -> R.string.event_attendees
                },
            )
            Text(info.settings.title)
            if (invitations && info.active) FindPeople(info)
            if (ballots) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Toggle(R.string.event_all, feed.vote == null) { filter(null) }
                    for ((value, label) in votes) Toggle(label, value == feed.vote) { filter(value) }
                }
            }
        }
        if (invitations && info.organizer) {
            items(hosts.drop(1)) { host ->
                AccountRow(host.account) { navigate(AccountProfileKey(host.account.id)) }
                if (info.active) {
                    Option(R.string.event_remove_host, ready) {
                        change(EventChange.Organizer(host.account.id, false))
                    }
                }
            }
        }
        items(page.people, key = { it.account.id }) { person ->
            val account = person.account.id
            AccountRow(person.account) { navigate(AccountProfileKey(account)) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val label = if (ballots) votes[person.response] else answers[person.response]
                if (label != null) Text(stringResource(label))
                if (person.approved) Text(stringResource(R.string.event_approved))
                if (info.active && info.manager) {
                    if (invitations) {
                        Option(R.string.event_revoke, ready) { change(EventChange.Invitation(account, false)) }
                    } else if (!ballots && !person.organizer && person.response in listOf("going", "maybe")) {
                        Option(if (person.approved) R.string.event_revoke_approval else R.string.event_approve, ready) {
                            change(EventChange.Approval(account, !person.approved))
                        }
                    }
                }
            }
            HorizontalDivider()
        }
        item {
            if (page.loaded && page.people.isEmpty() && !page.more) Text(stringResource(R.string.event_empty))
            More()
        }
    }
}

@Composable
private fun EventScreen.FindPeople(info: EventInfo) {
    var query by rememberSaveable { mutableStateOf("") }
    var search by rememberSaveable { mutableStateOf("") }
    var failure by remember { mutableStateOf<TimelineFailure?>(null) }
    Field(R.string.event_account, query) { query = it }
    Option(R.string.event_search, ready && query.isNotBlank()) { search = query.trim() }
    if (search.isEmpty()) return
    val lookup = SocialFeed(SocialKind.ACCOUNTS, search)
    val result by remember(lookup) { model.socials.observe(reader, lookup) }.collectAsStateWithLifecycle(SocialPage())
    LaunchedEffect(lookup) { failure = (model.socials.load(reader, lookup) as? TimelineLoad.Failed)?.failure }
    SocialError(failure)
    if (result.loaded && result.accounts.isEmpty()) Text(stringResource(R.string.event_empty))
    for (person in result.accounts.filter { user -> hosts.none { it.account.id == user.id } }) {
        AccountRow(person) { navigate(AccountProfileKey(person.id)) }
        FlowRow {
            if (page.people.none {
                    it.account.id == person.id
                }
            ) {
                Option(R.string.event_invite, ready) { change(EventChange.Invitation(person.id, true)) }
            }
            if (info.organizer &&
                hosts.size < 4
            ) {
                Option(R.string.event_add_host, ready) { change(EventChange.Organizer(person.id, true)) }
            }
        }
    }
    HorizontalDivider()
}
