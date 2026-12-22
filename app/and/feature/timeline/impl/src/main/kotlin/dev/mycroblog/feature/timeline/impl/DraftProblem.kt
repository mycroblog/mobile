package dev.mycroblog.feature.timeline.impl

import androidx.annotation.StringRes
import dev.mycroblog.core.model.ArticleDraft
import dev.mycroblog.core.model.EventPoll
import dev.mycroblog.core.model.PostDraft
import dev.mycroblog.core.model.PostVisibility
import dev.mycroblog.core.model.PostingDefaults

internal const val TITLE_LIMIT = 200
internal const val SUMMARY_LIMIT = 500
internal const val TAG_LIMIT = 10
internal const val OPTION_LIMIT = 50
internal const val DESCRIPTION_LIMIT = 1500
internal const val MEDIA_LIMIT = 4
private const val TAG_LENGTH = 257

/** Why a draft cannot be sent as it is, in the words of the person who writes it. */
internal enum class DraftProblem(@param:StringRes val message: Int) {
    EMPTY(R.string.compose_problem_empty),
    TITLE(R.string.compose_problem_title),
    LONG_TITLE(R.string.compose_problem_long_title),
    LONG_SUMMARY(R.string.compose_problem_long_summary),
    TAGS(R.string.compose_problem_tags),
    DIRECT_ARTICLE(R.string.compose_problem_direct_article),
    MEDIA(R.string.compose_max),
    POLL(R.string.compose_problem_poll),
    LONG(R.string.compose_problem_long),
    DESCRIPTION(R.string.compose_alt_required),
    QUOTE(R.string.quote_missing),
    AUDIENCE(R.string.compose_problem_audience),
    RECIPIENT(R.string.compose_problem_recipient),
    SCHEDULE(R.string.compose_invalid_time),
}

internal val String.points: Int get() = codePointCount(0, length)

/** What is wrong with one option of a poll, or null. */
internal enum class OptionProblem { EMPTY, LONG, REPEATED }

internal fun EventPoll.problem(index: Int): OptionProblem? {
    val option = options[index].trim()
    return when {
        option.isEmpty() -> OptionProblem.EMPTY
        option.points > OPTION_LIMIT -> OptionProblem.LONG
        options.take(index).any { it.trim() == option } -> OptionProblem.REPEATED
        else -> null
    }
}

private val EventPoll.valid: Boolean
    get() = options.size in 2..MEDIA_LIMIT && seconds in 300..2592000 && options.indices.all { problem(it) == null }

internal val ArticleDraft.validTags: Boolean
    get() = hashtags.size <= TAG_LIMIT && hashtags.all { it.points <= TAG_LENGTH }

private fun PostDraft.articleProblem(article: ArticleDraft): DraftProblem? = when {
    article.title.isBlank() -> DraftProblem.TITLE
    article.title.trim().points > TITLE_LIMIT -> DraftProblem.LONG_TITLE
    article.summary.points > SUMMARY_LIMIT -> DraftProblem.LONG_SUMMARY
    !article.validTags -> DraftProblem.TAGS
    text.isBlank() -> DraftProblem.EMPTY
    visibility == PostVisibility.DIRECT -> DraftProblem.DIRECT_ARTICLE
    media.size > 1 -> DraftProblem.MEDIA
    poll != null -> DraftProblem.POLL
    else -> null
}

/** What is wrong with the content alone, whatever the account and the server allow. */
internal fun PostDraft.contentProblem(): DraftProblem? {
    article?.let { return articleProblem(it) }
    val poll = poll
    return when {
        text.isBlank() && media.isEmpty() -> DraftProblem.EMPTY
        media.size > MEDIA_LIMIT -> DraftProblem.MEDIA
        poll != null && (media.isNotEmpty() || !poll.valid) -> DraftProblem.POLL
        else -> null
    }
}

internal fun PostDraft.canSend(): Boolean = contentProblem() == null

/** What keeps the draft from being sent. An edited post keeps the audience it has. */
internal fun PostDraft.problem(defaults: PostingDefaults, audiences: List<PostVisibility>, now: Long): DraftProblem? {
    contentProblem()?.let { return it }
    val scheduled = scheduledAt
    val edited = editedPostId != null
    return when {
        (defaults.remaining(this) ?: 0) < 0 -> DraftProblem.LONG
        defaults.requiresAlt(this) -> DraftProblem.DESCRIPTION
        quotedStatusId != null && quoteVisibility == null -> DraftProblem.QUOTE
        !edited && (!validQuote || visibility !in audiences) -> DraftProblem.AUDIENCE
        !edited && visibility == PostVisibility.DIRECT && directHandles(text).isEmpty() -> DraftProblem.RECIPIENT
        scheduled != null && !defaults.canSchedule(scheduled, now) -> DraftProblem.SCHEDULE
        else -> null
    }
}

/** The audience a new draft starts with: the preferred one, or the widest one that it contains and that is allowed. */
internal fun firstAudience(
    preferred: PostVisibility,
    ceiling: PostVisibility,
    allowed: List<PostVisibility>,
): PostVisibility {
    val choices = allowedAudiences(ceiling, allowed)
    return replyAudiences(preferred).firstOrNull { it in choices } ?: choices.lastOrNull() ?: PostVisibility.DIRECT
}

internal fun allowedAudiences(ceiling: PostVisibility, allowed: List<PostVisibility>): List<PostVisibility> =
    replyAudiences(ceiling).filter { it in allowed }

/** Applies the [fresh] values of a new draft to the fields that the person left as they were [before]. */
internal fun PostDraft.withDefaults(before: PostDraft, fresh: PostDraft): PostDraft = copy(
    visibility = if (visibility == before.visibility) fresh.visibility else visibility,
    language = if (language == before.language) fresh.language else language,
    policy = if (policy == before.policy) fresh.policy else policy,
)

internal val PostDraft.hasContent: Boolean
    get() = text.isNotBlank() || spoilerText.isNotBlank() || media.isNotEmpty() || poll != null || article != null
