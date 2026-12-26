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
import dev.mycroblog.core.data.keeping
import dev.mycroblog.core.data.store.WriteJournal.Part
import dev.mycroblog.core.data.storeJson
import dev.mycroblog.core.model.OpenLists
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
    version = 10,
    autoMigrations = [
        AutoMigration(from = 6, to = 7),
        AutoMigration(from = 7, to = 8),
        AutoMigration(from = 8, to = 9),
        AutoMigration(from = 9, to = 10),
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
    internal val journal = WriteJournal()

    /** The lists that the screens hold. */
    internal val open = OpenLists()

    /** Runs [block] as one change: no other write comes between what it reads and what it writes. */
    @Transaction
    open suspend fun atomically(block: suspend () -> Unit) = block()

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
    abstract suspend fun deleteSocialEntry(context: String, feed: String, id: String)

    @Transaction
    open suspend fun removeSocial(context: String, feed: String, id: String) {
        deleteSocialEntry(context, feed, id)
        journal.removed(context, Part.Entry(feed, id))
    }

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
    abstract suspend fun insertSocial(rows: List<SocialEntity>)

    /** Changes entries where they are. */
    @Transaction
    open suspend fun setSocial(rows: List<SocialEntity>) {
        insertSocial(rows)
        for (row in rows) journal.wrote(row.context, Part.Entry(row.feed, row.id))
    }

    /**
     * Writes the whole list of [header]. Its cursor is kept with the last of [rows] too, so that the list can go on from
     * there when what follows it is cut.
     */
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
        insertSocial(
            listOf(header) + rows.mapIndexed { index, entry ->
                val cursor = if (index == rows.lastIndex) header.cursor else entry.cursor
                entry.copy(position = index, cursor = cursor)
            },
        )
    }

    @Query("SELECT * FROM social WHERE position = -1 ORDER BY loaded_at DESC")
    abstract suspend fun feeds(): List<SocialEntity>

    @Query("DELETE FROM social WHERE (context, feed) NOT IN (SELECT context, feed FROM social WHERE position = -1)")
    abstract suspend fun deleteHeadlessFeeds()

    @Query("SELECT COUNT(*) FROM social WHERE context = :context AND feed = :feed AND position >= 0")
    abstract suspend fun socialSize(context: String, feed: String): Int

    @Query("DELETE FROM social WHERE context = :context AND feed = :feed AND position > :last")
    abstract suspend fun deleteSocialAfter(context: String, feed: String, last: Int)

    /** Cuts every feed to [max] entries, and keeps the [feeds] read last and those that a screen holds. */
    private suspend fun pruneSocial(max: Int, feeds: Int) {
        deleteHeadlessFeeds()
        feeds().forEachIndexed { index, head ->
            val isOpen = open.isOpen(head.context, head.feed)
            if (index >= feeds && !isOpen) return@forEachIndexed clearFeed(head.context, head.feed)
            if (socialSize(head.context, head.feed) <= max) return@forEachIndexed
            val rows = social(head.context, head.feed).drop(1)
            val cut = cut(rows.map { it.id }, max, open.places(head.context, head.feed)) ?: return@forEachIndexed
            val last = cut.endIn(rows.map { it.cursor })
            if (last != null) {
                deleteSocialAfter(head.context, head.feed, rows[last].position)
                insertSocial(listOf(head.copy(cursor = rows[last].cursor)))
            } else if (!isOpen) {
                clearFeed(head.context, head.feed)
            }
        }
    }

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

    @Query("SELECT context, unread FROM notification_states")
    abstract fun unreadNotifications(): Flow<List<UnreadRow>>

    @Query("SELECT * FROM notification_states WHERE context = :context")
    abstract suspend fun notificationState(context: String): NotificationStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun setNotificationState(state: NotificationStateEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertNotifications(rows: List<NotificationEntity>)

    @Query("DELETE FROM notifications WHERE context = :context")
    abstract suspend fun clearNotifications(context: String)

    @Query("DELETE FROM notifications WHERE context = :context AND id = :id")
    abstract suspend fun deleteNotificationRow(context: String, id: String)

    @Transaction
    open suspend fun deleteNotification(context: String, id: String) {
        deleteNotificationRow(context, id)
        journal.removed(context, Part.Notification(id))
    }

    @Query("DELETE FROM notification_states WHERE context = :context")
    abstract suspend fun clearNotificationState(context: String)

    @Query("DELETE FROM notifications WHERE context = :context AND post_id = :id")
    abstract suspend fun deletePostNotifications(context: String, id: String)

    @Query("UPDATE notifications SET seen = :seen WHERE context = :context AND id IN (:ids)")
    abstract suspend fun updateNotificationsSeen(context: String, ids: List<String>, seen: Boolean)

    @Transaction
    open suspend fun setNotificationsSeen(context: String, ids: List<String>, seen: Boolean) {
        updateNotificationsSeen(context, ids, seen)
        for (id in ids) journal.wrote(context, Part.Notification(id))
    }

    @Query("UPDATE notifications SET seen = 1 WHERE context = :context AND (id IN (:ids) OR id <= :through)")
    abstract suspend fun markNotifications(context: String, ids: List<String>, through: String?)

    /** Writes the notification of an event. One that is known stays with what is known of it. */
    @Transaction
    open suspend fun receiveNotification(
        row: NotificationEntity,
        posts: List<PostEntity>,
        accounts: List<AccountEntity>,
    ) {
        if (hasNotification(row.context, row.id)) return
        upsertAccounts(accounts)
        upsertPosts(posts)
        upsertNotifications(listOf(row))
        journal.wrote(row.context, Part.Entry(NOTIFICATIONS, row.id))
    }

    /** Those of [rows] that were neither dismissed nor lost their post after [asked], each as it was changed since. */
    private suspend fun remaining(
        context: String,
        rows: List<NotificationEntity>,
        posts: List<PostEntity>,
        asked: Long,
    ): List<NotificationEntity> {
        val gone = removedAmong(posts, asked)
        val stored = notifications(context).associateBy { it.id }
        return rows.map { it.copy(cursor = stored[it.id]?.cursor) }.filterNot {
            it.postId in gone ||
                journal.isRemoved(context, Part.Notification(it.id), asked)
        }
            .map { row ->
                stored[row.id]?.takeIf { journal.isChanged(context, Part.Notification(row.id), asked) } ?: row
            }
    }

    /**
     * Writes [rows] among the others, as the answer to a request made at [asked]. A page says [after] which cursor it
     * comes and what the [next] one is; it is left out when the list was read again since.
     */
    @Transaction
    open suspend fun addNotifications(
        context: String,
        rows: List<NotificationEntity>,
        posts: List<PostEntity>,
        accounts: List<AccountEntity>,
        asked: Long,
        after: String? = null,
        next: String? = null,
    ) {
        if (after != null) {
            val state = notificationState(context)
            if (state?.nextCursor != after) return
            setNotificationState(state.copy(nextCursor = next))
        }
        upsertAccounts(accounts, asked)
        upsertPosts(posts, asked)
        upsertNotifications(remaining(context, rows, posts, asked))
        if (after != null) keepCursor(context)
    }

    /**
     * Writes the answer to a refresh that began at [asked]. Of the stored notifications that it does not have, it keeps
     * the [older] ones, those that a block or a mute [hidden] from it, and those that came since.
     */
    @Transaction
    open suspend fun refreshNotifications(
        state: NotificationStateEntity,
        through: String?,
        rows: List<NotificationEntity>,
        posts: List<PostEntity>,
        accounts: List<AccountEntity>,
        older: Set<String>,
        hidden: Set<String>,
        asked: Long,
    ) {
        val context = state.context
        upsertAccounts(accounts, asked)
        upsertPosts(posts, asked)
        if (journal.isNewer(context, Part.Order(NOTIFICATIONS), asked)) return
        journal.answered(context, Part.Order(NOTIFICATIONS), asked)
        journal.release(context, NOTIFICATIONS, asked)
        val answered = remaining(context, rows, posts, asked)
        val listed = answered.mapTo(mutableSetOf()) { it.id }
        val arrived = journal.arrivals(context, NOTIFICATIONS, asked).toSet() - listed
        val kept = notifications(context).filter { it.id !in listed }.mapNotNull { row ->
            when (row.id) {
                in arrived -> row
                in older, in hidden -> if (through != null && row.id <= through) row.copy(seen = true) else row
                else -> null
            }
        }
        val current = notificationState(context)
        clearNotifications(context)
        upsertNotifications(answered + kept)
        // The marker may not know of what arrived since. It is read again for that.
        val counted = arrived.isEmpty() && !journal.isNewer(context, Part.Marker, asked)
        if (counted) journal.answered(context, Part.Marker, asked)
        setNotificationState(
            state.copy(
                nextCursor = if (kept.any { it.id in older }) current?.nextCursor else state.nextCursor,
                unread = if (counted) state.unread else current?.unread ?: 0,
            ),
        )
        keepCursor(context)
    }

    /**
     * Writes the marker of an event, or with [asked] that of the answer to a request made then. An individual read
     * leaves all the other rows beyond the shared marker untouched.
     */
    @Transaction
    open suspend fun readNotifications(
        context: String,
        ids: List<String>,
        through: String?,
        unread: Int,
        asked: Long? = null,
    ) {
        if (asked != null) {
            if (journal.isNewer(context, Part.Marker, asked)) return
            journal.answered(context, Part.Marker, asked)
        } else {
            journal.wrote(context, Part.Marker)
        }
        val read = notifications(context).filter { !it.seen && (it.id in ids || (through != null && it.id <= through)) }
        for (row in read) journal.wrote(context, Part.Notification(row.id))
        markNotifications(context, ids, through)
        val state = notificationState(context) ?: NotificationStateEntity(context)
        setNotificationState(state.copy(unread = unread))
    }

    @Query("SELECT context FROM notifications GROUP BY context HAVING COUNT(*) > :max")
    abstract suspend fun longInboxes(max: Int): List<String>

    /** Cuts the notifications of every account to [max]. */
    private suspend fun pruneNotifications(max: Int) {
        for (context in longInboxes(max)) {
            val rows = notifications(context)
            val cut = cut(rows.map { it.id }, max, open.places(context, NOTIFICATIONS)) ?: continue
            val last = cut.endIn(rows.map { it.cursor })
            val state = notificationState(context) ?: continue
            if (last != null) {
                rows.drop(last + 1).forEach { deleteNotificationRow(context, it.id) }
                setNotificationState(state.copy(nextCursor = rows[last].cursor))
            } else if (!open.isOpen(context, NOTIFICATIONS)) {
                clearNotifications(context)
                setNotificationState(state.copy(loaded = false, nextCursor = null))
            }
        }
    }

    /** Keeps the cursor of the list with its oldest entry, as [writeSocial] does. */
    @Query(
        """
        UPDATE notifications SET next_cursor = (SELECT next_cursor FROM notification_states WHERE context = :context)
        WHERE context = :context AND id = (
            SELECT id FROM notifications WHERE context = :context ORDER BY created_at, id LIMIT 1
        )
        """,
    )
    abstract suspend fun keepCursor(context: String)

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
    abstract suspend fun insertPosts(posts: List<PostEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertAccounts(accounts: List<AccountEntity>)

    /** Whether the answer to a request made at [asked] may write [part], or without it an event or an action. */
    private fun takes(context: String, part: Part, asked: Long?): Boolean {
        if (asked == null) {
            journal.wrote(context, part)
            return true
        }
        if (journal.isNewer(context, part, asked)) return false
        journal.answered(context, part, asked)
        return true
    }

    /** The IDs of those of [posts] that were deleted after [asked], alone or with the post that they boost. */
    internal fun removedAmong(posts: List<PostEntity>, asked: Long): Set<String> = posts.filter { post ->
        listOfNotNull(post.id, post.boostId).any { journal.isRemoved(post.context, Part.Post(it), asked) }
    }.mapTo(mutableSetOf()) { it.id }

    /**
     * Writes the records of an event or of an action of the reader, or, with [asked], those of the answer to a request
     * made then: it leaves what is newer as it is, and what was deleted since stays deleted.
     */
    @Transaction
    open suspend fun upsertPosts(posts: List<PostEntity>, asked: Long? = null) {
        val gone = if (asked == null) emptySet() else removedAmong(posts, asked)
        insertPosts(posts.filter { it.id !in gone && takes(it.context, Part.Post(it.id), asked) })
        if (asked == null || posts.isEmpty()) return
        val context = posts.first().context
        for (source in journal.removedPosts(context, asked)) expireQuotes(context, source)
    }

    @Transaction
    open suspend fun upsertAccounts(accounts: List<AccountEntity>, asked: Long? = null) {
        insertAccounts(accounts.filter { takes(it.context, Part.Account(it.id), asked) })
    }

    /** The answer to an action on the post [id] that was sent at [asked]. A post deleted since stays deleted. */
    @Transaction
    open suspend fun changePost(
        context: String,
        id: String,
        posts: List<PostEntity>,
        accounts: List<AccountEntity>,
        asked: Long,
    ) {
        if (journal.isRemoved(context, Part.Post(id), asked)) return
        upsertAccounts(accounts)
        upsertPosts(posts)
    }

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
     * Writes the answer to a refresh that began at [asked], records and order at once, so that a screen never sees the
     * order without its posts. The page takes the place of the entries it [covered]. With [meets], older ones follow
     * it. What arrived since stays above it, and what a block or a mute [hidden] stays in its place.
     */
    @Transaction
    open suspend fun refreshTimeline(
        context: String,
        timeline: String,
        page: PageEntity,
        covered: Set<String>,
        meets: Boolean,
        hidden: Set<String>,
        asked: Long,
    ) {
        upsertAccounts(page.accounts, asked)
        upsertPosts(page.posts, asked)
        if (journal.isNewer(context, Part.Order(timeline), asked)) return
        journal.answered(context, Part.Order(timeline), asked)
        val gone = removedAmong(page.posts, asked)
        val answered = page.ids.distinct() - gone
        val current = ids(context, timeline)
        val new = journal.arrivals(context, timeline, asked) + journal.loose(context, timeline)
        val held = journal.release(context, timeline, asked).filter { it !in current && hasPost(context, it) }
        val arrived = (held + current.filter { it in new }) - answered.toSet()
        val listed = (answered + arrived).toSet()
        val older = if (meets) current.filter { it !in covered && it !in listed } else emptyList()
        val order = arrived + keeping(hidden - listed, current.filter { it in covered }, answered) + older
        val state = timeline(context, timeline)
        writeOrder(
            context,
            timeline,
            order,
            if (older.isEmpty()) page.nextCursor else state?.nextCursor,
            older.isNotEmpty() && state?.trimmed == true,
        )
    }

    /** Writes the [page] after the cursor [after], unless the timeline was read again since [asked]. */
    @Transaction
    open suspend fun addOlder(context: String, timeline: String, page: PageEntity, after: String, asked: Long) {
        if (timeline(context, timeline)?.nextCursor != after) return
        upsertAccounts(page.accounts, asked)
        upsertPosts(page.posts, asked)
        val order = (ids(context, timeline) + (page.ids - removedAmong(page.posts, asked))).distinct()
        writeOrder(context, timeline, order, page.nextCursor, trimmed = false)
    }

    private suspend fun writeOrder(
        context: String,
        timeline: String,
        ids: List<String>,
        nextCursor: String?,
        trimmed: Boolean,
    ) {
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

    /**
     * A duplicate event after catch-up must neither duplicate a row nor reorder the page just fetched. While the timeline
     * is on hold, an entry of the stream waits in the journal. The reader's [own] post never does.
     */
    @Transaction
    open suspend fun applyStatus(
        context: String,
        timeline: String,
        posts: List<PostEntity>,
        accounts: List<AccountEntity>,
        prepend: Boolean,
        own: Boolean = false,
    ) {
        val id = posts.first().id
        if (!prepend && !hasPost(context, id)) return
        upsertAccounts(accounts)
        upsertPosts(posts)
        if (!prepend || hasEntry(context, timeline, id)) return
        if (own) journal.addLoose(context, timeline, id)
        if (own || !journal.holds(context, timeline, id)) {
            journal.wrote(context, Part.Entry(timeline, id))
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
            journal.removed(context, Part.Post(entry))
        }
    }

    /**
     * Cuts every list to its newest [max] entries and keeps the [maxThreads] threads and feeds read last, then drops the
     * records no list holds (ADR-0008 §3). A list stays whole down to its reader, and what a screen holds stays. A cut
     * list ends at another cursor than before. What hides posts, a block, a mute or a muted server, stays.
     */
    @Transaction
    open suspend fun prune(max: Int, maxThreads: Int) {
        pruneSocial(max, maxThreads)
        pruneNotifications(max)
        for (timeline in longTimelines(max)) {
            val places =
                open.places(timeline.context, timeline.timeline) + listOfNotNull(timeline.anchorId?.let(::listOf))
            val cut = cut(ids(timeline.context, timeline.timeline), max, places)
            if (cut != null) cutTimeline(timeline, cut.limit)
        }
        for (thread in threads().drop(maxThreads)) {
            if (!open.isOpen(
                    thread.context,
                    OpenLists.thread(thread.postId),
                )
            ) {
                deleteThread(thread.context, thread.postId)
            }
        }
        deleteUnheldThreadEntries()
        // The posts that wait in the journal are in no list yet.
        if (!journal.isHolding()) {
            deleteUnheldPosts()
            deleteUnheldAccounts()
            deleteUnheldPostStates()
        }
        pruneRelationships(max)
    }

    /** A list keeps [limit] entries, and those down to [reader] in any case. */
    private class Cut(val reader: Int, val limit: Int) {
        /** The entry that the list ends with: the last one whose cursor is known, or the next one after the limit. */
        fun endIn(cursors: List<String?>): Int? = (limit - 1 downTo reader.coerceAtLeast(0)).firstOrNull {
            cursors[it] != null
        } ?: (limit..cursors.lastIndex).firstOrNull { reader >= 0 && cursors[it] != null }
    }

    /**
     * How to cut the list of [ids] to [max] entries, and more when a reader at one of the [places] is further down.
     * Null leaves it as it is, because it is no longer, or a reader may be anywhere in it.
     */
    private fun cut(ids: List<String>, max: Int, places: List<List<String>>): Cut? {
        val index = ids.withIndex().associate { it.value to it.index }
        val reader = places.maxOfOrNull { place -> place.mapNotNull(index::get).maxOrNull() ?: return null } ?: -1
        val limit = if (reader < 0) max else maxOf(max, reader + 1 + READER_MARGIN)
        return if (ids.size > limit) Cut(reader, limit) else null
    }

    @Query(
        """
        DELETE FROM post_states WHERE NOT EXISTS (
            SELECT 1 FROM posts p WHERE p.context = post_states.context AND p.id = post_states.post_id
        )
        """,
    )
    abstract suspend fun deleteUnheldPostStates()

    @Query(
        """
        SELECT * FROM timelines WHERE (
            SELECT COUNT(*) FROM timeline_entries e
            WHERE e.context = timelines.context AND e.timeline = timelines.timeline
        ) > :max
        """,
    )
    abstract suspend fun longTimelines(max: Int): List<TimelineEntity>

    @Query(
        """
        DELETE FROM timeline_entries WHERE context = :context AND timeline = :timeline AND position NOT IN (
            SELECT position FROM timeline_entries WHERE context = :context AND timeline = :timeline
            ORDER BY position LIMIT :limit
        )
        """,
    )
    abstract suspend fun deleteEntriesFrom(context: String, timeline: String, limit: Int)

    /** The cursor of a timeline continues after its last entry: it must not outlive that entry. */
    private suspend fun cutTimeline(timeline: TimelineEntity, limit: Int) {
        deleteEntriesFrom(timeline.context, timeline.timeline, limit)
        upsertTimeline(timeline.copy(nextCursor = null, trimmed = true))
    }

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

    /** The threads, the one read last first. */
    @Query("SELECT * FROM threads ORDER BY loaded_at DESC")
    abstract suspend fun threads(): List<ThreadEntity>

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

    /**
     * Writes a thread's records and its order at once, so that a screen never sees the order without its posts. A reply
     * that came after [asked] stays in it.
     */
    @Transaction
    open suspend fun writeThread(
        posts: List<PostEntity>,
        accounts: List<AccountEntity>,
        thread: ThreadEntity,
        entries: List<ThreadEntryEntity>,
        asked: Long,
    ) {
        val context = thread.context
        val name = threadName(thread.postId)
        upsertAccounts(accounts, asked)
        upsertPosts(posts, asked)
        val gone = removedAmong(posts, asked)
        if (thread.postId in gone || journal.isNewer(context, Part.Order(name), asked)) return
        journal.answered(context, Part.Order(name), asked)
        val replies = journal.arrivals(context, name, asked).associateWith { replyParent(context, thread.postId, it) }
        replaceThread(context, thread.postId, entries.filter { it.postId !in gone })
        upsertThread(thread)
        for ((id, parent) in replies) if (parent != null) insertReply(context, thread.postId, parent, id)
    }

    private suspend fun replaceThread(context: String, threadId: String, entries: List<ThreadEntryEntity>) {
        deleteThreadEntries(context, threadId)
        insertThreadEntries(entries.mapIndexed { index, entry -> entry.copy(position = index) })
    }

    @Query("SELECT * FROM thread_entries WHERE context = :context AND thread_id = :threadId ORDER BY position")
    abstract suspend fun threadEntries(context: String, threadId: String): List<ThreadEntryEntity>

    /** The post that the reply [id] of a stored thread answers: the nearest one above it that is less deep. */
    private suspend fun replyParent(context: String, threadId: String, id: String): String? {
        val entries = threadEntries(context, threadId)
        val index = entries.indexOfFirst { it.postId == id }
        if (index < 0) return null
        return entries.take(index).lastOrNull { it.depth < entries[index].depth }?.postId
    }

    @Query("SELECT DISTINCT thread_id FROM thread_entries WHERE context = :context AND post_id = :postId")
    abstract suspend fun threadsHolding(context: String, postId: String): List<String>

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
        for (thread in threadsHolding(context, parent)) insertReply(context, thread, parent, id)
    }

    private suspend fun insertReply(context: String, thread: String, parent: String, id: String) {
        val entries = threadEntries(context, thread)
        val index = entries.indexOfFirst { it.postId == parent }
        val holder = entries.getOrNull(index) ?: return
        // The thread of a post does not include other replies to the posts above it.
        if (holder.role == ThreadRole.ANCESTOR.name || entries.any { it.postId == id }) return
        var end = index + 1
        while (end < entries.size && entries[end].depth > holder.depth) end++
        val reply = ThreadEntryEntity(context, thread, 0, id, ThreadRole.DESCENDANT.name, holder.depth + 1)
        replaceThread(context, thread, entries.take(end) + reply + entries.drop(end))
        journal.wrote(context, Part.Entry(threadName(thread), id))
    }

    /** Forgets the thread read for the post [threadId], as when the post is deleted. */
    @Transaction
    open suspend fun deleteThread(context: String, threadId: String) {
        deleteThreadEntries(context, threadId)
        deleteThreadRecord(context, threadId)
    }

    /** Forgets the thread of a post that is gone, as the server said to who asked at [asked]. */
    @Transaction
    open suspend fun threadGone(context: String, threadId: String, asked: Long) {
        val order = Part.Order(threadName(threadId))
        if (journal.isNewer(context, order, asked)) return
        journal.answered(context, order, asked)
        deleteThread(context, threadId)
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

/** The records of an answered page, and the entries it lists. */
class PageEntity(
    val posts: List<PostEntity>,
    val accounts: List<AccountEntity>,
    val ids: List<String>,
    val nextCursor: String?,
)

/** The name of the notifications as a list. */
internal const val NOTIFICATIONS = OpenLists.NOTIFICATIONS

/** How many entries stay below the last one that a reader sees, or that the position is kept of. */
internal const val READER_MARGIN = 100

private fun threadName(postId: String) = "thread:$postId"
