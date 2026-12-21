package dev.mycroblog.core.data

import dev.mycroblog.core.api.ApiJson
import dev.mycroblog.core.api.RetryAfterRecorder
import dev.mycroblog.core.api.client.AccountsClient
import dev.mycroblog.core.api.client.NetworkError
import dev.mycroblog.core.api.client.NetworkResult
import dev.mycroblog.core.api.client.NotificationsClient
import dev.mycroblog.core.api.client.StatusesClient
import dev.mycroblog.core.api.models.Notification
import dev.mycroblog.core.api.models.NotificationMarkerUpdate
import dev.mycroblog.core.api.models.NotificationRequestSummary
import dev.mycroblog.core.api.queryValue
import dev.mycroblog.core.data.store.NotificationEntity
import dev.mycroblog.core.data.store.NotificationStateEntity
import dev.mycroblog.core.data.store.StoreDatabase
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.HomeTimeline
import dev.mycroblog.core.model.NotificationDetails
import dev.mycroblog.core.model.NotificationItem
import dev.mycroblog.core.model.NotificationRequests
import dev.mycroblog.core.model.Notifications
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    private val writing = Mutex()
    private val details = DecodedCache(NotificationDetails.serializer())

    override suspend fun requests(context: ReaderContext): NotificationRequests = withContext(Dispatchers.Default) {
        require(context.accountId != null)
        contextClient(engine, accounts, context).use { client ->
            val held = (NotificationsClient(client).getNotificationRequestSummary() as? NetworkResult.Success)?.data
            val follows = (AccountsClient(client).listFollowRequests() as? NetworkResult.Success)?.data
            val interactions = (StatusesClient(client).listInteractionRequests() as? NetworkResult.Success)?.data
            NotificationRequests(
                follows = follows?.items.orEmpty().mapTo(mutableSetOf()) { it.id.toString() },
                interactions = interactions?.items.orEmpty().mapTo(mutableSetOf()) { it.id.toString() },
                moreFollows = follows?.nextCursor != null,
                moreInteractions = interactions?.nextCursor != null,
                held = held?.notificationsCount ?: 0L,
                senders = held?.accountsCount ?: 0L,
            )
        }
    }

    override fun items(context: ReaderContext): Flow<List<NotificationItem>> = dao.notificationRows(context.key)
        .map { rows ->
            rows.map { row ->
                val actor = row.actor?.let(authors::decode)
                val status = row.status?.let {
                    val post = posts.decode(it.post) ?: return@let null
                    val author = authors.decode(it.account) ?: return@let null
                    val boosted = it.boost?.let(posts::decode)
                    val original = it.boostAccount?.let(authors::decode)
                    timelinePost(post, author, boosted) { id -> original?.takeIf { account -> account.id == id } }
                }
                NotificationItem(
                    row.id, row.type, row.createdAt, row.seen, actor, status, row.eventId, row.voiceRoomId,
                    row.details?.let(details::decode) ?: NotificationDetails(),
                )
            }
        }.distinctUntilChanged().flowOn(Dispatchers.Default)

    override fun account(context: ReaderContext, id: String): Flow<Account?> = dao.accountData(context.key, id)
        .map { it?.let(authors::decode) }.distinctUntilChanged().flowOn(Dispatchers.Default)

    override fun state(context: ReaderContext): Flow<StoredNotifications> = dao.observeNotifications(context.key)
        .map { StoredNotifications(it?.loaded == true, it?.nextCursor != null, it?.unread ?: 0) }
        .distinctUntilChanged()

    /** A push can arrive before the stream or the first page. Resolve it in the same cache as the list. */
    suspend fun resolve(context: ReaderContext, id: String): NotificationItem? {
        val outcome = fetchOne(context, id)
        if (outcome is TimelineLoad.Failed && outcome.failure != TimelineFailure.NoAnswer) return null
        return items(context).first().find { it.id == id }
    }

    suspend fun fetchOne(context: ReaderContext, id: String): TimelineLoad = load(context) { api ->
        val uuid = UUID.fromString(id)
        val notification = api.getNotification(uuid).result()
        require(notification.id == uuid)
        write(context, listOf(notification))
    }

    override suspend fun refresh(context: ReaderContext): TimelineLoad = load(context) { api ->
        val stored = dao.notifications(context.key)
        val positions = stored.withIndex().associate { it.value.id to it.index }
        val newest = mutableListOf<Notification>()
        var tail = emptyList<NotificationEntity>()
        var cursor: String? = null
        for (pageNumber in 1..TimelineSync.MAX_PAGES) {
            val page = api.listNotifications(cursor = cursor?.let(::queryValue)).result()
            newest += page.items
            cursor = page.nextCursor
            if (stored.isEmpty() || cursor == null) break
            val last = page.items.mapNotNull { positions[it.id.toString()] }.maxOrNull() ?: continue
            tail = stored.drop(last + 1)
            if (tail.isNotEmpty()) cursor = dao.notificationState(context.key)?.nextCursor
            break
        }
        val marker = api.getNotificationMarker().result()
        val state = NotificationStateEntity(context.key, true, cursor, marker.unreadCount.count())
        val through = marker.lastReadId?.toString()
        val older = if (through == null) tail else tail.map { if (it.id <= through) it.copy(seen = true) else it }
        write(context, newest, state, replace = true, tail = older)
    }

    override suspend fun loadOlder(context: ReaderContext): TimelineLoad = load(context) { api ->
        val state = dao.notificationState(context.key) ?: return@load
        val cursor = state.nextCursor ?: return@load
        val page = api.listNotifications(cursor = queryValue(cursor)).result()
        write(context, page.items, state.copy(nextCursor = page.nextCursor))
    }

    override suspend fun markThrough(context: ReaderContext, id: String): TimelineLoad = load(context) { api ->
        val body = NotificationMarkerUpdate(UUID.fromString(id))
        val marker = api.updateNotificationMarker(body, UUID.randomUUID().toString()).result()
        accounts.writeForContext(context) {
            dao.readNotifications(context.key, null, marker.lastReadId?.toString(), marker.unreadCount.count())
        }
    }

    override suspend fun dismiss(context: ReaderContext, id: String): TimelineLoad = load(context) { api ->
        api.dismissNotification(UUID.fromString(id), UUID.randomUUID().toString()).result()
        accounts.writeForContext(context) { dao.deleteNotification(context.key, id) }
        updateMarker(context, api)
    }

    override suspend fun markRead(context: ReaderContext, id: String): TimelineLoad = load(context) { api ->
        api.readNotification(UUID.fromString(id), UUID.randomUUID().toString()).result()
        accounts.writeForContext(context) { dao.markNotifications(context.key, id, null) }
        updateMarker(context, api)
    }

    private suspend fun updateMarker(context: ReaderContext, api: NotificationsClient) {
        val marker = api.getNotificationMarker().result()
        accounts.writeForContext(context) {
            dao.readNotifications(context.key, null, marker.lastReadId?.toString(), marker.unreadCount.count())
        }
    }

    override suspend fun stream(
        context: ReaderContext,
        onRequests: (Long, Long) -> Unit,
        onRefresh: (TimelineLoad) -> Unit,
    ) {
        if (context.accountId == null) return
        timelines.accountStreams.collect(
            context,
            onOpen = { onRefresh(refresh(context)) },
            onEvent = { event ->
                when (event.kind) {
                    "notification", "notifications_read" -> applyEvent(context, event)

                    "notification_requests" -> {
                        val summary = ApiJson.decodeFromString<NotificationRequestSummary>(event.data)
                        onRequests(summary.notificationsCount, summary.accountsCount)
                    }

                    "status_update", "delete" -> {
                        timelines.applyEvent(context, HomeTimeline, event)
                        if (event.kind == "delete") load(context) { updateMarker(context, it) }
                    }
                }
            },
        )
    }

    internal suspend fun applyEvent(context: ReaderContext, event: StreamEvent): TimelineLoad = load(context) { api ->
        when (event.kind) {
            "notification" -> {
                val notification = ApiJson.decodeFromString(Notification.serializer(), event.data)
                // The catch-up page can already contain this event, including a newer read flag.
                if (!dao.hasNotification(context.key, notification.id.toString())) {
                    write(context, listOf(notification))
                }
                updateMarker(context, api)
            }

            "notifications_read" -> {
                val read = ApiJson.decodeFromString<NotificationsRead>(event.data)
                accounts.writeForContext(context) {
                    dao.readNotifications(context.key, read.id, read.through, read.unread.count())
                }
            }
        }
    }

    /** Keep the status and actor records separate from the notification that refers to them. */
    private suspend fun write(
        context: ReaderContext,
        notifications: List<Notification>,
        state: NotificationStateEntity? = null,
        replace: Boolean = false,
        tail: List<NotificationEntity> = emptyList(),
    ) {
        val records = notifications.mapNotNull { it.status?.toRecords() }
        val postRows = records.flatMap { it.posts }.distinctBy { it.id }.map { it.toEntity(context) }
        val actors = notifications.mapNotNull { it.account?.toAccount() }
        val accountRows = (actors + records.flatMap { it.accounts }).distinctBy { it.id }.map { it.toEntity(context) }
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
                it.storedDetails(),
            )
        }
        val uniqueRows = (rows + tail).distinctBy { it.id }
        accounts.writeForContext(context) {
            dao.writeNotifications(context.key, postRows, accountRows, uniqueRows, replace, state)
        }
    }

    private suspend fun load(context: ReaderContext, block: suspend (NotificationsClient) -> Unit): TimelineLoad =
        withContext(Dispatchers.Default) {
            if (context.accountId == null) return@withContext TimelineLoad.Failed(TimelineFailure.Unexpected)
            writing.withLock {
                val retry = RetryAfterRecorder()
                try {
                    contextClient(engine, accounts, context, retry).use { block(NotificationsClient(it)) }
                    TimelineLoad.Loaded
                } catch (e: CancellationException) {
                    throw e
                } catch (e: FetchFailed) {
                    TimelineLoad.Failed(e.error.toFailure(retry.value))
                } catch (_: Exception) {
                    TimelineLoad.Failed(TimelineFailure.Unexpected)
                }
            }
        }

    private class FetchFailed(val error: NetworkError) : Exception()

    private fun <T> NetworkResult<T>.result(): T = when (this) {
        is NetworkResult.Success -> data
        is NetworkResult.Failure -> throw FetchFailed(error)
    }

    private fun Long.count(): Int = coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
}

/** The SSE payload also identifies a single notification read beyond the shared marker. */
@Serializable
private data class NotificationsRead(
    val id: String? = null,
    @SerialName("last_read_id") val through: String? = null,
    @SerialName("unread_count") val unread: Long,
)

private fun Notification.storedDetails(): String? {
    val extra = NotificationDetails(
        interactionId = interactionRequestId,
        draftId = scheduledStatusFailure?.draftId,
        movedTo = accountMove?.target?.id?.toString(),
        announcementId = announcement?.id?.toString(),
        reaction = reaction?.let {
            dev.mycroblog.core.model.PostReaction(it.name, 1, false, it.shortcode, it.domain, it.emoji?.toModel())
        },
        description = listOfNotNull(
            reaction?.name, event?.title, voiceRoom?.name, announcement?.title,
            scheduledStatusFailure?.let { "${it.publishAt} · ${it.reason.value.replace('_', ' ')}" },
            accountMove?.target?.acct, accountMove?.outcome?.value,
            moderationAction?.kindLabel, moderationAction?.publicReason,
            hookAppeal?.state?.value, supporterSubscription?.planName, supporterSubscription?.state?.value,
            customEmojiRequest?.shortcode, customEmojiRequest?.state?.value, customEmojiRequest?.reason,
            serviceClosure?.change?.value, serviceClosure?.closesAt?.toString(),
            relationshipSeverance?.domain, relationshipSeverance?.kind?.value,
            autoDeleteLimit?.let { "${it.maxAgeDays} days · ${it.enforceFrom}" },
        ).joinToString(" · ").ifEmpty { null },
    )
    return if (extra == NotificationDetails()) null else storeJson().encodeToString(extra)
}
