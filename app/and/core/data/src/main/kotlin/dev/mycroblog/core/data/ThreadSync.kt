package dev.mycroblog.core.data

import dev.mycroblog.core.api.RetryAfterRecorder
import dev.mycroblog.core.api.client.NetworkError
import dev.mycroblog.core.api.client.NetworkResult
import dev.mycroblog.core.api.client.StatusesClient
import dev.mycroblog.core.api.models.Status
import dev.mycroblog.core.api.models.StatusContext
import dev.mycroblog.core.api.problem
import dev.mycroblog.core.data.store.StoreDatabase
import dev.mycroblog.core.data.store.ThreadEntity
import dev.mycroblog.core.data.store.ThreadEntryEntity
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ThreadEntry
import dev.mycroblog.core.model.ThreadFailure
import dev.mycroblog.core.model.ThreadLoad
import dev.mycroblog.core.model.ThreadLoader
import dev.mycroblog.core.model.ThreadReply
import dev.mycroblog.core.model.arrangeThread
import io.ktor.client.engine.HttpClientEngine
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The one component that writes the threads of a reader context into the store (ADR-0008 §1): a post with
 * `GET /statuses/{id}` and its ancestors and descendants with `GET /statuses/{id}/context`, as records of the same
 * store as the timelines', so that a post changed in a thread shows changed in every timeline (§2). Screens read what
 * it wrote through [ThreadRepository]. The time of each read orders the threads for pruning.
 */
@Singleton
class ThreadSync @Inject constructor(
    private val engine: HttpClientEngine,
    database: StoreDatabase,
    private val accounts: AccountRepository? = null,
) : ThreadLoader {
    private val now: () -> Long = System::currentTimeMillis
    private val dao = database.timelines()

    /**
     * Reads the post [postId] and its thread again and replaces the stored thread; a remote thread may have grown.
     * When the server says the post is gone (404), the stored thread is forgotten.
     */
    override suspend fun refresh(context: ReaderContext, postId: String): ThreadLoad = try {
        dao.journal.asking { asked -> refreshGuarded(context, postId, asked) }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        ThreadLoad.Failed(ThreadFailure.Unexpected)
    }

    private suspend fun refreshGuarded(context: ReaderContext, postId: String, asked: Long): ThreadLoad {
        val id = try {
            UUID.fromString(postId)
        } catch (_: IllegalArgumentException) {
            return gone(context, postId, asked)
        }
        val retryAfter = RetryAfterRecorder()
        val (status, thread) = contextClient(engine, accounts, context, retryAfter).use { client ->
            val api = StatusesClient(client)
            val status = when (val result = api.getStatus(id)) {
                is NetworkResult.Success -> result.data
                is NetworkResult.Failure -> return failed(context, postId, result.error, retryAfter.value, asked)
            }
            val thread = when (val result = api.getStatusContext(id)) {
                is NetworkResult.Success -> result.data
                is NetworkResult.Failure -> return failed(context, postId, result.error, retryAfter.value, asked)
            }
            status to thread
        }
        write(context, postId, status, thread, asked)
        return ThreadLoad.Loaded
    }

    private suspend fun write(
        context: ReaderContext,
        postId: String,
        status: Status,
        thread: StatusContext,
        asked: Long,
    ) {
        val (posts, accounts, entries) = withContext(Dispatchers.Default) {
            val statuses = thread.ancestors + status + thread.descendants
            val records = statuses.map { it.toRecords() }
            val posts = records.flatMap { it.posts }.distinctBy { it.id }.map { it.toEntity(context) }
            val accounts = records.flatMap { it.accounts }.distinctBy { it.id }.map { it.toEntity(context) }
            val order = threadOrder(status, thread)
            val entries = order.mapIndexed { index, entry ->
                ThreadEntryEntity(context.key, postId, index, entry.id, entry.role.name, entry.depth)
            }
            Triple(posts, accounts, entries)
        }
        this.accounts.writeForContext(context) {
            dao.writeThread(posts, accounts, ThreadEntity(context.key, postId, now()), entries, asked)
        }
    }

    /** Shows the reply [status] to [parent] in the threads read before it was sent, then reads the parent's again. */
    internal suspend fun published(context: ReaderContext, parent: String, status: Status) {
        val records = status.toRecords()
        accounts.writeForContext(context) {
            dao.addReply(
                context.key,
                parent,
                records.posts.map { it.toEntity(context) },
                records.accounts.map { it.toEntity(context) },
            )
        }
        refresh(context, parent)
    }

    private suspend fun failed(
        context: ReaderContext,
        postId: String,
        error: NetworkError,
        retryAfter: String?,
        asked: Long,
    ): ThreadLoad {
        if (error is NetworkError.Http && error.statusCode == HTTP_NOT_FOUND) return gone(context, postId, asked)
        return ThreadLoad.Failed(error.toThreadFailure(retryAfter))
    }

    private suspend fun gone(context: ReaderContext, postId: String, asked: Long): ThreadLoad {
        accounts.writeForContext(context) { dao.threadGone(context.key, postId, asked) }
        return ThreadLoad.Failed(ThreadFailure.Gone)
    }
}

/** The order of the thread of [status] that [thread] holds (`shared/fixtures/thread/expected.json`). */
internal fun threadOrder(status: Status, thread: StatusContext): List<ThreadEntry> = arrangeThread(
    ancestors = thread.ancestors.map { it.id.toString() },
    focus = status.id.toString(),
    descendants = thread.descendants.map { ThreadReply(it.id.toString(), it.inReplyToId?.toString()) },
)

private fun NetworkError.toThreadFailure(retryAfter: String?): ThreadFailure = when (this) {
    is NetworkError.Http -> when (statusCode) {
        HTTP_TOO_MANY_REQUESTS -> ThreadFailure.RateLimited(
            retryAfter?.let { retryAtMillis(it, System.currentTimeMillis()) },
        )

        else -> problem()?.let { ThreadFailure.Problem(it.title) } ?: ThreadFailure.Unexpected
    }

    is NetworkError.Serialization -> ThreadFailure.Unexpected

    is NetworkError.Network, is NetworkError.Unknown -> ThreadFailure.NoAnswer
}

private const val HTTP_NOT_FOUND = 404
private const val HTTP_TOO_MANY_REQUESTS = 429
