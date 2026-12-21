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
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.Accounts
import dev.mycroblog.core.model.ArticlePreview
import dev.mycroblog.core.model.ComposerSource
import dev.mycroblog.core.model.DraftAction
import dev.mycroblog.core.model.DraftConflict
import dev.mycroblog.core.model.Notifications
import dev.mycroblog.core.model.PostDraft
import dev.mycroblog.core.model.PostOutbox
import dev.mycroblog.core.model.PostQuote
import dev.mycroblog.core.model.PostVisibility
import dev.mycroblog.core.model.PostingDefaults
import dev.mycroblog.core.model.ServerDraft
import dev.mycroblog.core.model.ServerDrafts
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.model.Socials
import dev.mycroblog.core.model.ThreadStore
import dev.mycroblog.core.model.TimelineLoad
import dev.mycroblog.core.model.TimelinePost
import dev.mycroblog.core.model.audiences
import dev.mycroblog.core.model.narrowTo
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
    private val composer: ComposerSource,
    private val social: Socials,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(key: ComposeKey): ComposeViewModel
    }

    private val writes = Mutex()
    val context = key.context
    var defaults by mutableStateOf(PostingDefaults())
        private set
    var matches by mutableStateOf<List<Account>?>(null)
        private set
    var needsApproval by mutableStateOf(false)
        private set
    private var replyId = key.replyId
    val direct = key.direct || key.directTo != null
    private val draftId = when {
        key.recoveryId != null -> key.recoveryId
        key.serverDraftId != null -> "server:${key.serverDraftId}"
        key.editArticleId != null -> "article:${key.editArticleId}"
        key.quotedStatusId != null -> "quote:${key.quotedStatusId}"
        direct -> "direct:${key.directTo.orEmpty()}"
        else -> key.shareId ?: key.replyId
    }
    val remote = key.serverDraftId != null
    val editingArticle = key.editArticleId != null
    val replying get() = replyId != null
    val mayWriteArticle get() = existing == null && defaults.canWriteArticle && !replying && !direct &&
        key.shareId == null &&
        key.quotedStatusId == null &&
        !editingArticle &&
        !remote
    private var existing by mutableStateOf<ServerDraft?>(null)
    var autoSaved by mutableStateOf(false)
        private set
    private var requestKey = UUID.randomUUID().toString()
    var preview by mutableStateOf<ArticlePreview?>(null)
        private set
    var conflict by mutableStateOf(false)
        private set
    var handle by mutableStateOf("")
        private set
    var recipient by mutableStateOf<String?>(null)
        private set
    private var choices: List<PostVisibility> = PostVisibility.entries
    val audiences get() = draft?.let { current -> choices.filter { it in current.quoteAudiences } } ?: choices
    var quotePreview by mutableStateOf<PostQuote?>(null)
        private set
    var quoteApproval by mutableStateOf(false)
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
        defaults = composer.defaults(context)
        if (key.recoveryId != null && saved == null) {
            closed = true
            return@runExclusive
        }
        key.serverDraftId?.let { id ->
            val result = server.get(context, id)
            existing = result
            replyId = result.reply
            draft = prepareQuote(saved ?: result.draft)
            choices =
                if (result.reply == null) {
                    defaults.audiences
                } else {
                    replyAudiences(result.draft.visibility).filter { it in defaults.audiences }
                }
            return@runExclusive
        }
        key.editArticleId?.let { id ->
            draft = saved ?: server.article(context, id)
            return@runExclusive
        }
        saved?.savedArticleId?.let { id ->
            existing = ServerDraft(id, saved, null, 0, null, null, saved.serverVersion)
        }
        val incoming = saved?.takeIf { key.shareId != null && it.incoming }
        val share = incoming?.takeIf { it.media.isEmpty() }?.let { parseShareLink(context.origin, it.text) }
        val target = share?.takeIf { it.id != null || it.uri != null }?.let {
            composer.target(context, it.id, it.uri)?.takeIf { post ->
                if (it.reply) post.post.allowsReply else post.post.canQuote(context.accountId)
            }
        }
        replyId = key.replyId ?: saved?.sharedReply ?: target?.takeIf { share.reply }?.post?.id
        val original = target ?: replyId?.let { threads.post(context, it).first() }
        needsApproval = replying && original?.post?.approvalRequired == true
        val ceiling = when {
            direct -> PostVisibility.DIRECT
            key.quotedStatusId != null -> key.quotedVisibility ?: PostVisibility.DIRECT
            target != null -> target.post.visibility ?: PostVisibility.DIRECT
            saved?.sharedAudience != null -> checkNotNull(saved.sharedAudience)
            replying -> original?.post?.visibility ?: saved?.visibility ?: PostVisibility.DIRECT
            else -> PostVisibility.PUBLIC
        }
        choices = ceiling.audiences().filter { it in defaults.audiences }
        val preferred = share?.visibility ?: if (replying) ceiling else defaults.visibility
        val visibility = preferred.audiences().firstOrNull { it in choices } ?: preferred.narrowTo(ceiling)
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
        val initial = when {
            incoming != null -> incoming.copy(
                text = mention + (share?.text ?: incoming.text),
                incoming = false,
                sharedReply = replyId,
                sharedAudience = ceiling,
                missingTarget = target == null && (share?.id != null || share?.uri != null),
                visibility = visibility, policy = defaults.policy, language = defaults.language,
                quotedStatusId = target?.takeUnless { replying }?.post?.id,
            )

            saved == null -> PostDraft(
                text = mention,
                visibility = visibility,
                quotedStatusId = key.quotedStatusId,
                language = defaults.language,
                policy = defaults.policy,
            )

            saved.quotedStatusId != null || saved.visibility in choices -> saved

            else -> saved.copy(
                visibility = replyAudiences(saved.visibility).firstOrNull { it in choices } ?: saved.visibility,
            )
        }
        val restored = prepareQuote(initial, target, fresh = saved == null || incoming != null)
        draft = restored
        if (incoming != null) outbox.save(context, draftId, restored)
    }

    private suspend fun prepareQuote(value: PostDraft, known: TimelinePost? = null, fresh: Boolean = false): PostDraft {
        quotePreview = null
        quoteApproval = false
        val id = value.quotedStatusId ?: return value
        val item = try {
            known ?: composer.target(context, id, null)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        val source = item?.post
        if (item == null || source == null || source.id != id || !source.canQuote(context.accountId)) {
            return value.copy(quoteRemote = null, quoteVisibility = null)
        }
        val limit = checkNotNull(source.visibility)
        quotePreview = PostQuote.from("accepted", source, item.author)
        quoteApproval = source.quoteApprovalRequired
        return value.copy(
            quoteRemote = item.author.handle?.drop(1)?.contains('@') != false,
            quoteVisibility = limit,
            visibility = if (fresh) value.visibility.narrowTo(limit) else value.visibility,
        )
    }

    fun retryQuote() = runExclusive(R.string.compose_read_error) {
        draft = prepareQuote(checkNotNull(draft))
    }

    fun search(query: String) = runExclusive(R.string.compose_read_error) {
        val feed = SocialFeed(SocialKind.ACCOUNTS, query.trim(), resolve = true)
        check(social.load(context, feed) == TimelineLoad.Loaded)
        matches =
            social.observe(context, feed).first().accounts.filter { it.id != context.accountId && it.handle != null }
    }

    fun valid(value: PostDraft): Boolean =
        value.validQuote && value.visibility in audiences && value.canSend() && !defaults.requiresAlt(value) &&
            (defaults.remaining(value) ?: 0) >= 0 &&
            (value.visibility != PostVisibility.DIRECT || directHandles(value.text).isNotEmpty())

    fun edit(value: PostDraft) {
        if (busy || closed) return
        requestKey = UUID.randomUUID().toString()
        preview = null
        draft = value
        scheduleAutosave()
        viewModelScope.launch {
            writes.withLock {
                attempt(R.string.compose_write_error) { outbox.save(context, draftId, checkNotNull(draft)) }
            }
        }
    }

    fun attach(uris: List<String>, onFinished: () -> Unit = {}) {
        val before = draft
        if (uris.isEmpty() || before == null || closed || busy) {
            onFinished()
            return
        }
        if (before.media.size + uris.size > (if (before.article == null) 4 else 1)) {
            onFinished()
            error = R.string.compose_max
            return
        }
        runExclusive(R.string.compose_attach_error) {
            try {
                for (uri in uris) {
                    val media = outbox.importMedia(context, uri)
                    val current = checkNotNull(draft)
                    val updated = current.copy(media = current.media + media)
                    outbox.save(context, draftId, updated)
                    requestKey = UUID.randomUUID().toString()
                    draft = updated
                    scheduleAutosave()
                }
            } finally {
                onFinished()
            }
        }
    }

    // Closing drains writes. A send and the last keystroke must not race and recreate an already sent draft.
    fun close() = runExclusive(R.string.compose_write_error) {
        val empty = draft?.let {
            it.text.isEmpty() && it.spoilerText.isEmpty() && it.media.isEmpty() && it.poll == null &&
                it.article == null && it.quotedStatusId == null
        } == true
        if (key.shareId != null || autoSaved || (empty && key.recoveryId == null && !remote)) {
            outbox.discardDraft(context, draftId)
        } else {
            if (key.recoveryId == null) draft?.let { outbox.save(context, draftId, it) }
        }
        closed = true
    }

    fun send() = runExclusive(R.string.compose_queue_error) {
        val value = checkNotNull(draft)
        require(valid(value) && value.visibility in audiences && !remote)
        val articleId = key.editArticleId
        if (articleId != null) {
            server.edit(context, articleId, value, requestKey)
            outbox.discardDraft(context, draftId)
        } else if (existing != null) {
            publishOrSave(value, false, DraftAction.Publish)
            return@runExclusive
        } else {
            outbox.enqueue(context, replyId, value.copy(refusalId = null, sharedAudience = value.visibility), draftId)
        }
        closed = true
    }

    // Each edit gets a new request id. Only the last pause starts a save, and an in-flight
    // response advances the ETag without replacing anything typed while the request was running.
    private fun scheduleAutosave() {
        autoSaved = false
        if (draft?.article == null || editingArticle || existing?.scheduled != null || conflict) return
        val key = requestKey
        viewModelScope.launch {
            kotlinx.coroutines.delay(1400)
            if (key != requestKey) return@launch
            writes.withLock {
                if (key != requestKey || closed || busy || conflict) return@withLock
                attempt(R.string.compose_autosave_failed) {
                    try {
                        save(checkNotNull(draft), false, autosave = true)
                    } catch (_: DraftConflict) {
                        conflict = true
                        requestKey = UUID.randomUUID().toString()
                    }
                }
            }
        }
    }

    private suspend fun save(value: PostDraft, copy: Boolean, autosave: Boolean = false): ServerDraft {
        val key = requestKey
        val result = server.save(context, value, existing?.reply ?: replyId, key, if (copy) null else existing)
        existing = result
        if (requestKey == key) {
            autoSaved = autosave
            requestKey = UUID.randomUUID().toString()
        }
        val current = checkNotNull(draft)
        val updated = current.copy(
            serverVersion = result.etag,
            savedArticleId = result.id.takeIf { current.article != null },
            media = current.media.map { item ->
                val position = value.media.indexOfFirst { it.id == item.id }
                val remote = result.draft.media.getOrNull(position)?.remoteId
                if (remote != null) {
                    item.copy(remoteId = remote, storedFocus = value.media[position].focus)
                } else {
                    item
                }
            },
        )
        draft = updated
        outbox.save(context, draftId, updated)
        return result
    }

    fun saveRemote(copy: Boolean = false, after: DraftAction? = null) = runExclusive(R.string.drafts_failed) {
        publishOrSave(checkNotNull(draft), copy, after)
    }

    private suspend fun publishOrSave(value: PostDraft, copy: Boolean, after: DraftAction?) {
        if (conflict && !copy) return
        require(value.validQuote && (value.quotedStatusId == null || value.visibility in audiences))
        autoSaved = false
        try {
            if (after != null) {
                require(valid(value) && value.visibility in audiences)
                if (after is DraftAction.Schedule) {
                    require(defaults.canSchedule(checkNotNull(after.time), System.currentTimeMillis()))
                }
            }
            val saved = save(value, copy)
            if (after != null) server.act(context, saved.id, after, requestKey)
        } catch (_: DraftConflict) {
            conflict = true
            requestKey = UUID.randomUUID().toString()
            return
        }
        outbox.discardDraft(context, draftId)
        closed = true
    }

    fun reload() = runExclusive(R.string.drafts_failed) {
        val result = server.get(context, checkNotNull(existing?.id))
        outbox.discardDraft(context, draftId)
        existing = result
        replyId = result.reply
        choices = defaults.audiences.filter { result.reply == null || it in result.draft.visibility.audiences() }
        draft = prepareQuote(result.draft.copy(savedArticleId = result.id.takeIf { result.draft.article != null }))
        autoSaved = true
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
        scheduleAutosave()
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
internal fun replyAudiences(original: PostVisibility): List<PostVisibility> = original.audiences()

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
