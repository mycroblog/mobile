package dev.mycroblog.feature.events.impl

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.CalendarContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.EventBusy
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.Headset
import androidx.compose.material.icons.outlined.HowToVote
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import dev.mycroblog.core.designsystem.Avatar
import dev.mycroblog.core.designsystem.FailureBanner
import dev.mycroblog.core.designsystem.FailureState
import dev.mycroblog.core.designsystem.FormField
import dev.mycroblog.core.designsystem.LoadingState
import dev.mycroblog.core.designsystem.MenuAction
import dev.mycroblog.core.designsystem.OverflowMenu
import dev.mycroblog.core.designsystem.PersonRow
import dev.mycroblog.core.designsystem.SectionHeader
import dev.mycroblog.core.designsystem.characters
import dev.mycroblog.core.model.EventChange
import dev.mycroblog.core.model.EventFeed
import dev.mycroblog.core.model.EventInfo
import dev.mycroblog.core.model.EventPlaces
import dev.mycroblog.core.model.EventSection
import dev.mycroblog.core.model.ReportTarget
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.social.openLink
import dev.mycroblog.core.social.reportAction
import dev.mycroblog.core.social.shareLink
import dev.mycroblog.feature.events.api.EventAttendeesKey
import dev.mycroblog.feature.events.api.EventBoardKey
import dev.mycroblog.feature.events.api.EventDatesKey
import dev.mycroblog.feature.events.api.EventEditorKey
import dev.mycroblog.feature.events.api.EventInvitationsKey
import dev.mycroblog.feature.profile.api.AccountProfileKey
import dev.mycroblog.feature.voice.api.VoiceRoomKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EventScreen.Details(id: String) {
    val feed = EventFeed(EventSection.DETAILS, id)
    val page = page(feed)
    val event = page.events.firstOrNull()
    val load = model.load(feed)
    val failure = load.failure
    Follow(feed)
    EventFrame(R.string.event_event, actions = { if (event != null) DetailActions(event) }) {
        Column {
            if (failure != null && event != null) FailureBanner(failure, { model.refresh(feed, pulled = false) })
            PullToRefreshBox(load.refreshing, { model.refresh(feed) }, Modifier.fillMaxSize()) {
                when {
                    event != null -> Column(
                        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Column(Modifier.widthIn(max = 640.dp)) {
                            About(event)
                            Answer(event)
                            Places(event)
                            Sections(event)
                            page.people.forEachIndexed { index, person ->
                                if (index == 0) SectionHeader(stringResource(R.string.event_organizer))
                                if (index == 1) SectionHeader(stringResource(R.string.event_coorganizers))
                                PersonRow(person.account) { navigate(AccountProfileKey(person.account.id)) }
                            }
                        }
                    }

                    failure != null -> FailureState(failure, { model.refresh(feed, pulled = false) })

                    else -> LoadingState()
                }
            }
        }
    }
}

@Composable
private fun EventScreen.DetailActions(event: EventInfo) {
    val context = LocalContext.current
    val url = "${reader.origin}/events/${event.id}"
    var canceling by rememberSaveable { mutableStateOf(false) }
    if (canceling) CancelDialog(event) { canceling = false }
    val export = calendarExport()
    if (event.manager && event.active) {
        IconButton({ navigate(EventEditorKey(event.id)) }) {
            Icon(Icons.Outlined.Edit, stringResource(R.string.event_edit))
        }
    }
    IconButton({ context.shareLink(url) }) { Icon(Icons.Outlined.Share, stringResource(R.string.event_share)) }
    OverflowMenu(
        buildList {
            if (event.manager) {
                add(
                    MenuAction(stringResource(R.string.event_invitations), Icons.Outlined.PersonAdd) {
                        navigate(EventInvitationsKey(event.id))
                    },
                )
            }
            if (event.state == "scheduled") {
                add(
                    MenuAction(stringResource(R.string.event_calendar_add), Icons.Outlined.CalendarMonth) {
                        if (!context.addToCalendar(event, url)) export(event)
                    },
                )
                add(
                    MenuAction(
                        stringResource(R.string.event_calendar),
                        Icons.Outlined.SaveAlt,
                        enabled = "calendar" !in model.pending,
                    ) { export(event) },
                )
            }
        },
        if (event.organizer && event.active) {
            listOf(
                MenuAction(
                    stringResource(R.string.event_cancel_event),
                    Icons.Outlined.EventBusy,
                    destructive = true,
                ) { canceling = true },
            )
        } else {
            event.organizerId?.takeUnless { event.manager }?.let {
                reportAction(reader, ReportTarget.Event(it, event.settings.title, event.id))
            }.orEmpty()
        },
    )
}

/** Opens the calendar app with the event filled in. Without a calendar app it says so. */
private fun Context.addToCalendar(event: EventInfo, url: String): Boolean {
    val places = event.settings.places
    val intent = Intent(Intent.ACTION_INSERT).setData(CalendarContract.Events.CONTENT_URI)
        .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, event.date.start)
        .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, event.date.end)
        .putExtra(CalendarContract.Events.TITLE, event.settings.title)
        .putExtra(CalendarContract.Events.DESCRIPTION, calendarNote(event.settings.description, url))
        .putExtra(CalendarContract.Events.EVENT_LOCATION, places.location())
        .putExtra(CalendarContract.Events.EVENT_TIMEZONE, event.settings.timeZone)
    return try {
        startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}

internal fun calendarNote(description: String, url: String) =
    listOf(description.trim(), url).filter(String::isNotEmpty).joinToString("\n\n")

internal fun EventPlaces.location() = listOf(venue, address).filter(String::isNotBlank).joinToString(", ").ifEmpty {
    link
}

/** Downloads the calendar file first, and asks where to keep it only when there is something to keep. */
@Composable
private fun EventScreen.calendarExport(): (EventInfo) -> Unit {
    val resolver = LocalContext.current.contentResolver
    var name by rememberSaveable { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/calendar")) { uri ->
        if (uri == null) {
            model.calendar = null
        } else {
            model.storeCalendar { contents ->
                withContext(Dispatchers.IO) {
                    checkNotNull(resolver.openOutputStream(uri)).use { it.write(contents.toByteArray()) }
                }
            }
        }
    }
    LaunchedEffect(model.calendar != null && name.isNotEmpty()) {
        if (model.calendar == null || name.isEmpty()) return@LaunchedEffect
        val file = name
        name = ""
        try {
            picker.launch(file)
        } catch (_: ActivityNotFoundException) {
            model.calendar = null
            model.failure = TimelineFailure.Unexpected
        }
    }
    return { event ->
        name = event.settings.title.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), " ").trim().take(60) + ".ics"
        model.downloadCalendar(event.id)
    }
}

@Composable
private fun EventScreen.CancelDialog(event: EventInfo, close: () -> Unit) {
    var reason by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.event_cancel_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(stringResource(R.string.event_cancel_note))
                FormField(
                    stringResource(R.string.event_reason),
                    reason,
                    { reason = it },
                    limit = MAX_REASON,
                    singleLine = false,
                )
            }
        },
        confirmButton = {
            TextButton(enabled = reason.characters() <= MAX_REASON, onClick = {
                close()
                val feed = EventFeed(EventSection.DETAILS, event.id)
                model.change(feed, "cancel", EventChange.Cancel(reason.trim()))
            }) { Text(stringResource(R.string.event_cancel_event), color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(close) { Text(stringResource(R.string.event_keep)) } },
    )
}

@Composable
private fun About(event: EventInfo) {
    val settings = event.settings
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(settings.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
        if (event.state == "canceled") {
            Text(
                stringResource(
                    when (event.reason) {
                        "moderator" -> R.string.event_canceled_mod
                        "organizer_deleted", "organizer_suspended" -> R.string.event_canceled_account
                        else -> R.string.event_canceled_host
                    },
                ),
                color = MaterialTheme.colorScheme.error,
            )
            event.cancellation?.let { Text(it) }
        }
        Fact(Icons.Outlined.Schedule) {
            Text(
                if (event.state == "unscheduled") {
                    stringResource(R.string.event_unscheduled)
                } else {
                    event.date.label(settings.timeZone)
                },
            )
        }
        visibility[settings.visibility]?.let { Fact(Icons.Outlined.Visibility) { Text(stringResource(it)) } }
        if (settings.description.isNotBlank()) Description(settings.description)
    }
}

@Composable
private fun Fact(icon: ImageVector, content: @Composable () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        content()
    }
}

/** Whether the person comes, for an event still ahead. */
@Composable
private fun EventScreen.Answer(event: EventInfo) {
    val open = event.state == "scheduled" && event.date.start > System.currentTimeMillis()
    if (!open && !event.approved) return
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (event.invited && event.answer == null) {
            Text(stringResource(R.string.event_invitation), style = MaterialTheme.typography.titleMedium)
        }
        if (open) {
            val feed = EventFeed(EventSection.DETAILS, event.id)
            ChoiceButtons(answers, event.answer, "answer" !in model.pending) {
                model.change(feed, "answer", EventChange.Respond(it))
            }
            Text(
                stringResource(R.string.event_rsvp_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (event.approved) Text(stringResource(R.string.event_you_approved))
    }
}

/** A few answers beside each other. The [selected] one stays marked. */
@Composable
internal fun ChoiceButtons(options: Map<String, Int>, selected: String?, enabled: Boolean, choose: (String) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.entries.forEachIndexed { index, (value, label) ->
            SegmentedButton(
                value == selected,
                { if (value != selected) choose(value) },
                SegmentedButtonDefaults.itemShape(index, options.size),
                enabled = enabled,
            ) { Text(stringResource(label)) }
        }
    }
}

@Composable
private fun EventScreen.Places(event: EventInfo) {
    val places = event.settings.places
    if (places == EventPlaces() && event.hiddenPlaces.isEmpty()) return
    val context = LocalContext.current
    fun open(url: String): (() -> Unit)? = if (validUrl(url)) ({ context.openLink(url) }) else null
    SectionHeader(stringResource(R.string.event_places))
    if (event.hiddenPlaces.isNotEmpty()) {
        ListItem(leadingContent = { Icon(Icons.Outlined.Lock, null) }) { Text(stringResource(R.string.event_hidden)) }
    }
    if (places.venue.isNotEmpty()) {
        ListItem(
            leadingContent = { Icon(Icons.Outlined.Place, null) },
            supportingContent = { Text(places.address) },
        ) { Text(places.venue) }
        open(places.map)?.let {
            SectionRow(Icons.Outlined.Map, stringResource(R.string.event_map_open), external = true, onClick = it)
        }
    }
    open(places.link)?.let {
        SectionRow(Icons.AutoMirrored.Outlined.OpenInNew, places.linkName, places.link, external = true, onClick = it)
    }
    if (places.speakers == null) return
    val room = event.voiceRoom
    if (room != null) {
        SectionRow(Icons.Outlined.Headset, stringResource(R.string.event_open_room)) { navigate(VoiceRoomKey(room)) }
    } else {
        ListItem(
            leadingContent = { Icon(Icons.Outlined.Headset, null) },
            supportingContent = {
                Text(
                    stringResource(
                        when (event.unavailable) {
                            "disabled" -> R.string.event_voice_disabled
                            "not_eligible" -> R.string.event_not_eligible
                            "too_many_rooms" -> R.string.event_too_many
                            "hosting_elsewhere" -> R.string.event_hosting_elsewhere
                            null -> R.string.event_no_room
                            else -> R.string.event_voice_unavailable
                        },
                    ),
                )
            },
        ) { Text(stringResource(R.string.event_voice)) }
    }
}

/** The other screens of the event. */
@Composable
private fun EventScreen.Sections(event: EventInfo) {
    HorizontalDivider(Modifier.padding(vertical = 8.dp))
    val attendees = EventFeed(EventSection.ATTENDEES, event.id)
    Follow(attendees)
    val people = page(attendees).people.filter { it.response == "going" }.take(3)
    SectionRow(
        Icons.Outlined.Group,
        stringResource(R.string.event_attendees),
        goingCount(event),
        extra = {
            Row {
                people.forEachIndexed { index, person ->
                    Box(Modifier.offset(x = ((people.size - 1 - index) * 8).dp)) {
                        Avatar(person.account.avatar, size = 32.dp)
                    }
                }
            }
        },
    ) { navigate(EventAttendeesKey(event.id)) }
    SectionRow(Icons.Outlined.HowToVote, stringResource(R.string.event_dates)) { navigate(EventDatesKey(event.id)) }
    if (event.boardReadable) {
        SectionRow(Icons.Outlined.Forum, stringResource(R.string.event_board)) { navigate(EventBoardKey(event.id)) }
    }
}

@Composable
private fun SectionRow(
    icon: ImageVector,
    label: String,
    supporting: String? = null,
    external: Boolean = false,
    extra: @Composable () -> Unit = {},
    onClick: () -> Unit,
) {
    ListItem(
        onClick = onClick,
        leadingContent = { Icon(icon, null) },
        supportingContent = supporting?.let { { Text(it) } },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                extra()
                if (!external) Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null)
            }
        },
    ) { Text(label) }
}

internal fun eventLinks(text: String) = Regex("""(?i)https?://[^\s<>"“”]+""").findAll(text).mapNotNull {
    val url = it.value.trimEnd { char -> char in ".,;:!?)]}。、！？」" }
    if (validUrl(url)) it.range.first to url else null
}

@Composable
private fun Description(text: String) {
    val context = LocalContext.current
    val styles = TextLinkStyles(style = SpanStyle(color = MaterialTheme.colorScheme.primary))
    Text(
        buildAnnotatedString {
            var offset = 0
            for ((start, url) in eventLinks(text)) {
                append(text.substring(offset, start))
                withLink(LinkAnnotation.Clickable(url, styles) { context.openLink(url) }) { append(url) }
                offset = start + url.length
            }
            append(text.substring(offset))
        },
        style = MaterialTheme.typography.bodyLarge,
    )
}

private const val MAX_REASON = 500
