package dev.mycroblog.feature.timeline.impl

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.mycroblog.core.model.DraftFocus
import dev.mycroblog.core.model.DraftMedia
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class AttachmentKind { IMAGE, VIDEO, AUDIO }

/** A medium from this device has a MIME type, and one from the server the kind that the API names. */
internal val DraftMedia.kind: AttachmentKind
    get() = when {
        mimeType.startsWith("audio") -> AttachmentKind.AUDIO
        mimeType.startsWith("video") || mimeType == "gifv" -> AttachmentKind.VIDEO
        else -> AttachmentKind.IMAGE
    }

/** The focus that a tap or a drag to [position] in a picture of [size] means. Up is positive, as in the API. */
internal fun focusAt(position: Offset, size: IntSize): DraftFocus {
    if (size.width == 0 || size.height == 0) return DraftFocus()
    return DraftFocus(
        (position.x / size.width * 2.0 - 1.0).coerceIn(-1.0, 1.0),
        (1.0 - position.y / size.height * 2.0).coerceIn(-1.0, 1.0),
    )
}

/** What stands for an attachment: its picture, or for a video a frame of it with its length. */
private class Still(val model: Any?, val duration: Long? = null)

@Composable
private fun rememberStill(media: DraftMedia, file: File?): Still {
    val still by produceState(
        Still(
            if (media.kind ==
                AttachmentKind.IMAGE
            ) {
                file ?: media.preview
            } else {
                null
            },
        ),
        media.id,
    ) {
        if (media.kind == AttachmentKind.IMAGE) return@produceState
        value = if (file == null) Still(media.preview) else withContext(Dispatchers.IO) { readStill(file) }
    }
    return still
}

private fun readStill(file: File): Still = try {
    MediaMetadataRetriever().use { reader ->
        reader.setDataSource(file.path)
        val duration = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
        val frame: Bitmap? =
            reader.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, FRAME_SIZE, FRAME_SIZE)
        Still(frame, duration)
    }
} catch (_: Exception) {
    // The server decides whether it can play the file. Here it only has no picture.
    Still(null)
}

/** The attachments of a draft in their order. A tap opens one to describe, frame or move it. */
@Composable
internal fun Attachments(
    items: List<DraftMedia>,
    file: (DraftMedia) -> File?,
    describe: Boolean,
    enabled: Boolean,
    update: (List<DraftMedia>) -> Unit,
) {
    if (items.isEmpty()) return
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items.forEachIndexed { index, media ->
            AttachmentCard(
                media,
                attachmentName(media.kind, index),
                file(media),
                missing = describe && media.description.isBlank(),
                enabled = enabled,
                open = { opened = media.id },
                remove = { update(items - media) },
            )
        }
    }
    val index = items.indexOfFirst { it.id == opened }
    val media = items.getOrNull(index) ?: return
    AttachmentSheet(
        media,
        attachmentName(media.kind, index),
        file(media),
        update = { next -> update(items.toMutableList().also { it[index] = next }) },
        earlier = { update(items.moved(index, index - 1)) }.takeIf { index > 0 },
        later = { update(items.moved(index, index + 1)) }.takeIf { index < items.lastIndex },
        close = { opened = null },
    )
}

/** The picture of an attachment where it cannot be changed. */
@Composable
internal fun AttachmentThumbnail(media: DraftMedia, file: File?) {
    Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Picture(media, rememberStill(media, file), Modifier.fillMaxSize(), ContentScale.Crop)
    }
}

internal fun <T> List<T>.moved(from: Int, to: Int): List<T> = toMutableList().apply { add(to, removeAt(from)) }

@Composable
private fun attachmentName(kind: AttachmentKind, index: Int): String = stringResource(
    when (kind) {
        AttachmentKind.IMAGE -> R.string.attachment_photo
        AttachmentKind.VIDEO -> R.string.attachment_video
        AttachmentKind.AUDIO -> R.string.attachment_audio
    },
    index + 1,
)

@Composable
private fun AttachmentCard(
    media: DraftMedia,
    name: String,
    file: File?,
    missing: Boolean,
    enabled: Boolean,
    open: () -> Unit,
    remove: () -> Unit,
) {
    val still = rememberStill(media, file)
    Surface(
        Modifier.size(144.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Box(Modifier.clickable(enabled = enabled, onClick = open).semantics { contentDescription = name }) {
            Picture(media, still, Modifier.fillMaxSize(), ContentScale.Crop)
            if (media.kind != AttachmentKind.IMAGE) {
                Badge(Modifier.align(Alignment.Center), Icons.Filled.PlayArrow, still.duration)
            }
            Surface(
                Modifier.align(Alignment.BottomStart).fillMaxWidth(),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
            ) {
                Text(
                    media.description.ifBlank { stringResource(R.string.attachment_describe) },
                    Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (missing) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            FilledTonalIconButton(remove, Modifier.align(Alignment.TopEnd), enabled = enabled) {
                Icon(Icons.Outlined.Close, stringResource(R.string.attachment_remove, name))
            }
        }
    }
}

@Composable
private fun Badge(modifier: Modifier, icon: androidx.compose.ui.graphics.vector.ImageVector, duration: Long?) {
    Surface(modifier, shape = CircleShape, color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f)) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(20.dp))
            duration?.let {
                Text(DateUtils.formatElapsedTime(it / 1000), style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun Picture(
    media: DraftMedia,
    still: Still,
    modifier: Modifier,
    scale: ContentScale,
    onSize: (Float) -> Unit = {},
) {
    if (still.model == null) {
        Box(modifier, contentAlignment = Alignment.Center) {
            Icon(
                if (media.kind == AttachmentKind.AUDIO) Icons.Outlined.AudioFile else Icons.Outlined.Image,
                null,
                Modifier.size(40.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    val focus = media.focus ?: DraftFocus()
    AsyncImage(
        still.model,
        null,
        modifier,
        contentScale = scale,
        alignment = BiasAlignment(focus.x.toFloat(), -focus.y.toFloat()),
        onSuccess = { state ->
            val size = state.painter.intrinsicSize
            if (size.width > 0 && size.height > 0) onSize(size.width / size.height)
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AttachmentSheet(
    media: DraftMedia,
    name: String,
    file: File?,
    update: (DraftMedia) -> Unit,
    earlier: (() -> Unit)?,
    later: (() -> Unit)?,
    close: () -> Unit,
) {
    val still = rememberStill(media, file)
    ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                if (earlier != null || later != null) {
                    IconButton({ earlier?.invoke() }, enabled = earlier != null) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.attachment_earlier))
                    }
                    IconButton({ later?.invoke() }, enabled = later != null) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowForward, stringResource(R.string.attachment_later))
                    }
                }
            }
            if (still.model != null) FocusEditor(media, still) { update(media.copy(focus = it)) }
            OutlinedTextField(
                media.description,
                { if (it.points <= DESCRIPTION_LIMIT) update(media.copy(description = it)) },
                Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.compose_description)) },
                supportingText = {
                    Text(stringResource(R.string.compose_counter, media.description.points, DESCRIPTION_LIMIT))
                },
                minLines = 3,
            )
        }
    }
}

/** The whole picture with a mark on what matters in it, over the shape that a timeline cuts out around that mark. */
@Composable
private fun FocusEditor(media: DraftMedia, still: Still, choose: (DraftFocus) -> Unit) {
    var ratio by remember(media.id) { mutableStateOf<Float?>(null) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val focus = media.focus ?: DraftFocus()
    val move by rememberUpdatedState(choose)
    val label = stringResource(R.string.focus_label)
    val state = stringResource(
        R.string.focus_position,
        ((focus.x + 1) * 50).roundToInt(),
        ((1 - focus.y) * 50).roundToInt(),
    )
    fun step(x: Double, y: Double): Boolean {
        choose(DraftFocus((focus.x + x).coerceIn(-1.0, 1.0), (focus.y + y).coerceIn(-1.0, 1.0)))
        return true
    }
    val actions = listOf(
        CustomAccessibilityAction(stringResource(R.string.focus_left)) { step(-FOCUS_STEP, 0.0) },
        CustomAccessibilityAction(stringResource(R.string.focus_right)) { step(FOCUS_STEP, 0.0) },
        CustomAccessibilityAction(stringResource(R.string.focus_up)) { step(0.0, FOCUS_STEP) },
        CustomAccessibilityAction(stringResource(R.string.focus_down)) { step(0.0, -FOCUS_STEP) },
    )
    val aspect = ratio
    Box(
        Modifier.fillMaxWidth().heightIn(max = 320.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            (if (aspect == null) Modifier.fillMaxWidth() else Modifier.aspectRatio(aspect, aspect < 1f))
                .onSizeChanged { size = it }
                .semantics {
                    contentDescription = label
                    stateDescription = state
                    customActions = actions
                }
                .pointerInput(Unit) { detectTapGestures { move(focusAt(it, this.size)) } }
                .pointerInput(Unit) {
                    detectDragGestures { change, _ ->
                        change.consume()
                        move(focusAt(change.position, this.size))
                    }
                },
        ) {
            Picture(media, still, Modifier.fillMaxWidth(), ContentScale.Fit) { ratio = it }
            FocusMark(focus, size)
        }
    }
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Picture(
            media,
            still,
            Modifier.widthIn(max = 128.dp).aspectRatio(16f / 9f).clip(MaterialTheme.shapes.small),
            ContentScale.Crop,
        )
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.focus_hint), style = MaterialTheme.typography.bodySmall)
            TextButton({ choose(DraftFocus()) }, enabled = focus != DraftFocus()) {
                Text(stringResource(R.string.compose_center))
            }
        }
    }
}

@Composable
private fun FocusMark(focus: DraftFocus, size: IntSize) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Box(
        Modifier.offset {
            val half = (MARK_SIZE / 2).roundToPx()
            val x = ((focus.x + 1) / 2 * size.width).roundToInt() - half
            // The mark starts at the right edge in a right-to-left layout, and pictures do not turn around.
            IntOffset(if (rtl) size.width - x - 2 * half else x, ((1 - focus.y) / 2 * size.height).roundToInt() - half)
        }.size(MARK_SIZE).border(3.dp, Color.White, CircleShape).padding(3.dp)
            .border(2.dp, Color.Black, CircleShape).background(Color.White.copy(alpha = 0.3f), CircleShape),
    )
}

private val MARK_SIZE = 40.dp
private const val FOCUS_STEP = 0.1
private const val FRAME_SIZE = 1280
