package dev.mycroblog.core.data

import dev.mycroblog.core.data.store.DraftEntity
import dev.mycroblog.core.model.PostDraft
import dev.mycroblog.core.model.ReaderContext
import java.net.URI
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

class ShareTooLarge : Exception()

/** Plain text, links, and content provider references at the boundary of an Android share. */
data class SharedContent(val type: String, val text: String, val files: List<String>, val multiple: Boolean) {
    init {
        require('\u0000' !in text)
        if (type == "text/plain" || type == "text/uri-list") {
            require(!multiple && files.isEmpty() && text.isNotBlank())
        } else {
            require(type.substringBefore('/') in MEDIA || (multiple && type == "*/*"))
            require(files.size in 1..if (multiple) 4 else 1)
            for (file in files) {
                val uri = URI(file)
                require(uri.scheme == "content" && !uri.authority.isNullOrBlank())
            }
        }
    }

    internal fun accepts(mime: String): Boolean {
        val kind = mime.substringBefore('/')
        return kind in MEDIA && (type == "*/*" || type == "$kind/*" || type == mime)
    }

    private companion object {
        val MEDIA = setOf("image", "audio", "video")
    }
}

/**
 * The sending activity's grants can disappear before the reader chooses an account. Stage all bytes immediately in
 * a private directory, then move them into the chosen account. Neither step reads or changes the shown account.
 */
@Singleton
class ShareRepository @Inject constructor(private val storage: OutboxStorage, private val accounts: AccountRepository) {
    private val dao = storage.dao
    private val json = storeJson()

    suspend fun receive(input: SharedContent): String = withContext(Dispatchers.IO) {
        val key = "$PREFIX${UUID.randomUUID()}"
        try {
            // The row comes first, so that a share whose process ends while it copies is found by [sweep].
            storage.directory(key).mkdirs()
            dao.save(DraftEntity(key, "", json.encodeToString(PostDraft(incoming = true))))
            var remaining = MAX_BYTES
            val media = input.files.map { uri ->
                val (mime, source) = storage.openMedia(uri)
                source.use {
                    require(input.accepts(mime))
                    val item = storage.copy(key, mime, it, remaining)
                    remaining -= storage.file(key, item.id).length()
                    item
                }
            }
            val draft = PostDraft(text = input.text, media = media, incoming = true)
            dao.save(DraftEntity(key, "", json.encodeToString(draft)))
            key
        } catch (e: Exception) {
            cancel(key)
            throw e
        }
    }

    suspend fun assign(key: String, context: ReaderContext) = withContext(Dispatchers.IO) {
        require(key.startsWith(PREFIX))
        var assigned = false
        accounts.writeIfSignedIn(context) {
            val staged = checkNotNull(dao.draft(key, ""))
            val draft = json.decodeFromString<PostDraft>(staged.draft)
            val moved = draft.media.map { storage.file(key, it.id) to storage.file(context.key, it.id) }
            try {
                for ((source, target) in moved) {
                    target.parentFile?.mkdirs()
                    check(source.renameTo(target))
                }
                dao.assignShare(key, context.key)
                assigned = true
            } finally {
                if (!assigned) moved.forEach { (source, target) -> if (!source.exists()) target.renameTo(source) }
            }
            storage.directory(key).delete()
        }
        check(assigned) { "The selected account is no longer signed in" }
    }

    suspend fun cancel(key: String) = withContext(Dispatchers.IO + NonCancellable) {
        require(key.startsWith(PREFIX))
        dao.discardDraft(key, "")
        storage.directory(key).deleteRecursively()
        Unit
    }

    /** Deletes the shares that nobody gave an account within a day: their screen ended without closing them. */
    suspend fun sweep(now: Long = System.currentTimeMillis()) = withContext(Dispatchers.IO) {
        for (key in dao.draftOwners(PREFIX)) {
            // A share without a directory is one of a version that made none for text alone.
            if (storage.directory(key).lastModified() < now - LIFETIME) cancel(key)
        }
    }

    private companion object {
        const val PREFIX = "share:"
        const val LIFETIME = 24L * 60 * 60 * 1000

        // An untrusted provider can stream indefinitely without declaring a size.
        const val MAX_BYTES = 512L * 1024 * 1024
    }
}
