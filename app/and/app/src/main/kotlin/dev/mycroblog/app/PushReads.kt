package dev.mycroblog.app

import dev.mycroblog.core.data.AccountRepository
import dev.mycroblog.core.data.NotificationRepository
import dev.mycroblog.core.data.PushRepository
import javax.inject.Inject
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Takes the system notifications away that the account on the screen has read. The server sends no message about what
 * this device read itself, and one about another device may not have arrived.
 */
class PushReads @Inject constructor(
    private val accounts: AccountRepository,
    private val repository: NotificationRepository,
    private val push: PushRepository,
    private val notifications: PushNotifications,
) {
    suspend fun follow() = accounts.shown.map { it.context }.distinctUntilChanged().collectLatest { context ->
        if (context?.accountId == null) return@collectLatest
        repository.read(context).collect { read ->
            push.registration(context)?.let { registration -> notifications.read(registration) { it in read } }
        }
    }
}
