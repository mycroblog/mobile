package dev.mycroblog.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.NotificationManager.IMPORTANCE_DEFAULT
import android.app.NotificationManager.IMPORTANCE_NONE
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.await
import androidx.work.workDataOf
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.request.transformations
import coil3.toBitmap
import coil3.transform.CircleCropTransformation
import com.google.firebase.FirebaseApp
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dev.mycroblog.core.data.PushScheduler
import dev.mycroblog.core.data.ReceivedPush
import dev.mycroblog.core.model.NotificationItem
import dev.mycroblog.core.model.SignedInAccount
import dev.mycroblog.core.social.noticeText
import dev.mycroblog.core.social.plain
import dev.mycroblog.core.social.preview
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
        PushChannel.entries.any { manager.getNotificationChannel(it.id)?.importance != IMPORTANCE_NONE }

    override fun synchronize() {
        if (!configured) return
        channels()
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

    /** Takes the summary of an account away with the last notification under it, of which [opened] is one. */
    fun opened(registrationId: String, opened: String?) {
        if (shown(registrationId).none { it.tag != opened }) manager.cancel(summary(registrationId), ID)
    }

    /** Takes the notifications of an account away that [isRead] says were read, in the app or on another device. */
    fun read(registrationId: String, isRead: (String) -> Boolean) {
        val (gone, left) = shown(registrationId).partition { shown ->
            shown.notification.extras.getString(NOTIFICATION)?.let(isRead) == true
        }
        gone.forEach { manager.cancel(it.tag, it.id) }
        if (gone.isNotEmpty() && left.isEmpty()) manager.cancel(summary(registrationId), ID)
    }

    private fun shown(registrationId: String) = manager.activeNotifications.filter {
        it.tag?.startsWith("$registrationId/") == true && it.tag != summary(registrationId)
    }

    private fun summary(registrationId: String) = "$registrationId/summary"

    /** Display first, even for an empty or undecipherable payload. WorkManager may defer the fetch. */
    suspend fun post(registrationId: String, received: ReceivedPush) {
        val tag = "$registrationId/${received.notificationId ?: UUID.randomUUID()}"
        if (!show(registrationId, tag, received, null)) return
        val request = OneTimeWorkRequestBuilder<PushDetailWorker>()
            .setConstraints(online)
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .addTag(registrationId)
            .setInputData(
                workDataOf(
                    REGISTRATION to registrationId,
                    NOTIFICATION to received.notificationId,
                    TAG to tag,
                    COUNTED to (received.unread != null),
                ),
            )
            .build()
        work.enqueue(request).await()
    }

    /** Adds what the notification is about. The title that the server worded for the person stays. */
    suspend fun update(registrationId: String, tag: String, account: SignedInAccount, item: NotificationItem) {
        val avatar = (item.account?.avatar ?: item.post?.author?.avatar)?.let { avatar(it) }
        val original = shown(registrationId).find { it.tag == tag } ?: return
        val title = original.notification.extras.getString(TITLE)
        show(registrationId, tag, ReceivedPush(account, item.id, title, item.type), item, avatar)
    }

    private suspend fun avatar(url: String): Icon? {
        val request = ImageRequest.Builder(context)
            .data(url)
            .size(context.resources.getDimensionPixelSize(android.R.dimen.notification_large_icon_width))
            // The system reads the pixels in its own process.
            .allowHardware(false)
            .transformations(CircleCropTransformation())
            .build()
        val image = (context.imageLoader.execute(request) as? SuccessResult)?.image ?: return null
        return Icon.createWithBitmap(image.toBitmap())
    }

    /** One channel for each kind, so that the person can silence one. A person who silenced all keeps them silent. */
    private fun channels() {
        val inherited = manager.getNotificationChannel(PushChannel.OTHER.id)?.importance ?: IMPORTANCE_DEFAULT
        manager.createNotificationChannels(
            PushChannel.entries.map {
                val importance = manager.getNotificationChannel(it.id)?.importance ?: inherited
                NotificationChannel(it.id, context.getString(it.label), importance)
            },
        )
    }

    private fun show(
        registrationId: String,
        tag: String,
        received: ReceivedPush,
        item: NotificationItem?,
        avatar: Icon? = null,
    ): Boolean {
        if (!enabled) return false
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        channels()
        val channel = PushChannel.of(received.type)
        val title = received.title
            ?: item?.let { context.resources.noticeText(it.type, it.account).plain() }
            ?: context.getString(R.string.push_new)
        val excerpt = item?.let {
            it.post?.let { post -> context.resources.preview(post).plain() } ?: it.details.subject
        }
        val builder = Notification.Builder(context, channel.id)
            .setSmallIcon(R.drawable.ic_push)
            .setContentTitle(title)
            .setSubText(received.account.handle)
            .setContentIntent(entry(registrationId, tag, received))
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setGroup(registrationId)
            .addExtras(
                Bundle().apply {
                    putString(TITLE, received.title)
                    putString(NOTIFICATION, received.notificationId)
                },
            )
        if (!excerpt.isNullOrBlank()) {
            builder.setContentText(excerpt).setStyle(Notification.BigTextStyle().bigText(excerpt))
        }
        if (avatar != null) builder.setLargeIcon(avatar)
        manager.notify(tag, ID, builder.build())
        summarize(registrationId, channel, received)
        return true
    }

    /** The notifications of one account stay together, and apart from those of another, once there are several. */
    private fun summarize(registrationId: String, channel: PushChannel, received: ReceivedPush) {
        if (shown(registrationId).size < 2) return
        val tag = summary(registrationId)
        manager.notify(
            tag,
            ID,
            Notification.Builder(context, channel.id)
                .setSmallIcon(R.drawable.ic_push)
                .setContentTitle(received.account.handle)
                .setSubText(received.account.handle)
                .setContentIntent(entry(registrationId, tag, ReceivedPush(received.account, null, null)))
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setAutoCancel(true)
                .setGroup(registrationId)
                .setGroupSummary(true)
                .setGroupAlertBehavior(Notification.GROUP_ALERT_CHILDREN)
                .build(),
        )
    }

    private fun entry(registrationId: String, tag: String, received: ReceivedPush): PendingIntent {
        val entry = Intent(context, PushEntryActivity::class.java)
            .setIdentifier(tag)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(REGISTRATION, registrationId)
            .putExtra(ACCOUNT, received.account.context.key)
            .putExtra(NOTIFICATION, received.notificationId)
            .putExtra(TAG, tag)
        return PendingIntent.getActivity(
            context,
            0,
            entry,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        const val REGISTRATION = "registration_id"
        const val ACCOUNT = "account"
        const val NOTIFICATION = "notification_id"
        internal const val TAG = "tag"

        /** Whether the message told how many notifications are unread. */
        internal const val COUNTED = "counted"
        private const val TITLE = "server_title"
        private const val ID = 1
        private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
    }
}
