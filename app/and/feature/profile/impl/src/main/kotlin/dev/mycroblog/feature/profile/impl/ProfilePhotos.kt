package dev.mycroblog.feature.profile.impl

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.mycroblog.core.model.profileMimeType
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.time.Duration.Companion.days
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The photos picked for a profile and not sent yet. The right to read what was picked ends with the process, so that
 * each is copied to a file of [directory], whose name the state of the screen keeps.
 */
internal class ProfilePhotos(
    private val saved: SavedStateHandle,
    private val directory: File,
    private val files: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val photos = mutableStateMapOf<String, ByteArray>()

    /** The new photo; null leaves the one there is, and an empty one removes it. */
    val avatar: ByteArray? get() = photos[AVATAR]
    val header: ByteArray? get() = photos[HEADER]
    var decoding by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set

    init {
        load { restore() }
    }

    private suspend fun restore() {
        for (kind in listOf(AVATAR, HEADER)) {
            val name = saved.get<String>(kind) ?: continue
            photos[kind] =
                if (name == REMOVED) byteArrayOf() else withContext(files) { File(directory, name).readBytes() }
        }
        withContext(files) {
            // Those of a screen that never came back.
            val old = System.currentTimeMillis() - 7.days.inWholeMilliseconds
            directory.listFiles().orEmpty().filter { it.lastModified() < old }.forEach { it.delete() }
        }
    }

    fun select(resolver: ContentResolver, uri: Uri, isHeader: Boolean) = load {
        val name = UUID.randomUUID().toString()
        val bytes = withContext(files) {
            crop(resolver, uri, if (isHeader) 3 else 1).also {
                if (!directory.isDirectory && !directory.mkdirs()) throw IOException("No place for the photo")
                File(directory, name).writeBytes(it)
            }
        }
        set(isHeader, name, bytes)
    }

    fun remove(isHeader: Boolean) = set(isHeader, REMOVED, byteArrayOf())

    /** Leaves the photo that the profile has. */
    fun undo(isHeader: Boolean) = set(isHeader, null, null)

    fun forget() {
        undo(true)
        undo(false)
        failed = false
    }

    override fun onCleared() = forget()

    private fun set(isHeader: Boolean, name: String?, bytes: ByteArray?) {
        val kind = if (isHeader) HEADER else AVATAR
        saved.get<String>(kind)?.takeIf { it != REMOVED }?.let { File(directory, it).delete() }
        saved[kind] = name
        if (bytes == null) photos -= kind else photos[kind] = bytes
    }

    private fun load(block: suspend () -> Unit) {
        failed = false
        decoding = true
        viewModelScope.launch {
            try {
                block()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                failed = true
            } finally {
                decoding = false
            }
        }
    }

    private companion object {
        const val AVATAR = "avatar"
        const val HEADER = "header"
        const val REMOVED = ""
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
