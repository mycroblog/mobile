package dev.mycroblog.core.data.auth

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dev.mycroblog.core.data.AccountRepository
import java.util.concurrent.TimeUnit

/** Sends the revocations of signed-out accounts later, once the device is online (ADR-0007 §6). */
fun interface RevocationScheduler {
    fun schedule()
}

/** The scheduler of the app: one unique WorkManager job, run when the device is online, retried until it is sent. */
class WorkManagerRevocationScheduler(private val context: Context) : RevocationScheduler {
    override fun schedule() {
        val request = OneTimeWorkRequestBuilder<RevocationWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_MINUTES, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, request)
    }

    private companion object {
        const val WORK_NAME = "revocations"
        const val BACKOFF_MINUTES = 1L
    }
}

/** Sends the revocations that are still to be sent, and asks to run again while some are left. */
@HiltWorker
class RevocationWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val accounts: AccountRepository,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = if (accounts.sendPendingRevocations()) Result.success() else Result.retry()
}
