package dev.mycroblog.core.data

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dev.mycroblog.core.api.client.DraftsClient
import dev.mycroblog.core.api.client.MediaClient
import dev.mycroblog.core.api.client.NetworkError
import dev.mycroblog.core.api.client.NetworkResult
import dev.mycroblog.core.api.client.StatusesClient
import dev.mycroblog.core.api.models.ArticlePreviewRequest
import dev.mycroblog.core.api.models.ArticleSource
import dev.mycroblog.core.api.models.Draft
import dev.mycroblog.core.api.models.DraftArticleInput
import dev.mycroblog.core.api.models.DraftPoll
import dev.mycroblog.core.api.models.DraftRequest
import dev.mycroblog.core.api.models.DraftScheduleOutcomeOutcome
import dev.mycroblog.core.api.models.DraftScheduleRequest
import dev.mycroblog.core.api.models.InteractionAudience
import dev.mycroblog.core.api.models.InteractionPolicyChange
import dev.mycroblog.core.api.models.InteractionRule
import dev.mycroblog.core.api.models.MediaAttachment
import dev.mycroblog.core.api.models.Status
import dev.mycroblog.core.api.models.StatusMediaItem
import dev.mycroblog.core.api.models.Visibility
import dev.mycroblog.core.api.queryValue
import dev.mycroblog.core.data.store.SocialEntity
import dev.mycroblog.core.data.store.StoreDatabase
import dev.mycroblog.core.data.store.WriteJournal.Part
import dev.mycroblog.core.model.ArticleDraft
import dev.mycroblog.core.model.ArticlePreview
import dev.mycroblog.core.model.DraftAction
import dev.mycroblog.core.model.DraftConflict
import dev.mycroblog.core.model.DraftFocus
import dev.mycroblog.core.model.DraftGone
import dev.mycroblog.core.model.DraftMedia
import dev.mycroblog.core.model.DraftPage
import dev.mycroblog.core.model.DraftPolicy
import dev.mycroblog.core.model.DraftRule
import dev.mycroblog.core.model.EventPoll
import dev.mycroblog.core.model.PostContentParser
import dev.mycroblog.core.model.PostDraft
import dev.mycroblog.core.model.PostVisibility
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ServerDraft
import dev.mycroblog.core.model.ServerDrafts
import dev.mycroblog.core.model.chosenLanguage
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpSend
import io.ktor.client.plugins.plugin
import io.ktor.http.HttpHeaders
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Module
@InstallIn(SingletonComponent::class)
abstract class DraftModule {
    @Binds abstract fun drafts(repository: DraftRepository): ServerDrafts
}

internal fun InteractionRule.model() = DraftRule(automatic.value, manual?.value)
private fun DraftRule.request() =
    InteractionRule(InteractionAudience.fromValue(automatic), manual?.let(InteractionAudience::fromValue))
internal fun DraftPolicy.request() = InteractionPolicyChange(reply?.request(), boost?.request(), quote?.request())

private fun StatusMediaItem.model() = DraftMedia(id.toString(), "media", description.orEmpty(), id.toString())

/** The cover of an article as a draft holds it, with the picture that [status] shows of it. */
internal fun ArticleSource.cover(status: Status): List<DraftMedia> =
    listOfNotNull(cover?.model()?.copy(preview = status.article?.cover?.previewUrl?.toString()))

internal fun Draft.model(etag: String? = null): ServerDraft {
    val data = PostDraft(
        text = text, spoilerText = spoilerText, language = language.orEmpty(),
        visibility = PostVisibility.valueOf(
            visibility.name,
        ),
        sensitive = sensitive, media = (article?.cover?.let(::listOf) ?: media).map { it.model() },
        poll = poll?.let { EventPoll(it.options, it.expiresIn, it.multiple == true, it.hideTotals == true) },
        quotedStatusId = quotedStatusId?.toString(),
        article = article?.let { ArticleDraft(it.title, it.summary, it.tags.joinToString(" ")) },
        policy = interactionPolicy?.let { DraftPolicy(it.reply?.model(), it.announce?.model(), it.quote?.model()) },
        serverVersion = etag,
        serverDraftId = id.toString(),
        scheduledAt = scheduledAt?.toEpochMilliseconds(),
    )
    return ServerDraft(
        id.toString(),
        data,
        inReplyToId?.toString(),
        updatedAt.toEpochMilliseconds(),
        scheduledAt?.toEpochMilliseconds(),
        lastSchedule?.takeIf { it.outcome == DraftScheduleOutcomeOutcome.FAILED }?.let { it.reason?.value.orEmpty() },
    )
}

/** A medium the server already has, as an editor starts from it. */
internal fun MediaAttachment.draft(): DraftMedia {
    val focus = meta.focus.let { DraftFocus(it.x, it.y) }
    return DraftMedia(
        id.toString(),
        type.value,
        description.orEmpty(),
        id.toString(),
        focus,
        focus,
        previewUrl?.toString(),
    )
}

/** The drafts of one client, with the ETag of the last answer, which the generated client leaves out. */
internal class DraftClient(client: HttpClient) {
    val api = DraftsClient(client)
    var etag: String? = null
        private set

    init {
        client.plugin(HttpSend).intercept { request ->
            execute(request).also { etag = it.response.headers[HttpHeaders.ETag] }
        }
    }

    /** Creates a draft, or replaces the draft [id] if it is still at [version] (at its current one when null). */
    suspend fun save(body: DraftRequest, id: UUID?, version: String?, key: String): NetworkResult<Draft> {
        if (id == null) return api.createDraft(body, key)
        val known = version ?: when (val current = api.getDraft(id)) {
            is NetworkResult.Success -> checkNotNull(etag)
            is NetworkResult.Failure -> return current
        }
        return api.updateDraft(body, id, known, key)
    }
}

internal fun PostDraft.request(reply: String?, items: List<StatusMediaItem>) = DraftRequest(
    text = text,
    spoilerText = spoilerText.ifBlank { null },
    sensitive = sensitive,
    language = language.chosenLanguage(),
    visibility = Visibility.valueOf(visibility.name),
    inReplyToId = reply,
    quotedStatusId = quotedStatusId,
    interactionPolicy = policy?.request(),
    media = items.takeIf { article == null && it.isNotEmpty() }?.map { media ->
        buildJsonObject {
            put("id", media.id.toString())
            media.description?.let { put("description", it) }
        }
    },
    poll = poll?.let { DraftPoll(it.options, it.seconds, it.multiple, it.hideTotals) },
    article = article?.let { DraftArticleInput(it.title, it.summary, items.singleOrNull(), it.hashtags) },
)

private fun <T> NetworkResult<T>.draftResult(): T {
    if (this is NetworkResult.Failure) {
        when ((error as? NetworkError.Http)?.statusCode) {
            404 -> throw DraftGone()
            412 -> throw DraftConflict()
        }
    }
    return socialResult()
}

private const val FEED = "server-drafts"

@Singleton
class DraftRepository @Inject constructor(
    private val engine: HttpClientEngine,
    private val accounts: AccountRepository,
    private val storage: OutboxStorage,
    database: StoreDatabase,
    private val timelines: TimelineSync,
) : ServerDrafts {
    private val dao = database.timelines()
    private val json = storeJson()

    override fun observe(reader: ReaderContext) =
        dao.socialRows(reader.key, FEED).holding(dao.open, reader, FEED).map { rows ->
            val header = rows.firstOrNull { it.entry.position == -1 }?.entry ?: return@map DraftPage()
            DraftPage(
                rows.drop(1).mapNotNull { json.stored<ServerDraft>(it.entry.metadata) },
                true,
                header.cursor != null,
            )
        }.distinctUntilChanged().flowOn(Dispatchers.Default)

    private suspend fun <T> request(reader: ReaderContext, block: suspend (HttpClient) -> T): T =
        withContext(Dispatchers.IO) {
            authorizedClient(engine, checkNotNull(accounts.session(reader))).use { block(it) }
        }

    override suspend fun refresh(reader: ReaderContext, older: Boolean) {
        while (!read(reader, older)) {
            // A draft changed while the answer was on its way, so it may tell of an earlier state: it is asked again.
        }
    }

    /** Reads one page. False says that a change of a draft came between, and that the page was left out. */
    private suspend fun read(reader: ReaderContext, older: Boolean): Boolean = dao.journal.asking { asked ->
        val cursor = if (older) dao.social(reader.key, FEED).firstOrNull()?.cursor ?: return true else null
        val page = request(reader) { DraftsClient(it).listDrafts(cursor = cursor?.let(::queryValue)).socialResult() }
        val values = page.items.map { row(reader, it.model()) }
        var current = true
        write(reader) {
            if (dao.journal.isChanged(reader.key, Part.Order(FEED), asked)) {
                current = false
                return@write
            }
            val stored = dao.social(reader.key, FEED)
            val end = stored.firstOrNull()?.cursor
            if (!dao.journal.takesPage(reader.key, FEED, cursor, end, asked)) return@write
            val rows = if (older) stored.drop(1) + values else values
            val header = SocialEntity(
                reader.key,
                FEED,
                -1,
                "",
                cursor = page.nextCursor,
                loadedAt = System.currentTimeMillis(),
            )
            dao.writeSocial(header, rows.distinctBy { it.id }, emptyList(), emptyList())
        }
        current
    }

    private fun row(reader: ReaderContext, draft: ServerDraft) =
        SocialEntity(reader.key, FEED, 0, draft.id, metadata = json.encodeToString(draft))

    private suspend fun write(reader: ReaderContext, block: suspend () -> Unit) =
        accounts.writeIfSignedIn(reader) { dao.atomically(block) }

    /** Notes that the drafts on the server may have changed, so that no answer asked for before is kept. */
    internal fun changed(reader: ReaderContext) = dao.journal.wrote(reader.key, Part.Order(FEED))

    /** Takes the draft [id] out of the list: it was deleted or published. */
    internal suspend fun gone(reader: ReaderContext, id: String) = write(reader) {
        dao.removeSocial(reader.key, FEED, id)
    }

    /** Runs a request that changes a draft. Without an answer it may have changed it too. */
    private suspend fun <T> change(reader: ReaderContext, block: suspend (HttpClient) -> T): T = try {
        request(reader, block)
    } finally {
        changed(reader)
    }

    /** Shows the answer to a change of a draft of the list. A new one comes with the next refresh. */
    private suspend fun show(reader: ReaderContext, draft: ServerDraft) = write(reader) {
        val known = dao.social(reader.key, FEED).find { it.id == draft.id } ?: return@write
        dao.setSocial(listOf(known.copy(metadata = json.encodeToString(draft))))
    }

    override suspend fun get(reader: ReaderContext, id: String) = request(reader) { client ->
        val drafts = DraftClient(client)
        val result = drafts.api.getDraft(UUID.fromString(id)).draftResult().model(checkNotNull(drafts.etag))
        val files = result.draft.media.map { item ->
            val response = MediaClient(client).getMedia(UUID.fromString(item.id))
            if (response is NetworkResult.Success) {
                val focus = response.data.meta.focus.let { DraftFocus(it.x, it.y) }
                item.copy(
                    mimeType = response.data.type.value,
                    focus = focus,
                    storedFocus = focus,
                    preview = response.data.previewUrl?.toString(),
                )
            } else {
                item
            }
        }
        result.copy(draft = result.draft.copy(media = files))
    }

    private suspend fun prepare(
        client: HttpClient,
        reader: ReaderContext,
        media: List<DraftMedia>,
        key: String,
    ): List<StatusMediaItem> {
        val uploader = MediaUploader(client, storage, reader.key, key)
        return media.map {
            val id = it.remoteId?.let(UUID::fromString) ?: uploader.upload(it).id
            uploader.awaitReady(id) { true }
            uploader.updateFocus(id, it)
            StatusMediaItem(id, it.description)
        }
    }

    override suspend fun insertImage(reader: ReaderContext, media: DraftMedia) = request(reader) { client ->
        try {
            prepare(client, reader, listOf(media), UUID.randomUUID().toString()).single().id.toString()
        } finally {
            if (media.remoteId == null) storage.file(reader.key, media.id).delete()
        }
    }

    override suspend fun save(reader: ReaderContext, draft: PostDraft, reply: String?, key: String) =
        change(reader) { client ->
            require(draft.validQuote)
            val drafts = DraftClient(client)
            val body = draft.request(reply, prepare(client, reader, draft.media, key))
            val id = draft.serverDraftId?.let(UUID::fromString)
            val result = drafts.save(body, id, draft.serverVersion, key).draftResult()
            result.model() to checkNotNull(drafts.etag)
        }.let { (stored, etag) ->
            show(reader, stored)
            stored.copy(draft = stored.draft.copy(serverVersion = etag))
        }

    /** Writes the language of a new post into the draft [id] that has none, before it goes out as it is. */
    private suspend fun giveLanguage(reader: ReaderContext, client: HttpClient, id: UUID, key: String) {
        val drafts = DraftClient(client)
        val answer = drafts.api.getDraft(id)
        // A repeated request may find the draft published already, which its own answer tells.
        if (((answer as? NetworkResult.Failure)?.error as? NetworkError.Http)?.statusCode == 404) return
        val stored = answer.draftResult()
        if (stored.language.chosenLanguage() != null) return
        val draft = stored.model().draft.copy(language = accounts.newPostLanguage(reader))
        val media = stored.article?.cover?.let(::listOf) ?: stored.media
        val body = draft.request(stored.inReplyToId?.toString(), media)
        drafts.save(body, id, checkNotNull(drafts.etag), "$key:language").draftResult()
    }

    override suspend fun act(reader: ReaderContext, id: String, action: DraftAction, key: String) {
        val uuid = UUID.fromString(id)
        when (action) {
            DraftAction.Delete -> {
                change(reader) { DraftsClient(it).deleteDraft(uuid, key).draftResult() }
                gone(reader, id)
            }

            DraftAction.Publish -> {
                val post = change(reader) {
                    giveLanguage(reader, it, uuid, key)
                    DraftsClient(it).publishDraft(uuid, key).draftResult()
                }
                gone(reader, id)
                timelines.published(reader, post)
            }

            is DraftAction.Schedule -> {
                val time = action.time?.let { DraftScheduleRequest(Instant.fromEpochMilliseconds(it)) }
                val draft = change(reader) { client ->
                    val api = DraftsClient(client)
                    val result = if (time ==
                        null
                    ) {
                        api.unscheduleDraft(uuid, key)
                    } else {
                        giveLanguage(reader, client, uuid, key)
                        api.scheduleDraft(time, uuid, key)
                    }
                    result.draftResult()
                }
                show(reader, draft.model())
            }
        }
    }

    override suspend fun source(reader: ReaderContext, id: String) = request(reader) { client ->
        val api = StatusesClient(client)
        val uuid = UUID.fromString(id)
        val current = api.getStatus(uuid).draftResult()
        val source = api.getStatusSource(uuid).draftResult()
        val article = source.article
        // An edit sends the whole post again. What this app cannot send back would be lost.
        check(article != null || (current.poll == null && (current.omittedMediaCount ?: 0) == 0))
        PostDraft(
            text = source.text,
            spoilerText = source.spoilerText,
            language = source.language.chosenLanguage().orEmpty(),
            sensitive = current.sensitive,
            visibility = PostVisibility.valueOf(current.visibility.name),
            article = article?.let { ArticleDraft(it.title, it.summary, it.tags.joinToString(" ")) },
            media = if (article == null) {
                current.mediaAttachments.map { it.draft() }
            } else {
                article.cover(current)
            },
            editedPostId = id,
        )
    }

    override suspend fun preview(reader: ReaderContext, draft: PostDraft) = request(reader) { client ->
        val body = ArticlePreviewRequest(draft.text, draft.article?.summary)
        val result = StatusesClient(client).previewArticle(body, UUID.randomUUID().toString()).socialResult()
        val blocks = PostContentParser.parseHtml(result.content, emptyList())
        ArticlePreview(blocks, result.summary, result.bytes, result.maxBytes, result.images, result.maxImages)
    }
}
