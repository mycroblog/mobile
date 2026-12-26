package dev.mycroblog.core.data

import dev.mycroblog.core.api.client.AccountsClient
import dev.mycroblog.core.api.client.NetworkResult
import dev.mycroblog.core.api.client.NotificationsClient
import dev.mycroblog.core.api.models.Relationship
import dev.mycroblog.core.api.queryValue
import dev.mycroblog.core.data.store.MutedServerEntity
import dev.mycroblog.core.data.store.RelationshipEntity
import dev.mycroblog.core.data.store.TimelineDao
import dev.mycroblog.core.data.store.TimelineRow
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.HomeTimeline
import dev.mycroblog.core.model.PostQuote
import dev.mycroblog.core.model.PostRecord
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.model.SocialRelation
import dev.mycroblog.core.model.Timeline
import dev.mycroblog.core.model.TimelinePost
import io.ktor.client.HttpClient
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.transformLatest

/** Which posts of a muted server a list leaves out. */
internal enum class Place {
    /** Home and the lists show whom the reader follows, on a muted server or not, but no boosts of its posts. */
    FOLLOWED,
    OPEN,
}

internal val Timeline.place get() = if (this == HomeTimeline) Place.FOLLOWED else Place.OPEN

/** Null for what shows what the server answered: a profile, a board, the posts that the reader saved. */
internal val SocialKind.place
    get() = when (this) {
        SocialKind.LIST_POSTS -> Place.FOLLOWED
        SocialKind.HASHTAG, SocialKind.POSTS -> Place.OPEN
        else -> null
    }

/**
 * Whom the reader blocked or muted, and which servers, as far as the store knows it: it decides what of the stored
 * timelines and notifications is shown, as the server decides it for a page it answers. The records themselves stay.
 */
internal data class Exclusions(
    private val readerId: String? = null,
    private val blocked: Set<String> = emptySet(),
    /** The muted accounts, and whether the mute hides their notifications. */
    private val muted: Map<String, Boolean> = emptyMap(),
    /** The accounts known to be neither blocked nor muted. Of every other one the store knows nothing. */
    private val cleared: Set<String> = emptySet(),
    private val servers: Set<String> = emptySet(),
) {
    val isEmpty get() = blocked.isEmpty() && muted.isEmpty() && servers.isEmpty()

    private fun names(account: Account) = account.id in blocked || account.id in muted

    private fun mutesServerOf(account: Account): Boolean {
        val host = account.handle?.drop(1)?.substringAfter('@', "")?.lowercase().orEmpty()
        return host.isNotEmpty() && servers.any { host == it || host.endsWith(".$it") }
    }

    /** Whether a list at [place] leaves [post] out. */
    fun hides(post: TimelinePost, place: Place): Boolean {
        if (names(post.author)) return true
        // Home shows a post of someone the reader does not follow for its hashtags, as an open list does.
        val booster = post.boostedBy
            ?: return (place == Place.OPEN || post.post.followedTags.isNotEmpty()) && mutesServerOf(post.author)
        return names(booster) || (booster.id != readerId && mutesServerOf(post.author))
    }

    /** [relation] to the account [id] without a mute that ended since it was read. */
    fun applyTo(relation: SocialRelation, id: String) =
        if (relation.muting && id in cleared) relation.copy(muting = false) else relation

    fun hidesNotification(actor: Account) = actor.id in blocked || muted[actor.id] == true || mutesServerOf(actor)

    /** [post] with its quote in the state that the server would give it now. */
    fun applyTo(post: TimelinePost): TimelinePost {
        val quote = post.post.quote ?: return post
        val author = quote.author?.takeIf { it.id != readerId } ?: return post
        val shown = when {
            author.id in blocked -> PostQuote("blocked_account")
            author.id in muted -> quote.copy(state = "muted_account")
            mutesServerOf(author) -> quote.copy(state = "blocked_domain")
            quote.state == "muted_account" && author.id in cleared -> quote.copy(state = "accepted")
            else -> quote
        }
        if (shown == quote) return post
        return post.copy(post = post.post.copy(quote = shown, quotedPostId = shown.id, quoteState = shown.state))
    }

    companion object {
        fun of(context: ReaderContext, known: List<RelationshipEntity>, servers: List<String>, now: Long): Exclusions {
            val blocked = known.filter { it.blocking }
            val (active, over) = (known - blocked.toSet()).partition { it.muting && !it.endedAt(now) }
            return Exclusions(
                context.accountId,
                blocked.mapTo(mutableSetOf()) { it.id },
                active.mapNotNull { row -> row.hidesNotifications?.let { row.id to it } }.toMap(),
                over.mapTo(mutableSetOf()) { it.id },
                servers.mapTo(mutableSetOf()) { it.lowercase() },
            )
        }
    }
}

internal fun RelationshipEntity.endedAt(now: Long) = mutedUntil?.let { it <= now } ?: false

/** What hides posts of [context], now and after every change. The end of a mute is such a change. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun TimelineDao.exclusions(context: ReaderContext): Flow<Exclusions> =
    combine(relationships(context.key), mutedServers(context.key), ::Pair)
        .transformLatest { (known, servers) ->
            while (true) {
                val now = System.currentTimeMillis()
                emit(Exclusions.of(context, known, servers.map { it.domain }, now))
                val end =
                    known.filter { it.muting }.mapNotNull { it.mutedUntil }.filter { it > now }.minOrNull() ?: break
                // A delay does not count the time that the device was suspended.
                delay((end - now).coerceAtMost(LONGEST_DELAY))
            }
        }.distinctUntilChanged().flowOn(Dispatchers.Default)

private const val LONGEST_DELAY = 60_000L

/** The post of a row, or null when a record it needs is missing or cannot be read. */
internal fun TimelineRow.toPost(posts: DecodedCache<PostRecord>, accounts: DecodedCache<Account>): TimelinePost? {
    val entry = posts.decode(post) ?: return null
    val author = accounts.decode(account) ?: return null
    val original = boostAccount?.let(accounts::decode)
    return timelinePost(entry, author, boost?.let(posts::decode)) { original?.takeIf { a -> a.id == it } }
}

/**
 * The entries that the server answered, [fresh], with those of [stored] that it left out because they are [hidden]:
 * each stays after the entry it followed, so that it shows again when the block or the mute ends.
 */
internal fun keeping(hidden: Set<String>, stored: List<String>, fresh: List<String>): List<String> {
    if (hidden.isEmpty()) return fresh
    val answered = fresh.toSet()
    // Those above every stored entry that the server still answers go before the first of them.
    val next = stored.firstOrNull { it in answered } ?: return fresh + stored.filter { it in hidden }
    val above = stored.takeWhile { it != next }.filter { it in hidden }
    val following = mutableMapOf<String, MutableList<String>>()
    var previous = next
    for (id in stored.dropWhile { it != next }) {
        if (id in answered) {
            previous = id
        } else if (id in hidden) {
            following.getOrPut(previous) { mutableListOf() } += id
        }
    }
    return fresh.flatMap { id -> (if (id == next) above else emptyList()) + id + following[id].orEmpty() }
}

/** The settings of a mute, which only the list of the mutes tells: it ends at [until], or only when it is undone. */
data class MuteSettings(val hidesNotifications: Boolean, val until: Long?)

/** The settings of those of [relationships] that are mutes. One whose settings cannot be read is left out. */
internal suspend fun AccountsClient.muteSettings(relationships: List<Relationship>): Map<String, MuteSettings> {
    val left = relationships.filter { it.muting == true }.mapTo(mutableSetOf()) { it.id.toString() }
    val found = mutableMapOf<String, MuteSettings>()
    var cursor: String? = null
    while (left.isNotEmpty()) {
        val page = (listMutes(cursor = cursor?.let(::queryValue)) as? NetworkResult.Success)?.data ?: break
        for (item in page.items) {
            val id = item.account.id.toString()
            if (left.remove(id)) found[id] = MuteSettings(item.hideNotifications, item.expiresAt?.toEpochMilliseconds())
        }
        cursor = page.nextCursor?.takeIf { it != cursor } ?: break
    }
    return found
}

internal fun Relationship.toEntity(context: ReaderContext, mute: MuteSettings?, readAt: Long) = RelationshipEntity(
    context.key,
    id.toString(),
    blocking == true,
    muting == true,
    mute?.hidesNotifications,
    mute?.until,
    readAt,
)

/**
 * The stream tells nothing of a block or a mute that ended on another device, so what the store knows is read again on
 * each connection. What cannot be read stays as it is until the next one.
 */
internal suspend fun HttpClient.refreshExclusions(
    context: ReaderContext,
    dao: TimelineDao,
    accounts: AccountRepository?,
) {
    val users = AccountsClient(this)
    val start = System.currentTimeMillis()
    val known = dao.relationships(context.key).first().filter {
        it.blocking || it.muting
    }.map { UUID.fromString(it.id) }
    val answers = known.chunked(MAX_RELATIONSHIPS).flatMap {
        (users.getRelationships(it) as? NetworkResult.Success)?.data?.items.orEmpty()
    }
    if (answers.isNotEmpty()) {
        val settings = users.muteSettings(answers)
        val rows = answers.map { it.toEntity(context, settings[it.id.toString()], System.currentTimeMillis()) }
        accounts.writeForContext(context) { dao.saveRelationships(rows, start) }
    }
    val servers = dao.mutedServers(context.key).first().filter { it.readAt <= start }
    if (servers.isEmpty()) return
    val muted = mutableSetOf<String>()
    var cursor: String? = null
    while (true) {
        val page = (users.listDomainMutes(cursor = cursor?.let(::queryValue)) as? NetworkResult.Success)?.data ?: return
        page.items.mapTo(muted) { it.domain }
        cursor = page.nextCursor?.takeIf { it != cursor } ?: break
    }
    accounts.writeForContext(context) {
        for (server in servers.filter { it.domain !in muted }) dao.forgetMutedServer(context.key, server.domain, start)
    }
}

/** The server counts no unread notification that a block or a mute hides. The next refresh brings what fails here. */
internal suspend fun HttpClient.refreshUnread(context: ReaderContext, dao: TimelineDao, accounts: AccountRepository?) {
    dao.journal.asking { asked ->
        val marker = (NotificationsClient(this).getNotificationMarker() as? NetworkResult.Success)?.data ?: return
        val unread = marker.unreadCount.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
        accounts.writeForContext(context) {
            dao.readNotifications(context.key, emptyList(), marker.lastReadId?.toString(), unread, asked)
        }
    }
}

internal fun mutedServer(context: ReaderContext, domain: String) =
    MutedServerEntity(context.key, domain, System.currentTimeMillis())

internal const val MAX_RELATIONSHIPS = 40
