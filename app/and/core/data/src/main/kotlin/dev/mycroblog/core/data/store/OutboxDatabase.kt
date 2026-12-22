package dev.mycroblog.core.data.store

import androidx.room3.AutoMigration
import androidx.room3.ColumnInfo
import androidx.room3.Dao
import androidx.room3.Database
import androidx.room3.Entity
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.RoomDatabase
import androidx.room3.Transaction
import kotlinx.coroutines.flow.Flow

/** Drafts and unconfirmed writes cannot be recreated on a cache reset. Never migrate them destructively. */
@Database(
    entities = [DraftEntity::class, OutboxEntity::class, ActionEntity::class],
    version = 3,
    autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3)],
)
abstract class OutboxDatabase : RoomDatabase() {
    abstract fun posts(): OutboxDao
}

@Entity(tableName = "drafts", primaryKeys = ["context", "reply"])
data class DraftEntity(val context: String, val reply: String, val draft: String)

/**
 * [id] is also the status request's idempotency key. [uploads] maps local file ids to server media ids. [kind] is a
 * `DeliveryKind`, with the [time] of a schedule, and [saved] says that the server holds the draft as it is here, so
 * that only its last step is left.
 */
@Entity(tableName = "outbox", primaryKeys = ["id"])
data class OutboxEntity(
    val id: String,
    val context: String,
    val replyId: String?,
    val draft: String,
    val createdAt: Long,
    val uploads: String = "{}",
    val retryAt: Long = 0,
    val failure: String? = null,
    val reason: String? = null,
    @ColumnInfo(defaultValue = "PUBLISH") val kind: String = "PUBLISH",
    val time: Long? = null,
    @ColumnInfo(defaultValue = "0") val saved: Boolean = false,
)

/** Only the latest desired state for a given post or account should be retried. */
@Entity(tableName = "social_actions", primaryKeys = ["context", "target"])
data class ActionEntity(
    val context: String,
    val target: String,
    val id: String,
    val action: String,
    val createdAt: Long,
    val retryAt: Long = 0,
    val failure: String? = null,
)

@Dao
abstract class OutboxDao {
    @Query("SELECT * FROM social_actions WHERE context = :context ORDER BY createdAt DESC")
    abstract fun actions(context: String): Flow<List<ActionEntity>>

    @Query("SELECT * FROM social_actions WHERE id = :id")
    abstract suspend fun action(id: String): ActionEntity?

    @Query("SELECT * FROM social_actions WHERE failure IS NULL")
    abstract suspend fun pendingActions(): List<ActionEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun enqueueAction(row: ActionEntity)

    @Query("UPDATE social_actions SET retryAt = :time WHERE id = :id")
    abstract suspend fun delayAction(id: String, time: Long)

    @Query("UPDATE social_actions SET failure = :reason WHERE id = :id AND failure IS NULL")
    abstract suspend fun failAction(id: String, reason: String)

    @Query("DELETE FROM social_actions WHERE context = :context AND id = :id")
    abstract suspend fun removeAction(context: String, id: String)

    @Query("DELETE FROM social_actions WHERE context = :context")
    abstract suspend fun removeActions(context: String)

    @Query("SELECT * FROM drafts WHERE context = :context AND reply = :reply")
    abstract suspend fun draft(context: String, reply: String): DraftEntity?

    @Query("SELECT context FROM drafts WHERE context LIKE :prefix || '%'")
    abstract suspend fun draftOwners(prefix: String): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun save(draft: DraftEntity)

    @Query("DELETE FROM drafts WHERE context = :context AND reply = :reply")
    abstract suspend fun discardDraft(context: String, reply: String)

    @Query("SELECT * FROM outbox WHERE context = :context ORDER BY createdAt DESC")
    abstract fun observe(context: String): Flow<List<OutboxEntity>>

    @Query("SELECT * FROM outbox WHERE failure IS NULL")
    abstract suspend fun pending(): List<OutboxEntity>

    @Query("SELECT * FROM outbox WHERE id = :id")
    abstract suspend fun post(id: String): OutboxEntity?

    @Insert
    abstract suspend fun insert(post: OutboxEntity)

    @Transaction
    open suspend fun enqueue(post: OutboxEntity, draftId: String) {
        insert(post)
        discardDraft(post.context, draftId)
    }

    /** Assign a private incoming draft to the account chosen in the share sheet. */
    @Transaction
    open suspend fun assignShare(shareId: String, context: String) {
        val staged = checkNotNull(draft(shareId, ""))
        save(DraftEntity(context, shareId, staged.draft))
        discardDraft(shareId, "")
    }

    @Query(
        "UPDATE outbox SET draft = :value, failure = 'DRAFT', reason = NULL, uploads = '{}', saved = 0 WHERE context = :context AND id = :id AND failure IS NOT NULL",
    )
    abstract suspend fun editFailed(context: String, id: String, value: String): Int

    @Query("UPDATE outbox SET failure = :failure, reason = :reason, draft = :value WHERE id = :id AND failure IS NULL")
    abstract suspend fun refuse(id: String, failure: String, reason: String?, value: String)

    @Query("UPDATE outbox SET uploads = :uploads WHERE id = :id")
    abstract suspend fun uploaded(id: String, uploads: String)

    @Query("UPDATE outbox SET saved = 1, draft = :draft WHERE id = :id")
    abstract suspend fun saved(id: String, draft: String)

    @Query("UPDATE outbox SET retryAt = :retryAt WHERE id = :id")
    abstract suspend fun delayRetry(id: String, retryAt: Long)

    @Query("UPDATE outbox SET failure = :failure, reason = :reason WHERE id = :id AND failure IS NULL")
    abstract suspend fun fail(id: String, failure: String, reason: String?): Int

    @Query("DELETE FROM outbox WHERE context = :context AND id = :id")
    abstract suspend fun remove(context: String, id: String): Int

    @Transaction
    open suspend fun retry(id: String, replacement: OutboxEntity): Boolean {
        if (remove(replacement.context, id) == 0) return false
        insert(replacement)
        return true
    }

    @Query("DELETE FROM drafts WHERE context = :context")
    abstract suspend fun removeDrafts(context: String)

    @Query("DELETE FROM outbox WHERE context = :context")
    abstract suspend fun removePosts(context: String)

    @Transaction
    open suspend fun removeContext(context: String) {
        removeDrafts(context)
        removePosts(context)
        removeActions(context)
    }
}
