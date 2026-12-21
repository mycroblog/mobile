package dev.mycroblog.core.model

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

@Serializable
enum class PostVisibility { PUBLIC, LOCAL, UNLISTED, PRIVATE, DIRECT }

/** The opaque id points to the app's private copy of an attachment. */
@Serializable
data class DraftMedia(val id: String, val mimeType: String, val description: String = "", val remoteId: String? = null)

@Serializable
data class PostDraft(
    val text: String = "",
    val spoilerText: String = "",
    val language: String = "",
    val visibility: PostVisibility = PostVisibility.PUBLIC,
    val media: List<DraftMedia> = emptyList(),
    val sensitive: Boolean = false,
    val eventId: String? = null,
    val poll: EventPoll? = null,
    val quotedStatusId: String? = null,
    val article: ArticleDraft? = null,
    val policy: DraftPolicy? = null,
    val serverVersion: String? = null,

)

enum class PostFailure { EXPIRED, REJECTED, MEDIA, SIGN_IN }

/** A pending post until delivered, or an unsent one when [failure] is set. */
data class OutgoingPost(
    val id: String,
    val replyId: String?,
    val draft: PostDraft,
    val createdAt: Long,
    val failure: PostFailure? = null,
    val reason: String? = null,
)

/** Local drafts and the durable send queue of a signed-in account (ADR-0008 §6). */
interface PostOutbox {
    suspend fun load(context: ReaderContext, draftId: String?): PostDraft?

    suspend fun save(context: ReaderContext, draftId: String?, draft: PostDraft)

    suspend fun discardDraft(context: ReaderContext, draftId: String?)

    suspend fun importMedia(context: ReaderContext, uriString: String): DraftMedia

    /** An incoming share has its own draft, independent of the account's unsent new post. */
    suspend fun enqueue(context: ReaderContext, replyId: String?, draft: PostDraft, draftId: String? = replyId): String

    fun observe(context: ReaderContext): Flow<List<OutgoingPost>>

    suspend fun retry(context: ReaderContext, id: String)

    suspend fun discard(context: ReaderContext, id: String)
}
