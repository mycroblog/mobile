package dev.mycroblog.app

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.google.android.gms.tasks.Tasks
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.AndroidEntryPoint
import dev.mycroblog.core.data.AccountRepository
import dev.mycroblog.core.data.NotificationRepository
import dev.mycroblog.core.data.PushRepository
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.TimelineLoad
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

@AndroidEntryPoint
class PushService : FirebaseMessagingService() {
    @Inject lateinit var notifications: PushNotifications

    @Inject lateinit var push: PushRepository

    @Inject lateinit var repository: NotificationRepository

    // The relay sends HTTP v1 message.token. The Firebase 26 APIs onRegistered and register use message.fid instead.
    override fun onNewToken(token: String) = notifications.synchronize()

    /** FCM calls on a worker thread. Finish only the local work here, before returning control to Android. */
    override fun onMessageReceived(message: RemoteMessage) {
        val registration = message.data["registration"] ?: return
        runBlocking {
            push.read(message.data)?.let { read ->
                notifications.read(registration, read::covers)
                count(registration, read.unread)
                return@runBlocking
            }
            val received = push.receive(message.data) ?: return@runBlocking
            notifications.post(registration, received)
            count(registration, received.unread)
            if (push.account(registration) == null) notifications.cancel(registration)
        }
    }

    private suspend fun count(registration: String, unread: Int?) {
        if (unread != null) push.account(registration)?.let { repository.pushed(it.context, unread) }
    }
}

@HiltWorker
class PushSyncWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val notifications: PushNotifications,
    private val push: PushRepository,
    private val accounts: AccountRepository,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        val active = notifications.enabled && accounts.accounts.first().any { !it.needsSignIn }
        val token = withContext(Dispatchers.IO) {
            val messaging = FirebaseMessaging.getInstance()
            messaging.isAutoInitEnabled = active
            if (active) Tasks.await(messaging.token, 30, TimeUnit.SECONDS) else null
        }
        if (push.synchronize(token)) Result.success() else Result.retry()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        Result.retry()
    }
}

@HiltWorker
class PushDetailWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val notifications: PushNotifications,
    private val push: PushRepository,
    private val repository: NotificationRepository,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val registration = inputData.getString(PushNotifications.REGISTRATION) ?: return Result.failure()
        val tag = inputData.getString(PushNotifications.TAG) ?: return Result.failure()
        val id = inputData.getString(PushNotifications.NOTIFICATION)
        val account = push.account(registration)
        if (account == null) {
            notifications.cancel(registration)
            return Result.success()
        }
        val outcome = if (id != null) {
            if (!inputData.getBoolean(PushNotifications.COUNTED, false)) repository.refreshUnread(account.context)
            repository.fetchOne(account.context, id)
        } else {
            repository.refresh(account.context)
        }
        if (outcome is TimelineLoad.Failed) {
            return if (outcome.failure == TimelineFailure.NotOffered ||
                runAttemptCount >= 3
            ) {
                Result.success()
            } else {
                Result.retry()
            }
        }
        val item = push.matching(repository.items(account.context).first(), id)
        if (item != null) {
            notifications.update(registration, tag, account, item)
            if (push.account(registration) == null) notifications.cancel(registration)
        }
        return Result.success()
    }
}
