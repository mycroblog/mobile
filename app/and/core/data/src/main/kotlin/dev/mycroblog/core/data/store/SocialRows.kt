package dev.mycroblog.core.data.store

import androidx.room3.ColumnInfo
import androidx.room3.Embedded
import androidx.room3.Entity
import androidx.room3.Index

/**
 * Ordered references. The page cursor and a person's profile are stored at position -1, even for an empty page. The
 * [cursor][SocialEntity.cursor] of any other entry continues after it: a page ended there. The
 * metadata of a conversation is the JSON list of the IDs of its other accounts.
 */
@Entity(
    tableName = "social",
    primaryKeys = ["context", "feed", "position"],
    indices = [Index("context", "post_id"), Index("context", "account_id")],
)
data class SocialEntity(
    val context: String,
    val feed: String,
    val position: Int,
    val id: String,
    @ColumnInfo(name = "post_id") val postId: String? = null,
    @ColumnInfo(name = "account_id") val accountId: String? = null,
    val metadata: String? = null,
    val unread: Boolean = false,
    val relation: String? = null,
    val cursor: String? = null,
    @ColumnInfo(name = "loaded_at") val loadedAt: Long = 0,
)

data class SocialRow(@Embedded val entry: SocialEntity, val person: String?, @Embedded val status: TimelineRow?)
