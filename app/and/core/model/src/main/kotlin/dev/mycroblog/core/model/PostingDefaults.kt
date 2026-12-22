package dev.mycroblog.core.model

import kotlinx.serialization.Serializable

/** The last defaults and limits observed for this account, usable when opening a draft offline. */
@Serializable
data class PostingDefaults(
    val visibility: PostVisibility = PostVisibility.PRIVATE,
    val language: String = "",
    val policy: DraftPolicy? = null,
    val audiences: List<PostVisibility> = PostVisibility.entries,
    val requireDescriptions: Boolean = false,
    val maxCharacters: Int? = null,
    val canWriteArticle: Boolean = true,
    val zone: String? = null,
    val minMinutes: Int = 0,
    val maxDays: Int? = null,
) {
    fun canSchedule(time: Long, now: Long): Boolean = time > now && time - now >= minMinutes * 60_000L &&
        (maxDays == null || time - now <= maxDays * 86_400_000L)

    fun remaining(draft: PostDraft): Int? = if (draft.article == null) {
        maxCharacters?.minus(
            draft.text.codePointCount(0, draft.text.length) +
                draft.spoilerText.codePointCount(0, draft.spoilerText.length),
        )
    } else {
        null
    }

    fun requiresAlt(draft: PostDraft) = requireDescriptions && draft.media.any { it.description.isBlank() }
}

data class PickerEmoji(
    val code: String,
    val image: String,
    val category: String?,
    val aliases: List<String>,
    val staticImage: String = image,
) {
    fun custom(): CustomEmoji? {
        if (image.isEmpty() || !code.startsWith(':') || !code.endsWith(':') || code.length < 3) return null
        return CustomEmoji(code.removeSurrounding(":"), image, staticImage)
    }
}

interface ComposerSource {
    /** The defaults observed last, without a request. Their language is that of a new post, never empty. */
    suspend fun cached(reader: ReaderContext): PostingDefaults

    suspend fun defaults(reader: ReaderContext): PostingDefaults
    suspend fun emoji(reader: ReaderContext): List<PickerEmoji>
    suspend fun target(reader: ReaderContext, id: String?, uri: String?): TimelinePost?
    suspend fun redraft(reader: ReaderContext, id: String): Pair<String?, PostDraft>
}
