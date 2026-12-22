package dev.mycroblog.core.data

import dev.mycroblog.core.data.store.SocialEntity
import dev.mycroblog.core.data.store.SocialRow
import dev.mycroblog.core.data.store.TimelineDao
import dev.mycroblog.core.data.store.WriteJournal.Part
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.Room
import dev.mycroblog.core.model.RoomEntry
import dev.mycroblog.core.model.RoomIcon
import dev.mycroblog.core.model.RoomInvitation
import dev.mycroblog.core.model.RoomInvitations
import dev.mycroblog.core.model.RoomMember
import dev.mycroblog.core.model.RoomPage
import dev.mycroblog.core.model.RoomQuery
import dev.mycroblog.core.model.RoomView
import dev.mycroblog.core.model.VoiceSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable

/** A room without its people, whose accounts are records of their own. */
@Serializable
private data class RoomRecord(val settings: VoiceSettings, val count: Int, val canSpeak: Boolean, val icon: RoomIcon?)

@Serializable
private data class MemberRecord(
    val speaker: Boolean,
    val hosting: Boolean,
    val cohost: Boolean,
    val hand: Boolean,
    val blocked: Boolean,
    val session: String?,
)

/**
 * The voice rooms as they were read last, among the ordered references of [SocialEntity]: the lists of the lobby, each
 * room with the people in it, and who is invited.
 */
internal class RoomStore(val dao: TimelineDao, private val accounts: AccountRepository) {
    private val json = storeJson()
    private val people = DecodedCache(Account.serializer())

    /** Runs [block], which reads what it writes here, with the time at which it asked. */
    suspend inline fun asking(block: suspend (Long) -> Unit) = dao.journal.asking(block)

    private val RoomQuery.feed get() = if (history) "VOICE_HISTORY" else "VOICE_ROOMS:${tag.removePrefix("#")}"
    private fun room(id: String) = "VOICE_ROOM:$id"
    private fun guests(id: String) = "VOICE_GUESTS:$id"

    fun list(context: ReaderContext, query: RoomQuery): Flow<RoomPage?> = observe(context, query.feed) { head, rows ->
        RoomPage(
            rows.mapNotNull { row -> row.metadata<RoomEntry>()?.copy(host = row.account()) },
            head.entry.cursor,
        )
    }

    /** Puts the page asked for at [asked] above the rooms it does not reach, or after the cursor [after]. */
    suspend fun keep(context: ReaderContext, query: RoomQuery, page: RoomPage, after: String?, asked: Long) {
        val feed = query.feed
        keepPage(context, feed, page.entries.mapNotNull { it.host }, after, page.next, asked) { stored, tail ->
            val answered = page.entries.map { it.row(context, feed) }
            if (after != null) {
                stored + answered to page.next
            } else {
                val listed = answered.mapTo(mutableSetOf()) { it.id }
                val overlap = stored.indexOfLast { it.id in listed }
                val older = if (overlap < 0 || page.next == null) emptyList() else stored.drop(overlap + 1)
                answered + older to if (older.isEmpty()) page.next else tail
            }
        }
    }

    /** Writes a page of [feed] with what [merge] makes of the stored entries and their cursor. */
    private suspend fun keepPage(
        context: ReaderContext,
        feed: String,
        known: List<Account>,
        after: String?,
        next: String?,
        asked: Long,
        merge: (List<SocialEntity>, String?) -> Pair<List<SocialEntity>, String?>,
    ) = accounts.writeIfSignedIn(context) {
        dao.atomically {
            val stored = dao.social(context.key, feed)
            val cursor = stored.firstOrNull()?.cursor
            if (!dao.journal.takesPage(context.key, feed, after, cursor, asked)) return@atomically
            upsert(context, known, asked)
            val (rows, end) = merge(stored.drop(1), cursor)
            dao.writeSocial(
                head(context, feed).copy(cursor = end),
                rows.distinctBy { it.id },
                emptyList(),
                emptyList(),
            )
        }
    }

    private suspend fun upsert(context: ReaderContext, known: List<Account>, asked: Long?) =
        dao.upsertAccounts(known.distinctBy { it.id }.map { it.toEntity(context) }, asked)

    fun invitations(context: ReaderContext, id: String): Flow<RoomInvitations?> =
        observe(context, guests(id)) { head, rows ->
            RoomInvitations(
                rows.mapNotNull { row -> row.account()?.let { RoomInvitation(it, row.metadata<Boolean>() == true) } },
                head.entry.cursor,
            )
        }

    /** Writes a page of the invitations of the room [id]. Who was invited or not any more since [asked] stays so. */
    suspend fun keep(context: ReaderContext, id: String, page: RoomInvitations, after: String?, asked: Long) {
        val feed = guests(id)
        keepPage(context, feed, page.entries.map { it.account }, after, page.next, asked) { stored, _ ->
            val answered = page.entries.map { guest(context, id, it.account.id, it.speaker) }.filterNot {
                dao.journal.isRemoved(context.key, Part.Entry(feed, it.id), asked)
            }
            val kept = if (after != null) {
                stored
            } else {
                stored.filter { dao.journal.isChanged(context.key, Part.Entry(feed, it.id), asked) }
            }
            kept + answered to page.next
        }
    }

    suspend fun invite(context: ReaderContext, id: String, invitation: RoomInvitation) {
        val person = invitation.account
        change(context, id, listOf(person)) { rows ->
            dao.journal.wrote(context.key, Part.Entry(guests(id), person.id))
            rows.filterNot { it.id == person.id } + guest(context, id, person.id, invitation.speaker)
        }
    }

    suspend fun uninvite(context: ReaderContext, id: String, person: String) =
        change(context, id, emptyList()) { rows ->
            dao.journal.removed(context.key, Part.Entry(guests(id), person))
            rows.filterNot { it.id == person }
        }

    private suspend fun change(
        context: ReaderContext,
        id: String,
        known: List<Account>,
        change: (List<SocialEntity>) -> List<SocialEntity>,
    ) = accounts.writeIfSignedIn(context) {
        dao.atomically {
            val stored = dao.social(context.key, guests(id))
            val rows = change(stored.drop(1))
            val head = stored.firstOrNull() ?: return@atomically
            dao.writeSocial(head, rows, emptyList(), known.map { it.toEntity(context) })
        }
    }

    fun room(context: ReaderContext, id: String): Flow<RoomView?> = observe(context, room(id)) { head, rows ->
        val host = head.account()
        if (head.entry.id.isEmpty()) {
            return@observe RoomView(null, head.metadata<RoomEntry>()?.copy(host = host))
        }
        val record = head.metadata<RoomRecord>()
        if (record == null || host == null) return@observe null
        val members = rows.mapNotNull { row ->
            val account = row.account() ?: return@mapNotNull null
            val member = row.metadata<MemberRecord>() ?: return@mapNotNull null
            with(member) { RoomMember(account, speaker, hosting, cohost, hand, blocked, session) }
        }
        RoomView(Room(id, record.settings, host, record.count, members, record.canSpeak, record.icon))
    }

    /**
     * Writes the room as an action of the reader left it, or, with [asked], as it was read then: that never takes the
     * place of a newer one. The head of a room holds the room itself, with its ID; that of a summary has none.
     */
    suspend fun keep(context: ReaderContext, id: String, view: RoomView, asked: Long? = null) {
        val feed = room(id)
        val room = view.room
        if (room == null) {
            val summary = view.summary ?: return
            val head = summary.row(context, feed).copy(id = "", position = -1, loadedAt = System.currentTimeMillis())
            return write(context, head, emptyList(), listOfNotNull(summary.host), asked)
        }
        val record = RoomRecord(room.settings, room.count, room.canSpeak, room.icon)
        write(
            context,
            head(context, feed).copy(
                id = id,
                accountId = room.host.id,
                metadata = json.encodeToString(record),
            ),
            room.people.map {
                val member = MemberRecord(it.speaker, it.hosting, it.cohost, it.hand, it.blocked, it.session)
                reference(context, feed, it.id, it.id, json.encodeToString(member))
            },
            room.people.map { it.account } + room.host,
            asked,
        )
    }

    private fun RoomEntry.row(context: ReaderContext, feed: String) =
        reference(context, feed, id, host?.id, json.encodeToString(copy(host = null)))

    private fun guest(context: ReaderContext, id: String, person: String, speaker: Boolean) =
        reference(context, guests(id), person, person, json.encodeToString(speaker))

    private fun head(context: ReaderContext, feed: String) =
        SocialEntity(context.key, feed, position = -1, id = "", loadedAt = System.currentTimeMillis())

    private fun reference(context: ReaderContext, feed: String, id: String, person: String?, data: String) =
        SocialEntity(context.key, feed, position = 0, id = id, accountId = person, metadata = data)

    private suspend fun write(
        context: ReaderContext,
        head: SocialEntity,
        rows: List<SocialEntity>,
        known: List<Account>,
        asked: Long?,
    ) = accounts.writeIfSignedIn(context) {
        dao.atomically {
            if (asked == null) {
                dao.journal.wrote(context.key, Part.Order(head.feed))
            } else if (!dao.journal.takesPage(context.key, head.feed, null, null, asked)) {
                return@atomically
            }
            upsert(context, known, asked)
            dao.writeSocial(head, rows, emptyList(), emptyList())
        }
    }

    private fun <T : Any> observe(
        context: ReaderContext,
        feed: String,
        read: (head: SocialRow, rows: List<SocialRow>) -> T?,
    ): Flow<T?> = dao.socialRows(context.key, feed).holding(dao.open, context, feed).paced()
        .map { rows -> rows.firstOrNull()?.let { read(it, rows.drop(1)) } }
        .distinctUntilChanged().flowOn(Dispatchers.Default)

    private fun SocialRow.account() = person?.let(people::decode)

    /** What an earlier version of the app wrote may not be read: it is fetched again. */
    private inline fun <reified T> SocialRow.metadata(): T? = try {
        entry.metadata?.let { json.decodeFromString<T>(it) }
    } catch (_: IllegalArgumentException) {
        null
    }
}
