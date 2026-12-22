package dev.mycroblog.core.data

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.mycroblog.core.model.MediaCopy
import dev.mycroblog.core.model.MediaFiles
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.utils.io.jvm.javaio.copyTo
import java.io.File
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Reads media from their server into the cache, and from there into MediaStore, which needs no permission for it. */
class MediaFileRepository @Inject constructor(
    private val engine: HttpClientEngine,
    @param:ApplicationContext private val context: Context,
) : MediaFiles {
    override suspend fun copy(url: String): MediaCopy = withContext(Dispatchers.IO) {
        val folder = File(context.cacheDir, FOLDER).apply { mkdirs() }
        // Another app may still be reading a file shared a moment ago.
        val old = System.currentTimeMillis() - KEPT_MILLIS
        folder.listFiles().orEmpty().filter { it.lastModified() < old }.forEach { it.delete() }
        client().use { client ->
            client.prepareGet(url).execute { response ->
                if (!response.status.isSuccess()) throw IOException("The media answered ${response.status.value}")
                val type = response.contentType()?.let { "${it.contentType}/${it.contentSubtype}" }
                    ?: "application/octet-stream"
                val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(type)
                val file = File.createTempFile("mycroblog-", if (extension == null) "" else ".$extension", folder)
                try {
                    file.outputStream().use { response.bodyAsChannel().copyTo(it) }
                } catch (e: Throwable) {
                    file.delete()
                    throw e
                }
                MediaCopy(file, type)
            }
        }
    }

    override suspend fun save(url: String): Unit = withContext(Dispatchers.IO) {
        val copy = copy(url)
        try {
            store(copy)
        } finally {
            copy.file.delete()
        }
    }

    private fun store(copy: MediaCopy) {
        val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
        val (collection, folder) = when (copy.mimeType.substringBefore('/')) {
            "image" -> MediaStore.Images.Media.getContentUri(volume) to Environment.DIRECTORY_PICTURES
            "video" -> MediaStore.Video.Media.getContentUri(volume) to Environment.DIRECTORY_MOVIES
            "audio" -> MediaStore.Audio.Media.getContentUri(volume) to Environment.DIRECTORY_MUSIC
            else -> MediaStore.Downloads.getContentUri(volume) to Environment.DIRECTORY_DOWNLOADS
        }
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, copy.file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, copy.mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: throw IOException("MediaStore gave no place for the file")
        try {
            val output = resolver.openOutputStream(uri) ?: throw IOException("MediaStore gave no file")
            output.use { out -> copy.file.inputStream().use { it.copyTo(out) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: IOException) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    private fun client() = HttpClient(engine) {
        install(HttpTimeout) {
            requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
            socketTimeoutMillis = 30_000
        }
    }

    private companion object {
        /** The folder of the cache that the app's FileProvider shares (capture_paths.xml). */
        const val FOLDER = "shared-media"
        const val KEPT_MILLIS = 24 * 60 * 60 * 1000L
    }
}
