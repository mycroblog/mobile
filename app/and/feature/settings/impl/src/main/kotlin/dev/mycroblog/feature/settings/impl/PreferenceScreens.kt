package dev.mycroblog.feature.settings.impl

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.ViewStream
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.mycroblog.core.designsystem.LanguageSearch
import dev.mycroblog.core.designsystem.LanguageSheet
import dev.mycroblog.core.designsystem.RadioRow
import dev.mycroblog.core.designsystem.SearchSheet
import dev.mycroblog.core.designsystem.SectionHeader
import dev.mycroblog.core.designsystem.deviceLanguages
import dev.mycroblog.core.designsystem.failureMessage
import dev.mycroblog.core.designsystem.languageName
import dev.mycroblog.core.model.AccountPreferences
import dev.mycroblog.core.model.Audience
import dev.mycroblog.core.model.AudienceRule
import dev.mycroblog.core.model.Interaction
import dev.mycroblog.core.model.PostVisibility
import dev.mycroblog.core.model.PreferenceChange
import java.time.Instant
import java.util.TimeZone

/** The parts of the account's preferences, each with a screen of its own. */
internal enum class PreferenceGroup(@param:StringRes val label: Int, val icon: ImageVector) {
    WRITING(R.string.account_writing, Icons.Outlined.Edit),
    READING(R.string.account_reading, Icons.Outlined.ViewStream),
    LANGUAGE(R.string.account_language, Icons.Outlined.Language),
}

@Composable
internal fun PreferencesScreen(model: AccountToolsViewModel, group: PreferenceGroup, up: () -> Unit) {
    SectionScreen(stringResource(group.label), model.preferences, up) { preferences, state ->
        when (group) {
            PreferenceGroup.WRITING -> writing(model, preferences, state)
            PreferenceGroup.READING -> reading(model, preferences, state)
            PreferenceGroup.LANGUAGE -> region(model, preferences)
        }
    }
}

private fun LazyListScope.writing(
    model: AccountToolsViewModel,
    preferences: AccountPreferences,
    state: SectionState<AccountPreferences>,
) {
    item {
        ChoiceRow(
            stringResource(R.string.pref_visibility),
            listOf(PostVisibility.PUBLIC, PostVisibility.LOCAL, PostVisibility.UNLISTED, PostVisibility.PRIVATE),
            preferences.visibility,
            { stringResource(it.label) },
        ) { model.change(PreferenceChange.Visibility(it)) }
    }
    item {
        LanguageRow(R.string.pref_language, preferences.postLanguage) {
            model.change(PreferenceChange.PostLanguage(it))
        }
    }
    item {
        SwitchRow(
            stringResource(R.string.pref_alt),
            preferences.requireDescriptions,
            busy = state.sending(PreferenceChange.RequireDescriptions::class),
        ) { model.change(PreferenceChange.RequireDescriptions(it)) }
    }
    for (interaction in Interaction.entries) {
        val rule = preferences.rules[interaction] ?: continue
        val change = { changed: AudienceRule -> model.change(PreferenceChange.Rule(interaction, changed)) }
        item { SectionHeader(stringResource(interaction.label)) }
        item {
            ChoiceRow(
                stringResource(R.string.pref_automatic),
                Audience.entries,
                rule.automatic,
                { stringResource(it.label) },
            ) { change(rule.letting(it)) }
        }
        if (rule.askable.isNotEmpty()) {
            item {
                // Nobody is never wider than the audience above, so here it stands for asking being off.
                ChoiceRow(
                    stringResource(R.string.pref_manual),
                    listOf(Audience.NOBODY) + rule.askable,
                    rule.manual ?: Audience.NOBODY,
                    { stringResource(it.label) },
                ) { audience -> change(rule.copy(manual = audience.takeIf { it != Audience.NOBODY })) }
            }
        }
    }
}

private fun LazyListScope.reading(
    model: AccountToolsViewModel,
    preferences: AccountPreferences,
    state: SectionState<AccountPreferences>,
) {
    val display = preferences.display
    item { TimelineLanguagesRow(model, display.languages, state.saves[PreferenceChange.TimelineLanguages::class]) }
    item {
        SwitchRow(
            stringResource(R.string.pref_insert),
            display.autoInsert,
            busy = state.sending(PreferenceChange.AutoInsert::class),
        ) { model.change(PreferenceChange.AutoInsert(it)) }
    }
    item {
        ChoiceRow(
            stringResource(R.string.pref_cards),
            listOf(false, true),
            display.smallCards,
            { small -> stringResource(if (small) R.string.pref_small else R.string.pref_large) },
        ) { model.change(PreferenceChange.SmallCards(it)) }
    }
}

private fun LazyListScope.region(model: AccountToolsViewModel, preferences: AccountPreferences) {
    val display = preferences.display
    item {
        LanguageRow(R.string.pref_locale, display.language, device = true) {
            model.change(PreferenceChange.Language(it.ifEmpty { null }))
        }
    }
    item { ZoneRow(display.zone) { model.change(PreferenceChange.Zone(it)) } }
}

/** One language. With [device], null follows the device, and the choice of it is the empty string. */
@Composable
private fun LanguageRow(@StringRes title: Int, selected: String?, device: Boolean = false, choose: (String) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    val follows = stringResource(R.string.pref_device)
    ValueRow(stringResource(title), selected?.let { languageName(it) } ?: follows) { open = true }
    if (!open) return
    val first = listOfNotNull(selected) + deviceLanguages()
    if (!device) {
        LanguageSheet(selected.orEmpty(), first, choose) { open = false }
    } else {
        val pick = { language: String ->
            open = false
            choose(language)
        }
        LanguageSearch(
            first,
            close = { open = false },
            header = { DeviceChoice(follows, selected == null) { pick("") } },
        ) { tag ->
            RadioRow(languageName(tag), tag == selected, Modifier.padding(horizontal = 16.dp)) { pick(tag) }
        }
    }
}

@Composable
private fun DeviceChoice(label: String, selected: Boolean, choose: () -> Unit) {
    RadioRow(label, selected, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp), onClick = choose)
}

@Composable
private fun TimelineLanguagesRow(model: AccountToolsViewModel, selected: List<String>, save: Save?) {
    var open by rememberSaveable { mutableStateOf(false) }
    val names = selected.map { languageName(it) }
    ValueRow(
        stringResource(R.string.pref_languages),
        names.ifEmpty { listOf(stringResource(R.string.pref_all_languages)) }.joinToString(),
    ) { open = true }
    if (!open) return
    val close = {
        open = false
        model.preferences.settle(PreferenceChange.TimelineLanguages::class)
    }
    // Tags hold no spaces, and a string is what saved state keeps of them.
    var tags by rememberSaveable { mutableStateOf(selected.joinToString(" ")) }
    val opened = rememberSaveable { tags }
    val chosen = tags.words()
    val sending = save == Save.Sending
    LaunchedEffect(save) { if (save == Save.Done) close() }
    val header: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (chosen.isEmpty()) {
                        stringResource(R.string.pref_all_languages)
                    } else {
                        pluralStringResource(R.plurals.pref_languages_chosen, chosen.size, chosen.size)
                    },
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                )
                TextButton(
                    onClick = { model.submit(PreferenceChange.TimelineLanguages(chosen)) },
                    enabled = !sending && chosen.toSet() != selected.toSet(),
                ) { Text(stringResource(R.string.tools_save)) }
            }
            if (sending) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (save is Save.Failed) {
                Text(
                    failureMessage(save.failure),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
    LanguageSearch(opened.words() + deviceLanguages(), close, header) { tag ->
        val checked = tag in chosen
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .toggleable(
                    checked,
                    enabled = !sending && (checked || chosen.size < MAX_TIMELINE_LANGUAGES),
                    role = Role.Checkbox,
                ) { tags = (if (it) chosen + tag else chosen - tag).joinToString(" ") }
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked, onCheckedChange = null, Modifier.padding(end = 16.dp))
            Text(languageName(tag), style = MaterialTheme.typography.bodyLarge)
        }
    }
}

private fun String.words(): List<String> = split(' ').filter { it.isNotEmpty() }

@Composable
private fun ZoneRow(selected: String?, choose: (String?) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    val locale = LocalConfiguration.current.locales[0]
    val names = rememberZoneNames(locale)
    val follows = stringResource(R.string.pref_device)
    ValueRow(stringResource(R.string.pref_zone), selected?.let { names.name(it) } ?: follows) { open = true }
    if (!open) return
    val pick = { zone: String? ->
        open = false
        choose(zone)
    }
    val now = Instant.now()
    val first = listOfNotNull(selected, TimeZone.getDefault().id)
    SearchSheet(
        label = stringResource(R.string.pref_zone_search),
        none = stringResource(R.string.pref_zone_none),
        find = { query -> zoneChoices(query, first, names) },
        onClose = { open = false },
        header = { DeviceChoice(follows, selected == null) { pick(null) } },
    ) { zone ->
        RadioRow(
            stringResource(R.string.pref_zone_offset, names.name(zone), zoneOffset(zone, now)),
            zone == selected,
            Modifier.padding(horizontal = 16.dp),
        ) { pick(zone) }
    }
}

internal val PostVisibility.label: Int
    @StringRes get() = when (this) {
        PostVisibility.PUBLIC -> R.string.pref_public
        PostVisibility.LOCAL -> R.string.pref_local
        PostVisibility.UNLISTED -> R.string.pref_unlisted
        PostVisibility.PRIVATE -> R.string.pref_followers
        PostVisibility.DIRECT -> R.string.pref_mentioned
    }

private val Audience.label: Int
    @StringRes get() = when (this) {
        Audience.NOBODY -> R.string.pref_nobody
        Audience.MENTIONED -> R.string.pref_mentioned
        Audience.FOLLOWERS -> R.string.pref_followers
        Audience.EVERYONE -> R.string.pref_everyone
    }

private val Interaction.label: Int
    @StringRes get() = when (this) {
        Interaction.REPLY -> R.string.pref_reply
        Interaction.BOOST -> R.string.pref_announce
        Interaction.QUOTE -> R.string.pref_quote
    }

/** The most languages the server keeps for the timelines. */
private const val MAX_TIMELINE_LANGUAGES = 64
