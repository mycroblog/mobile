package dev.mycroblog.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.await
import androidx.work.workDataOf
import com.google.firebase.FirebaseApp
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dev.mycroblog.core.data.PushScheduler
import dev.mycroblog.core.data.ReceivedPush
import dev.mycroblog.core.model.NotificationItem
import dev.mycroblog.feature.notifications.impl.R as NotificationsR
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class PushModule {
    @Binds abstract fun scheduler(notifications: PushNotifications): PushScheduler
}

@Singleton
class PushNotifications @Inject constructor(@param:ApplicationContext private val context: Context) : PushScheduler {
    private val manager = checkNotNull(context.getSystemService(NotificationManager::class.java))
    private val work get() = WorkManager.getInstance(context)

    // Firebase's provider reads google_app_id, project_id, google_api_key and gcm_defaultSenderId from
    // the local res/values/firebase_local.xml. A checkout without that file runs without push.
    val configured: Boolean get() = FirebaseApp.getApps(context).isNotEmpty()

    val enabled: Boolean get() = manager.areNotificationsEnabled() &&
        manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE

    override fun synchronize() {
        if (!configured) return
        val request = OneTimeWorkRequestBuilder<PushSyncWorker>()
            .setConstraints(online)
            .build()
        work.enqueueUniqueWork("push-sync", ExistingWorkPolicy.REPLACE, request)
    }

    override fun cancel(registrationId: String) {
        work.cancelAllWorkByTag(registrationId)
        manager.activeNotifications.filter { it.tag?.startsWith("$registrationId/") == true }
            .forEach { manager.cancel(it.tag, it.id) }
    }

    /** Display first, even for an empty or undecipherable payload. WorkManager may defer the fetch. */
    suspend fun post(registrationId: String, received: ReceivedPush) {
        val tag = "$registrationId/${received.notificationId ?: UUID.randomUUID()}"
        if (!show(registrationId, tag, received, null)) return
        val request = OneTimeWorkRequestBuilder<PushDetailWorker>()
            .setConstraints(online)
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .addTag(registrationId)
            .setInputData(
                workDataOf(REGISTRATION to registrationId, NOTIFICATION to received.notificationId, TAG to tag),
            )
            .build()
        work.enqueue(request).await()
    }

    fun update(registrationId: String, tag: String, received: ReceivedPush, item: NotificationItem) {
        val original = manager.activeNotifications.find { it.tag == tag } ?: return
        val title = original.notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
        show(registrationId, tag, received.copy(title = title), item)
    }

    private fun show(registrationId: String, tag: String, received: ReceivedPush, item: NotificationItem?): Boolean {
        if (!enabled) return false
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        val channel = NotificationChannel(
            CHANNEL,
            context.getString(R.string.destination_notifications),
            NotificationManager.IMPORTANCE_DEFAULT,
        )
        manager.createNotificationChannel(channel)
        val entry = Intent(context, PushEntryActivity::class.java)
            .setIdentifier(tag)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(REGISTRATION, registrationId)
            .putExtra(NOTIFICATION, item?.id ?: received.notificationId)
        val content = PendingIntent.getActivity(
            context,
            0,
            entry,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_push)
            .setContentTitle(received.account.handle)
            .setContentText(item?.message() ?: received.title ?: context.getString(R.string.push_new))
            .setContentIntent(content)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build()
        manager.notify(tag, 1, notification)
        return true
    }

    private fun NotificationItem.message(): String? {
        val actor = account?.handle ?: return null
        val resource = when (type) {
            "mention" -> NotificationsR.string.notifications_mention
            "favourite" -> NotificationsR.string.notifications_favourite
            "boost" -> NotificationsR.string.notifications_boost
            "follow" -> NotificationsR.string.notifications_follow
            else -> return null
        }
        return context.getString(resource, actor)
    }

    companion object {
        const val REGISTRATION = "registration_id"
        const val NOTIFICATION = "notification_id"
        internal const val TAG = "tag"
        private const val CHANNEL = "notifications"
        private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
    }
}
