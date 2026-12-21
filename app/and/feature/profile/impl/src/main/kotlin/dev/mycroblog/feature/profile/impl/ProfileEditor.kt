package dev.mycroblog.feature.profile.impl

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.mycroblog.core.designsystem.MotionImage
import dev.mycroblog.core.model.ProfileDraft
import dev.mycroblog.core.model.ProfileFieldInput
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialProfile
import dev.mycroblog.core.model.profileMimeType
import dev.mycroblog.core.social.SocialError
import dev.mycroblog.core.social.SocialViewModel
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class Changes(val original: ProfileDraft) {
    var draft by mutableStateOf(original)
    var avatar by mutableStateOf<ByteArray?>(null)
    var header by mutableStateOf<ByteArray?>(null)
    var submitted by mutableStateOf(false)
    var headerSelected by mutableStateOf(false)
    var decoding by mutableStateOf(false)
    var failed by mutableStateOf(false)
    val dirty get() = draft != original || avatar != null || header != null

    fun replace(index: Int, field: ProfileFieldInput) {
        draft = draft.copy(fields = draft.fields.toMutableList().apply { set(index, field) })
    }
}

// Photos are intentionally kept out of saved instance state.
private class ProfileEditor : ViewModel() {
    var changes: Changes? = null

    fun select(resolver: ContentResolver, uri: Uri) {
        val target = changes ?: return
        val header = target.headerSelected
        target.failed = false
        target.decoding = true
        viewModelScope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) { crop(resolver, uri, if (header) 3 else 1) }
                if (header) target.header = bytes else target.avatar = bytes
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                target.failed = true
            } finally {
                target.decoding = false
            }
        }
    }
}

private fun crop(resolver: ContentResolver, uri: Uri, ratio: Int): ByteArray {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT)
    resolver.openInputStream(uri)?.buffered()?.use { input ->
        val prefix = ByteArray(6)
        if (input.read(prefix) == prefix.size && prefix.profileMimeType() == "image/gif") {
            val output = ByteArrayOutputStream()
            output.write(prefix)
            val buffer = ByteArray(8192)
            while (true) {
                val length = input.read(buffer)
                if (length < 0) break
                require(output.size() + length <= 32 * 1024 * 1024)
                output.write(buffer, 0, length)
            }
            return output.toByteArray()
        }
    }
    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
        val w = info.size.width
        val h = info.size.height
        require(w > 0 && h > 0 && w.toLong() * h <= 150_000_000)
        val divisor = maxOf(w, h, 2048)
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetSize(maxOf(1, w * 2048 / divisor), maxOf(1, h * 2048 / divisor))
    }
    val h = minOf(bitmap.height, bitmap.width / ratio)
    val w = h * ratio
    val cropped = Bitmap.createBitmap(bitmap, (bitmap.width - w) / 2, (bitmap.height - h) / 2, w, h)
    val output = ByteArrayOutputStream()
    check(cropped.compress(Bitmap.CompressFormat.JPEG, 90, output))
    return output.toByteArray()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditProfile(
    profile: SocialProfile,
    context: ReaderContext,
    model: SocialViewModel,
    feed: SocialFeed,
    close: () -> Unit,
) {
    val editor = viewModel<ProfileEditor>(key = context.key) { ProfileEditor() }
    val form = editor.changes ?: Changes(checkNotNull(profile.editor)).also { editor.changes = it }
    val busy = model.writing || form.decoding
    val resolver = LocalContext.current.contentResolver
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) editor.select(resolver, uri)
    }
    var discard by rememberSaveable { mutableStateOf(false) }
    fun finish() {
        editor.changes = null
        close()
    }
    fun cancel() {
        if (!busy) {
            if (form.dirty) discard = true else finish()
        }
    }
    LaunchedEffect(form.submitted, model.writing) {
        if (form.submitted && !model.writing) {
            if (model.writeFailure == null) finish() else form.submitted = false
        }
    }
    Dialog(onDismissRequest = ::cancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            modifier = Modifier.fillMaxSize().imePadding(),
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(R.string.profile_edit), maxLines = 1) },
                    navigationIcon = {
                        IconButton(onClick = ::cancel, enabled = !busy) {
                            Icon(Icons.Filled.Close, stringResource(android.R.string.cancel))
                        }
                    },
                    actions = {
                        TextButton(
                            enabled = !busy && form.dirty && form.draft.valid,
                            onClick = {
                                form.submitted = true
                                model.update(context, feed, form.original, form.draft, form.avatar, form.header)
                            },
                        ) { Text(stringResource(R.string.profile_save)) }
                    },
                )
            },
        ) { padding ->
            Column(Modifier.padding(padding)) {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                SocialError(model.writeFailure)
                if (form.failed) {
                    Text(
                        stringResource(R.string.profile_image_error),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Box(Modifier.fillMaxWidth()) {
                        for (header in listOf(true, false)) {
                            val bytes = if (header) form.header else form.avatar
                            val url = if (header) profile.details.header else profile.account.avatar
                            val modifier = if (header) {
                                Modifier.padding(bottom = 44.dp).fillMaxWidth().aspectRatio(3f)
                            } else {
                                Modifier.align(Alignment.BottomStart).padding(start = 16.dp)
                                    .background(MaterialTheme.colorScheme.surface, CircleShape)
                                    .padding(4.dp).size(88.dp).clip(CircleShape)
                            }
                            EditablePhoto(header, bytes, url, modifier, busy, { change ->
                                if (header) form.header = change else form.avatar = change
                            }) {
                                form.headerSelected = header
                                picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            }
                        }
                    }
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        profile.account.handle?.let {
                            Text(
                                it,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        ProfileForm(form, busy)
                    }
                }
            }
        }
    }
    if (discard) {
        AlertDialog(
            onDismissRequest = { discard = false },
            title = { Text(stringResource(R.string.profile_discard)) },
            confirmButton = { TextButton(onClick = ::finish) { Text(stringResource(R.string.profile_drop)) } },
            dismissButton = {
                TextButton(onClick = { discard = false }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun EditablePhoto(
    header: Boolean,
    bytes: ByteArray?,
    url: String?,
    modifier: Modifier,
    busy: Boolean,
    change: (ByteArray?) -> Unit,
    choose: () -> Unit,
) {
    val label = stringResource(if (header) R.string.profile_header else R.string.profile_avatar)
    var menu by rememberSaveable(header) { mutableStateOf(false) }
    Box(
        modifier.background(MaterialTheme.colorScheme.surfaceVariant).clickable(enabled = !busy, onClickLabel = label) {
            menu = true
        },
    ) {
        if (bytes == null || bytes.isNotEmpty()) {
            MotionImage(bytes ?: url, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        }
        Box(
            Modifier.align(
                Alignment.Center,
            ).background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.54f), CircleShape)
                .padding(10.dp),
        ) {
            Icon(Icons.Outlined.PhotoCamera, label, tint = androidx.compose.ui.graphics.Color.White)
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text(stringResource(R.string.profile_change_photo, label)) }, onClick = {
                    menu = false
                    choose()
                })
                if (bytes != null) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.profile_undo_photo)) }, onClick = {
                        menu = false
                        change(null)
                    })
                }
                if (url != null && bytes == null) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.profile_remove, label)) }, onClick = {
                        menu = false
                        change(byteArrayOf())
                    })
                }
            }
        }
    }
}

@Composable
private fun ProfileForm(form: Changes, busy: Boolean) {
    androidx.compose.runtime.CompositionLocalProvider(LocalEditing provides !busy) { ProfileInputs(form) }
}

private val LocalEditing = androidx.compose.runtime.compositionLocalOf { true }

@Composable
private fun ProfileInputs(form: Changes) {
    val draft = form.draft
    Field(R.string.profile_name, draft.name, 30) { form.draft = form.draft.copy(name = it) }
    Field(R.string.profile_bio, draft.bio, 500, false) { form.draft = form.draft.copy(bio = it) }
    Text(stringResource(R.string.profile_fields), style = MaterialTheme.typography.titleMedium)
    draft.fields.forEachIndexed { index, field ->
        Field(R.string.profile_field_name, field.name, 255) { form.replace(index, field.copy(name = it)) }
        Field(R.string.profile_field_value, field.value, 255) { form.replace(index, field.copy(value = it)) }
        TextButton(enabled = LocalEditing.current, onClick = {
            form.draft = draft.copy(fields = draft.fields.filterIndexed { i, _ -> i != index })
        }) { Text(stringResource(R.string.profile_remove_field)) }
    }
    if (draft.fields.size < 4) {
        TextButton(enabled = LocalEditing.current, onClick = {
            form.draft = draft.copy(fields = draft.fields + ProfileFieldInput())
        }) { Text(stringResource(R.string.profile_add_field)) }
    }
    Expandable(R.string.profile_discovery) {
        Option(R.string.profile_private, draft.locked) { form.draft = draft.copy(locked = it) }
        Option(R.string.profile_automated, draft.bot) { form.draft = draft.copy(bot = it) }
        Option(R.string.profile_discoverable, draft.discoverable) { form.draft = draft.copy(discoverable = it) }
        Option(R.string.profile_indexable, draft.indexable) { form.draft = draft.copy(indexable = it) }
        if (draft.aiPolicy == "deny") {
            Text(stringResource(R.string.profile_server_ai))
        } else {
            if (draft.aiPolicy == "deny_training") Text(stringResource(R.string.profile_server_training))
            Option(R.string.profile_ai, draft.aiOptOut) { form.draft = draft.copy(aiOptOut = it) }
        }
        Option(R.string.profile_feed, draft.feed ?: draft.indexable) { form.draft = draft.copy(feed = it) }
        if (draft.feed == null) Text(stringResource(R.string.profile_inherited))
        Text(stringResource(R.string.profile_follows))
        FlowRow {
            val options = mapOf(
                "public" to R.string.profile_public,
                "followers" to R.string.profile_followers,
                "private" to R.string.profile_only_me,
            )
            for ((value, label) in options) {
                FilterChip(draft.follows == value, {
                    form.draft = draft.copy(follows = value)
                }, { Text(stringResource(label)) }, enabled = LocalEditing.current)
            }
        }
    }
    Expandable(R.string.profile_author_credit, draft.websites.size > 100) {
        Text(stringResource(R.string.profile_domain_help), style = MaterialTheme.typography.bodySmall)
        Field(R.string.profile_domains, draft.domains, 100, false, draft.websites.size) {
            form.draft = form.draft.copy(domains = it)
        }
    }
}

@Composable
private fun Expandable(title: Int, invalid: Boolean = false, content: @Composable () -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clickable { open = !open }.padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(title),
            Modifier.weight(1f),
            style = MaterialTheme.typography.titleMedium,
            color = if (invalid) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        )
        Icon(if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null)
    }
    if (open) content()
}

@Composable
private fun Field(
    label: Int,
    value: String,
    limit: Int,
    singleLine: Boolean = true,
    count: Int = value.codePointCount(0, value.length),
    change: (String) -> Unit,
) {
    OutlinedTextField(
        value,
        change,
        Modifier.fillMaxWidth(),
        label = { Text(stringResource(label)) },
        supportingText = { Text(stringResource(R.string.profile_count, count, limit)) },
        isError = count > limit,
        singleLine = singleLine,
        minLines = if (singleLine) 1 else 3,
        enabled = LocalEditing.current,
    )
}

@Composable
private fun Option(label: Int, selected: Boolean, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(
            selected,
            enabled = LocalEditing.current,
            role = Role.Switch,
            onValueChange = change,
        ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(label), Modifier.weight(1f))
        Switch(selected, onCheckedChange = null)
    }
}
