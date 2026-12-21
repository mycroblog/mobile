package dev.mycroblog.core.model

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

@Serializable
data class ArticleDraft(val title: String = "", val summary: String = "", val tags: String = "")

@Serializable
data class Article(val title: String, val summary: String, val body: String)

data class ArticlePreview(
    val html: String,
    val summary: String,
    val bytes: Int,
    val maxBytes: Int,
    val images: Int,
    val maxImages: Int,
)

@Serializable
data class DraftRule(val automatic: String, val manual: String? = null)

@Serializable
data class DraftPolicy(val reply: DraftRule? = null, val boost: DraftRule? = null, val quote: DraftRule? = null)

@Serializable
data class ServerDraft(
    val id: String,
    val draft: PostDraft,
    val reply: String?,
    val updated: Long,
    val scheduled: Long?,
    val outcome: String?,
    val etag: String? = null,
)

data class DraftPage(val rows: List<ServerDraft> = emptyList(), val loaded: Boolean = false, val more: Boolean = false)

sealed interface DraftAction {
    data class Schedule(val time: Long?) : DraftAction
    data object Delete : DraftAction
    data object Publish : DraftAction
}

interface ServerDrafts {
    fun observe(reader: ReaderContext): Flow<DraftPage>
    suspend fun refresh(reader: ReaderContext, older: Boolean = false)
    suspend fun get(reader: ReaderContext, id: String): ServerDraft
    suspend fun save(
        reader: ReaderContext,
        draft: PostDraft,
        reply: String?,
        key: String,
        existing: ServerDraft? = null,
    ): ServerDraft
    suspend fun act(reader: ReaderContext, id: String, action: DraftAction, key: String)
    suspend fun article(reader: ReaderContext, id: String): PostDraft
    suspend fun edit(reader: ReaderContext, id: String, draft: PostDraft, key: String)
    suspend fun preview(reader: ReaderContext, draft: PostDraft): ArticlePreview
    suspend fun insertImage(reader: ReaderContext, media: DraftMedia): String
}

class DraftConflict : Exception()
