package dev.mycroblog.core.data

import android.content.Context
import android.os.Build
import androidx.core.net.toUri
import androidx.hilt.work.HiltWorker
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import androidx.work.workDataOf
import dagger.Module
import dagger.Provides
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dev.mycroblog.core.data.store.OutboxDatabase
import dev.mycroblog.core.data.store.StoreDatabase
import dev.mycroblog.core.model.PostOutbox
import dev.mycroblog.core.model.SocialActions
import io.ktor.client.engine.HttpClientEngine
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

private const val POST_ID = "post"

/**
 * Sends with WorkManager, and a large post that the person sends while the app is visible with a user-initiated data
 * transfer job, which has no ten-minute limit and no quota (API 34).
 */
private class OutboxScheduler(private val app: Context) : PostScheduler {
    override suspend fun transfer(context: String, id: String, bytes: Long): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return false
        return PostTransferService.schedule(app, context, id, bytes)
    }

    override suspend fun stop(id: String) {
        WorkManager.getInstance(app).cancelUniqueWork("post:$id").await()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) PostTransferService.stop(app, id)
    }

    override suspend fun schedule(context: String, id: String) {
        val request = OneTimeWorkRequestBuilder<PostWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(workDataOf(POST_ID to id))
            .addTag("outbox:${outboxOwner(context)}")
            .build()
        WorkManager.getInstance(app).enqueueUniqueWork("post:$id", ExistingWorkPolicy.KEEP, request).await()
    }

    override suspend fun cancel(context: String) {
        WorkManager.getInstance(app).cancelAllWorkByTag("outbox:${outboxOwner(context)}").await()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            PostTransferService.stopAll(app, outboxOwner(context))
        }
    }
}

@HiltWorker
class PostWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val posts: PostRepository,
    private val actions: SocialActionRepository,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val id = inputData.getString(POST_ID) ?: return Result.failure()
        return try {
            val done = if (id.startsWith("action:")) {
                actions.send(id.removePrefix("action:"))
            } else {
                coroutineScope {
                    val notice = launch { showProgress(id) }
                    try {
                        posts.send(id)
                    } finally {
                        notice.cancel()
                    }
                }
            }
            if (done) Result.success() else Result.retry()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Result.retry()
        }
    }

    /**
     * Before API 34 there is no transfer job: a foreground service lets a long upload pass the worker's ten minutes.
     * A retry in the background may not start one, and then sends for as long as a worker may run.
     */
    private suspend fun showProgress(id: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        posts.progress(id).filterNotNull().conflate().collect { progress ->
            try {
                val notice = OutboxNotice.build(applicationContext, id, progress)
                setForeground(ForegroundInfo(id.hashCode(), notice))
            } catch (_: IllegalStateException) {
                return@collect
            }
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
object OutboxModule {
    @Provides
    @Singleton
    fun storage(@ApplicationContext app: Context): OutboxStorage {
        val directory = app.noBackupFilesDir
        val db = Room.databaseBuilder<OutboxDatabase>(app, directory.resolve("outbox.db").absolutePath)
            .setDriver(BundledSQLiteDriver())
            .build()
        return OutboxStorage(db, directory.resolve("attachments"), OutboxScheduler(app)) { value ->
            val uri = value.toUri()
            require(uri.scheme == "content")
            val mime = requireNotNull(app.contentResolver.getType(uri))
            mime to requireNotNull(app.contentResolver.openInputStream(uri))
        }
    }

    @Provides
    @Singleton
    fun posts(
        engine: HttpClientEngine,
        accounts: AccountRepository,
        timelines: TimelineSync,
        threads: ThreadSync,
        storage: OutboxStorage,
        drafts: DraftRepository,
    ): PostRepository = PostRepository(engine, accounts, timelines, threads, storage, drafts)

    @Provides
    @Singleton
    fun actions(
        engine: HttpClientEngine,
        accounts: AccountRepository,
        database: StoreDatabase,
        storage: OutboxStorage,
        social: SocialRepository,
    ): SocialActionRepository = SocialActionRepository(engine, accounts, database, storage, social::relationship)

    @Provides
    fun socialActions(actions: SocialActionRepository): SocialActions = actions

    @Provides
    fun postOutbox(posts: PostRepository): PostOutbox = posts
}
