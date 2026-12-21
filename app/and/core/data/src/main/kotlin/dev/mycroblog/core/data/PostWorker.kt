package dev.mycroblog.core.data

import android.content.Context
import androidx.core.net.toUri
import androidx.hilt.work.HiltWorker
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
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

private const val POST_ID = "post"

private class WorkManagerPostScheduler(private val app: Context) : PostScheduler {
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
            val done = if (id.startsWith("action:")) actions.send(id.removePrefix("action:")) else posts.send(id)
            if (done) Result.success() else Result.retry()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Result.retry()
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
        return OutboxStorage(db, directory.resolve("attachments"), WorkManagerPostScheduler(app)) { value ->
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
    ): PostRepository = PostRepository(engine, accounts, timelines, threads, storage)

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
