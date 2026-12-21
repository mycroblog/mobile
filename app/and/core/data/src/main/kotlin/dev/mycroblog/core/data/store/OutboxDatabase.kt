package dev.mycroblog.core.data.store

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
@Database(entities = [DraftEntity::class, OutboxEntity::class], version = 1)
abstract class OutboxDatabase : RoomDatabase() {
    abstract fun posts(): OutboxDao
}

@Entity(tableName = "drafts", primaryKeys = ["context", "reply"])
data class DraftEntity(val context: String, val reply: String, val draft: String)

/** [id] is also the status request's idempotency key. [uploads] maps local file ids to server media ids. */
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
)

@Dao
abstract class OutboxDao {
    @Query("SELECT * FROM drafts WHERE context = :context AND reply = :reply")
    abstract suspend fun draft(context: String, reply: String): DraftEntity?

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

    @Query("UPDATE outbox SET uploads = :uploads WHERE id = :id")
    abstract suspend fun uploaded(id: String, uploads: String)

    @Query("UPDATE outbox SET retryAt = :retryAt WHERE id = :id")
    abstract suspend fun delayRetry(id: String, retryAt: Long)

    @Query("UPDATE outbox SET failure = :failure, reason = :reason WHERE id = :id AND failure IS NULL")
    abstract suspend fun fail(id: String, failure: String, reason: String?)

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
    }
}
