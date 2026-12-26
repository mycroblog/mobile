package dev.mycroblog.core.model

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

/** A notification may come from the server itself, or concern a post the reader can no longer see. */
data class NotificationItem(
    val id: String,
    val type: String,
    val createdAt: Long,
    val read: Boolean,
    val account: Account?,
    val post: TimelinePost?,
    val eventId: String? = null,
    val voiceRoomId: String? = null,
    val details: NotificationDetails = NotificationDetails(),
)

/** What a notification tells besides its account and post, as values that the screen words in the reader's language. */
@kotlinx.serialization.Serializable
data class NotificationDetails(
    val interactionId: String? = null,
    val draftId: String? = null,
    val movedTo: String? = null,
    val announcementId: String? = null,
    val reaction: PostReaction? = null,
    /** A name given by people or the server, such as an event's title, an account or a server. */
    val subject: String? = null,
    /** The server's value for an outcome, a state or a reason; what it means depends on the notification's type. */
    val reason: String? = null,
    /** An explanation written by a moderator or an administrator. */
    val note: String? = null,
    val date: Long? = null,
    val days: Int? = null,
    val exportUntil: Long? = null,
    val followersLost: Int? = null,
    val followingLost: Int? = null,
)

@Serializable
data class NotificationRequests(
    val follows: Set<String> = emptySet(),
    val interactions: Set<String> = emptySet(),
    val moreFollows: Boolean = false,
    val moreInteractions: Boolean = false,
    val held: Long = 0L,
    val senders: Long = 0L,
)

/** The server counts unread notifications across pages, including ones not loaded here. */
data class StoredNotifications(val loaded: Boolean = false, val hasOlder: Boolean = false, val unreadCount: Int = 0)

/** The outcome of a change of several notifications: those the server did not take, and why. */
data class NotificationChange(val failed: Set<String> = emptySet(), val failure: TimelineFailure? = null)

interface Notifications {
    fun account(context: ReaderContext, id: String): Flow<Account?>

    /** What waits for the reader's decision, as it was read last. */
    fun requests(context: ReaderContext): Flow<NotificationRequests>

    /** Reads what waits. A part that cannot be read stays as it was. */
    suspend fun refreshRequests(context: ReaderContext)

    fun items(context: ReaderContext): Flow<List<NotificationItem>>

    fun state(context: ReaderContext): Flow<StoredNotifications>

    /** How many notifications are unread, by the key of each context that was counted. */
    fun unread(): Flow<Map<String, Int>>

    suspend fun refresh(context: ReaderContext): TimelineLoad

    suspend fun loadOlder(context: ReaderContext): TimelineLoad

    suspend fun markThrough(context: ReaderContext, id: String): TimelineLoad

    suspend fun dismiss(context: ReaderContext, ids: List<String>): NotificationChange

    /** They show as read at once. Those the server does not take show as unread again. */
    suspend fun markRead(context: ReaderContext, ids: List<String>): NotificationChange

    /** The active account owns this subscription while the app is visible, even outside the list. */
    suspend fun stream(context: ReaderContext, onRefresh: (TimelineLoad) -> Unit = {})
}
