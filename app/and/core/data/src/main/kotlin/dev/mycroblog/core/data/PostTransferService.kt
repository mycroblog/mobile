package dev.mycroblog.core.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PersistableBundle
import androidx.annotation.RequiresApi
import androidx.work.Configuration
import androidx.work.WorkerFactory
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

private const val LAST_WORK_ID = 999_999

/** WorkManager's configuration: the jobs it schedules and those of [PostTransferService] have ids of their own. */
fun workConfiguration(workers: WorkerFactory): Configuration =
    Configuration.Builder().setWorkerFactory(workers).setJobSchedulerJobIdRange(0, LAST_WORK_ID).build()

/**
 * Sends one large post as a user-initiated data transfer job (ADR-0008 §6). When the system stops the job, or the
 * post has to wait, the system starts it again; the queue holds everything a new attempt needs.
 */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
@AndroidEntryPoint
class PostTransferService : JobService() {
    @Inject lateinit var posts: PostRepository

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val running = mutableMapOf<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        val id = params.extras.getString(POST) ?: return false
        show(params, id, null)
        running[params.jobId] = scope.launch {
            val notice = launch { posts.progress(id).filterNotNull().conflate().collect { show(params, id, it) } }
            val done = try {
                posts.send(id)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            } finally {
                notice.cancel()
            }
            jobFinished(params, !done)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running.remove(params.jobId)?.cancel()
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun show(params: JobParameters, id: String, progress: Float?) {
        val notice = OutboxNotice.build(this, id, progress)
        setNotification(params, params.jobId, notice, JOB_END_NOTIFICATION_POLICY_REMOVE)
    }

    internal companion object {
        private const val POST = "post"
        private const val OWNER = "owner"

        /** Above the ids that WorkManager uses ([workConfiguration]). */
        private fun jobId(id: String) = LAST_WORK_ID + 1 + (id.hashCode() and 0x3FFFFFFF)

        private fun jobs(app: Context) =
            checkNotNull(app.getSystemService(JobScheduler::class.java)).forNamespace("outbox")

        fun schedule(app: Context, context: String, id: String, bytes: Long): Boolean {
            val jobs = jobs(app)
            if (jobs.getPendingJob(jobId(id)) != null) return true
            val extras = PersistableBundle().apply {
                putString(POST, id)
                putString(OWNER, outboxOwner(context))
            }
            val job = JobInfo.Builder(jobId(id), ComponentName(app, PostTransferService::class.java))
                .setUserInitiated(true)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setEstimatedNetworkBytes(JobInfo.NETWORK_BYTES_UNKNOWN.toLong(), bytes)
                .setExtras(extras)
                .build()
            // The system refuses when the app is not visible. WorkManager sends then.
            return jobs.schedule(job) == JobScheduler.RESULT_SUCCESS
        }

        fun stop(app: Context, id: String) = jobs(app).cancel(jobId(id))

        fun stopAll(app: Context, owner: String) {
            val jobs = jobs(app)
            jobs.allPendingJobs.filter { it.extras.getString(OWNER) == owner }.forEach { jobs.cancel(it.id) }
        }
    }
}

/** The Cancel action of the notification: it keeps the post as an unsent draft. */
@AndroidEntryPoint
class CancelPostReceiver : BroadcastReceiver() {
    @Inject lateinit var posts: PostRepository

    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.action ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                posts.cancel(id)
            } finally {
                pending.finish()
            }
        }
    }
}

/** The notification of a post being sent. It never shows the text of the post. */
internal object OutboxNotice {
    private const val CHANNEL = "outbox"

    fun build(context: Context, id: String, progress: Float?): Notification {
        checkNotNull(context.getSystemService(NotificationManager::class.java)).createNotificationChannel(
            NotificationChannel(
                CHANNEL,
                context.getString(R.string.outbox_channel),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val cancel = PendingIntent.getBroadcast(
            context,
            0,
            Intent(context, CancelPostReceiver::class.java).setAction(id),
            flags,
        )
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.let { PendingIntent.getActivity(context, 0, it, flags) }
        return Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_outbox)
            .setContentTitle(context.getString(R.string.outbox_sending))
            .setProgress(100, ((progress ?: 0f) * 100).toInt(), progress == null || progress >= 1f)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(
                Notification.Action.Builder(null, context.getString(android.R.string.cancel), cancel).build(),
            )
            .build()
    }
}
