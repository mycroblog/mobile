package dev.mycroblog.core.data.store

import androidx.room3.ColumnInfo
import androidx.room3.Embedded
import androidx.room3.Entity
import androidx.room3.Index

/**
 * References the same actor and post records as timelines and threads (ADR-0008 §2). The [cursor] of
 * an entry that a page ended with continues after it.
 */
@Entity(tableName = "notifications", primaryKeys = ["context", "id"], indices = [Index("context", "post_id")])
data class NotificationEntity(
    val context: String,
    val id: String,
    val type: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    val seen: Boolean,
    @ColumnInfo(name = "event_id") val eventId: String? = null,
    @ColumnInfo(name = "voice_room_id") val voiceRoomId: String? = null,
    @ColumnInfo(name = "actor_id") val actorId: String?,
    @ColumnInfo(name = "post_id") val postId: String?,
    val details: String? = null,
    @ColumnInfo(name = "next_cursor") val cursor: String? = null,
)

@Entity(tableName = "notification_states", primaryKeys = ["context"])
data class NotificationStateEntity(
    val context: String,
    val loaded: Boolean = false,
    @ColumnInfo(name = "next_cursor") val nextCursor: String? = null,
    val unread: Int = 0,
)

data class NotificationRow(
    val id: String,
    val type: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    val seen: Boolean,
    @ColumnInfo(name = "event_id") val eventId: String? = null,
    @ColumnInfo(name = "voice_room_id") val voiceRoomId: String? = null,
    val details: String? = null,
    val actor: String?,
    @Embedded val status: TimelineRow?,
)

/** How many notifications of a context are unread. */
data class UnreadRow(val context: String, val unread: Int)
