package dev.mycroblog.core.model

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

interface SocialActions {
    suspend fun details(context: ReaderContext, request: PostDetailRequest): PostDetailPage
    suspend fun act(context: ReaderContext, action: SocialAction): TimelineLoad
    fun pending(context: ReaderContext): Flow<List<PendingAction>>
    suspend fun retry(context: ReaderContext, id: String)
    suspend fun discard(context: ReaderContext, id: String)
}

enum class ActionKind {
    FAVOURITE,
    UNFAVOURITE,
    BOOST,
    UNBOOST,
    BOOKMARK,
    UNBOOKMARK,
    FOLLOW,
    UNFOLLOW,
    BLOCK,
    UNBLOCK,
    MUTE,
    UNMUTE,
    DELETE,
    VOTE,
    PIN,
    UNPIN,
    MUTE_THREAD,
    UNMUTE_THREAD,
    REACT,
    UNREACT,
    REVOKE_QUOTE,
    POLICY,
}

@Serializable
data class SocialAction(
    val kind: ActionKind,
    val id: String,
    val text: String = "",
    val choices: List<Int> = emptyList(),
    val accountId: String? = null,
    val pollId: String? = null,
    val rule: PostRule? = null,
    val muteSeconds: Int = 0,
    val hideNotifications: Boolean = true,
)

data class PendingAction(val id: String, val action: SocialAction, val failed: Boolean, val reason: String? = null)

@Serializable
data class PostPoll(
    val id: String,
    val multiple: Boolean,
    val expired: Boolean,
    val voted: Boolean,
    val options: List<PollChoice>,
    val expiresAt: Long? = null,
    /** The votes, one per chosen option. */
    val votes: Int? = null,
    /** The people who voted, or null when the server does not know. */
    val voters: Int? = null,
) {
    /** What a share is a share of: a person can choose several options of a [multiple] poll. */
    val total: Int? get() = if (multiple) voters ?: votes else votes
}

@Serializable
data class PollChoice(val title: String, val votes: Int?, val chosen: Boolean)
