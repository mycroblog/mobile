package dev.mycroblog.feature.settings.impl

import android.content.Context
import androidx.core.net.toUri
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.mycroblog.core.model.AccountToolFailure
import dev.mycroblog.core.model.TimelineFailure
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The types of image a custom emoji can have. */
internal val emojiImageTypes = arrayOf("image/png", "image/gif", "image/webp")

/** Reads the images picked on this device for custom emoji. */
class EmojiImages @Inject constructor(@param:ApplicationContext private val context: Context) {
    class Image(val data: ByteArray, val mime: String)

    suspend fun read(uri: String): Image = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        try {
            val mime = resolver.getType(uri.toUri())
            if (mime !in emojiImageTypes) refuse()
            val data = resolver.openInputStream(uri.toUri())?.use { it.readAtMost(MAX_BYTES) } ?: refuse()
            if (data.isEmpty()) refuse()
            Image(data, checkNotNull(mime))
        } catch (_: IOException) {
            refuse()
        } catch (_: SecurityException) {
            // The app that offered the image took back the permission to read it.
            refuse()
        }
    }

    /** Everything this has, or null when that is more than [limit] bytes. */
    private fun InputStream.readAtMost(limit: Int): ByteArray? {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val count = read(buffer)
            if (count < 0) return output.toByteArray()
            if (output.size() + count > limit) return null
            output.write(buffer, 0, count)
        }
    }

    private fun refuse(): Nothing =
        throw AccountToolFailure(TimelineFailure.Problem(context.getString(R.string.emoji_image_unreadable)))

    private companion object {
        /** Far more than a server takes for an emoji: it says its own limit. */
        const val MAX_BYTES = 8 * 1024 * 1024
    }
}
