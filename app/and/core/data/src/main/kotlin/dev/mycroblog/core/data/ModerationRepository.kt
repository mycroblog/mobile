package dev.mycroblog.core.data

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dev.mycroblog.core.api.RetryAfterRecorder
import dev.mycroblog.core.api.client.InstanceClient
import dev.mycroblog.core.api.client.ModerationClient
import dev.mycroblog.core.api.client.NetworkResult
import dev.mycroblog.core.api.client.ReportsClient
import dev.mycroblog.core.api.client.StatusesClient
import dev.mycroblog.core.api.client.TimelinesClient
import dev.mycroblog.core.api.models.AppealHookDecisionRequest
import dev.mycroblog.core.api.models.AppealModerationActionRequest
import dev.mycroblog.core.api.models.CreateReportRequest
import dev.mycroblog.core.api.models.ModerationAction
import dev.mycroblog.core.api.models.OwnHookAppeal
import dev.mycroblog.core.api.models.ReportCategory
import dev.mycroblog.core.api.queryValue
import dev.mycroblog.core.data.store.SocialEntity
import dev.mycroblog.core.data.store.StoreDatabase
import dev.mycroblog.core.data.store.WriteJournal.Part
import dev.mycroblog.core.model.AppealResult
import dev.mycroblog.core.model.Moderation
import dev.mycroblog.core.model.ModerationDecision
import dev.mycroblog.core.model.ModerationFailure
import dev.mycroblog.core.model.ModerationPage
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.RefusalDraft
import dev.mycroblog.core.model.ReportDraft
import dev.mycroblog.core.model.ReportPosts
import dev.mycroblog.core.model.ReportRule
import dev.mycroblog.core.model.ReportTarget
import dev.mycroblog.core.model.Reports
import dev.mycroblog.core.model.TimelineFailure
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

@Module
@InstallIn(SingletonComponent::class)
interface ModerationModule {
    @Binds
    fun reports(repository: ModerationRepository): Reports

    @Binds
    fun moderation(repository: ModerationRepository): Moderation
}

class ModerationRepository @Inject constructor(
    private val engine: HttpClientEngine,
    private val accounts: AccountRepository,
    database: StoreDatabase,
) : Moderation,
    Reports {
    private val dao = database.timelines()

    override suspend fun rules(context: ReaderContext) = load(context) { InstanceClient(it).getInstance() }
        .rules.map { ReportRule(it.id.toString(), it.text, it.hint) }

    override suspend fun posts(context: ReaderContext, account: String, cursor: String?): ReportPosts {
        val page = load(context) {
            TimelinesClient(
                it,
            ).listAccountStatuses(UUID.fromString(account), excludeBoosts = true, cursor = cursor?.let(::queryValue))
        }
        return ReportPosts(
            page.items.filter {
                it.boost == null && it.account.id.toString() == account
            }.map { it.toTimelinePost() },
            page.nextCursor,
        )
    }

    override suspend fun submit(context: ReaderContext, report: ReportDraft, key: String) {
        require(context.accountId != report.target.accountId)
        load(context) { ReportsClient(it).createReport(report.request(), key) }
    }

    private suspend fun <T> load(context: ReaderContext, operation: suspend (HttpClient) -> NetworkResult<T>): T {
        val session = accounts.session(context) ?: throw ModerationFailure(TimelineFailure.Unexpected)
        val retry = RetryAfterRecorder()
        return when (val response = authorizedClient(engine, session, retry).use { operation(it) }) {
            is NetworkResult.Success -> response.data
            is NetworkResult.Failure -> throw ModerationFailure(response.error.toFailure(retry.value))
        }
    }

    override fun history(context: ReaderContext): Flow<ModerationPage?> = dao.socialRows(context.key, HISTORY)
        .holding(dao.open, context, HISTORY)
        .map { rows ->
            val head = rows.firstOrNull() ?: return@map null
            ModerationPage(rows.drop(1).mapNotNull { it.entry.decision() }, head.entry.cursor)
        }.distinctUntilChanged().flowOn(Dispatchers.Default)

    override suspend fun loadHistory(context: ReaderContext, older: Boolean) = dao.journal.asking { asked ->
        val cursor = if (older) dao.social(context.key, HISTORY).firstOrNull()?.cursor ?: return else null
        val page = load(context) { ModerationClient(it).listOwnModerationActions(cursor = cursor?.let(::queryValue)) }
        val head = SocialEntity(
            context.key,
            HISTORY,
            position = -1,
            id = "",
            cursor = page.nextCursor,
            loadedAt = System.currentTimeMillis(),
        )
        accounts.writeIfSignedIn(context) {
            dao.atomically {
                val stored = dao.social(context.key, HISTORY)
                if (dao.journal.takesPage(context.key, HISTORY, cursor, stored.firstOrNull()?.cursor, asked)) {
                    // An appeal sent meanwhile is known to the store alone.
                    val appealed = stored.drop(1).filter {
                        dao.journal.isChanged(context.key, Part.Entry(HISTORY, it.id), asked)
                    }.associateBy { it.id }
                    val answered = page.items.map { it.decision().entry(context) }.map { appealed[it.id] ?: it }
                    val rows = if (older) stored.drop(1) + answered else answered
                    dao.writeSocial(head, rows.distinctBy { it.id }, emptyList(), emptyList())
                }
            }
        }
    }

    override suspend fun appeal(context: ReaderContext, id: String, text: String, key: String): ModerationDecision {
        val updated = load(context) {
            ModerationClient(it).appealModerationAction(AppealModerationActionRequest(text), UUID.fromString(id), key)
        }.decision()
        accounts.writeIfSignedIn(context) {
            dao.atomically {
                val row = dao.social(context.key, HISTORY).find { it.id == updated.id }
                if (row != null) dao.setSocial(listOf(updated.entry(context).copy(position = row.position)))
            }
        }
        return updated
    }

    private fun ModerationDecision.entry(context: ReaderContext) =
        SocialEntity(context.key, HISTORY, position = 0, id = id, metadata = storeJson().encodeToString(this))

    /** What an earlier version of the app wrote may not be read: it is fetched again. */
    private fun SocialEntity.decision(): ModerationDecision? = try {
        metadata?.let { storeJson().decodeFromString<ModerationDecision>(it) }
    } catch (_: IllegalArgumentException) {
        null
    }

    override suspend fun current(context: ReaderContext, decision: String) = load(context) {
        StatusesClient(it).getOwnHookAppeal(UUID.fromString(decision))
    }.result()

    override suspend fun appealRefusal(
        context: ReaderContext,
        decision: String,
        text: String,
        comment: String,
        key: String,
    ) = load(context) {
        StatusesClient(it).appealHookDecision(
            AppealHookDecisionRequest(text, comment.ifEmpty { null }),
            UUID.fromString(decision),
            key,
        )
    }.result()

    override suspend fun refusalDraft(context: ReaderContext): RefusalDraft? =
        dao.social(context.key, REFUSAL_DRAFT).firstOrNull()?.metadata
            ?.let { storeJson().decodeFromString<RefusalDraft>(it) }

    override suspend fun keepRefusalDraft(context: ReaderContext, draft: RefusalDraft?) {
        accounts.writeIfSignedIn(context) {
            if (draft == null) {
                dao.clearFeed(context.key, REFUSAL_DRAFT)
            } else {
                // The newest feeds outlive the pruning of the store, and a draft must.
                dao.setSocial(
                    listOf(
                        SocialEntity(
                            context.key,
                            REFUSAL_DRAFT,
                            position = -1,
                            id = "",
                            metadata = storeJson().encodeToString(draft),
                            loadedAt = Long.MAX_VALUE,
                        ),
                    ),
                )
            }
        }
    }
}

/** The feed that holds the one unsent appeal of an account. */
private const val REFUSAL_DRAFT = "REFUSAL_DRAFT"

/** The feed of the decisions on an account. */
private const val HISTORY = "MODERATION"

internal fun ModerationAction.decision() = ModerationDecision(
    id.toString(), kindLabel, listOfNotNull(reasonCategoryLabel, publicReason).joinToString("\n"),
    state.value, issuedAt.toEpochMilliseconds(), expiresAt?.toEpochMilliseconds(), liftedAt?.toEpochMilliseconds(),
    statusIds.map { it.toString() }, appealable, appealDeadline?.toEpochMilliseconds(),
    appeal?.let {
        AppealResult(
            it.state.value,
            it.submittedAt.toEpochMilliseconds(),
            it.decidedAt?.toEpochMilliseconds(),
            it.decisionReason,
            it.text,
        )
    },
)

internal fun OwnHookAppeal.result() =
    AppealResult(state.value, submittedAt.toEpochMilliseconds(), decidedAt?.toEpochMilliseconds())

internal fun ReportDraft.request(): CreateReportRequest {
    require(valid())
    return CreateReportRequest(
        accountId = target.accountId,
        category = ReportCategory.valueOf(reason.name),
        statusIds = posts.takeIf { it.isNotEmpty() }?.sorted()?.map(UUID::fromString),
        ruleIds = rules.takeIf { it.isNotEmpty() }?.sorted()?.map(UUID::fromString),
        comment = comment.trim().ifEmpty { null },
        eventId = (target as? ReportTarget.Event)?.id,
        voiceRoomId = (target as? ReportTarget.Voice)?.id,
        forward = forward,
    )
}
