package dev.mycroblog.core.data

import dev.mycroblog.core.api.ApiJson
import dev.mycroblog.core.api.RetryAfterRecorder
import dev.mycroblog.core.api.client.AccountsClient
import dev.mycroblog.core.api.client.ConversationsClient
import dev.mycroblog.core.api.client.InstanceClient
import dev.mycroblog.core.api.client.NetworkError
import dev.mycroblog.core.api.client.NetworkResult
import dev.mycroblog.core.api.client.StatusesClient
import dev.mycroblog.core.api.client.TimelinesClient
import dev.mycroblog.core.api.models.Account as ApiAccount
import dev.mycroblog.core.api.models.Conversation
import dev.mycroblog.core.api.models.Relationship
import dev.mycroblog.core.api.models.Status
import dev.mycroblog.core.api.models.StatusPage
import dev.mycroblog.core.api.pathValue
import dev.mycroblog.core.api.queryValue
import dev.mycroblog.core.data.store.SocialEntity
import dev.mycroblog.core.data.store.SocialRow
import dev.mycroblog.core.data.store.StoreDatabase
import dev.mycroblog.core.data.store.TimelineRow
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.CommunityAction
import dev.mycroblog.core.model.CommunityDetails
import dev.mycroblog.core.model.CommunityItem
import dev.mycroblog.core.model.ContentBlock
import dev.mycroblog.core.model.PostContentParser
import dev.mycroblog.core.model.PostRecord
import dev.mycroblog.core.model.ProfileDraft
import dev.mycroblog.core.model.ProfileScope
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SearchOptions
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.model.SocialMessage
import dev.mycroblog.core.model.SocialPage
import dev.mycroblog.core.model.SocialProfile
import dev.mycroblog.core.model.SocialRelation
import dev.mycroblog.core.model.SocialTag
import dev.mycroblog.core.model.Socials
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.TimelineLoad
import dev.mycroblog.core.model.TimelinePost
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    private val loading = Mutex()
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
        val details: dev.mycroblog.core.model.ProfileDetails = dev.mycroblog.core.model.ProfileDetails(),
        val editor: ProfileDraft? = null,
    )

    override fun observe(context: ReaderContext, feed: SocialFeed): Flow<SocialPage> {
        val cached = dao.socialRows(context.key, feed.key)
            .map { rows -> page(feed, rows) }.distinctUntilChanged().flowOn(Dispatchers.Default)
        when (feed.kind) {
            SocialKind.MESSAGES, SocialKind.LIST_POSTS, SocialKind.ANNOUNCEMENTS,
            SocialKind.NOTIFICATION_REQUESTS, SocialKind.REQUEST_ITEMS,
            -> Unit

            else -> return cached
        }
        return channelFlow {
            launch { cached.collect { send(it) } }
            accounts.accountStreams.socialEvents.collect { (reader, event) ->
                if (reader != context) return@collect
                try {
                    applyEvent(context, feed, event)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Recover a malformed update from the authoritative page.
                    load(context, feed)
                }
            }
        }.flowOn(Dispatchers.Default)
    }

    @Serializable
    private data class ListUpdate(@SerialName("list_id") val listId: String, val status: Status)

    internal suspend fun applyEvent(context: ReaderContext, feed: SocialFeed, event: StreamEvent?) {
        when {
            event == null -> load(context, feed)

            event.kind == "conversation" && feed.kind == SocialKind.MESSAGES -> {
                val message = ApiJson.decodeFromString<Conversation>(event.data)
                val row = SocialEntity(context.key, feed.key, 0, message.id.toString())
                receive(context, message.entry(row), message.lastStatus)
            }

            event.kind == "list_update" && feed.kind == SocialKind.LIST_POSTS -> {
                val update = ApiJson.decodeFromString<ListUpdate>(event.data)
                if (update.listId != feed.value) return
                val id = update.status.id.toString()
                receive(context, SocialEntity(context.key, feed.key, 0, id, postId = id), update.status)
            }

            event.kind == "notification_requests" &&
                (feed.kind == SocialKind.NOTIFICATION_REQUESTS || feed.kind == SocialKind.REQUEST_ITEMS) ->
                load(context, feed)

            (event.kind == "announcement" || event.kind == "announcement_removed") &&
                feed.kind == SocialKind.ANNOUNCEMENTS -> load(context, feed)
        }
    }

    private suspend fun receive(context: ReaderContext, row: SocialEntity, status: Status) {
        loading.withLock {
            val records = status.toRecords()
            accounts.writeIfSignedIn(context) {
                val stored = dao.social(context.key, row.feed)
                val header = stored.firstOrNull() ?: return@writeIfSignedIn
                val previous = stored.drop(1)
                val current = previous.find { it.id == row.id }
                val rows = if (current?.postId == row.postId) {
                    // A read receipt or a duplicate must not reorder the feed.
                    previous.map { if (it.id == row.id) row else it }
                } else {
                    listOf(row) + previous.filterNot { it.id == row.id }
                }
                dao.writeSocial(
                    header,
                    rows,
                    records.posts.map {
                        it.toEntity(context)
                    },
                    records.accounts.map { it.toEntity(context) },
                )
            }
        }
    }

    private fun TimelineRow.decode(): TimelinePost? {
        val post = posts.decode(post) ?: return null
        val author = authors.decode(account) ?: return null
        val original = boostAccount?.let(authors::decode)
        return timelinePost(post, author, boost?.let(posts::decode)) { original?.takeIf { a -> a.id == it } }
    }

    private fun page(feed: SocialFeed, rows: List<SocialRow>): SocialPage {
        val header = rows.firstOrNull { it.entry.position == -1 } ?: return SocialPage()
        val profile = header.person?.let(authors::decode)?.let {
            val info = json.decodeFromString<ProfileInfo>(checkNotNull(header.entry.metadata))
            SocialProfile(
                it,
                info.bio,
                info.followers,
                info.following,
                header.entry.relation?.let { data ->
                    json.decodeFromString<SocialRelation>(data)
                },
                info.name,
                info.source,
                info.details,
                info.editor,
            )
        }
        val people = mutableListOf<Account>()
        val statuses = mutableListOf<TimelinePost>()
        val tags = mutableListOf<SocialTag>()
        val messages = mutableListOf<SocialMessage>()
        val tools = mutableListOf<CommunityItem>()
        val relationships = mutableMapOf<String, SocialRelation>()
        for (row in rows.drop(1)) {
            val entry = row.entry
            val post = row.status?.decode()
            when (feed.kind) {
                SocialKind.ACCOUNTS, SocialKind.FOLLOWERS, SocialKind.FOLLOWING ->
                    row.person?.let(authors::decode)?.let(people::add)

                SocialKind.SEARCH_ACCOUNTS -> {
                    row.person?.let(authors::decode)?.let(people::add)
                    entry.relation?.let { relationships[entry.id] = json.decodeFromString<SocialRelation>(it) }
                }

                SocialKind.TAGS -> tags += SocialTag(entry.id, entry.metadata?.toLongOrNull() ?: 0L)

                SocialKind.MESSAGES -> if (post != null) {
                    messages +=
                        SocialMessage(entry.id, json.decodeFromString(checkNotNull(entry.metadata)), post, entry.unread)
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
                    json.decodeFromString<CommunityDetails>(checkNotNull(entry.metadata)),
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
            people,
            statuses,
            tags,
            messages,
            profile,
            tools,
            pinnedIds,
            relationships,
        )
    }

    /** The action writer already holds the account's write lock. */
    internal suspend fun relationship(context: ReaderContext, value: Relationship) {
        dao.relationship(context.key, value.id.toString(), value.encoded())
        if (value.blocking == true || value.muting == true) {
            dao.expireQuotes(context.key, null, value.id.toString())
        }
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

    override suspend fun searchOptions(context: ReaderContext): SearchOptions {
        var offered = SearchOptions()
        request(context) { client ->
            val instance = InstanceClient(client).getInstance().socialResult()
            offered = SearchOptions(
                instance.fullTextSearch.available,
                !instance.singleUser,
                instance.federation.mode.value in setOf("both", "inbound"),
            )
        }
        return offered
    }

    override suspend fun load(context: ReaderContext, feed: SocialFeed, older: Boolean): TimelineLoad =
        request(context) { client ->
            val stored = dao.social(context.key, feed.key)
            val previous = stored.drop(1)
            val header = if (older) {
                stored.firstOrNull() ?: return@request
            } else {
                SocialEntity(
                    context.key,
                    feed.key,
                    -1,
                    "",
                    loadedAt = System.currentTimeMillis(),
                )
            }
            val incoming = Batch(client, context, feed, header)
            if (feed.kind == SocialKind.PROFILE && !older) incoming.profile()
            var cursor = if (older) header.cursor ?: return@request else null
            val positions = previous.withIndex().associate { it.value.id to it.index }
            var tail = emptyList<SocialEntity>()
            for (number in 1..TimelineSync.MAX_PAGES) {
                cursor = incoming.fetch(cursor?.let(::queryValue))
                if (older || previous.isEmpty() || cursor == null || feed.kind == SocialKind.PROFILE) break
                val overlap = incoming.rows.mapNotNull { positions[it.id] }.maxOrNull() ?: continue
                tail = previous.drop(overlap + 1)
                if (tail.isNotEmpty()) cursor = stored.first().cursor
                break
            }
            val rows = if (older) previous + incoming.rows else incoming.rows + tail
            accounts.writeIfSignedIn(context) {
                dao.writeSocial(
                    incoming.header.copy(cursor = cursor),
                    rows.distinctBy { it.id },
                    incoming.posts.distinctBy { it.id }.map { it.toEntity(context) },
                    incoming.people.distinctBy { it.id }.map { it.toEntity(context) },
                )
            }
        }

    private inner class Batch(
        val client: HttpClient,
        val context: ReaderContext,
        val feed: SocialFeed,
        var header: SocialEntity,
    ) {
        val users = AccountsClient(client)
        val statuses = StatusesClient(client)
        val timelines = TimelinesClient(client)
        val conversations = ConversationsClient(client)
        val rows = mutableListOf<SocialEntity>()
        val posts = mutableListOf<PostRecord>()
        val people = mutableListOf<Account>()

        private fun row(id: String) = SocialEntity(context.key, feed.key, 0, id)

        suspend fun profile() {
            val id = UUID.fromString(feed.value)
            val profile = users.getAccount(id).socialResult()
            val self = context.accountId == feed.value
            val relation = if (self) {
                null
            } else {
                users.getRelationships(listOf(id)).socialResult().items.find {
                    it.id ==
                        id
                }
            }
            val owner = if (self) users.verifyAccountCredentials().socialResult() else null
            val account = profile.toAccount()
            people += account
            val info = ProfileInfo(
                profile.displayName,
                PostContentParser.parseHtml(profile.note, account.emojis),
                profile.followersCount,
                profile.followingCount,
                owner?.source?.note,
                profile.details(client, owner),
                owner?.profileDraft()?.copy(
                    aiPolicy = when (val instance = InstanceClient(client).getInstance()) {
                        is NetworkResult.Success -> instance.data.aiUsage.value
                        is NetworkResult.Failure -> null
                    },
                ),
            )
            header =
                header.copy(
                    accountId = feed.value,
                    metadata = json.encodeToString(info),
                    relation = relation?.encoded(),
                )
        }

        private suspend fun accountMatches(name: String): List<ApiAccount> {
            val url = name.startsWith("https://", true) || name.startsWith("http://", true)
            val matches = if (url) emptyList() else users.searchAccounts(queryValue(name)).socialResult().items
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
                    val relations = ids.chunked(40).flatMap { users.getRelationships(it).socialResult().items }
                        .associateBy { it.id.toString() }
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
                    if (cursor == null && (scope == ProfileScope.POSTS || scope == ProfileScope.REPLIES)) {
                        for (pin in timelines.listAccountStatuses(id, pinned = true).socialResult().items) {
                            store(pin)
                            val pinnedId = pin.id.toString()
                            rows += row(pinnedId).copy(postId = pinnedId, metadata = "pinned")
                        }
                    }
                    val page = timelines.listAccountStatuses(
                        id,
                        excludeReplies = scope == ProfileScope.POSTS,
                        onlyMedia = scope == ProfileScope.MEDIA,
                        onlyLinks = scope == ProfileScope.LINKS,
                        articles = scope == ProfileScope.ARTICLES,
                        tagged = feed.tag?.let(::queryValue),
                        cursor = cursor,
                    ).socialResult()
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
        metadata = json.encodeToString(accounts.map { "@${it.acct}" }),
        unread = unread,
    )

    override suspend fun conversation(context: ReaderContext, id: String, hide: Boolean) = request(context) { client ->
        val api = ConversationsClient(client)
        val feed = SocialFeed(SocialKind.MESSAGES).key
        val uuid = UUID.fromString(id)
        val key = UUID.randomUUID().toString()
        if (hide) {
            api.hideConversation(uuid, key).socialResult()
            accounts.writeIfSignedIn(context) { dao.hideConversation(context.key, feed, id) }
        } else {
            val row = dao.social(context.key, feed).find { it.id == id } ?: return@request
            val latest = if (row.unread) {
                api.markConversationRead(
                    uuid,
                    key,
                ).socialResult()
            } else {
                api.getConversation(uuid).socialResult()
            }
            val records = latest.lastStatus.toRecords()
            accounts.writeIfSignedIn(context) {
                dao.upsertAccounts(records.accounts.map { it.toEntity(context) })
                dao.upsertPosts(records.posts.map { it.toEntity(context) })
                dao.setSocial(listOf(latest.entry(row)))
            }
        }
    }

    override suspend fun updateProfile(
        context: ReaderContext,
        feed: SocialFeed,
        original: ProfileDraft,
        changes: ProfileDraft,
        avatar: ByteArray?,
        header: ByteArray?,
    ): TimelineLoad {
        val result = request(context) { client ->
            val request = changes.request(
                original,
                client.profileImageId(avatar, "avatar"),
                client.profileImageId(header, "header"),
            )
            val own = AccountsClient(
                client,
            ).updateAccountCredentials(request, UUID.randomUUID().toString()).socialResult()
            accounts.update(context) { it.copy(displayName = own.displayName.ifEmpty { own.username }) }
        }
        if (result is TimelineLoad.Loaded) {
            return load(context, feed)
        }
        return result
    }

    override suspend fun manage(
        context: ReaderContext,
        feed: SocialFeed,
        action: CommunityAction,
        key: String,
    ): TimelineLoad {
        val result = request(context) { client ->
            client.manageCommunity(feed.kind, action, key)?.let { relation ->
                accounts.writeIfSignedIn(context) { relationship(context, relation) }
            }
            if (action is CommunityAction.SaveFilter) {
                accounts.writeIfSignedIn(context) { dao.expireQuotes(context.key, null, null) }
            }
            if (feed.kind == SocialKind.NOTIFICATION_REQUESTS && action is CommunityAction.Decide) {
                accounts.writeIfSignedIn(context) {
                    dao.clearFeed(context.key, SocialFeed(SocialKind.REQUEST_ITEMS, action.id).key)
                }
            }
        }
        return if (result == TimelineLoad.Loaded) load(context, feed) else result
    }

    private suspend fun request(context: ReaderContext, block: suspend (HttpClient) -> Unit): TimelineLoad =
        withContext(Dispatchers.Default) {
            loading.withLock {
                val retry = RetryAfterRecorder()
                try {
                    val session =
                        accounts.session(context) ?: return@withLock TimelineLoad.Failed(TimelineFailure.Unexpected)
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
        }
}

internal class SocialFailure(val error: NetworkError) : Exception()

internal fun <T> NetworkResult<T>.socialResult(): T = when (this) {
    is NetworkResult.Success -> data
    is NetworkResult.Failure -> throw SocialFailure(error)
}
