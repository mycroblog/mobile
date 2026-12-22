package dev.mycroblog.core.data.store

import androidx.room3.ColumnInfo
import androidx.room3.Entity

/**
 * Whether the reader blocks or mutes the account [id], as last read at [readAt]. A mute hides nothing while its
 * settings are unknown: [hidesNotifications] is null then. It ends at [mutedUntil], or only when it is undone.
 */
@Entity(tableName = "relationships", primaryKeys = ["context", "id"])
data class RelationshipEntity(
    val context: String,
    val id: String,
    val blocking: Boolean,
    val muting: Boolean,
    @ColumnInfo(name = "hides_notifications") val hidesNotifications: Boolean?,
    @ColumnInfo(name = "muted_until") val mutedUntil: Long?,
    @ColumnInfo(name = "read_at") val readAt: Long,
)

/** A server that the reader mutes, with its subdomains. */
@Entity(tableName = "muted_servers", primaryKeys = ["context", "domain"])
data class MutedServerEntity(val context: String, val domain: String, @ColumnInfo(name = "read_at") val readAt: Long)
