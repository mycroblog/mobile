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
import dev.mycroblog.core.api.models.ArticleCoverInput
import dev.mycroblog.core.api.models.ArticlePreviewRequest
import dev.mycroblog.core.api.models.Draft
import dev.mycroblog.core.api.models.DraftArticleInput
import dev.mycroblog.core.api.models.DraftPoll
import dev.mycroblog.core.api.models.DraftRequest
import dev.mycroblog.core.api.models.DraftScheduleRequest
import dev.mycroblog.core.api.models.EditArticleRequest
import dev.mycroblog.core.api.models.InteractionAudience
import dev.mycroblog.core.api.models.InteractionPolicyChange
import dev.mycroblog.core.api.models.InteractionRule
import dev.mycroblog.core.api.models.StatusMediaItem
import dev.mycroblog.core.api.models.Visibility
import dev.mycroblog.core.api.queryValue
import dev.mycroblog.core.data.store.SocialEntity
import dev.mycroblog.core.data.store.StoreDatabase
import dev.mycroblog.core.model.ArticleDraft
import dev.mycroblog.core.model.ArticlePreview
import dev.mycroblog.core.model.DraftAction
import dev.mycroblog.core.model.DraftConflict
import dev.mycroblog.core.model.DraftFocus
import dev.mycroblog.core.model.DraftMedia
import dev.mycroblog.core.model.DraftPage
import dev.mycroblog.core.model.DraftPolicy
import dev.mycroblog.core.model.DraftRule
import dev.mycroblog.core.model.EventPoll
import dev.mycroblog.core.model.PostDraft
import dev.mycroblog.core.model.PostVisibility
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ServerDraft
import dev.mycroblog.core.model.ServerDrafts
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Module
@InstallIn(SingletonComponent::class)
abstract class DraftModule {
    @Binds abstract fun drafts(repository: DraftRepository): ServerDrafts
}

internal fun ArticleDraft.hashtags() = tags.split(' ', ',', '\n').filter { it.isNotBlank() }

internal fun InteractionRule.model() = DraftRule(automatic.value, manual?.value)
private fun DraftRule.request() =
    InteractionRule(InteractionAudience.fromValue(automatic), manual?.let(InteractionAudience::fromValue))
internal fun DraftPolicy.request() = InteractionPolicyChange(reply?.request(), boost?.request(), quote?.request())

private fun StatusMediaItem.model() = DraftMedia(id.toString(), "media", description.orEmpty(), id.toString())

private fun Draft.model(etag: String? = null): ServerDraft {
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
    )
    return ServerDraft(
        id.toString(),
        data,
        inReplyToId?.toString(),
        updatedAt.toEpochMilliseconds(),
        scheduledAt?.toEpochMilliseconds(),
        lastSchedule?.let { it.reason?.value ?: it.outcome.value },
        etag,
    )
}

private const val FEED = "server-drafts"

@Singleton
class DraftRepository @Inject constructor(
    private val engine: HttpClientEngine,
    private val accounts: AccountRepository,
    private val storage: OutboxStorage,
    database: StoreDatabase,
    private val timelines: TimelineSync,
    private val threads: ThreadSync,
) : ServerDrafts {
    private val dao = database.timelines()
    private val json = storeJson()
    private val writes = Mutex()

    override fun observe(reader: ReaderContext) = dao.socialRows(reader.key, FEED).map { rows ->
        val header = rows.firstOrNull { it.entry.position == -1 }?.entry ?: return@map DraftPage()
        DraftPage(
            rows.drop(1).map { json.decodeFromString<ServerDraft>(checkNotNull(it.entry.metadata)) },
            true,
            header.cursor != null,
        )
    }.distinctUntilChanged().flowOn(Dispatchers.Default)

    private suspend fun <T> request(reader: ReaderContext, block: suspend (HttpClient) -> T): T =
        withContext(Dispatchers.IO) {
            authorizedClient(engine, checkNotNull(accounts.session(reader))).use { block(it) }
        }

    override suspend fun refresh(reader: ReaderContext, older: Boolean) = writes.withLock {
        val current = if (older) dao.social(reader.key, FEED) else emptyList()
        val cursor = if (older) current.firstOrNull()?.cursor ?: return@withLock else null
        val values = request(reader) { DraftsClient(it).listDrafts(cursor = cursor?.let(::queryValue)).socialResult() }
        val rows = current.drop(1) + values.items.map { item ->
            SocialEntity(reader.key, FEED, 0, item.id.toString(), metadata = json.encodeToString(item.model()))
        }
        val header =
            SocialEntity(reader.key, FEED, -1, "", cursor = values.nextCursor, loadedAt = System.currentTimeMillis())
        accounts.writeIfSignedIn(reader) {
            dao.writeSocial(header, rows.distinctBy { it.id }, emptyList(), emptyList())
        }
        Unit
    }

    override suspend fun get(reader: ReaderContext, id: String) = request(reader) { client ->
        // The generated client exposes the response body. A save also needs the ETag of this exact read.
        var etag: String? = null
        client.plugin(HttpSend).intercept { req -> execute(req).also { etag = it.response.headers[HttpHeaders.ETag] } }
        val result = DraftsClient(client).getDraft(UUID.fromString(id)).socialResult().model(checkNotNull(etag))
        val files = result.draft.media.map { item ->
            val response = MediaClient(client).getMedia(UUID.fromString(item.id))
            if (response is NetworkResult.Success) {
                val focus = response.data.meta.focus.let { DraftFocus(it.x, it.y) }
                item.copy(mimeType = response.data.type.value, focus = focus, storedFocus = focus)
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

    override suspend fun save(
        reader: ReaderContext,
        draft: PostDraft,
        reply: String?,
        key: String,
        existing: ServerDraft?,
    ) = request(reader) { client ->
        val api = DraftsClient(client)
        require(draft.validQuote)
        val items = prepare(client, reader, draft.media, key)
        val body =
            DraftRequest(
                text = draft.text,
                spoilerText = draft.spoilerText.ifBlank {
                    null
                },
                sensitive = draft.sensitive,
                language = draft.language.ifBlank { null }, visibility = Visibility.valueOf(draft.visibility.name),
                inReplyToId = reply, quotedStatusId = draft.quotedStatusId, interactionPolicy = draft.policy?.request(),
                media = items.takeIf { draft.article == null && it.isNotEmpty() }?.map { media ->
                    buildJsonObject {
                        put("id", media.id.toString())
                        media.description?.let { put("description", it) }
                    }
                },
                poll = draft.poll?.let { DraftPoll(it.options, it.seconds, it.multiple, it.hideTotals) },
                article = draft.article?.let {
                    DraftArticleInput(it.title, it.summary, items.singleOrNull(), it.hashtags())
                },
            )
        var etag: String? = null
        client.plugin(HttpSend).intercept { req -> execute(req).also { etag = it.response.headers[HttpHeaders.ETag] } }
        val result = if (existing == null) {
            api.createDraft(body, key)
        } else {
            val version = checkNotNull(draft.serverVersion ?: existing.etag)
            api.updateDraft(body, UUID.fromString(existing.id), version, key)
        }
        if (result is NetworkResult.Failure &&
            (result.error as? NetworkError.Http)?.statusCode == 412
        ) {
            throw DraftConflict()
        }
        result.socialResult().model(checkNotNull(etag))
    }

    override suspend fun act(reader: ReaderContext, id: String, action: DraftAction, key: String) {
        request(reader) { client ->
            val api = DraftsClient(client)
            val uuid = UUID.fromString(id)
            when (action) {
                DraftAction.Delete -> api.deleteDraft(uuid, key).socialResult()

                DraftAction.Publish -> {
                    val post = api.publishDraft(uuid, key).socialResult()
                    timelines.published(reader, post)
                }

                is DraftAction.Schedule -> {
                    val whenAt = action.time
                    if (whenAt == null) {
                        api.unscheduleDraft(uuid, key).socialResult()
                    } else {
                        api.scheduleDraft(
                            DraftScheduleRequest(Instant.fromEpochMilliseconds(whenAt)),
                            uuid,
                            key,
                        ).socialResult()
                    }
                    Unit
                }
            }
        }
    }

    override suspend fun article(reader: ReaderContext, id: String) = request(reader) { client ->
        val api = StatusesClient(client)
        val uuid = UUID.fromString(id)
        val current = api.getStatus(uuid).socialResult()
        val source = api.getStatusSource(uuid).socialResult()
        val details = checkNotNull(source.article)
        PostDraft(
            text = source.text,
            language = source.language,
            sensitive = current.sensitive,
            visibility = PostVisibility.valueOf(current.visibility.name),
            article = ArticleDraft(details.title, details.summary, details.tags.joinToString(" ")),
            media = listOfNotNull(details.cover?.model()),
        )
    }

    override suspend fun edit(reader: ReaderContext, id: String, draft: PostDraft, key: String) {
        request(reader) { client ->
            val item = prepare(client, reader, draft.media, key).singleOrNull()
            val article = checkNotNull(draft.article)
            val body =
                EditArticleRequest(
                    article.title,
                    article.summary,
                    item?.let {
                        ArticleCoverInput(it.id, it.description)
                    },
                    draft.text,
                    article.hashtags(),
                    draft.language.ifBlank { null },
                    draft.sensitive,
                )
            StatusesClient(client).editArticle(body, UUID.fromString(id), key).socialResult()
        }
        threads.refresh(reader, id)
    }

    override suspend fun preview(reader: ReaderContext, draft: PostDraft) = request(reader) { client ->
        val body = ArticlePreviewRequest(draft.text, draft.article?.summary)
        val result = StatusesClient(client).previewArticle(body, UUID.randomUUID().toString()).socialResult()
        ArticlePreview(result.content, result.summary, result.bytes, result.maxBytes, result.images, result.maxImages)
    }
}
