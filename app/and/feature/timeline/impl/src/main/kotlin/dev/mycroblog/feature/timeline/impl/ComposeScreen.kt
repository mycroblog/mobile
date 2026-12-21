package dev.mycroblog.feature.timeline.impl

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.mycroblog.core.designsystem.NavigateUpButton
import dev.mycroblog.core.model.PostDraft
import dev.mycroblog.core.model.PostVisibility

@Composable
internal fun ComposeButton(reply: Boolean = false, onClick: () -> Unit) {
    FloatingActionButton(onClick = onClick) {
        Text(
            stringResource(if (reply) R.string.compose_reply else R.string.compose_new),
            Modifier.padding(horizontal = 16.dp),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ComposeRoute(viewModel: ComposeViewModel, onClose: () -> Unit, onDrafts: (() -> Unit)? = null) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        viewModel.attach(uris.map { it.toString() })
    }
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
                                else -> R.string.compose_new
                            },
                        ),
                    )
                },
                actions = {
                    Button(
                        onClick = { if (viewModel.remote) viewModel.saveRemote() else viewModel.send() },
                        enabled = enabled && (viewModel.remote || draft?.canSend() == true),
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
                    Text(viewModel.handle, style = MaterialTheme.typography.labelLarge)
                    if (draft.visibility == PostVisibility.DIRECT) Text(stringResource(R.string.compose_direct_hint))
                    viewModel.recipient?.let { Text(stringResource(R.string.compose_reply_to, it)) }
                    val article = draft.article != null
                    ExtraFields(viewModel, draft, enabled)
                    Editor(
                        draft,
                        viewModel.audiences.filter { !article || it != PostVisibility.DIRECT },
                        enabled,
                        viewModel.editingArticle,
                        viewModel::edit,
                    ) {
                        picker.launch(if (article) arrayOf("image/*") else arrayOf("image/*", "video/*", "audio/*"))
                    }
                    DraftControls(viewModel, draft, enabled, onDrafts)
                }
            }
        }
    }
}

@Composable
private fun Editor(
    draft: PostDraft,
    audiences: List<PostVisibility>,
    enabled: Boolean,
    editingArticle: Boolean,
    update: (PostDraft) -> Unit,
    addMedia: () -> Unit,
) {
    OutlinedTextField(
        value = draft.text,
        onValueChange = { update(draft.copy(text = it)) },
        label = { Text(stringResource(R.string.compose_body)) },
        minLines = 5,
        modifier = Modifier.fillMaxWidth(),
        enabled = enabled,
    )
    Audience(draft.visibility, audiences, enabled && !editingArticle) { update(draft.copy(visibility = it)) }
    if (draft.article == null) {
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
        value = draft.language,
        onValueChange = { if (it.length <= 35) update(draft.copy(language = it)) },
        label = { Text(stringResource(R.string.compose_language)) },
        supportingText = { Text(stringResource(R.string.compose_lang_hint)) },
        modifier = Modifier.fillMaxWidth(),
        enabled = enabled,
        singleLine = true,
    )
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
    }
    if (draft.media.isNotEmpty() || draft.article != null) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Text(stringResource(R.string.compose_sensitive))
            Switch(draft.sensitive, { update(draft.copy(sensitive = it)) }, enabled = enabled)
        }
    }
    if (draft.poll ==
        null
    ) {
        OutlinedButton(
            onClick = addMedia,
            enabled =
                enabled && draft.media.size < (if (draft.article == null) 4 else 1),
        ) {
            Text(stringResource(if (draft.article == null) R.string.compose_attach else R.string.drafts_cover))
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
    current: PostVisibility,
    audiences: List<PostVisibility>,
    enabled: Boolean,
    select: (PostVisibility) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Text(stringResource(R.string.compose_audience))
        Box {
            OutlinedButton(onClick = { expanded = true }, enabled = enabled) {
                Text(stringResource(current.label))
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
