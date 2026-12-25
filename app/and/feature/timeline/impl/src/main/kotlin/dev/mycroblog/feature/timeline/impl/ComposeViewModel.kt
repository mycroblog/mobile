package dev.mycroblog.feature.timeline.impl

import androidx.annotation.StringRes
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.insert
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.text.TextRange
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
import dev.mycroblog.core.model.Delivery
import dev.mycroblog.core.model.DeliveryKind
import dev.mycroblog.core.model.DraftConflict
import dev.mycroblog.core.model.DraftGone
import dev.mycroblog.core.model.DraftMedia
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
import dev.mycroblog.core.model.chosenLanguage
import dev.mycroblog.core.model.narrowTo
import dev.mycroblog.feature.timeline.api.ComposeKey
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** What closing the editor asks about what it holds. */
internal enum class Leaving {
    /** Keep it as the draft of this device, or delete it. */
    DRAFT,

    /** Save the changes to the server draft, or drop them. */
    SERVER_DRAFT,

    /** Nothing keeps it: drop it or go on. */
    CHANGES,
}

/** The people found for [query]. [people] is null until the answer. */
internal data class RecipientSearch(
    val query: String = "",
    val people: List<Account>? = null,
    val failed: Boolean = false,
)

/**
 * The editor belongs to the stack entry, including while a system picker is on top. Nothing it reads from the network
 * holds up typing, closing or sending: what the person confirms goes to the durable outbox (ADR-0008 §6).
 */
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

    val context = key.context

    /** A draft opened from the server's list. */
    val remote = key.serverDraftId != null
    var editing by mutableStateOf(key.editPostId != null)
        private set
    val direct = key.direct || key.directTo != null
    private val draftId = when {
        key.recoveryId != null -> key.recoveryId
        key.serverDraftId != null -> "server:${key.serverDraftId}"
        key.editPostId != null -> "edit:${key.editPostId}"
        key.quotedStatusId != null -> "quote:${key.quotedStatusId}"
        direct -> "direct:${key.directTo.orEmpty()}"
        key.eventId != null -> "board:${key.eventId}:${key.replyId}"
        else -> key.shareId ?: key.replyId
    }

    /** Guards what is written on this device. No request to the server runs while it is held. */
    private val writes = Mutex()
    private var loading: Job? = null
    private var searching: Job? = null
    private var autosave: Job? = null

    /** Whether the autosave has started its request, so that its answer says what the server holds. */
    private var saving = false

    /** Holds pasted content while its images are copied: the right to read them can end with the content object. */
    private val grants = mutableListOf<Any>()
    private var requestKey = UUID.randomUUID().toString()

    /** What the editor started from, or null when it opened with a draft that was kept earlier. */
    private var original: PostDraft? = null
    private var ceiling by mutableStateOf(PostVisibility.PUBLIC)

    var defaults by mutableStateOf(PostingDefaults())
        private set
    var draft by mutableStateOf<PostDraft?>(null)
        private set

    /** The language that the post goes out with, or null for an edited post that has none. */
    val language: String?
        get() = draft?.language.chosenLanguage() ?: if (editing) null else defaults.language

    /** The text field of the draft's text. [draft] follows it, and [takeText] makes it do so at once. */
    val body = TextFieldState()
    private var replyId by mutableStateOf(key.replyId)
    val replying get() = replyId != null

    /** Whether the post is for the board of an event, which has an audience of its own. */
    var board by mutableStateOf(key.eventId != null)
        private set
    var needsApproval by mutableStateOf(false)
        private set
    var handle by mutableStateOf("")
        private set
    var recipient by mutableStateOf<String?>(null)
        private set
    internal var search by mutableStateOf(RecipientSearch())
        private set
    var quotePreview by mutableStateOf<PostQuote?>(null)
        private set
    var quoteApproval by mutableStateOf(false)
        private set
    var quoteLoading by mutableStateOf(false)
        private set

    /** Whether the server draft changed since this one was read, so that saving would drop the other change. */
    var conflict by mutableStateOf(false)
        private set

    /** Whether the draft waits on the server for its time already. */
    var scheduledOnServer by mutableStateOf(false)
        private set
    var autoSaved by mutableStateOf(false)
        private set
    var preview by mutableStateOf<ArticlePreview?>(null)
        private set

    /** A request or a copy that the person waits for and can cancel. */
    internal var work by mutableStateOf<Job?>(null)
        private set

    /** The local write that ends the editor. */
    var finishing by mutableStateOf(false)
        private set
    var closed by mutableStateOf(false)
        private set
    internal var leaving by mutableStateOf<Leaving?>(null)
        private set

    /** Why there is no draft to edit. */
    var failure by mutableStateOf<Int?>(null)
        private set

    /** Something to tell once, over the editor. */
    var notice by mutableStateOf<Int?>(null)
        private set

    val audiences get() = allowedAudiences(ceiling, defaults.audiences)
        .filter { audience -> draft?.let { audience in it.quoteAudiences } != false }
    val mayWriteArticle get() = draft?.let {
        defaults.canWriteArticle && !replying && !direct && !board && !editing && key.shareId == null &&
            it.quotedStatusId == null && it.poll == null && it.media.isEmpty() && it.spoilerText.isEmpty() &&
            it.visibility != PostVisibility.DIRECT
    } == true
    internal val problem get() = draft?.problem(defaults, audiences, System.currentTimeMillis())

    init {
        load()
        viewModelScope.launch { snapshotFlow { body.text.toString() }.collect { takeText() } }
    }

    fun load() {
        if (loading?.isActive == true) return
        failure = null
        loading = viewModelScope.launch {
            try {
                open()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failure = R.string.compose_read_error
            }
        }
    }

    private suspend fun open() {
        val account = accounts.accounts.first().first { it.context == context && !it.needsSignIn }
        handle = account.handle
        val saved = outbox.load(context, draftId)
        defaults = composer.cached(context)
        if ((key.recoveryId != null || key.shareId != null) && saved == null) {
            // A previous process may have committed the share or the unsent post just before the activity was restored.
            closed = true
            return
        }
        key.serverDraftId?.let { id ->
            val stored = try {
                server.get(context, id)
            } catch (e: Exception) {
                // Without an answer, the changes kept on this device can still be edited.
                if (e is CancellationException || saved == null) throw e
                null
            }
            start(saved ?: checkNotNull(stored).draft, stored?.draft)
            if (stored != null) {
                belongTo(stored)
                conflict = checkNotNull(draft).serverVersion.let { it != null && it != stored.draft.serverVersion }
            }
            updateDefaults(null)
            return
        }
        key.editPostId?.let { id ->
            val source = saved ?: server.source(context, id)
            start(source, source.takeIf { saved == null })
            return
        }
        if (saved?.editedPostId != null) {
            editing = true
            start(saved, null)
            return
        }
        create(account.id, saved)
    }

    /** Opens a new post, reply, quote, message or share, or continues the one [saved] on this device. */
    private suspend fun create(accountId: String, saved: PostDraft?) {
        val incoming = saved?.takeIf { key.shareId != null && it.incoming }
        val share = incoming?.takeIf { it.media.isEmpty() }?.let { parseShareLink(context.origin, it.text) }
        val target = share?.takeIf { it.id != null || it.uri != null }?.let {
            composer.target(context, it.id, it.uri)?.takeIf { post ->
                if (it.reply) post.post.allowsReply else post.post.canQuote(context.accountId)
            }
        }
        replyId = key.replyId ?: saved?.sharedReply ?: target?.takeIf { share.reply }?.post?.id
        val parent = target ?: replyId?.let { threads.post(context, it).first() }
        val event = key.eventId ?: parent?.post?.eventId ?: saved?.eventId
        board = event != null
        needsApproval = replying && parent?.post?.approvalRequired == true
        ceiling = when {
            board -> PostVisibility.PUBLIC
            direct -> PostVisibility.DIRECT
            key.quotedStatusId != null -> key.quotedVisibility ?: PostVisibility.DIRECT
            target != null -> target.post.visibility ?: PostVisibility.DIRECT
            saved?.sharedAudience != null -> checkNotNull(saved.sharedAudience)
            replying -> parent?.post?.visibility ?: saved?.visibility ?: PostVisibility.DIRECT
            else -> PostVisibility.PUBLIC
        }
        fun template() = PostDraft(
            visibility = firstAudience(
                share?.visibility ?: if (replying) ceiling else defaults.visibility,
                ceiling,
                defaults.audiences,
            ),
            language = defaults.language,
            policy = defaults.policy.takeUnless { board },
            eventId = event,
        )
        val first = template()
        val recipients = buildList {
            key.directTo?.let { add(checkNotNull(people.account(context, it).first()?.handle)) }
            if (first.visibility == PostVisibility.DIRECT && parent != null) {
                addAll(
                    directRecipients(accountId, parent.author.id, parent.author.handle, parent.post.mentionedHandles),
                )
            }
        }.distinct()
        recipient = if (recipients.isEmpty()) parent?.author?.handle else recipients.joinToString(" ")
        val mention = recipients.joinToString("") { "$it " }
        when {
            incoming != null -> {
                val value = incoming.copy(
                    text = mention + (share?.text ?: incoming.text),
                    incoming = false,
                    sharedReply = replyId,
                    sharedAudience = ceiling,
                    missingTarget = target == null && (share?.id != null || share?.uri != null),
                    visibility = first.visibility,
                    policy = first.policy,
                    language = first.language,
                    quotedStatusId = target?.takeUnless { replying }?.post?.id,
                )
                start(value, null, target)
                writes.withLock { outbox.save(context, draftId, checkNotNull(draft)) }
                updateDefaults(first, ::template)
            }

            saved == null -> {
                val value = first.copy(text = mention, quotedStatusId = key.quotedStatusId)
                start(value, value)
                updateDefaults(first, ::template)
            }

            else -> {
                val visibility = replyAudiences(saved.visibility).firstOrNull { it in audiences } ?: saved.visibility
                start(if (saved.quotedStatusId != null) saved else saved.copy(visibility = visibility), null)
                if (saved.serverDraftId != null) compare(saved)
                updateDefaults(null)
            }
        }
    }

    /** A reply stays a reply on the server, for at most the people it could reach. */
    private fun belongTo(stored: ServerDraft) {
        scheduledOnServer = stored.scheduled != null
        replyId = stored.reply
        ceiling = if (stored.reply == null) PostVisibility.PUBLIC else stored.draft.visibility
    }

    private fun start(value: PostDraft, from: PostDraft?, target: TimelinePost? = null) {
        original = from
        draft = value
        body.setTextAndPlaceCursorAtEnd(value.text)
        // Undo must not bring back what the field held before this draft.
        body.undoState.clearHistory()
        if (value.quotedStatusId != null) findQuote(target)
    }

    /**
     * Reads the account's current defaults behind the open editor. Those of a new draft take the place of the ones it
     * was opened with ([first]), where the person has not chosen something else.
     */
    private suspend fun updateDefaults(first: PostDraft?, template: () -> PostDraft = { PostDraft() }) {
        try {
            defaults = composer.defaults(context)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return
        }
        if (first == null || finishing || closed) return
        fun fresh(value: PostDraft): PostDraft {
            val next = value.withDefaults(first, template())
            val limit = next.quoteVisibility ?: return next
            return next.copy(visibility = next.visibility.narrowTo(limit))
        }
        draft = draft?.let(::fresh)
        original = original?.let(::fresh)
    }

    /** Finds out whether the server draft moved on while this copy waited here. */
    private suspend fun compare(saved: PostDraft) {
        try {
            val stored = server.get(context, checkNotNull(saved.serverDraftId))
            conflict = saved.serverVersion != null && stored.draft.serverVersion != saved.serverVersion
        } catch (e: CancellationException) {
            throw e
        } catch (_: DraftGone) {
            draft = draft?.copy(serverDraftId = null, serverVersion = null)
        } catch (_: Exception) {
            // The queue compares the versions again when it saves.
            return
        }
    }

    fun findQuote() = findQuote(null)

    private fun findQuote(known: TimelinePost?) {
        val id = draft?.quotedStatusId ?: return
        if (quoteLoading) return
        quoteLoading = true
        viewModelScope.launch {
            val item = try {
                known ?: composer.target(context, id, null)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } finally {
                quoteLoading = false
            }
            val source = item?.post?.takeIf { it.id == id && it.canQuote(context.accountId) }
            quotePreview = source?.let { PostQuote.from("accepted", it, item.author) }
            quoteApproval = source?.quoteApprovalRequired == true
            // A draft that nobody has changed follows the quoted post's audience. A chosen one is left to the person.
            val fresh = draft?.visibility == original?.visibility
            fun resolved(value: PostDraft): PostDraft {
                if (value.quotedStatusId != id) return value
                val limit = source?.visibility ?: return value.copy(quoteRemote = null, quoteVisibility = null)
                return value.copy(
                    quoteRemote = item.author.handle?.drop(1)?.contains('@') != false,
                    quoteVisibility = limit,
                    visibility = if (fresh) value.visibility.narrowTo(limit) else value.visibility,
                )
            }
            draft = draft?.let(::resolved)
            original = original?.let(::resolved)
        }
    }

    /** Finds people as the [query] is typed. An answer never shows under another query. */
    fun search(query: String) {
        searching?.cancel()
        search = RecipientSearch(query)
        val term = query.trim()
        if (term.isEmpty()) return
        searching = viewModelScope.launch {
            delay(SEARCH_PAUSE)
            // Only a full address is worth asking another server for.
            val feed = SocialFeed(SocialKind.ACCOUNTS, term, resolve = term.removePrefix("@").contains('@'))
            search = if (social.load(context, feed) == TimelineLoad.Loaded) {
                val found = social.observe(context, feed).first().accounts
                RecipientSearch(query, found.filter { it.id != context.accountId && it.handle != null })
            } else {
                RecipientSearch(query, failed = true)
            }
        }
    }

    /** Brings what the field holds into the draft. Whatever sends, saves or compares the draft calls this first. */
    private fun takeText() {
        draft?.let(::edit)
    }

    /** Puts [text] in the place of the selection. */
    fun insert(text: String) = write { inserted(text) }

    /** Puts the selection between [before] and [after]. */
    fun wrap(before: String, after: String) = write { wrapped(before, after) }

    private fun write(change: TextFieldState.() -> Unit) {
        if (draft == null || finishing || closed) return
        body.change()
        takeText()
    }

    /**
     * Replaces the draft with [value], a changed copy of [draft]. Its text goes into the field only where it differs from
     * that of [draft]: the field can already hold newer typing than the copy.
     */
    fun edit(value: PostDraft) {
        if (finishing || closed) return
        val typed = body.text.toString()
        val next = if (value.text == draft?.text) value.copy(text = typed) else value
        if (next == draft) return
        if (next.text != typed) body.setTextAndPlaceCursorAtEnd(next.text)
        requestKey = UUID.randomUUID().toString()
        preview = null
        draft = next
        keep()
        scheduleAutosave()
    }

    private fun keep() {
        viewModelScope.launch {
            writes.withLock {
                val value = draft
                if (value == null || finishing || closed) return@withLock
                try {
                    outbox.save(context, draftId, value)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    notice = R.string.compose_write_error
                }
            }
        }
    }

    fun noticeShown() {
        notice = null
    }

    /** The copy on this device of an attachment, for its picture. */
    fun file(media: DraftMedia) = outbox.file(context, media)

    fun attach(uris: List<String>, onFinished: () -> Unit = {}) {
        val current = draft
        val room = (if (current?.article == null) MEDIA_LIMIT else 1) - (current?.media?.size ?: 0)
        if (uris.isEmpty() || current == null || room <= 0) {
            if (room <= 0) notice = R.string.compose_max
            onFinished()
            return
        }
        if (uris.size > room) notice = R.string.compose_max
        wait(R.string.compose_attach_error, onFinished) {
            for (uri in uris.take(room)) {
                val media = outbox.importMedia(context, uri)
                draft?.let { edit(it.copy(media = it.media + media)) }
            }
        }
    }

    /**
     * Adds pasted [images] in their order: to the attachments of a post, or into the text of an article. They wait for
     * the work that runs. [grant] is what the right to read them lasts with, and is held until they are copied.
     */
    fun paste(images: List<String>, grant: Any) {
        grants += grant
        viewModelScope.launch {
            while (true) (work ?: break).join()
            when {
                draft?.article != null -> insertImages(images)
                draft?.poll != null -> notice = R.string.compose_poll_media
                else -> attach(images)
            }
            work?.join()
        }.invokeOnCompletion { grants.removeAll { it === grant } }
    }

    fun previewArticle() = wait(R.string.drafts_failed) {
        takeText()
        preview = server.preview(context, checkNotNull(draft))
    }

    fun previewShown() {
        preview = null
    }

    /** Puts the images of [uris] into the text at the cursor, in their order. */
    fun insertImages(uris: List<String>) = wait(R.string.compose_attach_error) {
        for (uri in uris) {
            val id = server.insertImage(context, outbox.importMedia(context, uri))
            insert("\n\n![](media:$id)\n\n")
        }
    }

    /** Drops the changes and continues with the draft as the server has it. */
    fun reload() = wait(R.string.drafts_failed) {
        val stored = server.get(context, checkNotNull(draft?.serverDraftId))
        writes.withLock { outbox.save(context, draftId, stored.draft) }
        belongTo(stored)
        conflict = false
        autoSaved = false
        requestKey = UUID.randomUUID().toString()
        start(stored.draft, stored.draft)
    }

    private fun wait(@StringRes message: Int, onFinished: () -> Unit = {}, block: suspend () -> Unit) {
        if (work != null || finishing || closed || draft == null) {
            onFinished()
            return
        }
        val job = viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                notice = message
            }
        }
        work = job
        job.invokeOnCompletion {
            work = null
            onFinished()
        }
    }

    fun cancelWork() {
        work?.cancel()
    }

    // An article is long work: a pause in the typing keeps it on the server too. An answer that arrives later advances
    // the version without replacing what was typed meanwhile.
    private fun scheduleAutosave() {
        autoSaved = false
        if (draft?.article == null || editing || remote || conflict) return
        if (!saving) autosave?.cancel()
        val previous = autosave
        autosave = viewModelScope.launch {
            delay(AUTOSAVE_PAUSE)
            previous?.join()
            // Typing that the draft did not have yet cancels this save and starts the pause again.
            takeText()
            ensureActive()
            saving = true
            try {
                saveOnServer(checkNotNull(draft))
            } catch (e: CancellationException) {
                throw e
            } catch (_: DraftConflict) {
                conflict = true
            } catch (_: DraftGone) {
                draft = draft?.copy(serverDraftId = null, serverVersion = null)
            } catch (_: Exception) {
                notice = R.string.compose_autosave_failed
            } finally {
                saving = false
            }
        }
    }

    private suspend fun saveOnServer(value: PostDraft) {
        val key = requestKey
        val stored = server.save(context, value, replyId, key)
        if (requestKey == key) autoSaved = true
        draft = draft?.savedAs(value, stored)
        keep()
    }

    /** Waits a moment for an autosave on its way, whose answer says which version the queue replaces. */
    private suspend fun settleAutosave() {
        val job = autosave ?: return
        if (saving) withTimeoutOrNull(SETTLE_TIME) { joinAll(job) }
        val unknown = saving
        job.cancel()
        // The version that a lost answer left on the server is this person's own.
        if (unknown) draft = draft?.copy(serverVersion = null)
    }

    /** Whether closing would lose something. */
    private val changed: Boolean
        get() {
            val value = draft ?: return false
            val from = original ?: return editing || remote || value.hasContent || key.recoveryId != null
            return value != from && (editing || remote || value.hasContent)
        }

    /** Closes the editor at once when it holds nothing, and asks what to do with it otherwise. */
    fun close() {
        if (finishing || closed) return
        takeText()
        if (!changed) {
            loading?.cancel()
            work?.cancel()
            if (draft == null) closed = true else leave(keep = false)
            return
        }
        leaving = when {
            editing || key.shareId != null -> Leaving.CHANGES
            remote -> Leaving.SERVER_DRAFT
            else -> Leaving.DRAFT
        }
    }

    fun stay() {
        leaving = null
    }

    /** Leaves the editor. With [keep] the draft stays: on the server when that is where it lives, or on this device. */
    fun leave(keep: Boolean) {
        leaving = null
        finish(R.string.compose_write_error) {
            val value = checkNotNull(draft)
            when {
                keep && value.serverDraftId != null && !conflict && !autoSaved ->
                    outbox.enqueue(context, replyId, value, draftId, Delivery(DeliveryKind.SAVE))

                keep && !autoSaved -> outbox.save(context, draftId, value)

                !keep && !remote && key.recoveryId == null && value.serverDraftId != null ->
                    outbox.enqueue(context, replyId, value, draftId, Delivery(DeliveryKind.DELETE_DRAFT))

                else -> outbox.discardDraft(context, draftId)
            }
        }
    }

    /** Sends the draft: publishes it, schedules it, or replaces the post that it edits. */
    fun send() {
        takeText()
        problem?.let {
            notice = it.message
            return
        }
        if (conflict) {
            notice = R.string.drafts_conflict
            return
        }
        val time = draft?.scheduledAt
        deliver(
            when {
                editing -> Delivery(DeliveryKind.EDIT)
                time != null -> Delivery(DeliveryKind.SCHEDULE, time)
                else -> Delivery()
            },
        )
    }

    /** Keeps the draft on the server, as a new one with [copy]. */
    fun saveRemote(copy: Boolean = false) {
        if (draft?.validQuote != true) {
            notice = DraftProblem.QUOTE.message
            return
        }
        if (copy) {
            draft = draft?.copy(serverDraftId = null, serverVersion = null, scheduledAt = null)
        }
        deliver(Delivery(DeliveryKind.SAVE))
    }

    private fun deliver(delivery: Delivery) = finish(R.string.compose_queue_error) {
        val value = checkNotNull(draft).copy(refusalId = null)
        val shared = if (editing) value else value.copy(sharedAudience = value.visibility)
        outbox.enqueue(context, replyId, shared, draftId, delivery)
    }

    /** Ends the editor with one local write. A send and the last keystroke must not race and bring the draft back. */
    private fun finish(@StringRes message: Int, block: suspend () -> Unit) {
        if (finishing || closed || draft == null) return
        takeText()
        finishing = true
        loading?.cancel()
        work?.cancel()
        searching?.cancel()
        viewModelScope.launch {
            try {
                settleAutosave()
                writes.withLock { block() }
                closed = true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                notice = message
            } finally {
                finishing = false
            }
        }
    }

    private companion object {
        const val SEARCH_PAUSE = 300L
        const val AUTOSAVE_PAUSE = 1400L
        const val SETTLE_TIME = 3000L
    }
}

/** This draft once the server has [stored] what it was a moment ago ([sent]). */
internal fun PostDraft.savedAs(sent: PostDraft, stored: ServerDraft): PostDraft = copy(
    serverVersion = stored.draft.serverVersion,
    serverDraftId = stored.id,
    media = media.map { item ->
        val position = sent.media.indexOfFirst { it.id == item.id }
        val id = stored.draft.media.getOrNull(position)?.remoteId
        if (id == null) item else item.copy(remoteId = id, storedFocus = sent.media[position].focus)
    },
)

/** Puts [text] in the place of the selection, and the cursor after it. */
internal fun TextFieldState.inserted(text: String) = edit {
    val start = selection.min
    replace(start, selection.max, text)
    selection = TextRange(start + text.length)
}

/** Puts the selection between [before] and [after], and keeps it selected. */
internal fun TextFieldState.wrapped(before: String, after: String) = edit {
    val (start, end) = selection.min to selection.max
    insert(end, after)
    insert(start, before)
    selection = TextRange(start + before.length, end + before.length)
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
