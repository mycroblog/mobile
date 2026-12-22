package dev.mycroblog.core.data

import dev.mycroblog.core.data.store.OutboxDatabase
import dev.mycroblog.core.model.DraftMedia
import dev.mycroblog.core.model.PostDraft
import java.io.File
import java.io.InputStream
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** WorkManager gets the row id only. No credentials, draft text or attachment bytes are work inputs. */
fun interface PostScheduler {
    suspend fun schedule(context: String, id: String)

    /** Sends the [bytes] of a large post as a transfer the person started. False when the system does not allow it. */
    suspend fun transfer(context: String, id: String, bytes: Long): Boolean = false

    /** Stops one post. */
    suspend fun stop(id: String) {}

    suspend fun cancel(context: String) {}
}

/** The private, non-cache directory holds a separate copy of each selection, across restarts and lost URI grants. */
class OutboxStorage(
    database: OutboxDatabase,
    private val root: File,
    internal val scheduler: PostScheduler,
    internal val openMedia: (String) -> Pair<String, InputStream> = { error("No document provider") },
) {
    internal val dao = database.posts()

    internal fun directory(context: String): File = root.resolve(outboxOwner(context))

    internal fun file(context: String, id: String): File = directory(context).resolve(UUID.fromString(id).toString())

    internal suspend fun copy(
        context: String,
        mime: String,
        input: InputStream,
        maxBytes: Long = Long.MAX_VALUE,
    ): DraftMedia = input.use {
        require(mime.matches(MEDIA_TYPE))
        val media = DraftMedia(UUID.randomUUID().toString(), mime)
        val file = file(context, media.id)
        file.parentFile?.mkdirs()
        try {
            file.outputStream().use { output ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var total = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > maxBytes) throw ShareTooLarge()
                    output.write(buffer, 0, count)
                }
                require(total > 0)
            }
            media
        } catch (e: Exception) {
            file.delete()
            throw e
        }
    }

    internal fun removeFiles(context: String, draft: PostDraft, keeping: PostDraft? = null) {
        val retained = keeping?.media.orEmpty().map { it.id }.toSet()
        draft.media.filterNot { it.id in retained }.forEach { file(context, it.id).delete() }
    }

    internal suspend fun signOut(context: String) = withContext(Dispatchers.IO) {
        try {
            scheduler.cancel(context)
        } finally {
            dao.removeContext(context)
            directory(context).deleteRecursively()
        }
    }

    private companion object {
        val MEDIA_TYPE = Regex("(image|video|audio)/[A-Za-z0-9.+_-]+")
    }
}

/** Opaque per-account name for attachment directories and WorkManager tags retained after sign-out. */
internal fun outboxOwner(context: String): String = UUID.nameUUIDFromBytes(context.toByteArray()).toString()
