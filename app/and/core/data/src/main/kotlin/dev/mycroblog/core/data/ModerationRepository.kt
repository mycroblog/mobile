package dev.mycroblog.core.data

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dev.mycroblog.core.api.RetryAfterRecorder
import dev.mycroblog.core.api.client.ModerationClient
import dev.mycroblog.core.api.client.NetworkResult
import dev.mycroblog.core.api.client.StatusesClient
import dev.mycroblog.core.api.models.AppealHookDecisionRequest
import dev.mycroblog.core.api.models.AppealModerationActionRequest
import dev.mycroblog.core.api.models.ModerationAction
import dev.mycroblog.core.api.models.OwnHookAppeal
import dev.mycroblog.core.api.queryValue
import dev.mycroblog.core.model.AppealResult
import dev.mycroblog.core.model.Moderation
import dev.mycroblog.core.model.ModerationDecision
import dev.mycroblog.core.model.ModerationFailure
import dev.mycroblog.core.model.ModerationPage
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.TimelineFailure
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import java.util.UUID
import javax.inject.Inject

@Module
@InstallIn(SingletonComponent::class)
interface ModerationModule {
    @Binds
    fun moderation(repository: ModerationRepository): Moderation
}

class ModerationRepository @Inject constructor(
    private val engine: HttpClientEngine,
    private val accounts: AccountRepository,
) : Moderation {
    private suspend fun <T> load(context: ReaderContext, operation: suspend (HttpClient) -> NetworkResult<T>): T {
        val session = accounts.session(context) ?: throw ModerationFailure(TimelineFailure.Unexpected)
        val retry = RetryAfterRecorder()
        return when (val response = authorizedClient(engine, session, retry).use { operation(it) }) {
            is NetworkResult.Success -> response.data
            is NetworkResult.Failure -> throw ModerationFailure(response.error.toFailure(retry.value))
        }
    }

    override suspend fun history(context: ReaderContext, cursor: String?): ModerationPage {
        val page = load(context) { ModerationClient(it).listOwnModerationActions(cursor = cursor?.let(::queryValue)) }
        return ModerationPage(page.items.map { it.decision() }, page.nextCursor)
    }

    override suspend fun appeal(context: ReaderContext, id: String, text: String, key: String) = load(context) {
        ModerationClient(it).appealModerationAction(AppealModerationActionRequest(text), UUID.fromString(id), key)
    }.decision()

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
}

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
