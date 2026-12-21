package dev.mycroblog.core.data

import dev.mycroblog.core.api.RetryAfterRecorder
import dev.mycroblog.core.api.client.NetworkResult
import dev.mycroblog.core.api.client.StatusesClient
import dev.mycroblog.core.api.models.InteractionAudience
import dev.mycroblog.core.api.models.InteractionPolicy
import dev.mycroblog.core.api.models.InteractionPolicyChange
import dev.mycroblog.core.api.models.InteractionRule
import dev.mycroblog.core.api.models.QuoteState
import dev.mycroblog.core.api.models.StatusTranslationRequest
import dev.mycroblog.core.api.queryValue
import dev.mycroblog.core.model.EmojiRun
import dev.mycroblog.core.model.PostAudience
import dev.mycroblog.core.model.PostContentParser
import dev.mycroblog.core.model.PostDetail
import dev.mycroblog.core.model.PostDetailEntry
import dev.mycroblog.core.model.PostDetailPage
import dev.mycroblog.core.model.PostDetailRequest
import dev.mycroblog.core.model.PostRule
import dev.mycroblog.core.model.SocialAction
import dev.mycroblog.core.model.TextRun
import java.util.UUID

private fun text(html: String) = PostContentParser.parseHtml(html, emptyList()).joinToString("\n") { block ->
    block.runs.joinToString("") {
        when (it) {
            is TextRun -> it.text
            is EmojiRun -> ":${it.shortcode}:"
        }
    }
}

private fun lines(values: List<String?>) = values.filterNotNull().filter { it.isNotBlank() }.joinToString("\n")

private inline fun <T> NetworkResult<T>.page(retry: RetryAfterRecorder, body: (T) -> PostDetailPage) = when (this) {
    is NetworkResult.Success -> body(data)
    is NetworkResult.Failure -> PostDetailPage(failure = error.toFailure(retry.value))
}

internal suspend fun StatusesClient.details(request: PostDetailRequest, retry: RetryAfterRecorder): PostDetailPage {
    val id = UUID.fromString(request.id)
    val cursor = request.cursor?.let(::queryValue)
    return when (request.detail) {
        PostDetail.HISTORY -> getStatusHistory(id).page(retry) { history ->
            PostDetailPage(
                history.items.map {
                    PostDetailEntry(
                        title = it.article?.title.orEmpty(),
                        body = lines(
                            listOf(it.article?.summary, text(it.content)) +
                                it.mediaAttachments.map { media -> media.description },
                        ),
                        warning = it.spoilerText,
                        date = it.createdAt.toEpochMilliseconds(),
                    )
                },
            )
        }

        PostDetail.TRANSLATION -> translateStatus(
            StatusTranslationRequest(request.language),
            id,
            UUID.randomUUID().toString(),
        ).page(retry) { translation ->
            val language = "${translation.sourceLanguage} → ${translation.language}"
            val title = listOfNotNull(language, translation.provider?.name).joinToString(" · ")
            val body = lines(
                listOf(text(translation.content)) + translation.pollOptions +
                    translation.mediaAttachments.map { it.description },
            )
            PostDetailPage(listOf(PostDetailEntry(title, body, translation.spoilerText)))
        }

        PostDetail.REACTIONS -> listStatusReactions(id, cursor = cursor).page(retry) { page ->
            PostDetailPage(
                page.items.map {
                    PostDetailEntry(
                        title = "@${it.account.acct}",
                        reaction = it.emoji.let { emoji ->
                            dev.mycroblog.core.model.PostReaction(
                                emoji.name,
                                1,
                                shortcode = emoji.shortcode,
                                domain = emoji.domain,
                                emoji = emoji.emoji?.toModel(),
                            )
                        },
                        profileId = it.account.id.toString(),
                        date = it.createdAt.toEpochMilliseconds(),
                    )
                },
                page.nextCursor,
            )
        }

        PostDetail.QUOTES -> listStatusQuotes(id, cursor = cursor).page(retry) { page ->
            PostDetailPage(
                page.items.map {
                    val warning = (
                        it.filtered.map { filter ->
                            filter.filter.title
                        } + it.spoilerText
                        ).filter(String::isNotBlank)
                    PostDetailEntry(
                        title = "@${it.account.acct}",
                        body = if (warning.isEmpty()) text(it.content) else warning.joinToString(" · "),
                        date = it.createdAt.toEpochMilliseconds(),
                        postId = it.id.toString(),
                        approved = it.quote?.state == QuoteState.ACCEPTED,
                    )
                },
                page.nextCursor,
            )
        }
    }
}

internal fun InteractionPolicy.postRules(): Map<String, PostRule> =
    mapOf("reply" to reply, "announce" to announce, "quote" to quote).mapNotNull { (kind, rule) ->
        val automatic = PostAudience.entries.find { it.name == rule.automatic.name } ?: return@mapNotNull null
        kind to PostRule(automatic, PostAudience.entries.find { it.name == rule.manual?.name })
    }.toMap()

internal fun SocialAction.policyChange(): InteractionPolicyChange {
    val selected = requireNotNull(rule)
    require(selected.manual == null || selected.manual in selected.wider)
    val value = InteractionRule(
        InteractionAudience.valueOf(selected.automatic.name),
        selected.manual?.let { InteractionAudience.valueOf(it.name) },
    )
    return when (text) {
        "reply" -> InteractionPolicyChange(reply = value)
        "announce" -> InteractionPolicyChange(announce = value)
        "quote" -> InteractionPolicyChange(quote = value)
        else -> error("Unknown interaction")
    }
}
