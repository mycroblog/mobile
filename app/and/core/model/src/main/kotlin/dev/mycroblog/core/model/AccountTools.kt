package dev.mycroblog.core.model

import kotlinx.serialization.Serializable

enum class AccountSection {
    RETENTION,
    PUBLISHING,
    DELIVERY,
    REQUESTS,
    TAGS,
    BADGES,
    SUBSCRIPTIONS,
    DOMAINS,
    ALIASES,
    SESSIONS,
    APPS,
    INVITES,
    EMOJIS,
    EMOJI_REQUESTS,
    DIRECTORY,
    TIPS,
    PLANS,
    SUPPORTERS,
    MEMBERSHIP,
    LISTING,
    ABOUT,
    FINANCE,
    COSTS,
    INCOME,
    RATES,
    RESTRICTIONS,
}

enum class AccountButton {
    REVOKE,
    UNMUTE,
    REMOVE,
    UNSUBSCRIBE,
    DISPLAY,
    HIDE,
    WITHDRAW,
    DELETE,
    MUTE,
    ALIAS,
    CREATE,
    REQUEST_EMOJI,
    REPLACE_IMAGE,
    EDIT,
    ENABLE,
    DISABLE,
    CHOOSE,
}

data class AccountItem(
    val title: String,
    val detail: String = "",
    val target: String = "",
    val buttons: List<AccountButton> = emptyList(),
    val choices: List<String> = emptyList(),
)

@Serializable
data class DisplayOptions(
    val language: String? = null,
    val zone: String? = null,
    val autoInsert: Boolean = true,
    val smallCards: Boolean = false,
    val languages: List<String> = emptyList(),
) {
    fun accepts(language: String?) = language.isNullOrEmpty() || language == "und" || languages.isEmpty() ||
        languages.any { it.equals(language, true) }
}

data class AccountPage(
    val items: List<AccountItem>,
    val cursor: String? = null,
    val options: DisplayOptions? = null,
    val about: ServerProfile? = null,
)

data class EmojiSubmission(val shortcode: String, val replacing: String? = null) {
    val valid: Boolean get() = replacing != null || shortcode.matches(Regex("[A-Za-z0-9_]{2,30}"))
}

interface AccountTools {
    suspend fun submitEmoji(context: ReaderContext, request: EmojiSubmission, data: ByteArray, mime: String)
    suspend fun page(context: ReaderContext, section: AccountSection, cursor: String? = null): AccountPage
    suspend fun apply(
        context: ReaderContext,
        section: AccountSection,
        target: String,
        action: AccountButton,
        input: String = "",
    )
}

/** The server may restrict a section to its own clients, a role or an enabled service. */
class AccountToolUnavailable(val status: Int) : Exception()
