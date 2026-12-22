package dev.mycroblog.core.model

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class ArticleDraft(val title: String = "", val summary: String = "", val tags: String = "") {
    val hashtags: List<String> get() = tags.split(' ', ',', '\n').filter { it.isNotBlank() }
}

/** What makes a post an article. Its [body] is empty where the server sent the summary alone. */
@Serializable
data class Article(
    val title: String,
    val summary: String,
    @SerialName("blocks") val body: List<ContentBlock> = emptyList(),
) {
    /** The images in the body, as the media viewer goes through them after the cover. */
    val images: List<Media>
        get() = body.mapNotNull { it.image }.map { image ->
            val ratio = image.height?.let { height -> image.width?.toFloat()?.div(height) }
            Media(MediaType.IMAGE, image.description, image.url, null, ratio, image.url, image.url)
        }
}

data class ArticlePreview(
    val body: List<ContentBlock>,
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

/** The [failure] says why its last schedule published nothing: a reason of the API, or empty for an unknown one. */
@Serializable
data class ServerDraft(
    val id: String,
    val draft: PostDraft,
    val reply: String?,
    val updated: Long,
    val scheduled: Long?,
    val failure: String? = null,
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

    /** Creates a server draft, or replaces the one that [draft] names if nobody changed it since. */
    suspend fun save(reader: ReaderContext, draft: PostDraft, reply: String?, key: String): ServerDraft
    suspend fun act(reader: ReaderContext, id: String, action: DraftAction, key: String)

    /** What the author typed of a published post or article, to edit it. */
    suspend fun source(reader: ReaderContext, id: String): PostDraft
    suspend fun preview(reader: ReaderContext, draft: PostDraft): ArticlePreview
    suspend fun insertImage(reader: ReaderContext, media: DraftMedia): String
}

class DraftConflict : Exception()

/** The draft or post is no longer on the server. */
class DraftGone : Exception()
