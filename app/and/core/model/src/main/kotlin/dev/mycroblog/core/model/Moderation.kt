package dev.mycroblog.core.model

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

@Serializable
data class ModerationDecision(
    val id: String,
    val kind: String,
    val reason: String,
    val state: String,
    val issued: Long,
    val expires: Long?,
    val lifted: Long?,
    val posts: List<String>,
    val appealable: Boolean,
    val deadline: Long?,
    val appeal: AppealResult?,
) {
    fun canAppeal(now: Long = System.currentTimeMillis()) =
        appealable && appeal == null && (deadline == null || now < deadline)
}

@Serializable
data class AppealResult(
    val state: String,
    val submitted: Long,
    val decided: Long?,
    val reason: String? = null,
    val text: String? = null,
)

data class ModerationPage(val items: List<ModerationDecision>, val cursor: String?)

/** An appeal against a refused post as entered so far. The post can be too long for the state of a screen. */
@Serializable
data class RefusalDraft(val decision: String = "", val post: String = "", val comment: String = "")

class ModerationFailure(val failure: TimelineFailure) : Exception()

interface Moderation {
    /** The decisions as they were read last, or null when they never were. */
    fun history(context: ReaderContext): Flow<ModerationPage?>
    suspend fun loadHistory(context: ReaderContext, older: Boolean = false)
    suspend fun appeal(context: ReaderContext, id: String, text: String, key: String): ModerationDecision
    suspend fun current(context: ReaderContext, decision: String): AppealResult
    suspend fun appealRefusal(
        context: ReaderContext,
        decision: String,
        text: String,
        comment: String,
        key: String,
    ): AppealResult

    /** The appeal the reader has not sent yet, or null. */
    suspend fun refusalDraft(context: ReaderContext): RefusalDraft?
    suspend fun keepRefusalDraft(context: ReaderContext, draft: RefusalDraft?)
}
