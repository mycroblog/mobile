package dev.mycroblog.core.model

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

interface SocialActions {
    suspend fun details(context: ReaderContext, request: PostDetailRequest): PostDetailPage
    suspend fun act(context: ReaderContext, action: SocialAction): TimelineLoad
    suspend fun source(context: ReaderContext, id: String): String?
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
    EDIT,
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
)

@Serializable
data class PollChoice(val title: String, val votes: Int?, val chosen: Boolean)
