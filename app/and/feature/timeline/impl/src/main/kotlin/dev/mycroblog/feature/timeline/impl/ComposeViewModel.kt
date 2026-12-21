package dev.mycroblog.feature.timeline.impl

import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.model.Accounts
import dev.mycroblog.core.model.ArticlePreview
import dev.mycroblog.core.model.DraftConflict
import dev.mycroblog.core.model.Notifications
import dev.mycroblog.core.model.PostDraft
import dev.mycroblog.core.model.PostOutbox
import dev.mycroblog.core.model.PostVisibility
import dev.mycroblog.core.model.ServerDraft
import dev.mycroblog.core.model.ServerDrafts
import dev.mycroblog.core.model.ThreadStore
import dev.mycroblog.feature.timeline.api.ComposeKey
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The editor belongs to the stack entry, including while the system document picker is on top. */
@HiltViewModel(assistedFactory = ComposeViewModel.Factory::class)
class ComposeViewModel @AssistedInject constructor(
    @Assisted private val key: ComposeKey,
    private val outbox: PostOutbox,
    private val accounts: Accounts,
    private val threads: ThreadStore,
    private val people: Notifications,
    private val server: ServerDrafts,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(key: ComposeKey): ComposeViewModel
    }

    private val writes = Mutex()
    private val context = key.context
    val direct = key.direct || key.directTo != null
    private val draftId = when {
        key.serverDraftId != null -> "server:${key.serverDraftId}"
        key.editArticleId != null -> "article:${key.editArticleId}"
        key.quotedStatusId != null -> "quote:${key.quotedStatusId}"
        direct -> "direct:${key.directTo.orEmpty()}"
        else -> key.shareId ?: key.replyId
    }
    val remote = key.serverDraftId != null
    val editingArticle = key.editArticleId != null
    val replying = key.replyId != null
    val mayWriteArticle =
        !replying && !direct && key.shareId == null && key.quotedStatusId == null && !editingArticle && !remote
    private var existing: ServerDraft? = null
    private var requestKey = UUID.randomUUID().toString()
    var preview by mutableStateOf<ArticlePreview?>(null)
        private set
    var conflict by mutableStateOf(false)
        private set
    var handle by mutableStateOf("")
        private set
    var recipient by mutableStateOf<String?>(null)
        private set
    var audiences: List<PostVisibility> = PostVisibility.entries
        private set
    var draft by mutableStateOf<PostDraft?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var closed by mutableStateOf(false)
        private set
    var error by mutableStateOf<Int?>(null)
        private set

    init {
        load()
    }

    fun load() = runExclusive(R.string.compose_read_error) {
        val account = accounts.accounts.first().first { it.context == context && !it.needsSignIn }
        handle = account.handle
        val saved = outbox.load(context, draftId)
        key.serverDraftId?.let { id ->
            val result = server.get(context, id)
            existing = result
            draft = saved ?: result.draft
            audiences =
                if (result.reply == null &&
                    result.draft.quotedStatusId == null
                ) {
                    PostVisibility.entries
                } else {
                    replyAudiences(result.draft.visibility)
                }
            return@runExclusive
        }
        key.editArticleId?.let { id ->
            draft = saved ?: server.article(context, id)
            return@runExclusive
        }
        val original = key.replyId?.let { threads.post(context, it).first() }
        val visibility = when {
            direct -> PostVisibility.DIRECT
            key.quotedStatusId != null -> key.quotedVisibility ?: PostVisibility.DIRECT
            replying -> original?.post?.visibility ?: PostVisibility.DIRECT
            else -> PostVisibility.PUBLIC
        }
        audiences = replyAudiences(visibility)
        val recipients = buildList {
            key.directTo?.let { add(checkNotNull(people.account(context, it).first()?.handle)) }
            if (visibility == PostVisibility.DIRECT && original != null) {
                addAll(
                    directRecipients(
                        account.id,
                        original.author.id,
                        original.author.handle,
                        original.post.mentionedHandles,
                    ),
                )
            }
        }.distinct()
        recipient = if (recipients.isEmpty()) original?.author?.handle else recipients.joinToString(" ")
        val mention = recipients.joinToString("") { "$it " }
        if (key.shareId != null && saved == null) {
            // A previous process may have committed the share just before the activity was restored.
            closed = true
            return@runExclusive
        }
        draft = when {
            saved == null -> PostDraft(text = mention, visibility = visibility, quotedStatusId = key.quotedStatusId)
            saved.visibility in audiences -> saved
            else -> saved.copy(visibility = visibility)
        }
    }

    fun edit(value: PostDraft) {
        if (busy || closed) return
        requestKey = UUID.randomUUID().toString()
        preview = null
        draft = value
        viewModelScope.launch {
            writes.withLock {
                attempt(R.string.compose_write_error) { outbox.save(context, draftId, value) }
            }
        }
    }

    fun attach(uris: List<String>) {
        if (uris.isEmpty()) return
        val before = draft ?: return
        if (before.media.size + uris.size > (if (before.article == null) 4 else 1)) {
            error = R.string.compose_max
            return
        }
        runExclusive(R.string.compose_attach_error) {
            for (uri in uris) {
                val media = outbox.importMedia(context, uri)
                val current = checkNotNull(draft)
                val updated = current.copy(media = current.media + media)
                outbox.save(context, draftId, updated)
                requestKey = UUID.randomUUID().toString()
                draft = updated
            }
        }
    }

    // Closing drains writes. A send and the last keystroke must not race and recreate an already sent draft.
    fun close() = runExclusive(R.string.compose_write_error) {
        if (key.shareId != null) {
            outbox.discardDraft(context, draftId)
        } else {
            draft?.let { outbox.save(context, draftId, it) }
        }
        closed = true
    }

    fun send() = runExclusive(R.string.compose_queue_error) {
        val value = checkNotNull(draft)
        require(value.canSend() && value.visibility in audiences && !remote)
        val articleId = key.editArticleId
        if (articleId != null) {
            server.edit(context, articleId, value, requestKey)
            outbox.discardDraft(context, draftId)
        } else {
            outbox.enqueue(context, key.replyId, value, draftId)
        }
        closed = true
    }

    fun saveRemote(copy: Boolean = false) = runExclusive(R.string.drafts_failed) {
        val value = checkNotNull(draft)
        val existing = existing
        try {
            server.save(context, value, existing?.reply ?: key.replyId, requestKey, if (copy) null else existing)
        } catch (e: DraftConflict) {
            conflict = true
            requestKey = UUID.randomUUID().toString()
            return@runExclusive
        }
        outbox.discardDraft(context, draftId)
        closed = true
    }

    fun reload() = runExclusive(R.string.drafts_failed) {
        val result = server.get(context, checkNotNull(key.serverDraftId))
        outbox.discardDraft(context, draftId)
        existing = result
        draft = result.draft
        requestKey = UUID.randomUUID().toString()
        conflict = false
    }

    fun previewArticle() = runExclusive(R.string.drafts_failed) {
        preview = server.preview(context, checkNotNull(draft))
    }

    fun insertImage(uri: String) = runExclusive(R.string.compose_attach_error) {
        val old = checkNotNull(draft)
        val id = server.insertImage(context, outbox.importMedia(context, uri))
        val next = old.copy(text = old.text + "\n\n![](media:$id)")
        outbox.save(context, draftId, next)
        preview = null
        requestKey = UUID.randomUUID().toString()
        draft = next
    }

    private fun runExclusive(@StringRes message: Int, block: suspend () -> Unit) {
        if (closed || busy) return
        busy = true
        viewModelScope.launch {
            try {
                writes.withLock { attempt(message, block) }
            } finally {
                busy = false
            }
        }
    }

    private suspend fun attempt(@StringRes message: Int, block: suspend () -> Unit) {
        error = null
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = message
        }
    }
}

/** Local and unlisted have different audiences. A reply can narrow either one to followers or mentions. */
internal fun replyAudiences(original: PostVisibility): List<PostVisibility> = when (original) {
    PostVisibility.PUBLIC -> PostVisibility.entries
    PostVisibility.DIRECT -> listOf(PostVisibility.DIRECT)
    PostVisibility.PRIVATE -> listOf(PostVisibility.PRIVATE, PostVisibility.DIRECT)
    PostVisibility.LOCAL, PostVisibility.UNLISTED -> listOf(original, PostVisibility.PRIVATE, PostVisibility.DIRECT)
}

/** Include other recipients even when replying to your own direct post. */
internal fun directRecipients(
    self: String,
    author: String,
    handle: String?,
    mentions: Map<String, String>,
): List<String> = buildList {
    if (author != self) handle?.let(::add)
    addAll(mentions.filterKeys { it != self }.values)
}.distinct()
