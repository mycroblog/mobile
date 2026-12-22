package dev.mycroblog.core.data.store

import androidx.room3.AutoMigration
import androidx.room3.ColumnInfo
import androidx.room3.Dao
import androidx.room3.Database
import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.RoomDatabase
import androidx.room3.Transaction
import dev.mycroblog.core.data.storeJson
import dev.mycroblog.core.model.PostQuote
import dev.mycroblog.core.model.PostRecord
import dev.mycroblog.core.model.ThreadRole
import kotlinx.coroutines.flow.Flow

/**
 * The store (ADR-0008): one record per post and per account, keyed by (context, id) (§2), the order of each timeline
 * and of each thread read, and the screen state of each timeline kept apart from the records. A record's [PostEntity.data] is the JSON of its
 * domain record. Everything here can be fetched again; the database is a cache that may be thrown away.
 */
@Database(
    entities = [
        SocialEntity::class,
        PostEntity::class,
        AccountEntity::class,
        TimelineEntryEntity::class,
        TimelineEntity::class,
        PostStateEntity::class,
        NotificationEntity::class,
        NotificationStateEntity::class,
        ThreadEntity::class,
        ThreadEntryEntity::class,
        RelationshipEntity::class,
        MutedServerEntity::class,
    ],
    version = 9,
    autoMigrations = [
        AutoMigration(from = 6, to = 7),
        AutoMigration(from = 7, to = 8),
        AutoMigration(from = 8, to = 9),
    ],
)
abstract class StoreDatabase : RoomDatabase() {
    abstract fun timelines(): TimelineDao
}

/** A post of a context: `PostRecord` as JSON, with the ids the timeline query joins on. */
@Entity(tableName = "posts", primaryKeys = ["context", "id"])
data class PostEntity(
    val context: String,
    val id: String,
    @ColumnInfo(name = "account_id") val accountId: String,
    @ColumnInfo(name = "boost_id") val boostId: String?,
    val data: String,
)

/** An account of a context: `Account` as JSON. */
@Entity(tableName = "accounts", primaryKeys = ["context", "id"])
data class AccountEntity(val context: String, val id: String, val data: String)

/** The post at [position] of a timeline. Lower positions come first, with live arrivals before the first page. */
@Entity(
    tableName = "timeline_entries",
    primaryKeys = ["context", "timeline", "position"],
    indices = [Index("context", "post_id")],
)
data class TimelineEntryEntity(
    val context: String,
    val timeline: String,
    val position: Int,
    @ColumnInfo(name = "post_id") val postId: String,
)

/**
 * The state of a timeline of a context: the cursor of its next older page (null at its end or before the first
 * load), and the reading position as an anchor post and the offset from it (ADR-0008 §3). A [trimmed] timeline lost its
 * oldest entries here, and with them the place its cursor continues from.
 */
@Entity(tableName = "timelines", primaryKeys = ["context", "timeline"])
data class TimelineEntity(
    val context: String,
    val timeline: String,
    @ColumnInfo(name = "loaded") val loaded: Boolean,
    @ColumnInfo(name = "next_cursor") val nextCursor: String?,
    @ColumnInfo(name = "anchor_id") val anchorId: String?,
    @ColumnInfo(name = "anchor_offset") val anchorOffset: Int,
    @ColumnInfo(name = "trimmed", defaultValue = "0") val trimmed: Boolean = false,
)

/**
 * What the reader opened of a post of a context: its content warning ([contentOpen]) and its sensitive media
 * ([mediaShown]). Screen state, kept apart from the post's record (ADR-0008 §2), so that fetching the post again keeps
 * it.
 */
@Entity(tableName = "post_states", primaryKeys = ["context", "post_id"])
data class PostStateEntity(
    val context: String,
    @ColumnInfo(name = "post_id") val postId: String,
    @ColumnInfo(name = "content_open") val contentOpen: Boolean,
    @ColumnInfo(name = "media_shown") val mediaShown: Boolean,
)

/** A thread read of a context, by the post it was read for, and when it was read (to keep the newest ones). */
@Entity(tableName = "threads", primaryKeys = ["context", "post_id"])
data class ThreadEntity(
    val context: String,
    @ColumnInfo(name = "post_id") val postId: String,
    @ColumnInfo(name = "loaded_at") val loadedAt: Long,
)

/** The post at [position] (0 the oldest ancestor) of the thread of [threadId], with its role and reply depth. */
@Entity(
    tableName = "thread_entries",
    primaryKeys = ["context", "thread_id", "position"],
    indices = [Index("context", "post_id")],
)
data class ThreadEntryEntity(
    val context: String,
    @ColumnInfo(name = "thread_id") val threadId: String,
    val position: Int,
    @ColumnInfo(name = "post_id") val postId: String,
    val role: String,
    val depth: Int,
)

/** A row of a thread: its post and author, and the post's role and reply depth. */
data class ThreadRow(val post: String, val account: String, val role: String, val depth: Int)

/** A row of a timeline: its entry's post and author, and for a boost the boosted post and its author. */
data class TimelineRow(
    val post: String,
    val account: String,
    val boost: String?,
    @ColumnInfo(name = "boost_account") val boostAccount: String?,
)

@Dao
abstract class TimelineDao {
    @Query("SELECT * FROM relationships WHERE context = :context")
    abstract fun relationships(context: String): Flow<List<RelationshipEntity>>

    @Query("SELECT * FROM relationships WHERE context = :context AND id = :id")
    abstract suspend fun relationshipWith(context: String, id: String): RelationshipEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun setRelationships(rows: List<RelationshipEntity>)

    /**
     * Writes [rows], but not over one that was written after [asked], when these were asked for. An answer that does
     * not tell the settings of a mute leaves them as they are.
     */
    @Transaction
    open suspend fun saveRelationships(rows: List<RelationshipEntity>, asked: Long = Long.MAX_VALUE) {
        setRelationships(
            rows.mapNotNull { row ->
                val known = relationshipWith(row.context, row.id) ?: return@mapNotNull row
                if (known.readAt > asked) return@mapNotNull null
                val ended = known.mutedUntil?.let { it <= row.readAt } ?: false
                if (!row.muting || row.hidesNotifications != null || !known.muting || ended) return@mapNotNull row
                row.copy(hidesNotifications = known.hidesNotifications, mutedUntil = known.mutedUntil)
            },
        )
    }

    @Query("DELETE FROM relationships WHERE context = :context")
    abstract suspend fun clearRelationships(context: String)

    @Query(
        """
        DELETE FROM relationships WHERE NOT blocking AND NOT muting AND rowid NOT IN (
            SELECT rowid FROM relationships ORDER BY read_at DESC LIMIT :max
        )
        """,
    )
    abstract suspend fun pruneRelationships(max: Int)

    @Query("SELECT * FROM muted_servers WHERE context = :context")
    abstract fun mutedServers(context: String): Flow<List<MutedServerEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun setMutedServer(row: MutedServerEntity)

    /** Forgets a muted server, but not one that was written after [asked]. */
    @Query("DELETE FROM muted_servers WHERE context = :context AND domain = :domain AND read_at <= :asked")
    abstract suspend fun forgetMutedServer(context: String, domain: String, asked: Long)

    @Query("DELETE FROM muted_servers WHERE context = :context")
    abstract suspend fun clearMutedServers(context: String)

    @Query(
        """
        SELECT s.*, person.data AS person, p.data AS post, a.data AS account, b.data AS boost, ba.data AS boost_account
        FROM social s
        LEFT JOIN accounts person ON person.context = s.context AND person.id = s.account_id
        LEFT JOIN posts p ON p.context = s.context AND p.id = s.post_id
        LEFT JOIN accounts a ON a.context = p.context AND a.id = p.account_id
        LEFT JOIN posts b ON b.context = p.context AND b.id = p.boost_id
        LEFT JOIN accounts ba ON ba.context = b.context AND ba.id = b.account_id
        WHERE s.context = :context AND s.feed = :feed ORDER BY s.position
        """,
    )
    abstract fun socialRows(context: String, feed: String): Flow<List<SocialRow>>

    @Query("SELECT * FROM social WHERE context = :context AND feed = :feed ORDER BY position")
    abstract suspend fun social(context: String, feed: String): List<SocialEntity>

    @Query(
        "UPDATE social SET relation = :relation WHERE context = :context AND account_id = :id AND relation IS NOT NULL",
    )
    abstract suspend fun relationship(context: String, id: String, relation: String)

    @Query("DELETE FROM social WHERE context = :context AND feed = :feed")
    abstract suspend fun clearFeed(context: String, feed: String)

    @Query("DELETE FROM social WHERE context = :context")
    abstract suspend fun clearSocial(context: String)

    @Query("DELETE FROM social WHERE context = :context AND post_id = :id")
    abstract suspend fun deleteSocialPost(context: String, id: String)

    @Query("DELETE FROM social WHERE context = :context AND feed = :feed AND id = :id")
    abstract suspend fun removeSocial(context: String, feed: String, id: String)

    @Query(
        "SELECT COUNT(*) FROM social WHERE context = :context AND feed = :feed AND position >= 0 AND unread = 1",
    )
    abstract fun unreadSocial(context: String, feed: String): Flow<Int>

    /** The accounts that the conversations of a context name. */
    @Query(
        """
        SELECT * FROM accounts WHERE context = :context AND id IN (
            SELECT person.value FROM social s, json_each(s.metadata) person
            WHERE s.context = :context AND s.feed = 'MESSAGES:'
        )
        """,
    )
    abstract fun participants(context: String): Flow<List<AccountEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun setSocial(rows: List<SocialEntity>)

    @Transaction
    open suspend fun writeSocial(
        header: SocialEntity,
        rows: List<SocialEntity>,
        posts: List<PostEntity>,
        accounts: List<AccountEntity>,
    ) {
        upsertAccounts(accounts)
        upsertPosts(posts)
        clearFeed(header.context, header.feed)
        setSocial(listOf(header) + rows.mapIndexed { index, entry -> entry.copy(position = index) })
    }

    @Query(
        """
        DELETE FROM social WHERE position >= :max OR (context, feed) NOT IN (
            SELECT context, feed FROM social WHERE position = -1 ORDER BY loaded_at DESC LIMIT :feeds
        )
        """,
    )
    abstract suspend fun pruneSocial(max: Int, feeds: Int)

    @Query(
        """
        SELECT n.id, n.type, n.created_at, n.seen, n.event_id, n.voice_room_id, n.details, actor.data AS actor,
               p.data AS post, a.data AS account, b.data AS boost, ba.data AS boost_account
        FROM notifications n
        LEFT JOIN accounts actor ON actor.context = n.context AND actor.id = n.actor_id
        LEFT JOIN posts p ON p.context = n.context AND p.id = n.post_id
        LEFT JOIN accounts a ON a.context = p.context AND a.id = p.account_id
        LEFT JOIN posts b ON b.context = p.context AND b.id = p.boost_id
        LEFT JOIN accounts ba ON ba.context = b.context AND ba.id = b.account_id
        WHERE n.context = :context
        ORDER BY n.created_at DESC, n.id DESC
        """,
    )
    abstract fun notificationRows(context: String): Flow<List<NotificationRow>>

    @Query("SELECT data FROM accounts WHERE context = :context AND id = :id")
    abstract fun accountData(context: String, id: String): Flow<String?>

    @Query("SELECT EXISTS(SELECT 1 FROM notifications WHERE context = :context AND id = :id)")
    abstract suspend fun hasNotification(context: String, id: String): Boolean

    @Query("SELECT * FROM notifications WHERE context = :context ORDER BY created_at DESC, id DESC")
    abstract suspend fun notifications(context: String): List<NotificationEntity>

    @Query("SELECT * FROM notification_states WHERE context = :context")
    abstract fun observeNotifications(context: String): Flow<NotificationStateEntity?>

    @Query("SELECT * FROM notification_states WHERE context = :context")
    abstract suspend fun notificationState(context: String): NotificationStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun setNotificationState(state: NotificationStateEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertNotifications(rows: List<NotificationEntity>)

    @Query("DELETE FROM notifications WHERE context = :context")
    abstract suspend fun clearNotifications(context: String)

    @Query("DELETE FROM notifications WHERE context = :context AND id = :id")
    abstract suspend fun deleteNotification(context: String, id: String)

    @Query("DELETE FROM notification_states WHERE context = :context")
    abstract suspend fun clearNotificationState(context: String)

    @Query("DELETE FROM notifications WHERE context = :context AND post_id = :id")
    abstract suspend fun deletePostNotifications(context: String, id: String)

    @Query("UPDATE notifications SET seen = :seen WHERE context = :context AND id IN (:ids)")
    abstract suspend fun setNotificationsSeen(context: String, ids: List<String>, seen: Boolean)

    @Query("UPDATE notifications SET seen = 1 WHERE context = :context AND (id IN (:ids) OR id <= :through)")
    abstract suspend fun markNotifications(context: String, ids: List<String>, through: String?)

    @Transaction
    open suspend fun writeNotifications(
        context: String,
        posts: List<PostEntity>,
        accounts: List<AccountEntity>,
        rows: List<NotificationEntity>,
        replace: Boolean,
        state: NotificationStateEntity?,
    ) {
        upsertAccounts(accounts)
        upsertPosts(posts)
        if (replace) clearNotifications(context)
        upsertNotifications(rows)
        if (state != null) setNotificationState(state)
    }

    /** An individual read leaves all the other rows beyond the shared marker untouched. */
    @Transaction
    open suspend fun readNotifications(context: String, ids: List<String>, through: String?, unread: Int) {
        markNotifications(context, ids, through)
        val state = notificationState(context) ?: NotificationStateEntity(context)
        setNotificationState(state.copy(unread = unread))
    }

    @Query(
        """
        DELETE FROM notifications WHERE rowid IN (
            SELECT entry FROM (
                SELECT rowid AS entry, ROW_NUMBER() OVER (PARTITION BY context ORDER BY created_at DESC, id DESC) AS ordinal
                FROM notifications
            ) WHERE ordinal > :max
        )
        """,
    )
    abstract suspend fun pruneNotifications(max: Int)

    /** The rows of a timeline, newest first; a row whose records are missing is left out. */
    @Query(
        """
        SELECT p.data AS post, a.data AS account, b.data AS boost, ba.data AS boost_account
        FROM timeline_entries e
        JOIN posts p ON p.context = e.context AND p.id = e.post_id
        JOIN accounts a ON a.context = p.context AND a.id = p.account_id
        LEFT JOIN posts b ON b.context = p.context AND b.id = p.boost_id
        LEFT JOIN accounts ba ON ba.context = b.context AND ba.id = b.account_id
        WHERE e.context = :context AND e.timeline = :timeline
        ORDER BY e.position
        """,
    )
    abstract fun rows(context: String, timeline: String): Flow<List<TimelineRow>>

    @Query("SELECT post_id FROM timeline_entries WHERE context = :context AND timeline = :timeline ORDER BY position")
    abstract suspend fun ids(context: String, timeline: String): List<String>

    @Query("SELECT * FROM timelines WHERE context = :context AND timeline = :timeline")
    abstract suspend fun timeline(context: String, timeline: String): TimelineEntity?

    @Query("SELECT * FROM timelines WHERE context = :context AND timeline = :timeline")
    abstract fun observeTimeline(context: String, timeline: String): Flow<TimelineEntity?>

    // A record replaces the one of its key whole (ADR-0008 §2). INSERT OR REPLACE, rather than @Upsert, which tells a
    // conflict from another failure by the message of the driver's exception, and that message can be missing.
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertPosts(posts: List<PostEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertAccounts(accounts: List<AccountEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertTimeline(timeline: TimelineEntity)

    @Query("SELECT * FROM post_states WHERE context = :context")
    abstract fun postStates(context: String): Flow<List<PostStateEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertPostState(state: PostStateEntity)

    @Insert
    abstract suspend fun insertEntries(entries: List<TimelineEntryEntity>)

    @Query("DELETE FROM timeline_entries WHERE context = :context AND timeline = :timeline")
    abstract suspend fun deleteEntries(context: String, timeline: String)

    @Query(
        "UPDATE timelines SET anchor_id = :anchorId, anchor_offset = :offset " +
            "WHERE context = :context AND timeline = :timeline",
    )
    abstract suspend fun updatePosition(context: String, timeline: String, anchorId: String?, offset: Int)

    /**
     * Writes a page's records and the timeline's new order and state at once, so that a screen never sees the order
     * without its posts.
     */
    @Transaction
    open suspend fun write(
        posts: List<PostEntity>,
        accounts: List<AccountEntity>,
        context: String,
        timeline: String,
        ids: List<String>,
        nextCursor: String?,
        trimmed: Boolean = false,
    ) {
        upsertAccounts(accounts)
        upsertPosts(posts)
        deleteEntries(context, timeline)
        insertEntries(ids.mapIndexed { index, id -> TimelineEntryEntity(context, timeline, index, id) })
        val current = timeline(context, timeline)
        upsertTimeline(
            TimelineEntity(
                context = context,
                timeline = timeline,
                loaded = true,
                nextCursor = nextCursor,
                anchorId = current?.anchorId,
                anchorOffset = current?.anchorOffset ?: 0,
                trimmed = trimmed,
            ),
        )
    }

    @Query("SELECT MIN(position) FROM timeline_entries WHERE context = :context AND timeline = :timeline")
    abstract suspend fun newestPosition(context: String, timeline: String): Int?

    @Query(
        "SELECT EXISTS(SELECT 1 FROM timeline_entries " +
            "WHERE context = :context AND timeline = :timeline AND post_id = :id)",
    )
    abstract suspend fun hasEntry(context: String, timeline: String, id: String): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM posts WHERE context = :context AND id = :id)")
    abstract suspend fun hasPost(context: String, id: String): Boolean

    /** A duplicate event after catch-up must neither duplicate a row nor reorder the page just fetched. */
    @Transaction
    open suspend fun applyStatus(
        context: String,
        timeline: String,
        posts: List<PostEntity>,
        accounts: List<AccountEntity>,
        prepend: Boolean,
    ) {
        val id = posts.first().id
        if (!prepend && !hasPost(context, id)) return
        upsertAccounts(accounts)
        upsertPosts(posts)
        if (prepend && !hasEntry(context, timeline, id)) {
            val position = (newestPosition(context, timeline) ?: 0) - 1
            insertEntries(listOf(TimelineEntryEntity(context, timeline, position, id)))
        }
    }

    @Query("SELECT id FROM posts WHERE context = :context AND boost_id = :id")
    abstract suspend fun boostsOf(context: String, id: String): List<String>

    @Query("DELETE FROM timeline_entries WHERE context = :context AND post_id = :id")
    abstract suspend fun deleteTimelinePost(context: String, id: String)

    @Query("DELETE FROM thread_entries WHERE context = :context AND post_id = :id")
    abstract suspend fun deleteThreadPost(context: String, id: String)

    @Query("DELETE FROM post_states WHERE context = :context AND post_id = :id")
    abstract suspend fun deletePostState(context: String, id: String)

    @Query("DELETE FROM posts WHERE context = :context AND id = :id")
    abstract suspend fun deletePost(context: String, id: String)

    @Query("SELECT * FROM posts WHERE context = :context AND instr(data, '\"quotedPostId\":') > 0")
    abstract suspend fun quotingPosts(context: String): List<PostEntity>

    /**
     * Clears the quotes of [source], which is deleted, or every quote without one: only the server knows which of them
     * a new keyword filter matches. Embedded excerpts may exist without a separate cached record for their source.
     */
    @Transaction
    open suspend fun expireQuotes(context: String, source: String?) {
        val json = storeJson()
        val changed = quotingPosts(context).mapNotNull { row ->
            val record = json.decodeFromString<PostRecord>(row.data)
            if (source != null && record.quotedPostId != source) return@mapNotNull null
            val state = if (source == null) "unauthorized" else "deleted"
            val cleared = record.copy(quote = PostQuote(state), quotedPostId = null, quoteState = state)
            row.copy(data = json.encodeToString(cleared))
        }
        if (changed.isNotEmpty()) upsertPosts(changed)
    }

    /** A deletion (including a hidden edit) removes even the cached boosts and their disclosure choices. */
    @Transaction
    open suspend fun removePost(context: String, id: String) {
        expireQuotes(context, id)
        for (entry in boostsOf(context, id) + id) {
            deleteSocialPost(context, entry)
            deletePostNotifications(context, entry)
            deleteTimelinePost(context, entry)
            deleteThreadPost(context, entry)
            deleteThread(context, entry)
            deletePostState(context, entry)
            deletePost(context, entry)
        }
    }

    /**
     * Cuts every timeline to its newest [max] entries and keeps the [maxThreads] threads read last, then drops the
     * records no timeline or thread holds (ADR-0008 §3). What hides posts, a block, a mute or a muted server, stays.
     */
    @Transaction
    open suspend fun prune(max: Int, maxThreads: Int) {
        pruneSocial(max, maxThreads)
        pruneNotifications(max)
        markTrimmed(max)
        deleteEntriesFrom(max)
        deleteOldThreads(maxThreads)
        deleteUnheldThreadEntries()
        deleteUnheldPosts()
        deleteUnheldAccounts()
        deleteUnheldPostStates()
        pruneRelationships(max)
    }

    @Query(
        """
        DELETE FROM post_states WHERE NOT EXISTS (
            SELECT 1 FROM posts p WHERE p.context = post_states.context AND p.id = post_states.post_id
        )
        """,
    )
    abstract suspend fun deleteUnheldPostStates()

    /** The cursor of a timeline continues after its last entry: it must not outlive that entry. */
    @Query(
        """
        UPDATE timelines SET next_cursor = NULL, trimmed = 1 WHERE (
            SELECT COUNT(*) FROM timeline_entries e
            WHERE e.context = timelines.context AND e.timeline = timelines.timeline
        ) > :max
        """,
    )
    abstract suspend fun markTrimmed(max: Int)

    @Query(
        """
        DELETE FROM timeline_entries WHERE rowid IN (
            SELECT entry FROM (
                SELECT rowid AS entry, ROW_NUMBER() OVER (PARTITION BY context, timeline ORDER BY position) AS ordinal
                FROM timeline_entries
            ) WHERE ordinal > :max
        )
        """,
    )
    abstract suspend fun deleteEntriesFrom(max: Int)

    @Query(
        """
        DELETE FROM posts WHERE NOT EXISTS (
            SELECT 1 FROM social s JOIN posts p ON p.context = s.context AND p.id = s.post_id
            WHERE s.context = posts.context AND (p.id = posts.id OR p.boost_id = posts.id)
        ) AND NOT EXISTS (
            SELECT 1 FROM timeline_entries e WHERE e.context = posts.context AND e.post_id = posts.id
        ) AND NOT EXISTS (
            SELECT 1 FROM timeline_entries e JOIN posts w ON w.context = e.context AND w.id = e.post_id
            WHERE w.context = posts.context AND w.boost_id = posts.id
        ) AND NOT EXISTS (
            SELECT 1 FROM notifications n WHERE n.context = posts.context AND n.post_id = posts.id
        ) AND NOT EXISTS (
            SELECT 1 FROM notifications n JOIN posts p ON p.context = n.context AND p.id = n.post_id
            WHERE p.context = posts.context AND p.boost_id = posts.id
        ) AND NOT EXISTS (
            SELECT 1 FROM thread_entries t WHERE t.context = posts.context AND t.post_id = posts.id
        )
        """,
    )
    abstract suspend fun deleteUnheldPosts()

    @Query("DELETE FROM threads WHERE rowid NOT IN (SELECT rowid FROM threads ORDER BY loaded_at DESC LIMIT :max)")
    abstract suspend fun deleteOldThreads(max: Int)

    @Query(
        """
        DELETE FROM thread_entries WHERE NOT EXISTS (
            SELECT 1 FROM threads t WHERE t.context = thread_entries.context AND t.post_id = thread_entries.thread_id
        )
        """,
    )
    abstract suspend fun deleteUnheldThreadEntries()

    /** The rows of the thread read for the post [threadId], in order; a row whose records are missing is left out. */
    @Query(
        """
        SELECT p.data AS post, a.data AS account, e.role AS role, e.depth AS depth
        FROM thread_entries e
        JOIN posts p ON p.context = e.context AND p.id = e.post_id
        JOIN accounts a ON a.context = p.context AND a.id = p.account_id
        WHERE e.context = :context AND e.thread_id = :threadId
        ORDER BY e.position
        """,
    )
    abstract fun threadRows(context: String, threadId: String): Flow<List<ThreadRow>>

    /** The post [id] with its author, and for a boost the boosted post and its author; null when it is not stored. */
    @Query(
        """
        SELECT p.data AS post, a.data AS account, b.data AS boost, ba.data AS boost_account
        FROM posts p
        JOIN accounts a ON a.context = p.context AND a.id = p.account_id
        LEFT JOIN posts b ON b.context = p.context AND b.id = p.boost_id
        LEFT JOIN accounts ba ON ba.context = b.context AND ba.id = b.account_id
        WHERE p.context = :context AND p.id = :id
        """,
    )
    abstract fun postRow(context: String, id: String): Flow<TimelineRow?>

    @Query("SELECT * FROM threads WHERE context = :context AND post_id = :threadId")
    abstract fun observeThread(context: String, threadId: String): Flow<ThreadEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertThread(thread: ThreadEntity)

    @Insert
    abstract suspend fun insertThreadEntries(entries: List<ThreadEntryEntity>)

    @Query("DELETE FROM thread_entries WHERE context = :context AND thread_id = :threadId")
    abstract suspend fun deleteThreadEntries(context: String, threadId: String)

    @Query("DELETE FROM threads WHERE context = :context AND post_id = :threadId")
    abstract suspend fun deleteThreadRecord(context: String, threadId: String)

    /** Writes a thread's records and its order at once, so that a screen never sees the order without its posts. */
    @Transaction
    open suspend fun writeThread(
        posts: List<PostEntity>,
        accounts: List<AccountEntity>,
        thread: ThreadEntity,
        entries: List<ThreadEntryEntity>,
    ) {
        upsertAccounts(accounts)
        upsertPosts(posts)
        deleteThreadEntries(thread.context, thread.postId)
        insertThreadEntries(entries)
        upsertThread(thread)
    }

    @Query(
        """
        SELECT * FROM thread_entries WHERE context = :context AND thread_id IN (
            SELECT thread_id FROM thread_entries WHERE context = :context AND post_id = :postId
        ) ORDER BY thread_id, position
        """,
    )
    abstract suspend fun threadsHolding(context: String, postId: String): List<ThreadEntryEntity>

    /** Puts a new reply (the first of [posts]) after the other replies to [parent] in every thread that holds them. */
    @Transaction
    open suspend fun addReply(
        context: String,
        parent: String,
        posts: List<PostEntity>,
        accounts: List<AccountEntity>,
    ) {
        upsertAccounts(accounts)
        upsertPosts(posts)
        val id = posts.first().id
        for ((thread, entries) in threadsHolding(context, parent).groupBy { it.threadId }) {
            val index = entries.indexOfFirst { it.postId == parent }
            val holder = entries[index]
            // The thread of a post does not include other replies to the posts above it.
            if (holder.role == ThreadRole.ANCESTOR.name || entries.any { it.postId == id }) continue
            var end = index + 1
            while (end < entries.size && entries[end].depth > holder.depth) end++
            val reply = ThreadEntryEntity(context, thread, 0, id, ThreadRole.DESCENDANT.name, holder.depth + 1)
            deleteThreadEntries(context, thread)
            insertThreadEntries(
                (entries.take(end) + reply + entries.drop(end)).mapIndexed { at, entry -> entry.copy(position = at) },
            )
        }
    }

    /** Forgets the thread read for the post [threadId], as when the server says the post is gone. */
    @Transaction
    open suspend fun deleteThread(context: String, threadId: String) {
        deleteThreadEntries(context, threadId)
        deleteThreadRecord(context, threadId)
    }

    /** Drops every record of the context [context], as when its account signs out (ADR-0007 §6). */
    @Transaction
    open suspend fun deleteContext(context: String) {
        clearSocial(context)
        clearRelationships(context)
        clearMutedServers(context)
        clearNotifications(context)
        clearNotificationState(context)
        deleteEntryRows(context)
        deleteTimelineRows(context)
        deleteThreadEntryRows(context)
        deleteThreadRows(context)
        deletePostStateRows(context)
        deletePostRows(context)
        deleteAccountRows(context)
    }

    @Query("DELETE FROM timeline_entries WHERE context = :context")
    abstract suspend fun deleteEntryRows(context: String)

    @Query("DELETE FROM timelines WHERE context = :context")
    abstract suspend fun deleteTimelineRows(context: String)

    @Query("DELETE FROM thread_entries WHERE context = :context")
    abstract suspend fun deleteThreadEntryRows(context: String)

    @Query("DELETE FROM threads WHERE context = :context")
    abstract suspend fun deleteThreadRows(context: String)

    @Query("DELETE FROM post_states WHERE context = :context")
    abstract suspend fun deletePostStateRows(context: String)

    @Query("DELETE FROM posts WHERE context = :context")
    abstract suspend fun deletePostRows(context: String)

    @Query("DELETE FROM accounts WHERE context = :context")
    abstract suspend fun deleteAccountRows(context: String)

    @Query(
        """
        DELETE FROM accounts WHERE NOT EXISTS (
            SELECT 1 FROM social s WHERE s.context = accounts.context AND s.account_id = accounts.id
        ) AND accounts.id NOT IN (
            SELECT person.value FROM social s, json_each(s.metadata) person
            WHERE s.context = accounts.context AND s.feed = 'MESSAGES:'
        ) AND NOT EXISTS (
            SELECT 1 FROM notifications n WHERE n.context = accounts.context AND n.actor_id = accounts.id
        ) AND NOT EXISTS (
            SELECT 1 FROM posts p WHERE p.context = accounts.context AND p.account_id = accounts.id
        )
        """,
    )
    abstract suspend fun deleteUnheldAccounts()
}
