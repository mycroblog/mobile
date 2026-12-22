package dev.mycroblog.feature.events.impl

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.EventBusy
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import dev.mycroblog.core.designsystem.ChoiceField
import dev.mycroblog.core.designsystem.FailureState
import dev.mycroblog.core.designsystem.FormField
import dev.mycroblog.core.designsystem.FormScreen
import dev.mycroblog.core.designsystem.LoadingState
import dev.mycroblog.core.designsystem.LocalReaderActions
import dev.mycroblog.core.designsystem.LocalTimeZone
import dev.mycroblog.core.designsystem.NavigateUpButton
import dev.mycroblog.core.designsystem.StateMessage
import dev.mycroblog.core.designsystem.SwitchRow
import dev.mycroblog.core.designsystem.characters
import dev.mycroblog.core.model.EventDate
import dev.mycroblog.core.model.EventInfo
import dev.mycroblog.core.model.EventPlaces
import dev.mycroblog.core.model.EventSettings
import java.net.URI
import java.time.ZoneId

/** The form of an event. It opens once the event is read, and never from an older copy on this device. */
@Composable
internal fun EventEditor(model: EventEditorViewModel, new: Boolean, close: () -> Unit) {
    LifecycleStartEffect(model) {
        model.check()
        onStopOrDispose {}
    }
    val base = model.base
    when {
        base != null && !(base.manager && base.active) ->
            EditorState(close) { StateMessage(stringResource(R.string.event_closed), it, Icons.Outlined.EventBusy) }

        base != null || new -> key(model.form) { EventForm(model, base, close) }

        else -> EditorState(close) { modifier ->
            val failure = model.load.failure
            if (failure == null) LoadingState(modifier) else FailureState(failure, model::read, modifier)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditorState(close: () -> Unit, content: @Composable (Modifier) -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.event_edit)) },
                navigationIcon = { NavigateUpButton(onClick = close) },
            )
        },
    ) { content(Modifier.padding(it)) }
}

@Composable
private fun EventForm(model: EventEditorViewModel, base: EventInfo?, close: () -> Unit) {
    val previous = base?.settings
    val accountZone = LocalTimeZone.current.id
    // A form that was not touched can be left without a question, whatever the clock did meanwhile.
    val initial = rememberSaveable { (base?.date ?: tomorrow()).let { listOf(it.start, it.end) } }
    var title by rememberSaveable { mutableStateOf(previous?.title.orEmpty()) }
    var description by rememberSaveable { mutableStateOf(previous?.description.orEmpty()) }
    var limited by rememberSaveable { mutableStateOf((previous?.capacity ?: 0) > 0) }
    var capacity by rememberSaveable { mutableStateOf(previous?.capacity?.takeIf { it > 0 }?.toString().orEmpty()) }
    var zone by rememberSaveable { mutableStateOf(previous?.timeZone ?: accountZone) }
    var audience by rememberSaveable { mutableStateOf(previous?.visibility ?: "public") }
    var disclosure by rememberSaveable { mutableStateOf(previous?.disclosure ?: "approved") }
    var board by rememberSaveable { mutableStateOf(previous?.writers ?: "coorganizers") }
    var approval by rememberSaveable { mutableStateOf(previous?.approval ?: "manual") }
    var places by rememberSaveable(stateSaver = PlacesSaver) { mutableStateOf(previous?.places ?: EventPlaces()) }
    var poll by rememberSaveable { mutableStateOf(false) }
    var fix by rememberSaveable { mutableStateOf(base?.state != "unscheduled") }
    var times by rememberSaveable { mutableStateOf(initial) }

    val dates = times.chunked(2).map { EventDate(it[0], it[1]) }.take(if (poll) MAX_DATES else 1)
    val settings = EventSettings(
        title.trim(),
        description,
        zone,
        if (limited) capacity.toIntOrNull() ?: -1 else 0,
        audience,
        disclosure,
        board,
        approval,
        places.trimmed(),
    )
    val now = System.currentTimeMillis()
    val kept = base?.date?.takeIf { base.state == "scheduled" }
    val dateErrors = dates.mapIndexed { index, date ->
        when {
            !fix || date == kept -> null
            !date.valid(now) -> R.string.event_dates_hint
            date in dates.take(index) -> R.string.event_date_taken
            else -> null
        }
    }
    val validCapacity = !limited || settings.capacity in 1..MAX_CAPACITY
    val changed = if (previous == null) {
        settings != newEvent(accountZone) || times != initial || poll
    } else {
        settings != previous || (fix && (base.state == "unscheduled" || dates.first() != base.date))
    }
    val valid = settings.title.isNotEmpty() && settings.title.characters() <= MAX_TITLE &&
        description.characters() <= MAX_DESCRIPTION && validCapacity && settings.places.valid() &&
        dateErrors.all { it == null }
    val submission = model.submission
    FormScreen(
        title = stringResource(if (base == null) R.string.event_create else R.string.event_edit),
        confirm = stringResource(if (base == null) R.string.event_create_confirm else R.string.event_save),
        changed = changed && submission.saved == null,
        canConfirm = valid && (base == null || changed),
        onConfirm = {
            if (base == null) {
                model.create(settings, dates, poll)
            } else {
                model.save(settings, dates.first().takeIf { fix })
            }
        },
        onClose = close,
        sending = submission.sending,
        failure = submission.failure,
    ) {
        if (model.newer != null) ChangedElsewhere(model::reload)
        FormField(stringResource(R.string.event_title), title, { title = it }, limit = MAX_TITLE)
        FormField(
            stringResource(R.string.event_description),
            description,
            { description = it },
            limit = MAX_DESCRIPTION,
            singleLine = false,
        )

        Section(R.string.event_section_date)
        if (base == null) {
            SwitchRow(
                stringResource(R.string.event_by_poll),
                poll,
                { poll = it },
                supporting = stringResource(R.string.event_by_poll_hint),
            )
        }
        if (base?.state == "unscheduled") SwitchRow(stringResource(R.string.event_fix), fix, { fix = it })
        ZoneField(zone) { zone = it }
        if (fix) {
            val clocks = remember(zone) { runCatching { ZoneId.of(zone) }.getOrDefault(ZoneId.systemDefault()) }
            dates.forEachIndexed { index, date ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        DateFields(date, clocks, dateErrors[index]?.let { stringResource(it) }) { next ->
                            times = times.toMutableList().apply {
                                set(index * 2, next.start)
                                set(index * 2 + 1, next.end)
                            }
                        }
                    }
                    if (poll && dates.size > 1) {
                        IconButton({ times = times.filterIndexed { i, _ -> i / 2 != index } }) {
                            Icon(Icons.Outlined.Delete, stringResource(R.string.event_remove_date, index + 1))
                        }
                    }
                }
            }
            if (poll && dates.size < MAX_DATES) {
                TextButton({ times = times + listOf(dates.last().start + DAY, dates.last().end + DAY) }) {
                    Icon(Icons.Filled.Add, null)
                    Text(stringResource(R.string.event_add_date), Modifier.padding(start = 8.dp))
                }
            }
        }

        Section(R.string.event_places)
        PlaceFields(places) { places = it }
        ChoiceField(
            stringResource(R.string.event_disclosure),
            listOf("approved", "viewers"),
            disclosure,
            {
                stringResource(
                    if (it == "viewers") R.string.event_viewers else R.string.event_approved_people,
                )
            },
            { disclosure = it },
        )

        Section(R.string.event_section_people)
        // Only the organizer decides who sees the event.
        if (base?.organizer != false) {
            ChoiceField(
                stringResource(R.string.event_visibility),
                visibility.keys.toList(),
                audience,
                { stringResource(visibility[it] ?: R.string.event_other) },
                { audience = it },
            )
        }
        ChoiceField(
            stringResource(R.string.event_approval),
            listOf("manual", "automatic"),
            approval,
            { stringResource(if (it == "automatic") R.string.event_automatic else R.string.event_manual) },
            { approval = it },
        )
        SwitchRow(stringResource(R.string.event_limited), limited, { limited = it })
        if (limited) {
            FormField(
                stringResource(R.string.event_capacity),
                capacity,
                { capacity = it },
                error = if (validCapacity ||
                    capacity.isEmpty()
                ) {
                    null
                } else {
                    stringResource(R.string.event_capacity_error)
                },
                hint = stringResource(R.string.event_capacity_hint),
                keyboard = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        }
        if (base?.organizer != false) {
            ChoiceField(
                stringResource(R.string.event_writers),
                writers.keys.toList(),
                board,
                { stringResource(writers[it] ?: R.string.event_other) },
                { board = it },
            )
        }
    }
}

private fun newEvent(zone: String) =
    EventSettings("", "", zone, 0, "public", "approved", "coorganizers", "manual", EventPlaces())

/** What the server has is no longer what this form was filled in from. */
@Composable
private fun ChangedElsewhere(reload: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.padding(start = 16.dp, top = 16.dp, end = 8.dp, bottom = 8.dp)) {
            Text(stringResource(R.string.event_changed))
            TextButton(reload, Modifier.align(Alignment.End)) { Text(stringResource(R.string.event_reload)) }
        }
    }
}

@Composable
internal fun Section(label: Int) = Text(
    stringResource(label),
    Modifier.fillMaxWidth().padding(top = 8.dp).semantics { heading() },
    style = MaterialTheme.typography.titleMedium,
)

@Composable
private fun PlaceFields(places: EventPlaces, change: (EventPlaces) -> Unit) {
    val errors = places.trimmed().errors()

    @Composable
    fun field(
        label: Int,
        value: String,
        problem: PlaceProblem?,
        limit: Int? = null,
        keyboard: KeyboardType = KeyboardType.Text,
        multi: Boolean = false,
        edit: (String) -> Unit,
    ) = FormField(
        stringResource(label),
        value,
        edit,
        limit = limit,
        error = problem?.takeIf { it in errors }?.let { stringResource(it.message) },
        singleLine = !multi,
        keyboard = KeyboardOptions(keyboardType = keyboard),
    )
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        field(R.string.event_venue, places.venue, PlaceProblem.VENUE, MAX_NAME) { change(places.copy(venue = it)) }
        field(R.string.event_address, places.address, PlaceProblem.ADDRESS, MAX_ADDRESS, multi = true) {
            change(places.copy(address = it))
        }
        field(R.string.event_map, places.map, PlaceProblem.MAP, keyboard = KeyboardType.Uri) {
            change(places.copy(map = it))
        }
        field(R.string.event_link, places.link, PlaceProblem.LINK, keyboard = KeyboardType.Uri) {
            change(places.copy(link = it))
        }
        field(R.string.event_link_name, places.linkName, PlaceProblem.LINK_NAME, MAX_NAME) {
            change(places.copy(linkName = it))
        }
        // The voice room of the event is opened by its organizer, who needs the right to.
        if (places.speakers != null || LocalReaderActions.current?.account?.rights?.startsRooms != false) {
            SwitchRow(
                stringResource(R.string.event_voice),
                places.speakers != null,
                { change(places.copy(speakers = if (it) "manual" else null)) },
                supporting = stringResource(R.string.event_voice_hint),
            )
        }
        places.speakers?.let { speakers ->
            ChoiceField(
                stringResource(R.string.event_speakers),
                listOf("manual", "everyone", "followers", "following", "mutuals"),
                speakers,
                {
                    stringResource(
                        when (it) {
                            "manual" -> R.string.event_nobody
                            "everyone" -> R.string.event_everyone
                            else -> visibility[it] ?: R.string.event_other
                        },
                    )
                },
                { change(places.copy(speakers = it)) },
            )
        }
    }
}

/** What is wrong with the places, each with the field that has to change. */
internal enum class PlaceProblem(val message: Int) {
    VENUE(R.string.event_venue_error),
    ADDRESS(R.string.event_address_error),
    MAP(R.string.event_map_error),
    LINK(R.string.event_link_wrong),
    LINK_NAME(R.string.event_link_name_error),
}

internal fun EventPlaces.errors(): Set<PlaceProblem> = buildSet {
    if (venue.isBlank() && (address.isNotBlank() || map.isNotBlank())) add(PlaceProblem.VENUE)
    if (address.isBlank() && venue.isNotBlank()) add(PlaceProblem.ADDRESS)
    if (map.isNotBlank() && !validUrl(map)) add(PlaceProblem.MAP)
    if (if (link.isBlank()) linkName.isNotBlank() else !validUrl(link)) add(PlaceProblem.LINK)
    if (link.isNotBlank() && linkName.isBlank()) add(PlaceProblem.LINK_NAME)
}

internal fun EventPlaces.valid(): Boolean = errors().isEmpty() && venue.characters() <= MAX_NAME &&
    address.characters() <= MAX_ADDRESS && linkName.characters() <= MAX_NAME

private fun EventPlaces.trimmed() =
    EventPlaces(venue.trim(), address.trim(), map.trim(), linkName.trim(), link.trim(), speakers)

private val PlacesSaver = listSaver<EventPlaces, String?>(
    save = { listOf(it.venue, it.address, it.map, it.linkName, it.link, it.speakers) },
    restore = {
        val (venue, address, map, name, link) = it
        EventPlaces(venue.orEmpty(), address.orEmpty(), map.orEmpty(), name.orEmpty(), link.orEmpty(), it[5])
    },
)

internal fun validUrl(value: String) = runCatching {
    val url = URI(value)
    value.length <= 2000 && url.scheme?.lowercase() in listOf("https", "http") && !url.host.isNullOrBlank() &&
        url.userInfo == null
}.getOrDefault(false)

private val writers = mapOf(
    "organizer" to R.string.event_organizer_only,
    "coorganizers" to R.string.event_with_coorganizers,
    "readers" to R.string.event_readers,
)

private const val MAX_TITLE = 100
private const val MAX_DESCRIPTION = 3000
private const val MAX_NAME = 100
private const val MAX_ADDRESS = 500
private const val MAX_CAPACITY = 10_000
