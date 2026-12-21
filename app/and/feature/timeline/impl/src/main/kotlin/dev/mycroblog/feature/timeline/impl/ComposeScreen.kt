package dev.mycroblog.feature.timeline.impl

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.mycroblog.core.designsystem.NavigateUpButton
import dev.mycroblog.core.model.DraftFocus
import dev.mycroblog.core.model.PostDraft
import dev.mycroblog.core.model.PostVisibility

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ComposeRoute(viewModel: ComposeViewModel, onClose: () -> Unit, onDrafts: (() -> Unit)? = null) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        viewModel.attach(uris.map { it.toString() })
    }
    val takePhoto = rememberPhotoCapture(viewModel)
    BackHandler { viewModel.close() }
    LaunchedEffect(viewModel.closed) { if (viewModel.closed) onClose() }
    val draft = viewModel.draft
    val enabled = !viewModel.busy && !viewModel.closed
    Scaffold(
        modifier = Modifier.imePadding(),
        topBar = {
            TopAppBar(
                navigationIcon = { NavigateUpButton(onClick = viewModel::close) },
                title = {
                    Text(
                        stringResource(
                            when {
                                viewModel.direct -> R.string.compose_direct_title
                                viewModel.replying -> R.string.compose_reply
                                draft?.quotedStatusId != null -> R.string.compose_quote_title
                                else -> R.string.compose_new
                            },
                        ),
                    )
                },
                actions = {
                    Button(
                        onClick = { if (viewModel.remote) viewModel.saveRemote() else viewModel.send() },
                        enabled =
                            enabled && !viewModel.conflict && draft != null &&
                                (if (viewModel.remote) draft.validQuote else viewModel.valid(draft)),
                    ) {
                        Text(
                            stringResource(
                                if (viewModel.remote ||
                                    viewModel.editingArticle
                                ) {
                                    R.string.drafts_save
                                } else {
                                    R.string.compose_send
                                },
                            ),
                        )
                    }
                },
            )
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 640.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (viewModel.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                viewModel.error?.let {
                    Text(stringResource(it), color = MaterialTheme.colorScheme.error)
                    if (draft == null) {
                        TextButton(onClick = viewModel::load) { Text(stringResource(R.string.compose_retry)) }
                    }
                }
                if (draft != null) {
                    val article = draft.article != null
                    var options by rememberSaveable { mutableStateOf(false) }
                    val expanded = options || viewModel.conflict || article || draft.poll != null || viewModel.remote
                    val audiences = viewModel.audiences.filter { !article || it != PostVisibility.DIRECT }
                    Audience(
                        viewModel.handle,
                        draft.visibility,
                        audiences,
                        enabled && !viewModel.editingArticle &&
                            (audiences.size > 1 || draft.visibility !in audiences) && audiences.isNotEmpty(),
                    ) { viewModel.edit(draft.copy(visibility = it)) }
                    if (draft.visibility == PostVisibility.DIRECT) Text(stringResource(R.string.compose_direct_hint))
                    viewModel.recipient?.let { Text(stringResource(R.string.compose_reply_to, it)) }
                    if (article) ExtraFields(viewModel, draft, enabled)
                    if (viewModel.needsApproval) Text(stringResource(R.string.compose_approval))
                    if (draft.missingTarget) Text(stringResource(R.string.compose_missing_target))
                    if (viewModel.direct && !viewModel.replying) Recipients(viewModel, draft, enabled)
                    Editor(
                        viewModel.context,
                        draft,
                        enabled = enabled,
                        focus = !viewModel.direct || viewModel.replying,
                        options = expanded,
                        toggleOptions = if (!article && draft.poll == null && !viewModel.remote &&
                            !viewModel.conflict
                        ) {
                            { options = !options }
                        } else {
                            null
                        },
                        update = viewModel::edit,
                        takePhoto = takePhoto,
                        remaining = viewModel.defaults.remaining(draft),
                    ) {
                        picker.launch(if (article) arrayOf("image/*") else arrayOf("image/*", "video/*", "audio/*"))
                    }
                    QuoteDraftPreview(viewModel, draft, enabled)
                    if (viewModel.autoSaved) Text(stringResource(R.string.compose_autosaved))
                    if (viewModel.defaults.requiresAlt(draft)) {
                        Text(stringResource(R.string.compose_alt_required), color = MaterialTheme.colorScheme.error)
                    }
                    if (expanded) {
                        if (!article) ExtraFields(viewModel, draft, enabled)
                        DraftControls(viewModel, draft, enabled, onDrafts)
                    }
                }
            }
        }
    }
}

@Composable
private fun Editor(
    reader: dev.mycroblog.core.model.ReaderContext,
    draft: PostDraft,
    enabled: Boolean,
    focus: Boolean,
    options: Boolean,
    toggleOptions: (() -> Unit)?,
    takePhoto: () -> Unit,
    remaining: Int?,
    update: (PostDraft) -> Unit,
    addMedia: () -> Unit,
) {
    var field by remember {
        mutableStateOf(
            androidx.compose.ui.text.input.TextFieldValue(
                draft.text,
                androidx.compose.ui.text.TextRange(draft.text.length),
            ),
        )
    }
    val body = if (draft.text == field.text) {
        field
    } else {
        field.copy(
            text = draft.text,
            selection = androidx.compose.ui.text.TextRange(draft.text.length),
        )
    }
    var warning by rememberSaveable { mutableStateOf(false) }
    val showWarning = warning || draft.spoilerText.isNotEmpty()
    val requester = remember { FocusRequester() }
    var focused by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(enabled, focus) {
        if (enabled && focus && !focused) {
            requester.requestFocus()
            focused = true
        }
    }
    if (showWarning && draft.article == null) {
        OutlinedTextField(
            value = draft.spoilerText,
            onValueChange = { update(draft.copy(spoilerText = it)) },
            label = { Text(stringResource(R.string.compose_warning)) },
            modifier = Modifier.fillMaxWidth(),
            enabled = enabled,
            singleLine = true,
        )
    }
    OutlinedTextField(
        value = body,
        onValueChange = {
            field = it
            if (it.text != draft.text) update(draft.copy(text = it.text))
        },
        label = { Text(stringResource(R.string.compose_body)) },
        minLines = 3,
        maxLines = 9,
        supportingText = remaining?.let { { Text(stringResource(R.string.compose_remaining, it)) } },
        isError = remaining != null && remaining < 0,
        modifier = Modifier.fillMaxWidth().focusRequester(requester),
        enabled = enabled,
    )
    FlowRow(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.Center) {
        if (draft.poll == null) {
            val attach = enabled && draft.media.size < (if (draft.article == null) 4 else 1)
            IconButton(onClick = addMedia, enabled = attach) {
                Icon(
                    Icons.Outlined.AddPhotoAlternate,
                    stringResource(if (draft.article == null) R.string.compose_attach else R.string.drafts_cover),
                )
            }
            PhotoButton(attach, takePhoto)
        }
        EmojiPicker(reader, enabled) { emoji ->
            val position = body.selection.min
            val value = body.text.replaceRange(position, body.selection.max, emoji)
            field =
                androidx.compose.ui.text.input.TextFieldValue(
                    value,
                    androidx.compose.ui.text.TextRange(position + emoji.length),
                )
            update(draft.copy(text = value))
        }
        if (draft.article == null) {
            IconToggleButton(
                checked = showWarning,
                enabled = enabled && draft.spoilerText.isEmpty(),
                onCheckedChange = { warning = it },
            ) { Icon(Icons.Outlined.VisibilityOff, stringResource(R.string.compose_warning)) }
        }
        if (toggleOptions != null) {
            IconToggleButton(checked = options, enabled = enabled, onCheckedChange = { toggleOptions() }) {
                Icon(Icons.Outlined.Tune, stringResource(R.string.compose_options))
            }
        }
    }
    if (options) {
        OutlinedTextField(
            value = draft.language,
            onValueChange = { if (it.length <= 35) update(draft.copy(language = it)) },
            label = { Text(stringResource(R.string.compose_language)) },
            supportingText = { Text(stringResource(R.string.compose_lang_hint)) },
            modifier = Modifier.fillMaxWidth(),
            enabled = enabled,
            singleLine = true,
        )
    }
    draft.media.forEachIndexed { index, media ->
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Text(stringResource(R.string.compose_file, index + 1, media.mimeType))
            TextButton(
                onClick = {
                    val remaining = draft.media - media
                    update(draft.copy(media = remaining, sensitive = draft.sensitive && remaining.isNotEmpty()))
                },
                enabled = enabled,
            ) {
                Text(stringResource(R.string.compose_remove))
            }
        }
        OutlinedTextField(
            value = media.description,
            onValueChange = { text ->
                if (text.length <= 1500) {
                    val items = draft.media.toMutableList()
                    items[index] = media.copy(description = text)
                    update(draft.copy(media = items))
                }
            },
            label = { Text(stringResource(R.string.compose_description)) },
            modifier = Modifier.fillMaxWidth(),
            enabled = enabled,
        )
        if (media.mimeType.startsWith("image") || media.mimeType.startsWith("video")) {
            val point = media.focus ?: DraftFocus()
            fun move(value: DraftFocus) {
                val items = draft.media.toMutableList()
                items[index] = media.copy(focus = value)
                update(draft.copy(media = items))
            }
            Text(stringResource(R.string.compose_horizontal))
            Slider(
                value = point.x.toFloat(),
                onValueChange = { move(point.copy(x = it.toDouble())) },
                enabled = enabled,
                valueRange = -1f..1f,
            )
            Text(stringResource(R.string.compose_vertical))
            Slider(
                value = point.y.toFloat(),
                onValueChange = { move(point.copy(y = it.toDouble())) },
                enabled = enabled,
                valueRange = -1f..1f,
            )
            TextButton(enabled = enabled, onClick = { move(DraftFocus()) }) {
                Text(stringResource(R.string.compose_center))
            }
        }
    }
    if (draft.media.isNotEmpty() || draft.article != null) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Text(stringResource(R.string.compose_sensitive))
            Switch(draft.sensitive, { update(draft.copy(sensitive = it)) }, enabled = enabled)
        }
    }
}

private val PostVisibility.label: Int
    get() = when (this) {
        PostVisibility.PUBLIC -> R.string.compose_public
        PostVisibility.LOCAL -> R.string.compose_local
        PostVisibility.UNLISTED -> R.string.compose_unlisted
        PostVisibility.PRIVATE -> R.string.compose_private
        PostVisibility.DIRECT -> R.string.compose_direct
    }

@Composable
private fun Audience(
    handle: String,
    current: PostVisibility,
    audiences: List<PostVisibility>,
    enabled: Boolean,
    select: (PostVisibility) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Text(
            handle,
            Modifier.weight(1f),
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        )
        Box {
            OutlinedButton(onClick = { expanded = true }, enabled = enabled) {
                Text(stringResource(R.string.compose_audience) + " · " + stringResource(current.label))
            }
            DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                audiences.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(stringResource(option.label)) },
                        onClick = {
                            expanded = false
                            select(option)
                        },
                    )
                }
            }
        }
    }
}
