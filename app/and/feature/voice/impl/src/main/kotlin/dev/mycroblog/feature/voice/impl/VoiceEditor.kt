package dev.mycroblog.feature.voice.impl

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.outlined.AddReaction
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.mycroblog.core.designsystem.ChoiceField
import dev.mycroblog.core.designsystem.FailureState
import dev.mycroblog.core.designsystem.FormField
import dev.mycroblog.core.designsystem.FormScreen
import dev.mycroblog.core.designsystem.LoadingState
import dev.mycroblog.core.designsystem.NavigateUpButton
import dev.mycroblog.core.designsystem.SwitchRow
import dev.mycroblog.core.designsystem.characters
import dev.mycroblog.core.designsystem.post.ReactionGlyph
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.VoiceSettings
import dev.mycroblog.core.social.EmojiDialog
import dev.mycroblog.core.social.rememberEmojiCatalog
import java.util.Locale

/** The form of a room. It closes only once the server has opened or changed the room. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VoiceEditor(
    context: ReaderContext,
    model: VoiceEditorViewModel,
    new: Boolean,
    close: () -> Unit,
    opened: (String) -> Unit,
) {
    LaunchedEffect(model.opened) { model.opened?.let(opened) }
    LaunchedEffect(model.saved) { if (model.saved) close() }
    val original = if (new) VoiceSettings() else model.original
    if (original != null) {
        RoomForm(context, model, original, new, close)
        return
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.voice_edit_room)) },
                navigationIcon = { NavigateUpButton(onClick = close) },
            )
        },
    ) { padding ->
        val failure = model.load.failure
        if (failure == null) {
            LoadingState(Modifier.padding(padding))
        } else {
            FailureState(failure, model::read, Modifier.padding(padding))
        }
    }
}

@Composable
private fun RoomForm(
    context: ReaderContext,
    model: VoiceEditorViewModel,
    original: VoiceSettings,
    new: Boolean,
    close: () -> Unit,
) {
    var name by rememberSaveable { mutableStateOf(original.name) }
    var icon by rememberSaveable { mutableStateOf(original.icon) }
    var description by rememberSaveable { mutableStateOf(original.description) }
    var tags by rememberSaveable { mutableStateOf(original.tags.joinToString(" ")) }
    var limit by rememberSaveable { mutableStateOf(original.capacity?.toString().orEmpty()) }
    var visibility by rememberSaveable { mutableStateOf(original.visibility) }
    var speakers by rememberSaveable { mutableStateOf(original.speakers) }
    var publishes by rememberSaveable { mutableStateOf(false) }
    // The post says the name of the room until the person writes their own.
    var post by rememberSaveable { mutableStateOf<String?>(null) }
    var language by rememberSaveable { mutableStateOf("") }
    val hashtags = tags.split(Regex("[,\\s]+")).map { it.removePrefix("#") }.filter(String::isNotBlank)
    val linked = new && visibility in LINKED
    val value = VoiceSettings(
        name.trim(),
        icon,
        description.trim(),
        hashtags,
        visibility,
        speakers,
        limit.toIntOrNull(),
        if (linked && publishes) post ?: name.trim() else null,
        if (linked && publishes) language else "",
    )
    // The server has no way back to "no limit of its own" for a room that is open.
    val validLimit = (new && limit.isBlank()) || (limit.toIntOrNull() ?: 0) >= MIN_PEOPLE
    val valid = value.name.isNotEmpty() && value.name.characters() <= MAX_NAME &&
        value.description.characters() <= MAX_DESCRIPTION && hashtags.size <= MAX_TAGS && validLimit
    FormScreen(
        title = stringResource(if (new) R.string.voice_start_a_room else R.string.voice_edit_room),
        confirm = stringResource(if (new) R.string.voice_start else R.string.voice_save),
        changed = value != original,
        canConfirm = valid && model.free && (new || value != original),
        onConfirm = { model.submit(value) },
        onClose = close,
        sending = model.sending,
        failure = model.failure,
    ) {
        FormField(stringResource(R.string.voice_name), name, { name = it }, limit = MAX_NAME)
        IconRow(context, icon) { icon = it }
        FormField(
            stringResource(R.string.voice_description),
            description,
            { description = it },
            limit = MAX_DESCRIPTION,
            singleLine = false,
        )
        FormField(
            stringResource(R.string.voice_hashtags),
            tags,
            { tags = it },
            error = if (hashtags.size > MAX_TAGS) stringResource(R.string.voice_tag_limit, MAX_TAGS) else null,
            hint = stringResource(R.string.voice_tag_hint, MAX_TAGS),
        )
        FormField(
            stringResource(R.string.voice_maximum_participants),
            limit,
            { limit = it },
            error = if (validLimit) null else stringResource(R.string.voice_capacity_error),
            hint = if (new) stringResource(R.string.voice_capacity_hint) else null,
            keyboard = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
        ChoiceField(
            stringResource(R.string.voice_who_can_join),
            listOf("local", "followers", "following", "mutuals", "invited"),
            visibility,
            { stringResource(scopeLabel(it)) },
            { visibility = it },
        )
        ChoiceField(
            stringResource(R.string.voice_who_can_speak),
            listOf("everyone", "followers", "following", "mutuals", "manual"),
            speakers,
            { stringResource(scopeLabel(it)) },
            { speakers = it },
        )
        if (linked) {
            val audience = if (visibility == "followers") R.string.voice_followers_post else R.string.voice_local_post
            SwitchRow(
                stringResource(R.string.voice_publish),
                publishes,
                { publishes = it },
                supporting = stringResource(audience),
            )
            if (publishes) {
                FormField(
                    stringResource(R.string.voice_opening_post),
                    post ?: name,
                    { post = it },
                    singleLine = false,
                )
                ChoiceField(
                    stringResource(R.string.voice_language),
                    listOf("") + deviceLanguages(),
                    language,
                    { tag ->
                        if (tag.isEmpty()) {
                            stringResource(R.string.voice_language_default)
                        } else {
                            val reader = LocalConfiguration.current.locales[0]
                            Locale.forLanguageTag(tag).getDisplayName(reader)
                        }
                    },
                    { language = it },
                )
            }
        }
    }
}

/** Opens the picker of emoji, and shows the chosen one as it looks before the name. */
@Composable
private fun IconRow(context: ReaderContext, icon: String, change: (String) -> Unit) {
    val catalog = rememberEmojiCatalog(context)
    var choosing by rememberSaveable { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).heightIn(min = 56.dp).clickable(role = Role.Button) { choosing = true },
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.voice_emoji), style = MaterialTheme.typography.bodyLarge)
                Text(
                    stringResource(R.string.voice_emoji_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (icon.isEmpty()) {
                Icon(Icons.Outlined.AddReaction, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                val code = iconCode(icon)
                ReactionGlyph(code, catalog[code])
            }
        }
        if (icon.isNotEmpty()) {
            IconButton(onClick = { change("") }) {
                Icon(Icons.Filled.Clear, stringResource(R.string.voice_remove_emoji))
            }
        }
    }
    // The server names its own without the colons that the picker writes.
    if (choosing) EmojiDialog(catalog, { choosing = false }) { change(it.trim(':')) }
}

/** The icon of a room as the picker writes it. */
internal fun iconCode(icon: String): String =
    if (icon.isNotEmpty() && icon.all { it.code < ASCII_END }) ":$icon:" else icon

@Composable
private fun deviceLanguages(): List<String> {
    val locales = LocalConfiguration.current.locales
    return remember(locales) { List(locales.size()) { locales[it].language }.distinct() }
}

/** Who a setting of a room lets in, or a sentence for a value of a newer server. */
internal fun scopeLabel(value: String): Int = when (value) {
    "local" -> R.string.voice_scope_local
    "followers" -> R.string.voice_scope_followers
    "following" -> R.string.voice_scope_following
    "mutuals" -> R.string.voice_scope_mutuals
    "invited" -> R.string.voice_scope_invited
    "everyone" -> R.string.voice_scope_everyone
    "manual" -> R.string.voice_scope_manual
    else -> R.string.voice_scope_other
}

/** The rooms whose opening can be posted. */
private val LINKED = listOf("local", "followers")
private const val MAX_NAME = 100
private const val MAX_DESCRIPTION = 500
private const val MAX_TAGS = 5
private const val MIN_PEOPLE = 2
private const val ASCII_END = 128
