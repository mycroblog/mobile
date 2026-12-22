package dev.mycroblog.feature.settings.impl

import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.mycroblog.core.designsystem.ConfirmDialog
import dev.mycroblog.core.designsystem.FormDialog
import dev.mycroblog.core.designsystem.FormScreen
import dev.mycroblog.core.designsystem.MenuAction
import dev.mycroblog.core.designsystem.MotionImage
import dev.mycroblog.core.designsystem.NavigateUpButton
import dev.mycroblog.core.designsystem.OverflowMenu
import dev.mycroblog.core.designsystem.failureMessage
import dev.mycroblog.core.designsystem.pick
import dev.mycroblog.core.model.EmojiChange
import dev.mycroblog.core.model.EmojiQuota
import dev.mycroblog.core.model.EmojiRequestState
import dev.mycroblog.core.model.EmojiSubmission
import dev.mycroblog.core.model.OwnEmoji
import dev.mycroblog.core.model.OwnEmojiPage
import dev.mycroblog.core.model.PickerEmoji
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.social.EmojiDirectory

/** The custom emoji the account made. */
@Composable
internal fun OwnEmojiScreen(model: AccountToolsViewModel, origin: String, up: () -> Unit) {
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    var asking by rememberSaveable { mutableStateOf(false) }
    // The emoji whose image the open form replaces, or null for a new emoji.
    var replacing by rememberSaveable { mutableStateOf<String?>(null) }
    val state by model.emojis.uiState.collectAsStateWithLifecycle()
    val request = stringResource(R.string.tools_request_emoji)
    SectionScreen(
        stringResource(R.string.tools_emojis),
        model.emojis,
        up,
        coveredBySheet = open != null,
        actions = {
            if (it.quota.left) {
                AddButton(request) {
                    replacing = null
                    asking = true
                }
            }
        },
    ) { page, _ ->
        item { Note(quotaText(page.quota)) }
        if (page.emojis.items.isEmpty()) item { ListItem { Text(stringResource(R.string.emoji_empty)) } }
        for (emoji in page.emojis.items) {
            item(key = emoji.id) {
                ListItem(
                    modifier = Modifier.clickable { open = emoji.id },
                    leadingContent = { EmojiImage(emoji.image, emoji.staticImage) },
                    supportingContent = {
                        val status = if (emoji.enabled) R.string.emoji_enabled else R.string.emoji_disabled
                        Text(listOf(stringResource(status), emoji.category).filter { it.isNotBlank() }.joinToString())
                    },
                ) { CodeText(emoji.shortcode) }
            }
        }
        item { BrowserRow(settingsPage(origin, "custom-emojis"), stringResource(R.string.tools_manage_web)) }
    }
    state.value?.emojis?.items?.firstOrNull { it.id == open }?.let { emoji ->
        EmojiSheet(model, emoji, state, replace = {
            replacing = emoji.id
            asking = true
        }) {
            open = null
            model.emojis.acknowledge()
        }
    }
    if (asking) {
        val emoji = state.value?.emojis?.items?.firstOrNull { it.id == replacing }
        EmojiRequestForm(
            model,
            emoji,
            replacing,
            state.saves[AccountToolsViewModel.NEW],
            onSubmit = { submission, image -> model.submitEmoji(submission, image.toString()) },
        ) {
            asking = false
            model.emojis.settle(AccountToolsViewModel.NEW)
        }
    }
}

@Composable
private fun quotaText(quota: EmojiQuota): String {
    val limit = quota.limit
    val used = if (limit == null) {
        pluralStringResource(R.plurals.emoji_used, quota.used, quota.used)
    } else {
        stringResource(R.string.emoji_used_of, quota.used, limit)
    }
    val pending = pluralStringResource(R.plurals.emoji_pending, quota.pending, quota.pending)
    val resets = stringResource(R.string.emoji_resets, readerDay(quota.resetsAt))
    return listOfNotNull(used, pending.takeIf { quota.pending > 0 }, resets.takeIf { limit != null })
        .joinToString("\n")
}

/** One of the account's emoji and what can be changed of it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EmojiSheet(
    model: AccountToolsViewModel,
    emoji: OwnEmoji,
    state: SectionState<OwnEmojiPage>,
    replace: () -> Unit,
    close: () -> Unit,
) {
    var editing by rememberSaveable { mutableStateOf<EmojiText?>(null) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    val sending = state.sending(emoji.id)
    ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            ListItem(leadingContent = { EmojiImage(emoji.image, emoji.staticImage, 56.dp) }) {
                CodeText(emoji.shortcode)
            }
            state.rejected?.let {
                Text(
                    failureMessage(it),
                    Modifier.padding(horizontal = 16.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    color = MaterialTheme.colorScheme.error,
                )
            }
            SwitchRow(stringResource(R.string.emoji_in_picker), emoji.inPicker, busy = sending) {
                model.showEmojiInPicker(emoji, it)
            }
            val none = stringResource(R.string.emoji_none)
            ValueRow(stringResource(R.string.emoji_category), emoji.category.ifBlank { none }, !sending) {
                editing = EmojiText.CATEGORY
            }
            ValueRow(
                stringResource(R.string.emoji_aliases),
                emoji.aliases.ifEmpty { listOf(none) }.joinToString(),
                !sending,
            ) { editing = EmojiText.ALIASES }
            ListItem(modifier = Modifier.clickable(!sending, onClick = replace)) {
                Text(stringResource(R.string.tools_replace_image))
            }
            ListItem(
                modifier = Modifier.clickable(!sending) { deleting = true },
                trailingContent = if (sending) ({ RowProgress() }) else null,
            ) { Text(stringResource(R.string.tools_delete), color = MaterialTheme.colorScheme.error) }
        }
    }
    editing?.let { text -> EmojiTextDialog(model, emoji, text, state.saves[emoji.id]) { editing = null } }
    if (deleting) {
        ConfirmDialog(
            title = stringResource(R.string.emoji_delete_ask, ":${emoji.shortcode}:".isolated()),
            confirm = stringResource(R.string.tools_delete),
            message = stringResource(R.string.emoji_delete_explain),
            destructive = true,
            onConfirm = {
                deleting = false
                model.deleteEmoji(emoji.id)
            },
            onDismiss = { deleting = false },
        )
    }
}

private enum class EmojiText { CATEGORY, ALIASES }

@Composable
private fun EmojiTextDialog(
    model: AccountToolsViewModel,
    emoji: OwnEmoji,
    text: EmojiText,
    save: Save?,
    close: () -> Unit,
) {
    val done = {
        close()
        model.emojis.settle(emoji.id)
    }
    when (text) {
        EmojiText.CATEGORY -> {
            val long = stringResource(R.string.emoji_category_long, MAX_CATEGORY)
            TextDialog(
                stringResource(R.string.emoji_category),
                stringResource(R.string.emoji_category),
                emoji.category,
                save,
                onSave = { model.changeEmoji(emoji.id, EmojiChange(category = it)) },
                onClose = done,
                allowBlank = true,
            ) { value -> if (value.codePointCount(0, value.length) > MAX_CATEGORY) long else null }
        }

        EmojiText.ALIASES -> {
            val wrong = stringResource(R.string.emoji_aliases_wrong, MAX_ALIASES)
            TextDialog(
                stringResource(R.string.emoji_aliases),
                stringResource(R.string.emoji_aliases),
                emoji.aliases.joinToString(" "),
                save,
                onSave = { model.changeEmoji(emoji.id, EmojiChange(aliases = aliasesOf(it))) },
                onClose = done,
                hint = stringResource(R.string.emoji_aliases_hint),
                allowBlank = true,
            ) { value ->
                val aliases = aliasesOf(value)
                if (aliases.size > MAX_ALIASES || !aliases.all(EmojiSubmission::isShortcode)) wrong else null
            }
        }
    }
}

/** The aliases in [text], which spaces or commas part. */
internal fun aliasesOf(text: String): List<String> =
    text.split(' ', ',', '、', '\u3000').map { it.trim(':') }.filter { it.isNotEmpty() }.distinct()

/** Asks the server's staff for a new emoji, or for a new image of [emoji], whose id is [replacing]. */
@Composable
private fun EmojiRequestForm(
    model: AccountToolsViewModel,
    emoji: OwnEmoji?,
    replacing: String?,
    save: Save?,
    onSubmit: (EmojiSubmission, Uri) -> Unit,
    onClose: () -> Unit,
) {
    var code by rememberSaveable { mutableStateOf("") }
    var image by rememberSaveable { mutableStateOf<Uri?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri?.scheme == "content") image = uri
    }
    LaunchedEffect(save) { if (save == Save.Done) onClose() }
    val limit by produceState<Long?>(null) { value = model.emojiImageLimit() }
    val tooLarge by produceState(false, image, limit) {
        value = false
        val file = image
        val bytes = limit
        if (file != null && bytes != null) value = model.isLarger(file.toString(), bytes)
    }
    val submission = EmojiSubmission(code.trim(), replacing)
    val sending = save == Save.Sending
    FormDialog(onClose) {
        FormScreen(
            title = stringResource(
                if (replacing ==
                    null
                ) {
                    R.string.tools_request_emoji
                } else {
                    R.string.tools_replace_image
                },
            ),
            confirm = stringResource(R.string.emoji_send),
            changed = code.isNotEmpty() || image != null,
            canConfirm = submission.valid && image != null && !tooLarge,
            onConfirm = { image?.let { onSubmit(submission, it) } },
            onClose = onClose,
            sending = sending,
            failure = (save as? Save.Failed)?.failure,
        ) {
            if (replacing == null) {
                OutlinedTextField(
                    code,
                    { code = it },
                    Modifier.fillMaxWidth(),
                    enabled = !sending,
                    textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr),
                    label = { Text(stringResource(R.string.emoji_shortcode)) },
                    prefix = { Text(":") },
                    suffix = { Text(":") },
                    supportingText = { Text(stringResource(R.string.emoji_shortcode_rule)) },
                    isError = code.isNotBlank() && !submission.valid,
                    singleLine = true,
                )
            } else if (emoji != null) {
                Text(stringResource(R.string.emoji_replaces, ":${emoji.shortcode}:".isolated()))
            }
            val picked = image
            if (picked != null) {
                Box(
                    Modifier.size(128.dp).clip(MaterialTheme.shapes.medium)
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    contentAlignment = Alignment.Center,
                ) {
                    MotionImage(
                        picked,
                        stringResource(R.string.emoji_preview),
                        Modifier.fillMaxSize().padding(8.dp),
                        contentScale = ContentScale.Fit,
                    )
                }
            }
            OutlinedButton(onClick = { picker.pick(emojiImageTypes) }, enabled = !sending) {
                Icon(Icons.Outlined.AddPhotoAlternate, null, Modifier.padding(end = 8.dp).size(18.dp))
                Text(stringResource(if (picked == null) R.string.emoji_pick else R.string.emoji_pick_other))
            }
            val size = limit?.let { Formatter.formatShortFileSize(LocalContext.current, it) }
            Text(
                when {
                    size == null -> stringResource(R.string.emoji_image_rule)
                    tooLarge -> stringResource(R.string.emoji_image_too_large, size)
                    else -> stringResource(R.string.emoji_image_rule_size, size)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (tooLarge) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** What the account asked for, and what the staff decided. */
@Composable
internal fun EmojiRequestsScreen(model: AccountToolsViewModel, origin: String, up: () -> Unit) {
    var withdrawing by rememberSaveable { mutableStateOf<String?>(null) }
    val state by model.requests.uiState.collectAsStateWithLifecycle()
    SectionScreen(stringResource(R.string.tools_emoji_requests), model.requests, up) { page, current ->
        if (page.items.isEmpty()) item { ListItem { Text(stringResource(R.string.emoji_requests_empty)) } }
        for (request in page.items) {
            item(key = request.id) {
                val withdraw = MenuAction(stringResource(R.string.tools_withdraw)) { withdrawing = request.id }
                ListItem(
                    leadingContent = { EmojiImage(request.image, request.staticImage) },
                    overlineContent = {
                        val kind = if (request.replaces) R.string.emoji_request_image else R.string.emoji_request_new
                        Text(stringResource(kind))
                    },
                    supportingContent = {
                        val label = stringResource(request.state.label)
                        Column {
                            Text(stringResource(R.string.emoji_request_status, label, readerDay(request.createdAt)))
                            request.reason?.let { Text(it) }
                        }
                    },
                    trailingContent = {
                        if (current.sending(request.id)) {
                            RowProgress()
                        } else if (request.state == EmojiRequestState.PENDING) {
                            OverflowMenu(listOf(withdraw))
                        }
                    },
                ) { CodeText(request.shortcode) }
            }
        }
        item { BrowserRow(settingsPage(origin, "custom-emojis"), stringResource(R.string.tools_manage_web)) }
    }
    state.value?.items?.firstOrNull { it.id == withdrawing }?.let { request ->
        ConfirmDialog(
            title = stringResource(R.string.emoji_withdraw_ask, ":${request.shortcode}:".isolated()),
            confirm = stringResource(R.string.tools_withdraw),
            onConfirm = {
                withdrawing = null
                model.withdraw(request.id)
            },
            onDismiss = { withdrawing = null },
        )
    }
}

/** Every custom emoji of the server. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EmojiDirectoryScreen(context: ReaderContext, up: () -> Unit) {
    var emoji by remember { mutableStateOf<PickerEmoji?>(null) }
    Scaffold(topBar = {
        TopAppBar(
            title = { Text(stringResource(R.string.tools_directory)) },
            navigationIcon = { NavigateUpButton(up) },
        )
    }) { padding ->
        EmojiDirectory(context, Modifier.fillMaxSize().padding(padding)) { emoji = it }
    }
    emoji?.let { item ->
        AlertDialog(
            onDismissRequest = { emoji = null },
            icon = { EmojiImage(item.image, item.staticImage, 64.dp) },
            title = { CodeText(item.code.trim(':')) },
            text = if (item.aliases.isEmpty()) {
                null
            } else {
                { Text(stringResource(R.string.emoji_also, item.aliases.joinToString())) }
            },
            confirmButton = { TextButton({ emoji = null }) { Text(stringResource(R.string.tools_done)) } },
        )
    }
}

@Composable
private fun EmojiImage(image: String?, still: String?, size: Dp = 40.dp) {
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        if (image != null) {
            MotionImage(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit, still = still ?: image)
        }
    }
}

/** The code of an emoji reads from left to right in every language. */
@Composable
private fun CodeText(shortcode: String) = HostText(":$shortcode:")

private val EmojiRequestState.label: Int
    @StringRes get() = when (this) {
        EmojiRequestState.PENDING -> R.string.emoji_state_pending
        EmojiRequestState.APPROVED -> R.string.emoji_state_approved
        EmojiRequestState.REJECTED -> R.string.emoji_state_rejected
        EmojiRequestState.WITHDRAWN -> R.string.emoji_state_withdrawn
        EmojiRequestState.LAPSED -> R.string.emoji_state_lapsed
        EmojiRequestState.UNKNOWN -> R.string.pref_unknown
    }

private const val MAX_CATEGORY = 64
private const val MAX_ALIASES = 10
