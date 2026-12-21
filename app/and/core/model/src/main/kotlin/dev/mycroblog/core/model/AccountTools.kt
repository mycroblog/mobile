package dev.mycroblog.core.model

enum class AccountSection {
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

data class AccountPage(val items: List<AccountItem>, val cursor: String? = null)

interface AccountTools {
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
