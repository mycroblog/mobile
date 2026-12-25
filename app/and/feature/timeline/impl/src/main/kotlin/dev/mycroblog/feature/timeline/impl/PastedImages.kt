package dev.mycroblog.feature.timeline.impl

import android.content.ClipData
import android.content.ContentResolver
import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.content.ReceiveContentListener
import androidx.compose.foundation.content.TransferableContent
import androidx.compose.foundation.content.consume
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext

/**
 * Takes the images out of what is pasted into a text field or sent by the keyboard, and leaves the rest to the field.
 * [paste] gets their URIs and the content, which it must hold while it reads them: the grant of a keyboard ends when
 * the content is garbage collected.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun rememberImageReceiver(paste: (images: List<String>, grant: Any) -> Unit): ReceiveContentListener {
    val resolver = LocalContext.current.contentResolver
    val current by rememberUpdatedState(paste)
    return remember(resolver) {
        ReceiveContentListener { content ->
            if (content.source == TransferableContent.Source.DragAndDrop || content.clipEntry.clipData.holdsText()) {
                return@ReceiveContentListener content
            }
            val images = mutableListOf<String>()
            val rest = content.consume { item ->
                val image = item.image(resolver::getType)
                if (image != null) images += image.toString()
                image != null
            }
            if (images.isNotEmpty()) current(images, content)
            rest
        }
    }
}

/** Whether any item is text. It is then pasted as text, without the images of it that come along. */
internal fun ClipData.holdsText(): Boolean = (0 until itemCount).any { !getItemAt(it).text.isNullOrEmpty() }

/** The image that this item is, by the [type] its provider gives, or null when it is something else. */
internal fun ClipData.Item.image(type: (Uri) -> String?): Uri? {
    val image = uri?.takeIf { it.scheme == ContentResolver.SCHEME_CONTENT } ?: return null
    val mime = try {
        type(image)
    } catch (_: Exception) {
        // The provider is another app's, and what it throws reaches this one.
        null
    }
    return image.takeIf { mime?.startsWith("image/") == true }
}
