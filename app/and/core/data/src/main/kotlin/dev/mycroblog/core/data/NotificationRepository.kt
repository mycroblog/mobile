package dev.mycroblog.core.data

import dev.mycroblog.core.api.ApiJson
import dev.mycroblog.core.api.RetryAfterRecorder
import dev.mycroblog.core.api.client.AccountsClient
import dev.mycroblog.core.api.client.NetworkError
import dev.mycroblog.core.api.client.NetworkResult
import dev.mycroblog.core.api.client.NotificationsClient
import dev.mycroblog.core.api.client.StatusesClient
import dev.mycroblog.core.api.models.Notification
import dev.mycroblog.core.api.models.NotificationIdsRequest
import dev.mycroblog.core.api.models.NotificationMarker
import dev.mycroblog.core.api.models.NotificationMarkerUpdate
import dev.mycroblog.core.api.models.NotificationRequestSummary
import dev.mycroblog.core.api.queryValue
import dev.mycroblog.core.data.store.AccountEntity
import dev.mycroblog.core.data.store.NOTIFICATIONS
import dev.mycroblog.core.data.store.NotificationEntity
import dev.mycroblog.core.data.store.NotificationStateEntity
import dev.mycroblog.core.data.store.PostEntity
import dev.mycroblog.core.data.store.SocialEntity
import dev.mycroblog.core.data.store.StoreDatabase
import dev.mycroblog.core.data.store.WriteJournal.Part
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.HomeTimeline
import dev.mycroblog.core.model.NotificationChange
import dev.mycroblog.core.model.NotificationDetails
import dev.mycroblog.core.model.NotificationItem
import dev.mycroblog.core.model.NotificationRequests
import dev.mycroblog.core.model.Notifications
import dev.mycroblog.core.model.PostReaction
import dev.mycroblog.core.model.PostRecord
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.StoredNotifications
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.TimelineLoad
import io.ktor.client.engine.HttpClientEngine
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** The list, its detail and the badge read the same account-scoped cache as the timelines. */
@Singleton
class NotificationRepository @Inject constructor(
    private val engine: HttpClientEngine,
    database: StoreDatabase,
    private val accounts: AccountRepository?,
    private val timelines: TimelineSync,
) : Notifications {
    private val dao = database.timelines()
    private val posts = DecodedCache(PostRecord.serializer())
    private val authors = DecodedCache(Account.serializer())
    private val json = storeJson()
    private val details = DecodedCache(NotificationDetails.serializer())

    override fun requests(context: ReaderContext): Flow<NotificationRequests> =
        dao.socialRows(context.key, REQUESTS).holding(dao.open, context, REQUESTS).map { rows ->
            rows.firstOrNull()?.entry.requests()
        }
            .distinctUntilChanged().flowOn(Dispatchers.Default)

    private fun SocialEntity?.requests(): NotificationRequests = try {
        this?.metadata?.let { json.decodeFromString<NotificationRequests>(it) }
    } catch (_: IllegalArgumentException) {
        null
    } ?: NotificationRequests()

    private suspend fun writeRequests(context: ReaderContext, value: NotificationRequests) {
        val row = SocialEntity(
            context.key,
            REQUESTS,
            position = -1,
            id = "",
            metadata = json.encodeToString(value),
            loadedAt = System.currentTimeMillis(),
        )
        dao.insertSocial(listOf(row))
    }

    private suspend fun storedRequests(context: ReaderContext) =
        dao.social(context.key, REQUESTS).firstOrNull().requests()

    /** Writes how many notifications are held back, as an event told. */
    private suspend fun hold(context: ReaderContext, summary: NotificationRequestSummary) =
        accounts.writeForContext(context) {
            dao.atomically {
                val known = storedRequests(context)
                writeRequests(
                    context,
                    known.copy(held = summary.notificationsCount, senders = summary.accountsCount),
                )
                dao.journal.wrote(context.key, HELD)
            }
        }

    override suspend fun refreshRequests(context: ReaderContext) = withContext(Dispatchers.Default) {
        require(context.accountId != null)
        dao.journal.asking { asked ->
            contextClient(engine, accounts, context).use { client ->
                coroutineScope {
                    val held = async { NotificationsClient(client).getNotificationRequestSummary() }
                    val follows = async { AccountsClient(client).listFollowRequests() }
                    val interactions = async { StatusesClient(client).listInteractionRequests() }
                    val summary = (held.await() as? NetworkResult.Success)?.data
                    val followers = (follows.await() as? NetworkResult.Success)?.data
                    val waiting = (interactions.await() as? NetworkResult.Success)?.data
                    accounts.writeForContext(context) {
                        dao.atomically {
                            val order = Part.Order(REQUESTS)
                            if (dao.journal.isNewer(context.key, order, asked)) return@atomically
                            dao.journal.answered(context.key, order, asked)
                            val known = storedRequests(context)
                            val count = summary.takeUnless { dao.journal.isChanged(context.key, HELD, asked) }
                            writeRequests(
                                context,
                                NotificationRequests(
                                    follows = followers?.items?.mapTo(mutableSetOf()) { it.id.toString() }
                                        ?: known.follows,
                                    interactions = waiting?.items?.mapTo(mutableSetOf()) { it.id.toString() }
                                        ?: known.interactions,
                                    moreFollows = followers?.let { it.nextCursor != null } ?: known.moreFollows,
                                    moreInteractions = waiting?.let { it.nextCursor != null }
                                        ?: known.moreInteractions,
                                    held = count?.notificationsCount ?: known.held,
                                    senders = count?.accountsCount ?: known.senders,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }

    override fun items(context: ReaderContext): Flow<List<NotificationItem>> = dao.notificationRows(context.key).paced()
        .combine(dao.exclusions(context)) { rows, exclusions ->
            rows.mapNotNull { row ->
                val actor = row.actor?.let(authors::decode)
                if (actor != null && exclusions.hidesNotification(actor)) return@mapNotNull null
                val status = row.status?.toPost(posts, authors)?.let(exclusions::applyTo)
                NotificationItem(
                    row.id, row.type, row.createdAt, row.seen, actor, status, row.eventId, row.voiceRoomId,
                    row.details?.let(details::decode) ?: NotificationDetails(),
                )
            }
        }.distinctUntilChanged().flowOn(Dispatchers.Default)

    /** The IDs of the stored notifications that are read. */
    fun read(context: ReaderContext): Flow<Set<String>> = dao.notificationRows(context.key).paced()
        .map { rows -> rows.filter { it.seen }.mapTo(mutableSetOf()) { it.id } as Set<String> }
        .distinctUntilChanged().flowOn(Dispatchers.Default)

    override fun account(context: ReaderContext, id: String): Flow<Account?> = dao.accountData(context.key, id)
        .map { it?.let(authors::decode) }.distinctUntilChanged().flowOn(Dispatchers.Default)

    override fun state(context: ReaderContext): Flow<StoredNotifications> = dao.observeNotifications(context.key)
        .map { StoredNotifications(it?.loaded == true, it?.nextCursor != null, it?.unread ?: 0) }
        .distinctUntilChanged()

    override fun unread(): Flow<Map<String, Int>> = dao.unreadNotifications()
        .map { rows -> rows.associate { it.context to it.unread } }.distinctUntilChanged()

    /** Reads how many notifications of an account are unread that no stream follows. The last count stays without an answer. */
    suspend fun refreshUnread(context: ReaderContext) =
        contextClient(engine, accounts, context).use { it.refreshUnread(context, dao, accounts) }

    /** Takes what a push says is unread of an account. The one that is shown has its stream, which knows better. */
    suspend fun pushed(context: ReaderContext, unread: Int) {
        if (accounts?.shown?.first()?.context == context) return
        accounts.writeForContext(context) {
            dao.readNotifications(context.key, emptyList(), null, unread.coerceAtLeast(0))
        }
    }

    /** A push can arrive before the stream or the first page. Resolve it in the same cache as the list. */
    suspend fun resolve(context: ReaderContext, id: String): NotificationItem? {
        val outcome = fetchOne(context, id)
        if (outcome is TimelineLoad.Failed && outcome.failure != TimelineFailure.NoAnswer) return null
        return items(context).first().find { it.id == id }
    }

    suspend fun fetchOne(context: ReaderContext, id: String): TimelineLoad = load(context) { api, asked ->
        val uuid = UUID.fromString(id)
        val notification = api.getNotification(uuid).result()
        require(notification.id == uuid)
        // The list may not have been read down to it.
        dao.journal.addLoose(context.key, NOTIFICATIONS, id)
        val (rows, posts, people) = records(context, listOf(notification))
        accounts.writeForContext(context) { dao.addNotifications(context.key, rows, posts, people, asked) }
    }

    override suspend fun refresh(context: ReaderContext): TimelineLoad = load(context) { api, asked ->
        val stored = dao.notifications(context.key).map { it.id }
        val loose = dao.journal.loose(context.key, NOTIFICATIONS)
        val positions = stored.withIndex().filter { it.value !in loose }.associate { it.value to it.index }
        val newest = mutableListOf<Notification>()
        var last: Int? = null
        var cursor: String? = null
        for (pageNumber in 1..TimelineSync.MAX_PAGES) {
            val page = api.listNotifications(cursor = cursor?.let(::queryValue)).result()
            newest += page.items
            cursor = page.nextCursor
            last = page.items.mapNotNull { positions[it.id.toString()] }.maxOrNull()
            if (positions.isEmpty() || cursor == null || last != null) break
        }
        val marker = api.getNotificationMarker().result()
        val state = NotificationStateEntity(context.key, true, cursor, marker.unreadCount.count())
        val covered = when {
            cursor == null -> stored
            last == null -> emptyList()
            else -> stored.take(last + 1)
        }
        val older = if (cursor == null || last == null) emptySet() else stored.drop(last + 1).toSet()
        val hidden = hidden(context, covered)
        val (rows, posts, people) = records(context, newest)
        accounts.writeForContext(context) {
            val through = marker.lastReadId?.toString()
            dao.refreshNotifications(state, through, rows, posts, people, older, hidden, asked)
        }
    }

    /** Those of [ids] that the server leaves out of a page because of a block or a mute, which stay for its end. */
    private suspend fun hidden(context: ReaderContext, ids: List<String>): Set<String> {
        val exclusions = dao.exclusions(context).first()
        if (exclusions.isEmpty) return emptySet()
        return dao.notificationRows(context.key).first()
            .filter { it.actor?.let(authors::decode)?.let(exclusions::hidesNotification) == true }
            .mapTo(mutableSetOf()) { it.id }.apply { retainAll(ids.toSet()) }
    }

    override suspend fun loadOlder(context: ReaderContext): TimelineLoad = load(context) { api, asked ->
        val cursor = dao.notificationState(context.key)?.nextCursor ?: return@load
        val page = api.listNotifications(cursor = queryValue(cursor)).result()
        val (rows, posts, people) = records(context, page.items)
        accounts.writeForContext(context) {
            dao.addNotifications(context.key, rows, posts, people, asked, after = cursor, next = page.nextCursor)
        }
    }

    override suspend fun markThrough(context: ReaderContext, id: String): TimelineLoad = load(context) { api, asked ->
        val body = NotificationMarkerUpdate(UUID.fromString(id))
        val marker = api.updateNotificationMarker(body, UUID.randomUUID().toString()).result()
        write(context, marker, asked)
    }

    override suspend fun dismiss(context: ReaderContext, ids: List<String>): NotificationChange = change(
        context,
        ids,
        together = { api, some -> api.dismissNotifications(some, UUID.randomUUID().toString()) },
        single = { api, id -> api.dismissNotification(id, UUID.randomUUID().toString()) },
    ) {
        it.forEach { id -> dao.deleteNotification(context.key, id) }
    }

    override suspend fun markRead(context: ReaderContext, ids: List<String>): NotificationChange {
        accounts.writeForContext(context) { dao.setNotificationsSeen(context.key, ids, true) }
        val change = change(
            context,
            ids,
            together = { api, some -> api.readNotifications(some, UUID.randomUUID().toString()) },
            single = { api, id -> api.readNotification(id, UUID.randomUUID().toString()) },
            // A refresh meanwhile may have written the rows as they were.
            apply = { dao.setNotificationsSeen(context.key, it, true) },
        )
        if (change.failed.isNotEmpty()) {
            accounts.writeForContext(context) { dao.setNotificationsSeen(context.key, change.failed.toList(), false) }
        }
        return change
    }

    /** Changes several notifications, without the rest of the list waiting for them. */
    private suspend fun change(
        context: ReaderContext,
        ids: List<String>,
        together: suspend (NotificationsClient, NotificationIdsRequest) -> NetworkResult<*>,
        single: suspend (NotificationsClient, UUID) -> NetworkResult<*>,
        apply: suspend (List<String>) -> Unit,
    ): NotificationChange = withContext(Dispatchers.Default) {
        val done = mutableListOf<String>()
        val retry = RetryAfterRecorder()
        var failure: TimelineFailure? = null
        try {
            require(context.accountId != null)
            contextClient(engine, accounts, context, retry).use { client ->
                val api = NotificationsClient(client)
                for (batch in ids.chunked(MAX_CHANGES)) {
                    for ((id, error) in send(api, batch, together, single)) {
                        if (error == null) done += id else failure = error.toFailure(retry.value)
                    }
                    if (failure is TimelineFailure.NoAnswer || failure is TimelineFailure.RateLimited) break
                }
                if (done.isNotEmpty()) {
                    accounts.writeForContext(context) { apply(done) }
                    updateMarker(context, api)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: FetchFailed) {
            // Only the count of unread ones is older than it could be; the next refresh brings it.
        } catch (_: Exception) {
            failure = TimelineFailure.Unexpected
        }
        NotificationChange(ids.toSet() - done.toSet(), failure)
    }

    /**
     * The error of each of [ids] that was sent, or null. The server changes them all or none: when it does not know one
     * of them any more, or as a server before 0.4.1 no request for several, each is sent on its own.
     */
    private suspend fun send(
        api: NotificationsClient,
        ids: List<String>,
        together: suspend (NotificationsClient, NotificationIdsRequest) -> NetworkResult<*>,
        single: suspend (NotificationsClient, UUID) -> NetworkResult<*>,
    ): List<Pair<String, NetworkError?>> {
        if (ids.size > 1) {
            val error = (
                together(
                    api,
                    NotificationIdsRequest(ids.map(UUID::fromString)),
                ) as? NetworkResult.Failure
                )?.error
            if ((error as? NetworkError.Http)?.statusCode !in SEPARATELY) return ids.map { it to error }
        }
        val sent = mutableListOf<Pair<String, NetworkError?>>()
        for (batch in ids.chunked(PARALLEL_CHANGES)) {
            sent += coroutineScope {
                batch.map { id -> async { id to (single(api, UUID.fromString(id)) as? NetworkResult.Failure)?.error } }
                    .awaitAll()
            }.map { (id, error) ->
                // One that is gone needs no change any more.
                id to error.takeUnless { (it as? NetworkError.Http)?.statusCode == 404 }
            }
            val last = sent.takeLast(batch.size).mapNotNull { it.second }
            if (last.any { it !is NetworkError.Http || it.statusCode == 429 }) break
        }
        return sent
    }

    /** Reads how many are unread. What an event says meanwhile is newer. */
    private suspend fun updateMarker(context: ReaderContext, api: NotificationsClient) = dao.journal.asking { asked ->
        write(context, api.getNotificationMarker().result(), asked)
    }

    private suspend fun write(context: ReaderContext, marker: NotificationMarker, asked: Long) {
        accounts.writeForContext(context) {
            val through = marker.lastReadId?.toString()
            dao.readNotifications(context.key, emptyList(), through, marker.unreadCount.count(), asked)
        }
    }

    /** The stream waits neither for the catch-up nor for the number of unread ones, which a burst reads once. */
    override suspend fun stream(context: ReaderContext, onRefresh: (TimelineLoad) -> Unit) {
        if (context.accountId == null) return
        coroutineScope {
            val opened = Channel<Unit>(Channel.CONFLATED)
            val arrived = Channel<Unit>(Channel.CONFLATED)
            launch { for (open in opened) onRefresh(refresh(context)) }
            launch {
                for (arrival in arrived) {
                    delay(BURST_MILLIS)
                    // The request sees all that came until now.
                    arrived.tryReceive()
                    load(context) { api, _ -> updateMarker(context, api) }
                }
            }
            var hold: Long? = null
            try {
                timelines.accountStreams.collect(
                    context,
                    onOpen = {
                        hold = dao.journal.hold(context.key, NOTIFICATIONS)
                        opened.send(Unit)
                    },
                    onEvent = { event ->
                        when (event.kind) {
                            "notification", "notifications_read" -> applyEvent(context, event)

                            "notification_requests" -> {
                                hold(context, ApiJson.decodeFromString<NotificationRequestSummary>(event.data))
                            }

                            "status_update", "delete" -> timelines.applyEvent(context, HomeTimeline, event)
                        }
                        if (event.kind == "notification" || event.kind == "delete") arrived.send(Unit)
                    },
                )
            } finally {
                hold?.let { dao.journal.drop(context.key, NOTIFICATIONS, it) }
            }
        }
    }

    internal suspend fun applyEvent(context: ReaderContext, event: StreamEvent) = withContext(Dispatchers.Default) {
        when (event.kind) {
            "notification" -> {
                val notification = ApiJson.decodeFromString(Notification.serializer(), event.data)
                val (rows, posts, people) = records(context, listOf(notification))
                accounts.writeForContext(context) {
                    // Until the list caught up with the stream, something may be missing below it.
                    val id = rows.single().id
                    if (dao.journal.holds(context.key, NOTIFICATIONS, id)) {
                        dao.journal.addLoose(context.key, NOTIFICATIONS, id)
                    }
                    dao.receiveNotification(rows.single(), posts, people)
                }
            }

            "notifications_read" -> {
                val read = ApiJson.decodeFromString<NotificationsRead>(event.data)
                accounts.writeForContext(context) {
                    dao.readNotifications(
                        context.key,
                        read.ids + listOfNotNull(read.id),
                        read.through,
                        read.unread.count(),
                    )
                }
            }
        }
    }

    /** Keep the status and actor records separate from the notification that refers to them. */
    private fun records(
        context: ReaderContext,
        notifications: List<Notification>,
    ): Triple<List<NotificationEntity>, List<PostEntity>, List<AccountEntity>> {
        val records = notifications.mapNotNull { it.status?.toRecords() }
        val actors = notifications.mapNotNull { it.account?.toAccount() }
        val rows = notifications.map {
            NotificationEntity(
                context.key,
                it.id.toString(),
                it.type.value,
                it.createdAt.toEpochMilliseconds(),
                it.read,
                it.eventId ?: it.event?.id?.toString(),
                it.voiceRoomId ?: it.voiceRoom?.id?.toString(),
                it.account?.id?.toString(),
                it.status?.id?.toString(),
                it.details().takeUnless { extra -> extra == NotificationDetails() }?.let(json::encodeToString),
            )
        }
        return Triple(
            rows.distinctBy { it.id },
            records.flatMap { it.posts }.distinctBy { it.id }.map { it.toEntity(context) },
            (actors + records.flatMap { it.accounts }).distinctBy { it.id }.map { it.toEntity(context) },
        )
    }

    /** Runs [block] with the time at which it asks. */
    private suspend fun load(
        context: ReaderContext,
        block: suspend (NotificationsClient, Long) -> Unit,
    ): TimelineLoad = withContext(Dispatchers.Default) {
        if (context.accountId == null) return@withContext TimelineLoad.Failed(TimelineFailure.Unexpected)
        val retry = RetryAfterRecorder()
        try {
            dao.journal.asking { asked ->
                contextClient(engine, accounts, context, retry).use { block(NotificationsClient(it), asked) }
            }
            TimelineLoad.Loaded
        } catch (e: CancellationException) {
            throw e
        } catch (e: FetchFailed) {
            TimelineLoad.Failed(e.error.toFailure(retry.value))
        } catch (_: Exception) {
            TimelineLoad.Failed(TimelineFailure.Unexpected)
        }
    }

    private class FetchFailed(val error: NetworkError) : Exception()

    private fun <T> NetworkResult<T>.result(): T = when (this) {
        is NetworkResult.Success -> data
        is NetworkResult.Failure -> throw FetchFailed(error)
    }

    private companion object {
        const val PARALLEL_CHANGES = 5

        /** How long the first notification of a burst waits for the others before their number is read. */
        const val BURST_MILLIS = 300L

        /** As many as the server takes in one request. */
        const val MAX_CHANGES = 100

        /** The answers to a request for several notifications after which each is sent on its own. */
        val SEPARATELY = setOf(404, 405)
    }

    private fun Long.count(): Int = coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
}

/** The feed whose head holds what waits for a decision. */
private const val REQUESTS = "REQUESTS"

/** The number of notifications held back, which events tell. */
private val HELD = Part.Entry(REQUESTS, "held")

/** The SSE payload also identifies the notifications read beyond the shared marker, one alone or several together. */
@Serializable
private data class NotificationsRead(
    val id: String? = null,
    val ids: List<String> = emptyList(),
    @SerialName("last_read_id") val through: String? = null,
    @SerialName("unread_count") val unread: Long,
)

/** Values only: the screens word them in the reader's language. */
internal fun Notification.details(): NotificationDetails {
    val base = NotificationDetails(
        interactionId = interactionRequestId,
        draftId = scheduledStatusFailure?.draftId,
        movedTo = accountMove?.target?.id?.toString(),
        announcementId = announcement?.id?.toString(),
        reaction = reaction?.let { PostReaction(it.name, 1, false, it.shortcode, it.domain, it.emoji?.toModel()) },
        subject = event?.title ?: voiceRoom?.name ?: announcement?.title,
        exportUntil = serviceClosure?.exportUntil?.toEpochMilliseconds(),
        followersLost = relationshipSeverance?.followersLost,
        followingLost = relationshipSeverance?.followingLost,
    )
    scheduledStatusFailure?.let {
        return base.copy(reason = it.reason.value, date = it.publishAt.toEpochMilliseconds())
    }
    accountMove?.let {
        return base.copy(subject = it.target?.acct?.let { name -> "@$name" }, reason = it.outcome?.value)
    }
    moderationAction?.let {
        val appeal = it.appeal
        return base.copy(
            subject = it.kindLabel,
            reason = appeal?.state?.value,
            note = if (appeal == null) it.publicReason ?: it.reasonCategoryLabel else appeal.decisionReason,
            date = it.expiresAt?.toEpochMilliseconds(),
        )
    }
    hookAppeal?.let { return base.copy(reason = it.state.value) }
    // A subscriber is told of a closure with the subscription that ends by it.
    serviceClosure?.let {
        return base.copy(
            subject = supporterSubscription?.planName,
            reason = it.change?.value,
            date = it.closesAt?.toEpochMilliseconds(),
        )
    }
    supporterSubscription?.let {
        val end = if (type.value == "supporter_payment_failed") it.graceEndsAt else it.periodEndsAt
        return base.copy(subject = it.planName, reason = it.state.value, date = end?.toEpochMilliseconds())
    }
    customEmojiRequest?.let {
        return base.copy(subject = ":${it.shortcode}:", reason = it.state.value, note = it.reason)
    }
    relationshipSeverance?.let { return base.copy(subject = it.domain, reason = it.kind.value) }
    autoDeleteLimit?.let {
        return base.copy(days = it.maxAgeDays, date = it.enforceFrom.toEpochMilliseconds())
    }
    return base
}
