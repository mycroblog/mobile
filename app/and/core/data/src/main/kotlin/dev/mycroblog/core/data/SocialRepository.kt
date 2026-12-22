package dev.mycroblog.core.data

import dev.mycroblog.core.api.ApiJson
import dev.mycroblog.core.api.RetryAfterRecorder
import dev.mycroblog.core.api.client.AccountsClient
import dev.mycroblog.core.api.client.ConversationsClient
import dev.mycroblog.core.api.client.EventsClient
import dev.mycroblog.core.api.client.InstanceClient
import dev.mycroblog.core.api.client.NetworkError
import dev.mycroblog.core.api.client.NetworkResult
import dev.mycroblog.core.api.client.StatusesClient
import dev.mycroblog.core.api.client.TimelinesClient
import dev.mycroblog.core.api.models.Account as ApiAccount
import dev.mycroblog.core.api.models.Conversation
import dev.mycroblog.core.api.models.CredentialAccount
import dev.mycroblog.core.api.models.Relationship
import dev.mycroblog.core.api.models.Status
import dev.mycroblog.core.api.models.StatusPage
import dev.mycroblog.core.api.pathValue
import dev.mycroblog.core.api.queryValue
import dev.mycroblog.core.data.store.RelationshipEntity
import dev.mycroblog.core.data.store.SocialEntity
import dev.mycroblog.core.data.store.SocialRow
import dev.mycroblog.core.data.store.StoreDatabase
import dev.mycroblog.core.data.store.WriteJournal
import dev.mycroblog.core.data.store.WriteJournal.Part
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.CommunityAction
import dev.mycroblog.core.model.CommunityDetails
import dev.mycroblog.core.model.CommunityItem
import dev.mycroblog.core.model.ContentBlock
import dev.mycroblog.core.model.FollowedResult
import dev.mycroblog.core.model.PostContentParser
import dev.mycroblog.core.model.PostRecord
import dev.mycroblog.core.model.ProfileDetails
import dev.mycroblog.core.model.ProfileDraft
import dev.mycroblog.core.model.ProfileScope
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SearchOptions
import dev.mycroblog.core.model.SearchOptionsResult
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.model.SocialMessage
import dev.mycroblog.core.model.SocialPage
import dev.mycroblog.core.model.SocialProfile
import dev.mycroblog.core.model.SocialRelation
import dev.mycroblog.core.model.SocialTag
import dev.mycroblog.core.model.Socials
import dev.mycroblog.core.model.TextRun
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.TimelineLoad
import dev.mycroblog.core.model.TimelinePost
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Only page membership, profile-specific information and conversation details live outside the canonical records. */
@Singleton
class SocialRepository @Inject constructor(
    private val engine: HttpClientEngine,
    database: StoreDatabase,
    private val accounts: AccountRepository,
) : Socials {
    private val dao = database.timelines()
    private val options = ConcurrentHashMap<ReaderContext, SearchOptions>()
    private val posts = DecodedCache(PostRecord.serializer())
    private val authors = DecodedCache(Account.serializer())
    private val json = storeJson()

    @Serializable
    private data class ProfileInfo(
        val name: String,
        val bio: List<ContentBlock>,
        val followers: Int?,
        val following: Int?,
        val source: String?,
        val details: ProfileDetails = ProfileDetails(),
        val editor: ProfileDraft? = null,
    )

    override fun observe(context: ReaderContext, feed: SocialFeed): Flow<SocialPage> {
        val rows = dao.socialRows(context.key, feed.key).paced()
        val place = feed.kind.place
        val pages = when {
            feed.kind == SocialKind.MESSAGES -> rows.combine(dao.participants(context.key)) { stored, people ->
                page(feed, stored, people.mapNotNull { authors.decode(it.data) }.associateBy { it.id })
            }

            // Until the profile was read, the person is known as the author of a post or from a list.
            feed.kind == SocialKind.ACCOUNT ->
                combine(
                    rows,
                    dao.accountData(context.key, feed.value),
                    dao.exclusions(context),
                ) { stored, person, exclusions ->
                    val page = page(feed, stored)
                    val profile = page.profile ?: person?.let(authors::decode)?.let(::known)
                    page.copy(
                        profile = profile?.copy(
                            relation = profile.relation?.let {
                                exclusions.applyTo(it, feed.value)
                            },
                        ),
                    )
                }

            place != null -> rows.combine(dao.exclusions(context)) { stored, exclusions ->
                val page = page(feed, stored)
                page.copy(posts = page.posts.filterNot { exclusions.hides(it, place) }.map(exclusions::applyTo))
            }

            feed.kind == SocialKind.SEARCH_ACCOUNTS -> rows.combine(dao.exclusions(context)) { stored, exclusions ->
                val page = page(feed, stored)
                page.copy(relationships = page.relationships.mapValues { (id, value) -> exclusions.applyTo(value, id) })
            }

            else -> rows.map { page(feed, it) }
        }
        val cached = pages.distinctUntilChanged().flowOn(Dispatchers.Default)
        when (feed.kind) {
            SocialKind.LIST_POSTS, SocialKind.ANNOUNCEMENTS,
            SocialKind.NOTIFICATION_REQUESTS, SocialKind.REQUEST_ITEMS,
            -> Unit

            else -> return cached
        }
        return channelFlow {
            launch { cached.collect { send(it) } }
            followEvents(context, feed)
        }.flowOn(Dispatchers.Default)
    }

    private fun known(account: Account) = SocialProfile(
        account,
        emptyList(),
        null,
        null,
        null,
        account.displayName.filterIsInstance<TextRun>().joinToString("") {
            it.text
        },
        null,
    )

    /** Whoever sends the events waits for each to be written, but not for a page that has to be read again. */
    private suspend fun followEvents(context: ReaderContext, feed: SocialFeed): Unit = coroutineScope {
        val stale = Channel<Unit>(Channel.CONFLATED)
        launch { for (reason in stale) read(context, feed, Read.CATCH_UP) }
        var hold: Long? = null
        try {
            accounts.accountStreams.socialEvents.collect { (reader, event) ->
                if (reader != context) return@collect
                if (event == null) hold = dao.journal.hold(context.key, feed.key)
                val again = try {
                    applyEvent(context, feed, event)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Recover a malformed update from the authoritative page.
                    true
                }
                if (again) stale.send(Unit)
            }
        } finally {
            hold?.let { dao.journal.drop(context.key, feed.key, it) }
        }
    }

    override fun unreadConversations(context: ReaderContext): Flow<Int> =
        dao.unreadSocial(context.key, conversations.key).distinctUntilChanged()

    override suspend fun followConversations(context: ReaderContext) = coroutineScope {
        // An open stream reads them again. The first time they are wanted even without one.
        if (dao.social(context.key, conversations.key).isEmpty()) {
            launch { read(context, conversations, Read.CATCH_UP) }
        }
        followEvents(context, conversations)
    }

    @Serializable
    private data class ListUpdate(@SerialName("list_id") val listId: String, val status: Status)

    /** Writes what [event] tells of [feed]. It returns whether the feed has to be read again. */
    internal suspend fun applyEvent(context: ReaderContext, feed: SocialFeed, event: StreamEvent?): Boolean {
        when {
            event == null -> return true

            event.kind == "conversation" && feed.kind == SocialKind.MESSAGES -> {
                val message = ApiJson.decodeFromString<Conversation>(event.data)
                val row = SocialEntity(context.key, feed.key, 0, message.id.toString())
                receive(context, message.entry(row), message.lastStatus, message.accounts.map { it.toAccount() })
                reply(context, message.lastStatus)
            }

            event.kind == "list_update" && feed.kind == SocialKind.LIST_POSTS -> {
                val update = ApiJson.decodeFromString<ListUpdate>(event.data)
                if (update.listId != feed.value) return false
                val id = update.status.id.toString()
                receive(context, SocialEntity(context.key, feed.key, 0, id, postId = id), update.status, emptyList())
            }

            event.kind == "notification_requests" &&
                (feed.kind == SocialKind.NOTIFICATION_REQUESTS || feed.kind == SocialKind.REQUEST_ITEMS) -> return true

            (event.kind == "announcement" || event.kind == "announcement_removed") &&
                feed.kind == SocialKind.ANNOUNCEMENTS -> return true
        }
        return false
    }

    /** Adds the message [status] to the open threads that hold what it answers, whether or not the list was read. */
    private suspend fun reply(context: ReaderContext, status: Status) {
        val parent = status.inReplyToId?.toString() ?: return
        val records = status.toRecords()
        write(context) {
            if (dao.threadsHolding(context.key, parent).isEmpty()) return@write
            dao.addReply(
                context.key,
                parent,
                records.posts.map { it.toEntity(context) },
                records.accounts.map { it.toEntity(context) },
            )
        }
    }

    private suspend fun receive(context: ReaderContext, row: SocialEntity, status: Status, people: List<Account>) {
        val records = status.toRecords()
        write(context) {
            val stored = dao.social(context.key, row.feed)
            val header = stored.firstOrNull() ?: return@write
            val previous = stored.drop(1)
            val current = previous.find { it.id == row.id }
            dao.journal.wrote(context.key, Part.Entry(row.feed, row.id))
            val rows = if (current?.postId == row.postId) {
                // A read receipt or a duplicate must not reorder the feed.
                previous.map { if (it.id == row.id) row else it }
            } else {
                // Until the feed caught up with the stream, something may be missing below it.
                if (dao.journal.holds(context.key, row.feed, row.id)) {
                    dao.journal.addLoose(context.key, row.feed, row.id)
                }
                listOf(row) + previous.filterNot { it.id == row.id }
            }
            dao.writeSocial(
                header,
                rows,
                records.posts.map { it.toEntity(context) },
                (records.accounts + people).distinctBy { it.id }.map { it.toEntity(context) },
            )
        }
    }

    private fun page(
        feed: SocialFeed,
        rows: List<SocialRow>,
        participants: Map<String, Account> = emptyMap(),
    ): SocialPage {
        val header = rows.firstOrNull { it.entry.position == -1 } ?: return SocialPage()
        val profile = header.person?.takeIf { feed.kind == SocialKind.ACCOUNT }?.let(authors::decode)?.let {
            val info = json.stored<ProfileInfo>(header.entry.metadata) ?: return@let null
            SocialProfile(
                it,
                info.bio,
                info.followers,
                info.following,
                json.stored<SocialRelation>(header.entry.relation),
                info.name,
                info.source,
                info.details,
                info.editor,
            )
        }
        val accounts = mutableListOf<Account>()
        val statuses = mutableListOf<TimelinePost>()
        val tags = mutableListOf<SocialTag>()
        val messages = mutableListOf<SocialMessage>()
        val tools = mutableListOf<CommunityItem>()
        val relationships = mutableMapOf<String, SocialRelation>()
        for (row in rows.drop(1)) {
            val entry = row.entry
            val post = row.status?.toPost(posts, authors)
            when (feed.kind) {
                SocialKind.ACCOUNTS, SocialKind.FOLLOWERS, SocialKind.FOLLOWING ->
                    row.person?.let(authors::decode)?.let(accounts::add)

                SocialKind.SEARCH_ACCOUNTS -> {
                    row.person?.let(authors::decode)?.let(accounts::add)
                    json.stored<SocialRelation>(entry.relation)?.let { relationships[entry.id] = it }
                }

                SocialKind.TAGS -> tags += SocialTag(entry.id, entry.metadata?.toLongOrNull() ?: 0L)

                SocialKind.MESSAGES -> if (post != null) {
                    val people = json.stored<List<String>>(entry.metadata).orEmpty()
                    messages += SocialMessage(entry.id, people.mapNotNull(participants::get), post, entry.unread)
                }

                SocialKind.BOOKMARKS -> if (post?.post?.bookmarked == true) statuses += post

                SocialKind.FAVOURITES -> if (post?.post?.favourited == true) statuses += post

                SocialKind.LIST_POSTS, SocialKind.PROFILE, SocialKind.HASHTAG, SocialKind.POSTS -> if (post !=
                    null
                ) {
                    statuses += post
                }

                else -> tools += CommunityItem(
                    entry.id,
                    json.stored<CommunityDetails>(entry.metadata) ?: continue,
                    row.person?.let(authors::decode),
                    post,
                )
            }
        }
        val pinnedIds = if (feed.kind == SocialKind.PROFILE) {
            rows.filter { it.entry.metadata == "pinned" }.map { it.entry.id }.toSet()
        } else {
            emptySet()
        }
        return SocialPage(
            true,
            header.entry.cursor != null,
            accounts,
            statuses,
            tags,
            messages,
            profile,
            tools,
            pinnedIds,
            relationships,
        )
    }

    /**
     * Stores the answer to a change of a relationship, with the settings of the [mute] when it was one. The action
     * writer already holds the account's write lock.
     */
    internal suspend fun relationship(context: ReaderContext, value: Relationship, mute: MuteSettings?) {
        dao.saveRelationships(listOf(value.toEntity(context, mute, System.currentTimeMillis())))
        dao.relationship(context.key, value.id.toString(), value.encoded())
        dao.journal.related(context.key, value.id.toString(), value.encoded())
        val id = value.id.toString()
        if (value.blocking != true) dao.removeSocial(context.key, SocialFeed(SocialKind.BLOCKS).key, id)
        if (value.muting != true) dao.removeSocial(context.key, SocialFeed(SocialKind.MUTES).key, id)
    }

    private fun Relationship.encoded() = json.encodeToString(
        SocialRelation(
            following == true,
            requested == true,
            blocking == true,
            muting == true,
            note.orEmpty(),
            notify == true,
            followedBy == true,
            showBoosts != false,
        ),
    )

    override suspend fun searchOptions(context: ReaderContext): SearchOptionsResult {
        val result = request(context) { client ->
            val instance = InstanceClient(client).getInstance().socialResult()
            options[context] = SearchOptions(
                instance.fullTextSearch.available,
                !instance.singleUser,
                instance.federation.mode.value in setOf("both", "inbound"),
            )
        }
        return SearchOptionsResult(options[context], (result as? TimelineLoad.Failed)?.failure)
    }

    override suspend fun followed(context: ReaderContext, ids: List<String>): FollowedResult {
        val known = mutableMapOf<String, Boolean>()
        val result = request(context) { client ->
            for (some in ids.chunked(MAX_RELATIONSHIPS)) {
                val relations = AccountsClient(client).getRelationships(some.map(UUID::fromString)).socialResult().items
                relations.associateTo(known) { it.id.toString() to (it.following == true || it.requested == true) }
            }
        }
        return FollowedResult(known, (result as? TimelineLoad.Failed)?.failure)
    }

    /** Why a page is read: the reader asked for the newest or for the next one, or the stream may have missed some. */
    private enum class Read { REFRESH, OLDER, CATCH_UP }

    override suspend fun load(context: ReaderContext, feed: SocialFeed, older: Boolean): TimelineLoad =
        read(context, feed, if (older) Read.OLDER else Read.REFRESH)

    private suspend fun write(context: ReaderContext, block: suspend () -> Unit) =
        accounts.writeIfSignedIn(context) { dao.atomically(block) }

    /**
     * Reads pages without holding any lock, and merges them with what the store holds once they are here: a slow
     * request keeps nothing else waiting, and a change made meanwhile stays.
     */
    private suspend fun read(context: ReaderContext, feed: SocialFeed, reason: Read): TimelineLoad =
        request(context) { client ->
            if (feed.kind == SocialKind.ACCOUNT) {
                return@request dao.journal.asking { readProfile(client, context, feed, it) }
            }
            dao.journal.asking { asked ->
                val before = dao.social(context.key, feed.key)
                val known = before.drop(1).mapTo(mutableSetOf()) { it.id }
                val joined = known - dao.journal.loose(context.key, feed.key)
                val older = reason == Read.OLDER
                val requested = if (older) before.firstOrNull()?.cursor ?: return@request else null
                val header = SocialEntity(context.key, feed.key, -1, "", loadedAt = System.currentTimeMillis())
                val incoming = Batch(client, context, feed, header)
                // Entries of a list the reader manages leave it anywhere, so a refresh does not trust the older ones.
                val keepsTail = when (feed.kind) {
                    SocialKind.PROFILE -> false
                    in managed -> reason == Read.CATCH_UP
                    else -> true
                }
                var cursor = requested
                for (number in 1..TimelineSync.MAX_PAGES) {
                    cursor = incoming.fetch(cursor?.let(::queryValue))
                    if (older || !keepsTail || joined.isEmpty() || cursor == null) break
                    if (incoming.rows.any { it.id in joined }) break
                }
                val hidden = hidden(context, feed)
                write(context) {
                    val stored = dao.social(context.key, feed.key)
                    // The list started again during the request: this page no longer follows its last one.
                    if (older && stored.firstOrNull()?.cursor != requested) return@write
                    dao.saveRelationships(incoming.relationships, header.loadedAt)
                    dao.upsertAccounts(incoming.people.distinctBy { it.id }.map { it.toEntity(context) }, asked)
                    dao.upsertPosts(incoming.posts.distinctBy { it.id }.map { it.toEntity(context) }, asked)
                    val order = Part.Order(feed.key)
                    if (!older) {
                        if (dao.journal.isNewer(context.key, order, asked)) return@write
                        dao.journal.answered(context.key, order, asked)
                        dao.journal.release(context.key, feed.key, asked)
                    }
                    val current = stored.drop(1).associateBy { it.id }
                    val answered = incoming.rows.distinctBy { it.id }.map { row ->
                        val relation = row.relation ?: return@map row
                        val newer = dao.journal.newerRelation(context.key, row.id, asked)
                        if (newer == null) dao.journal.related(context.key, row.id, relation, asked)
                        row.copy(relation = newer ?: relation)
                    }.filterNot { row ->
                        // Without a head the store has dropped the feed, and nobody took the entry out of it.
                        (stored.isNotEmpty() && row.id in known && row.id !in current) ||
                            dao.journal.isGone(context, feed, row, asked)
                    }
                    if (older) {
                        val rows = current.values + answered.filter { it.id !in current }
                        dao.writeSocial(stored.first().copy(cursor = cursor), rows, emptyList(), emptyList())
                        return@write
                    }
                    // A conversation with a newer message than the answer has moved up.
                    val (changed, fresh) = answered.partition { row ->
                        row.id in current && dao.journal.isChanged(context.key, Part.Entry(feed.key, row.id), asked)
                    }
                    val moved = changed.filter { current.getValue(it.id).postId != it.postId }.map { it.id }.toSet()
                    val rows = current + fresh.associateBy { it.id }
                    val ids = answered.map { it.id } - moved
                    val arrived = current.keys.filter { it in moved || (it !in known && it !in ids) }
                    val settled = current.keys - arrived.toSet()
                    val overlap = settled.indexOfLast { it in ids && it in joined }
                    val tail = if (keepsTail && cursor != null &&
                        overlap >= 0
                    ) {
                        settled.drop(overlap + 1)
                    } else {
                        emptyList()
                    }
                    val covered = when {
                        cursor == null -> settled.toList()
                        overlap >= 0 -> settled.take(overlap + 1)
                        else -> emptyList()
                    }
                    val list = arrived + keeping(hidden - arrived.toSet(), covered, ids) + tail
                    dao.writeSocial(
                        incoming.header.copy(cursor = if (tail.isEmpty()) cursor else stored.first().cursor),
                        list.distinct().map(rows::getValue),
                        emptyList(),
                        emptyList(),
                    )
                }
            }
        }

    /** Whether the entry [row] of an answer asked for at [asked] left the feed since, or its post was deleted. */
    private fun WriteJournal.isGone(context: ReaderContext, feed: SocialFeed, row: SocialEntity, asked: Long) =
        isRemoved(context.key, Part.Entry(feed.key, row.id), asked) ||
            row.postId?.let { isRemoved(context.key, Part.Post(it), asked) } == true

    /** The entries of [feed] that a block or a mute hides now. */
    private suspend fun hidden(context: ReaderContext, feed: SocialFeed): Set<String> {
        val place = feed.kind.place ?: return emptySet()
        val exclusions = dao.exclusions(context).first()
        if (exclusions.isEmpty) return emptySet()
        return dao.socialRows(context.key, feed.key).first()
            .filter { row -> row.status?.toPost(posts, authors)?.let { exclusions.hides(it, place) } == true }
            .mapTo(mutableSetOf()) { it.entry.id }
    }

    /**
     * Reads the person of [feed] and what else there is to say about them, side by side. The person is stored as soon
     * as the server answered who they are, and each other part when it comes. One that fails leaves what is known.
     */
    private suspend fun readProfile(client: HttpClient, context: ReaderContext, feed: SocialFeed, asked: Long): Unit =
        coroutineScope {
            val id = UUID.fromString(feed.value)
            val self = context.accountId == feed.value
            val users = AccountsClient(client)
            val start = System.currentTimeMillis()
            val person = async { users.getAccount(id) }
            val relation = if (self) null else async { users.getRelationships(listOf(id)) }
            val owner = if (self) async { users.verifyAccountCredentials() } else null
            val instance = if (self) async { InstanceClient(client).getInstance() } else null
            val events = async { EventsClient(client).listEvents(limit = 3, organizerId = id) }
            val profile = person.await().socialResult()
            store(context, feed, profile, asked)
            coroutineScope {
                launch {
                    val upcoming = events.await().orNull()?.items?.map { it.profileEvent() } ?: return@launch
                    if (profile.unavailable == true || profile.moved != null) return@launch
                    editProfile(context, feed, asked) { it.copy(details = it.details.copy(events = upcoming)) }
                }
                launch {
                    val answer = relation?.await()?.orNull()?.items?.find { it.id == id } ?: return@launch
                    val mute = users.muteSettings(listOf(answer))[feed.value]
                    write(context) {
                        dao.saveRelationships(
                            listOf(answer.toEntity(context, mute, System.currentTimeMillis())),
                            start,
                        )
                        val row = dao.social(context.key, feed.key).firstOrNull() ?: return@write
                        // An action of the reader meanwhile knows better.
                        val newer = dao.journal.newerRelation(context.key, feed.value, asked)
                        val relation = newer ?: answer.encoded()
                        if (newer == null) dao.journal.related(context.key, feed.value, relation, asked)
                        dao.setSocial(listOf(row.copy(relation = relation)))
                        // The rows of a search show the same person.
                        dao.relationship(context.key, feed.value, relation)
                    }
                }
                launch {
                    val own = owner?.await()?.orNull() ?: return@launch
                    editProfile(context, feed, asked) {
                        it.copy(
                            source = own.source.note,
                            details = it.details.copy(posts = own.statusesCount, requests = own.followRequestsCount),
                            editor = own.profileDraft().copy(aiPolicy = it.editor?.aiPolicy),
                        )
                    }
                    val policy = instance?.await()?.orNull()?.aiUsage?.value ?: return@launch
                    editProfile(context, feed, asked) { it.copy(editor = it.editor?.copy(aiPolicy = policy)) }
                }
            }
            // Without these the reader cannot act on the profile, so the screen offers to try again.
            relation?.await()?.socialResult()
            owner?.await()?.socialResult()
            Unit
        }

    private suspend fun store(context: ReaderContext, feed: SocialFeed, person: ApiAccount, asked: Long) {
        val account = person.toAccount()
        write(context) {
            dao.upsertAccounts(listOf(account.toEntity(context)), asked)
            val profile = Part.Profile(feed.value)
            if (dao.journal.isNewer(context.key, profile, asked)) return@write
            dao.journal.answered(context.key, profile, asked)
            val row = dao.social(context.key, feed.key).firstOrNull()
                ?: SocialEntity(context.key, feed.key, -1, "", accountId = feed.value)
            val known = json.stored<ProfileInfo>(row.metadata)
            val info = ProfileInfo(
                person.displayName,
                PostContentParser.parseHtml(person.note, account.emojis),
                person.followersCount,
                person.followingCount,
                known?.source,
                person.details(known?.details ?: ProfileDetails()),
                known?.editor,
            )
            dao.setSocial(
                listOf(row.copy(metadata = json.encodeToString(info), loadedAt = System.currentTimeMillis())),
            )
        }
    }

    /** Changes the stored profile, unless the reader edited it or it was read again since [asked]. */
    private suspend fun editProfile(
        context: ReaderContext,
        feed: SocialFeed,
        asked: Long,
        change: (ProfileInfo) -> ProfileInfo,
    ) = write(context) {
        if (dao.journal.isNewer(context.key, Part.Profile(feed.value), asked)) return@write
        val row = dao.social(context.key, feed.key).firstOrNull() ?: return@write
        val info = json.stored<ProfileInfo>(row.metadata) ?: return@write
        dao.setSocial(listOf(row.copy(metadata = json.encodeToString(change(info)))))
    }

    private inner class Batch(
        val client: HttpClient,
        val context: ReaderContext,
        val feed: SocialFeed,
        val header: SocialEntity,
    ) {
        val users = AccountsClient(client)
        val statuses = StatusesClient(client)
        val timelines = TimelinesClient(client)
        val conversations = ConversationsClient(client)
        val rows = mutableListOf<SocialEntity>()
        val posts = mutableListOf<PostRecord>()
        val people = mutableListOf<Account>()
        val relationships = mutableListOf<RelationshipEntity>()

        private suspend fun keep(values: List<Relationship>) {
            val settings = users.muteSettings(values)
            val now = System.currentTimeMillis()
            values.mapTo(relationships) { it.toEntity(context, settings[it.id.toString()], now) }
        }

        private fun row(id: String) = SocialEntity(context.key, feed.key, 0, id)

        private suspend fun accountMatches(name: String): List<ApiAccount> {
            val url = name.startsWith("https://", true) || name.startsWith("http://", true)
            val matches = if (url) {
                emptyList()
            } else {
                users.searchAccounts(queryValue(name), following = true.takeIf { feed.followed }).socialResult().items
            }
            if (feed.kind == SocialKind.SEARCH_ACCOUNTS && !feed.resolve) return matches
            val parts = name.split('@')
            val remote = parts.size == 2 && parts.all { it.isNotEmpty() && it.none(Char::isWhitespace) }
            if (!url && (!remote || matches.any { it.acct.equals(name, true) })) return matches
            val localName = name.takeIf { it.startsWith("${context.origin}/@") }
                ?.substringAfter("/@")?.substringBefore('?')?.substringBefore('#')?.trimEnd('/')
                ?.takeIf { it.isNotBlank() && '/' !in it && '@' !in it }
            val result = users.lookupAccount(queryValue(localName ?: name), resolve = localName == null)
            return when (result) {
                is NetworkResult.Success -> listOf(result.data) + matches.filterNot { it.id == result.data.id }

                is NetworkResult.Failure -> {
                    val status = (result.error as? NetworkError.Http)?.statusCode
                    if (status == 403 || status == 404) matches else throw SocialFailure(result.error)
                }
            }
        }

        private fun person(value: ApiAccount) {
            val account = value.toAccount()
            people += account
            rows += row(account.id).copy(accountId = account.id)
        }

        private fun post(value: Status) {
            store(value)
            val id = value.id.toString()
            rows += row(id).copy(postId = id)
        }

        private fun store(value: Status) {
            val records = value.toRecords()
            posts += records.posts
            people += records.accounts
        }

        private fun statuses(page: StatusPage): String? {
            page.items.forEach(::post)
            return page.nextCursor
        }

        suspend fun fetch(cursor: String?): String? {
            val value = feed.value
            return when (feed.kind) {
                SocialKind.SEARCH_ACCOUNTS -> {
                    val results = if (value.isEmpty()) {
                        users.listAccountSuggestions().socialResult().items.map { it.account }
                    } else {
                        accountMatches(value.removePrefix("@"))
                    }
                    val ids = results.map { it.id }.distinct().filter { it.toString() != context.accountId }
                    val answers =
                        ids.chunked(MAX_RELATIONSHIPS).flatMap { users.getRelationships(it).socialResult().items }
                    keep(answers)
                    val relations = answers.associateBy { it.id.toString() }
                    for (result in results) {
                        person(result)
                        val row = rows.last()
                        rows[rows.lastIndex] = row.copy(relation = relations[row.id]?.encoded())
                    }
                    null
                }

                SocialKind.ACCOUNTS -> {
                    accountMatches(value.removePrefix("@")).forEach(::person)
                    null
                }

                SocialKind.POSTS -> statuses(statuses.searchStatuses(queryValue(value), cursor = cursor).socialResult())

                SocialKind.TAGS -> {
                    for (tag in statuses.searchTags(queryValue(value.removePrefix("#"))).socialResult().items) {
                        rows += row(tag.name).copy(metadata = tag.statusesCount.toString())
                    }
                    null
                }

                SocialKind.HASHTAG -> statuses(
                    timelines.getHashtagTimeline(pathValue(value), cursor = cursor).socialResult(),
                )

                SocialKind.BOOKMARKS -> statuses(statuses.listBookmarks(cursor = cursor).socialResult())

                SocialKind.FAVOURITES -> statuses(statuses.listFavourites(cursor = cursor).socialResult())

                SocialKind.PROFILE -> {
                    val id = UUID.fromString(value)
                    val scope = feed.scope
                    val pins = cursor == null && (scope == ProfileScope.POSTS || scope == ProfileScope.REPLIES)
                    val (pinned, page) = coroutineScope {
                        val pinned = if (pins) async { timelines.listAccountStatuses(id, pinned = true) } else null
                        val page = timelines.listAccountStatuses(
                            id,
                            excludeReplies = scope == ProfileScope.POSTS,
                            onlyMedia = scope == ProfileScope.MEDIA,
                            onlyLinks = scope == ProfileScope.LINKS,
                            articles = scope == ProfileScope.ARTICLES,
                            tagged = feed.tag?.let(::queryValue),
                            cursor = cursor,
                        )
                        pinned?.await()?.socialResult()?.items.orEmpty() to page.socialResult()
                    }
                    for (pin in pinned) {
                        store(pin)
                        val pinnedId = pin.id.toString()
                        rows += row(pinnedId).copy(postId = pinnedId, metadata = "pinned")
                    }
                    page.items.forEach(::post)
                    page.nextCursor
                }

                SocialKind.FOLLOWERS, SocialKind.FOLLOWING -> {
                    val id = UUID.fromString(value)
                    val page = if (feed.kind == SocialKind.FOLLOWERS) {
                        users.listAccountFollowers(id, cursor = cursor)
                    } else {
                        users.listAccountFollowing(id, cursor = cursor)
                    }
                    page.socialResult().also { it.items.forEach(::person) }.nextCursor
                }

                SocialKind.LIST_POSTS -> statuses(
                    timelines.getListTimeline(UUID.fromString(value), cursor = cursor).socialResult(),
                )

                SocialKind.MESSAGES -> {
                    val page = conversations.listConversations(cursor = cursor).socialResult()
                    page.items.forEach {
                        store(it.lastStatus)
                        people += it.accounts.map { person -> person.toAccount() }
                        rows += it.entry(row(it.id.toString()))
                    }
                    page.nextCursor
                }

                else -> {
                    val incoming = client.community(feed, cursor)
                    for (item in incoming.items) {
                        item.person?.let { people += it.toAccount() }
                        item.post?.let { store(it) }
                        rows +=
                            row(item.id).copy(
                                accountId = item.person?.id?.toString(),
                                postId = item.post?.id?.toString(),
                                metadata = json.encodeToString<CommunityDetails>(item.details),
                            )
                    }
                    incoming.cursor
                }
            }
        }
    }

    private fun Conversation.entry(row: SocialEntity) = row.copy(
        postId = lastStatus.id.toString(),
        metadata = json.encodeToString(accounts.map { it.id.toString() }),
        unread = unread,
    )

    override suspend fun conversation(context: ReaderContext, id: String, hide: Boolean) = request(context) { client ->
        dao.journal.asking { asked ->
            val api = ConversationsClient(client)
            val feed = conversations.key
            val uuid = UUID.fromString(id)
            val key = UUID.randomUUID().toString()
            val row = dao.social(context.key, feed).find { it.id == id }

            // With a message that came during the request it is unread, and in the list again.
            suspend fun hasNewer() =
                dao.social(context.key, feed).find { it.id == id }.let { it != null && it.postId != row?.postId }
            if (hide) {
                api.hideConversation(uuid, key).socialResult()
                write(context) { if (!hasNewer()) dao.removeSocial(context.key, feed, id) }
            } else {
                if (row == null) return@request
                val latest = if (row.unread) {
                    api.markConversationRead(uuid, key).socialResult()
                } else {
                    api.getConversation(uuid).socialResult()
                }
                val records = latest.lastStatus.toRecords()
                write(context) {
                    val people = records.accounts + latest.accounts.map { it.toAccount() }
                    dao.upsertAccounts(people.distinctBy { it.id }.map { it.toEntity(context) }, asked)
                    dao.upsertPosts(records.posts.map { it.toEntity(context) }, asked)
                    // The conversation may have moved or left the list during the request.
                    val present = dao.social(context.key, feed).find { it.id == id }
                    if (present != null && !hasNewer()) dao.setSocial(listOf(latest.entry(present)))
                }
            }
        }
    }

    override suspend fun updateProfile(
        context: ReaderContext,
        original: ProfileDraft,
        changes: ProfileDraft,
        avatar: ByteArray?,
        header: ByteArray?,
    ): TimelineLoad = request(context) { client ->
        val request = changes.request(
            original,
            client.profileImageId(avatar, "avatar"),
            client.profileImageId(header, "header"),
        )
        val own = AccountsClient(client).updateAccountCredentials(request, UUID.randomUUID().toString()).socialResult()
        accounts.showOwn(context, own)
        accounts.writeIfSignedIn(context) { store(context, own) }
    }

    /** The answer to a change of the profile is its newest state: nothing has to be read again to show it. */
    private suspend fun store(context: ReaderContext, own: CredentialAccount) {
        val account = own.toRecord()
        dao.upsertAccounts(listOf(account.toEntity(context)))
        val row = dao.social(context.key, SocialFeed(SocialKind.ACCOUNT, account.id).key).firstOrNull() ?: return
        val info = json.decodeFromString<ProfileInfo>(row.metadata ?: return)
        dao.journal.wrote(context.key, Part.Profile(account.id))
        val updated = info.copy(
            name = own.displayName,
            bio = PostContentParser.parseHtml(own.note, account.emojis),
            source = own.source.note,
            details = own.applyTo(info.details, account.emojis),
            editor = own.profileDraft().copy(aiPolicy = info.editor?.aiPolicy),
        )
        dao.setSocial(listOf(row.copy(metadata = json.encodeToString(updated))))
    }

    override suspend fun manage(
        context: ReaderContext,
        feed: SocialFeed,
        action: CommunityAction,
        key: String,
    ): TimelineLoad = request(context) { client ->
        val relation = client.manageCommunity(feed.kind, action, key)
        accounts.writeIfSignedIn(context) {
            relation?.let { relationship(context, it, null) }
            if (action is CommunityAction.SaveFilter) dao.expireQuotes(context.key, null)
            applyChange(context, feed, action)
        }
        if (action is CommunityAction.Restore) accounts.refreshUnread(context, client)
    }

    /** What a change made of the stored lists, whichever page of them it is on. */
    private suspend fun applyChange(context: ReaderContext, feed: SocialFeed, action: CommunityAction) {
        suspend fun remove(kind: SocialKind, id: String, value: String = "") =
            dao.removeSocial(context.key, SocialFeed(kind, value).key, id)
        when (action) {
            is CommunityAction.Decide -> {
                if (feed.kind == SocialKind.NOTIFICATION_REQUESTS) {
                    dao.clearFeed(context.key, SocialFeed(SocialKind.REQUEST_ITEMS, action.id).key)
                    val held = dao.social(context.key, feed.key).find { it.id == action.id }?.details()
                    if (held is CommunityDetails.NotificationRequest) {
                        edit<CommunityDetails.RequestSummary>(context, feed, REQUEST_SUMMARY) {
                            CommunityDetails.RequestSummary(
                                (it.accounts - 1).coerceAtLeast(0),
                                (it.notifications - held.count).coerceAtLeast(0),
                            )
                        }
                    }
                }
                dao.removeSocial(context.key, feed.key, action.id)
            }

            is CommunityAction.Restore -> dao.removeSocial(context.key, feed.key, action.id)

            is CommunityAction.Membership -> {
                val change = if (action.add) 1 else -1
                for (lists in listOf("", action.account)) {
                    edit<CommunityDetails.NamedList>(context, SocialFeed(SocialKind.LISTS, lists), action.list) {
                        it.copy(count = (it.count + change).coerceAtLeast(0), member = lists.isNotEmpty() && action.add)
                    }
                }
                if (!action.add) remove(SocialKind.LIST_ACCOUNTS, action.account, action.list)
            }

            is CommunityAction.NameList -> action.id?.let { id ->
                edit<CommunityDetails.NamedList>(context, feed, id) { it.copy(name = action.name.trim()) }
            }

            is CommunityAction.DeleteList -> {
                remove(SocialKind.LISTS, action.id)
                dao.clearFeed(context.key, SocialFeed(SocialKind.LIST_POSTS, action.id).key)
                dao.clearFeed(context.key, SocialFeed(SocialKind.LIST_ACCOUNTS, action.id).key)
            }

            is CommunityAction.SaveFilter -> action.id?.let { id ->
                edit<CommunityDetails.Filter>(context, feed, id) { action.filter }
            }

            is CommunityAction.DeleteFilter -> remove(SocialKind.FILTERS, action.id)

            is CommunityAction.Hashtag -> {
                val name = action.name.trim().removePrefix("#")
                for (row in dao.social(context.key, feed.key)) {
                    if (!row.id.equals(name, ignoreCase = true)) continue
                    if (feed.value.isEmpty() && !action.follow) {
                        dao.removeSocial(context.key, feed.key, row.id)
                    } else {
                        edit<CommunityDetails.Hashtag>(context, feed, row.id) { it.copy(following = action.follow) }
                    }
                }
            }

            is CommunityAction.Read -> for (value in setOf("", "history", action.id)) {
                edit<CommunityDetails.Announcement>(
                    context,
                    SocialFeed(SocialKind.ANNOUNCEMENTS, value),
                    action.id,
                ) { it.copy(read = true) }
            }

            is CommunityAction.Note, is CommunityAction.ShowBoosts, is CommunityAction.Subscribe,
            is CommunityAction.RemoveFollower,
            -> Unit
        }
    }

    private fun SocialEntity.details(): CommunityDetails? = metadata?.let { json.decodeFromString(it) }

    private suspend inline fun <reified T : CommunityDetails> edit(
        context: ReaderContext,
        feed: SocialFeed,
        id: String,
        change: (T) -> T,
    ) {
        val row = dao.social(context.key, feed.key).find { it.position >= 0 && it.id == id } ?: return
        val details = row.details() as? T ?: return
        dao.setSocial(listOf(row.copy(metadata = json.encodeToString<CommunityDetails>(change(details)))))
    }

    private suspend fun request(context: ReaderContext, block: suspend (HttpClient) -> Unit): TimelineLoad =
        withContext(Dispatchers.Default) {
            val retry = RetryAfterRecorder()
            try {
                val session =
                    accounts.session(context) ?: return@withContext TimelineLoad.Failed(TimelineFailure.Unexpected)
                authorizedClient(engine, session, retry).use { block(it) }
                TimelineLoad.Loaded
            } catch (e: CancellationException) {
                throw e
            } catch (e: SocialFailure) {
                TimelineLoad.Failed(e.error.toFailure(retry.value))
            } catch (_: Exception) {
                TimelineLoad.Failed(TimelineFailure.Unexpected)
            }
        }

    private companion object {
        val conversations = SocialFeed(SocialKind.MESSAGES)

        /** The lists whose entries the reader decides on or removes. */
        val managed = setOf(
            SocialKind.BLOCKS,
            SocialKind.MUTES,
            SocialKind.FOLLOW_REQUESTS,
            SocialKind.INTERACTION_REQUESTS,
            SocialKind.NOTIFICATION_REQUESTS,
            SocialKind.REQUEST_ITEMS,
            SocialKind.LIST_ACCOUNTS,
        )
    }
}

/** The entry of [SocialKind.NOTIFICATION_REQUESTS] that counts all of them. */
internal const val REQUEST_SUMMARY = "summary"

internal class SocialFailure(val error: NetworkError) : Exception()

private fun <T> NetworkResult<T>.orNull(): T? = (this as? NetworkResult.Success)?.data

internal fun <T> NetworkResult<T>.socialResult(): T = when (this) {
    is NetworkResult.Success -> data
    is NetworkResult.Failure -> throw SocialFailure(error)
}
