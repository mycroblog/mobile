package dev.mycroblog.core.model

import kotlinx.coroutines.flow.Flow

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

@kotlinx.serialization.Serializable
data class NotificationDetails(
    val interactionId: String? = null,
    val draftId: String? = null,
    val movedTo: String? = null,
    val description: String? = null,
    val announcementId: String? = null,
    val reaction: PostReaction? = null,
)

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

interface Notifications {
    suspend fun requests(context: ReaderContext): NotificationRequests

    fun items(context: ReaderContext): Flow<List<NotificationItem>>

    fun state(context: ReaderContext): Flow<StoredNotifications>

    fun account(context: ReaderContext, id: String): Flow<Account?>

    suspend fun refresh(context: ReaderContext): TimelineLoad

    suspend fun loadOlder(context: ReaderContext): TimelineLoad

    suspend fun markThrough(context: ReaderContext, id: String): TimelineLoad

    suspend fun dismiss(context: ReaderContext, id: String): TimelineLoad

    suspend fun markRead(context: ReaderContext, id: String): TimelineLoad

    /** The active account owns this subscription while the app is visible, even outside the list. */
    suspend fun stream(
        context: ReaderContext,
        onRequests: (held: Long, senders: Long) -> Unit = { _, _ -> },
        onRefresh: (TimelineLoad) -> Unit = {},
    )
}
