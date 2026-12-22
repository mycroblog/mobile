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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSerializable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.mycroblog.core.designsystem.FormDialog
import dev.mycroblog.core.designsystem.FormScreen
import dev.mycroblog.core.designsystem.HandleText
import dev.mycroblog.core.designsystem.MotionImage
import dev.mycroblog.core.model.ProfileDraft
import dev.mycroblog.core.model.ProfileFieldInput
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialProfile
import dev.mycroblog.core.model.profileMimeType
import dev.mycroblog.core.social.SocialViewModel
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The entered text and choices, which outlive the process, and the photos, which only outlive a rotation. */
private class Changes(
    val original: ProfileDraft,
    entered: MutableState<ProfileDraft>,
    private val photos: ProfilePhotos,
) {
    var draft by entered
    var avatar by photos::avatar
    var header by photos::header
    val dirty get() = draft != original || avatar != null || header != null

    fun replace(index: Int, field: ProfileFieldInput) {
        draft = draft.copy(fields = draft.fields.toMutableList().apply { set(index, field) })
    }
}

private class ProfilePhotos : ViewModel() {
    var avatar by mutableStateOf<ByteArray?>(null)
    var header by mutableStateOf<ByteArray?>(null)
    var decoding by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set

    fun select(resolver: ContentResolver, uri: Uri, isHeader: Boolean) {
        failed = false
        decoding = true
        viewModelScope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) { crop(resolver, uri, if (isHeader) 3 else 1) }
                if (isHeader) header = bytes else avatar = bytes
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                failed = true
            } finally {
                decoding = false
            }
        }
    }

    fun forget() {
        avatar = null
        header = null
        failed = false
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

@Composable
internal fun EditProfile(profile: SocialProfile, context: ReaderContext, model: SocialViewModel, close: () -> Unit) {
    val photos = viewModel<ProfilePhotos>(key = context.key) { ProfilePhotos() }
    val shown = checkNotNull(profile.editor)
    // What the reader changed is told from what the profile was when they opened it, also after a restart.
    val original = rememberSerializable(serializer = ProfileDraft.serializer()) { shown }
    val entered = rememberSerializable(stateSerializer = ProfileDraft.serializer()) { mutableStateOf(original) }
    val changes = remember(photos, original) { Changes(original, entered, photos) }
    val form = rememberForm(model, "profile") {
        photos.forget()
        close()
    }
    val busy = form.sending || photos.decoding
    val resolver = LocalContext.current.contentResolver
    var pickingHeader by rememberSaveable { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) photos.select(resolver, uri, pickingHeader)
    }
    FormDialog(form.close) {
        FormScreen(
            title = stringResource(R.string.profile_edit),
            confirm = stringResource(R.string.profile_save),
            changed = changes.dirty,
            canConfirm = !busy && !model.writing && changes.dirty && changes.draft.valid,
            onConfirm = {
                model.update(context, original, changes.draft, changes.avatar, changes.header, form.name)
            },
            onClose = form.close,
            sending = form.sending,
            failure = form.failure,
        ) {
            if (photos.decoding) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (photos.failed) {
                Text(stringResource(R.string.profile_image_error), color = MaterialTheme.colorScheme.error)
            }
            Box(Modifier.fillMaxWidth()) {
                for (header in listOf(true, false)) {
                    val bytes = if (header) changes.header else changes.avatar
                    val url = if (header) profile.details.header else profile.account.avatar
                    val modifier = if (header) {
                        Modifier.padding(bottom = 44.dp).fillMaxWidth().aspectRatio(3f)
                            .clip(MaterialTheme.shapes.medium)
                    } else {
                        Modifier.align(Alignment.BottomStart).padding(start = 16.dp)
                            .background(MaterialTheme.colorScheme.surface, CircleShape)
                            .padding(4.dp).size(88.dp).clip(CircleShape)
                    }
                    EditablePhoto(header, bytes, url, modifier, busy, { change ->
                        if (header) changes.header = change else changes.avatar = change
                    }) {
                        pickingHeader = header
                        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    }
                }
            }
            profile.account.handle?.let { HandleText(it) }
            ProfileForm(changes, busy)
        }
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
        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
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
