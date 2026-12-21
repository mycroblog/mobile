package dev.mycroblog.core.data

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

/** The Android app handles scheduling and removal of already displayed notifications. */
interface PushScheduler {
    fun synchronize()
    fun cancel(registrationId: String)
}

@Serializable
internal data class RelayRegistration(val id: String, val secret: String, val endpoint: String)

@Serializable
internal data class Subscription(
    val relay: RelayRegistration,
    val token: String,
    val keys: WebPushKeys,
    val serverKey: String,
)

@Serializable
internal data class PushState(
    val subscriptions: Map<String, Subscription> = emptyMap(),
    val pendingDeletes: List<RelayRegistration> = emptyList(),
)

/** One encrypted, atomic snapshot. No network access while holding this lock, including during an FCM delivery. */
class PushStore internal constructor(
    private val scheduler: PushScheduler,
    private val read: suspend () -> PushState?,
    private val write: suspend (PushState) -> Unit,
) {
    private val lock = Mutex()

    internal fun schedule() = scheduler.synchronize()
    internal suspend fun state() = lock.withLock { read() ?: PushState() }

    internal suspend fun edit(change: (PushState) -> PushState) {
        lock.withLock {
            val state = read() ?: PushState()
            val next = change(state)
            if (next != state) write(next)
        }
    }

    /** Discard the keys now. Keep only what the relay requires to delete a registration when back online. */
    internal suspend fun signOut(key: String) {
        retire(key)
        schedule()
    }

    internal suspend fun retire(key: String) {
        edit { state ->
            val subscription = state.subscriptions[key] ?: return@edit state
            scheduler.cancel(subscription.relay.id)
            state.copy(
                subscriptions = state.subscriptions - key,
                pendingDeletes = state.pendingDeletes + subscription.relay,
            )
        }
    }
}
