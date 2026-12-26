package dev.mycroblog.core.data

import dev.mycroblog.core.api.client.InstanceClient
import dev.mycroblog.core.api.client.NetworkError
import dev.mycroblog.core.api.client.NetworkResult
import dev.mycroblog.core.api.client.PushClient
import dev.mycroblog.core.api.models.NotificationType
import dev.mycroblog.core.api.models.PushSubscriptionKeys
import dev.mycroblog.core.api.models.PushSubscriptionRequest
import dev.mycroblog.core.model.NotificationItem
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SignedInAccount
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The account comes solely from the opaque relay registration. Neither the payload nor the shown account selects it. */
data class ReceivedPush(
    val account: SignedInAccount,
    val notificationId: String?,
    val title: String?,
    val type: String? = null,
    /** How many notifications of the account are unread now, when the message says so. */
    val unread: Int? = null,
)

@Singleton
class PushRepository @Inject constructor(
    private val engine: HttpClientEngine,
    private val accounts: AccountRepository,
    private val store: PushStore,
) {
    private val syncing = Mutex()

    suspend fun account(registrationId: String): SignedInAccount? = registered(registrationId)?.first

    private suspend fun registered(registrationId: String): Pair<SignedInAccount, Subscription>? {
        val entry = store.state().subscriptions.entries.find { it.value.relay.id == registrationId } ?: return null
        val account = accounts.accounts.first().find { it.context.key == entry.key && !it.needsSignIn } ?: return null
        return account to entry.value
    }

    /** Without a body the relay can identify the subscription but not a specific notification. */
    fun matching(items: List<NotificationItem>, id: String?): NotificationItem? = items.find { item ->
        if (id != null) item.id == id else !item.read && alerts.any { it.value == item.type }
    }

    /** Null shows nothing: for a registration this app does not have, and for a message the relay calls quiet. */
    suspend fun receive(data: Map<String, String>): ReceivedPush? {
        if (data["quiet"] == "true") return null
        val (account, subscription) = registered(data["registration"] ?: return null) ?: return null
        val payload = runCatching { WebPush.decode(subscription.open(data)) }.getOrNull()
        return ReceivedPush(
            account,
            payload?.notificationId,
            payload?.title?.takeIf { it.isNotBlank() },
            payload?.type,
            payload?.unread,
        )
    }

    /** What a quiet message tells to be read, for the registration that it names. */
    suspend fun read(data: Map<String, String>): ReadElsewhere? {
        if (data["quiet"] != "true") return null
        val (_, subscription) = registered(data["registration"] ?: return null) ?: return null
        return runCatching { WebPush.decodeRead(subscription.open(data)) }.getOrNull()
    }

    private fun Subscription.open(data: Map<String, String>): ByteArray = WebPush.decrypt(
        keys,
        data.getValue("body"),
        data.getValue("encoding"),
        data["encryption"],
        data["cryptoKey"],
    )

    suspend fun registration(context: ReaderContext): String? = store.state().subscriptions[context.key]?.relay?.id

    /** Null token means system notifications are off. A failed token lookup must retry instead. */
    suspend fun synchronize(token: String?): Boolean = syncing.withLock {
        val active = accounts.accounts.first().filterNot { it.needsSignIn }
        val stale = store.state().subscriptions.keys - active.map { it.context.key }.toSet()
        for (key in stale) store.retire(key)
        var complete = true
        apiClient(engine, RELAY, redirects = false).use { relay ->
            for (account in active) {
                if (!attempt { syncAccount(relay, account, token) }) complete = false
            }
            for (registration in store.state().pendingDeletes) {
                if (!attempt { remove(relay, registration) }) complete = false
            }
        }
        complete
    }

    private suspend fun syncAccount(relay: HttpClient, account: SignedInAccount, token: String?): Boolean {
        val context = account.context
        val stored = store.state().subscriptions[context.key]
        val session = accounts.session(context) ?: return true
        if (token == null) {
            if (stored == null) return true
            val deleted = authorizedClient(engine, session).use { PushClient(it).deletePushSubscription() }
            if (deleted is NetworkResult.Failure && !deleted.missing()) return false
            store.retire(context.key)
            return true
        }

        val current = stored ?: run {
            val instance = authorizedClient(engine, session).use { InstanceClient(it).getInstance() }
            if (instance !is NetworkResult.Success) return false
            val serverKey = instance.data.pushServerKey ?: return true
            // If a newer synchronization supersedes this worker, keep the registration or its deletion durable.
            withContext(NonCancellable) { register(relay, account, token, serverKey) } ?: return false
        }
        // Token rotation belongs only to the relay. The server's endpoint and Web Push keys stay unchanged.
        val rotated = token != current.token
        val key = if (rotated) {
            current.serverKey
        } else {
            authorizedClient(engine, session).use { server -> subscribe(PushClient(server), current, stored != null) }
                ?: return false
        }
        val changes = buildMap {
            if (rotated) put("token", token)
            if (key != current.serverKey) put("vapidKey", key)
        }
        if (changes.isEmpty()) return true
        val response = relay.patch("$REGISTRATIONS/${current.relay.id}") {
            bearerAuth(current.relay.secret)
            contentType(ContentType.Application.Json)
            setBody(changes)
        }
        if (response.status.value == 404) store.retire(context.key)
        if (!response.status.isSuccess()) return false
        store.edit { state ->
            if (state.subscriptions[context.key]?.relay != current.relay) return@edit state
            val updated = current.copy(token = token, serverKey = key)
            state.copy(subscriptions = state.subscriptions + (context.key to updated))
        }
        return true
    }

    /** Keep the keys before giving the endpoint to my. Recover if the process stops between PUT and PATCH. */
    private suspend fun register(
        relay: HttpClient,
        account: SignedInAccount,
        token: String,
        serverKey: String,
    ): Subscription? {
        val keys = WebPush.generate()
        val response = relay.post(REGISTRATIONS) {
            contentType(ContentType.Application.Json)
            setBody(mapOf("platform" to "fcm", "token" to token, "vapidKey" to serverKey))
        }
        if (!response.status.isSuccess()) return null
        val registration = response.body<RelayRegistration>()
        require(registration.secret.isNotEmpty())
        require(registration.id.matches(Regex("[A-Za-z0-9_-]+")))
        require(registration.endpoint == "$RELAY/push/send/${registration.id}")
        val subscription = Subscription(registration, token, keys, serverKey)
        var saved = false
        accounts.writeIfSignedIn(account.context) {
            store.edit { it.copy(subscriptions = it.subscriptions + (account.context.key to subscription)) }
            saved = true
        }
        if (!saved) store.edit { it.copy(pendingDeletes = it.pendingDeletes + registration) }
        return subscription.takeIf { saved }
    }

    private suspend fun subscribe(server: PushClient, current: Subscription, check: Boolean): String? {
        if (check) {
            when (val existing = server.getPushSubscription()) {
                is NetworkResult.Failure -> if (!existing.missing()) return null

                is NetworkResult.Success -> {
                    val same = existing.data.endpoint.toString() == current.relay.endpoint
                    // The set of types grows with the app, and an earlier version subscribed with its own.
                    val types = existing.data.alerts.toSet() == alerts.toSet()
                    // A server that does not tell of reads elsewhere leaves this out.
                    val reads = existing.data.notificationsRead != false
                    if (same && types && reads && existing.data.serverKey == current.serverKey) {
                        return existing.data.serverKey
                    }
                }
            }
        }
        val encoder = Base64.getUrlEncoder().withoutPadding()
        val keys = PushSubscriptionKeys(
            encoder.encodeToString(current.keys.publicKey),
            encoder.encodeToString(current.keys.authSecret),
        )
        suspend fun put(types: List<NotificationType>) = server.putPushSubscription(
            PushSubscriptionRequest(current.relay.endpoint, keys, types, notificationsRead = true),
        )
        var result = put(alerts)
        if (((result as? NetworkResult.Failure)?.error as? NetworkError.Http)?.statusCode == 422) {
            result = put(alerts - laterAlerts)
        }
        if (result !is NetworkResult.Success || result.data.endpoint.toString() != current.relay.endpoint) return null
        return result.data.serverKey
    }

    private suspend fun remove(relay: HttpClient, registration: RelayRegistration): Boolean {
        val response = relay.delete("$REGISTRATIONS/${registration.id}") { bearerAuth(registration.secret) }
        if (!response.status.isSuccess() && response.status.value != 404) return false
        store.edit { it.copy(pendingDeletes = it.pendingDeletes - registration) }
        return true
    }

    private suspend fun attempt(action: suspend () -> Boolean): Boolean = try {
        action()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    private fun NetworkResult.Failure.missing() = (error as? NetworkError.Http)?.statusCode == 404

    private companion object {
        const val RELAY = "https://mobile.mycroblog.dev"
        const val REGISTRATIONS = "/push/registrations"
    }
}

/** The types of [alerts] that a server before 0.4.1, which takes 32 at most, is not asked for. */
internal val laterAlerts = setOf(
    NotificationType.RELATIONSHIPS_SEVERED,
    NotificationType.CUSTOM_EMOJI_REQUEST_DECIDED,
    NotificationType.SUPPORTER_PAYMENT_FAILED,
    NotificationType.SUPPORTER_SUBSCRIPTION_ENDED,
    NotificationType.SUPPORTER_PLAN_RETIRED,
    NotificationType.SUPPORTER_SERVICE_CLOSURE,
    NotificationType.AUTO_DELETE_LIMIT,
)

/** What arrives as a system notification, the types of shared/fixtures/web-push/alerts.json. */
internal val alerts = listOf(
    NotificationType.MENTION,
    NotificationType.QUOTE,
    NotificationType.STATUS,
    NotificationType.REACTION,
    NotificationType.FAVOURITE,
    NotificationType.BOOST,
    NotificationType.FOLLOW,
    NotificationType.FOLLOW_REQUEST,
    NotificationType.FOLLOW_ACCEPTED,
    NotificationType.REPLY_REQUEST,
    NotificationType.QUOTE_REQUEST,
    NotificationType.BOOST_REQUEST,
    NotificationType.INTERACTION_ACCEPTED,
    NotificationType.INTERACTION_REJECTED,
    NotificationType.POLL_CLOSED,
    NotificationType.SCHEDULED_STATUS_FAILED,
    NotificationType.ANNOUNCEMENT,
    NotificationType.ACCOUNT_MOVED,
    NotificationType.MODERATION_NOTICE,
    NotificationType.REPORT_RESOLVED,
    NotificationType.APPEAL_DECIDED,
    NotificationType.SERVICE_CLOSURE,
    NotificationType.VOICE_ROOM_STARTED,
    NotificationType.VOICE_ROOM_INVITED,
    NotificationType.EVENT_INVITED,
    NotificationType.EVENT_SCHEDULE_CONFIRMED,
    NotificationType.EVENT_CHANGED,
    NotificationType.EVENT_CANCELED,
    NotificationType.EVENT_REMINDER,
    NotificationType.EVENT_STARTED,
    NotificationType.EVENT_ROOM_UNAVAILABLE,
    NotificationType.EVENT_BOARD_POSTED,
) + laterAlerts
