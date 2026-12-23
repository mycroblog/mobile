package dev.mycroblog.feature.settings.api

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

/** The settings. */
@Serializable
data object SettingsKey : NavKey

@Serializable
data object AppSettingsShortcutKey : NavKey

/** The version of the app, its policies and where to write to. */
@Serializable
data object AboutAppKey : NavKey

/** The screen that looks up a server by its address and shows its instance, the first step of adding an account. */
@Serializable
data object ChooseServerKey : NavKey

/** The sections of an account's settings on its server that have a screen of their own. */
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
    EMOJIS,
    EMOJI_REQUESTS,
    DIRECTORY,
    SUPPORTERS,
    MEMBERSHIP,
    LISTING,
    ABOUT,
    RESTRICTIONS,
}

/**
 * The screen of an [AccountSection], by its name: a restored stack can hold one of another version of the app.
 * [preferenceGroup] is the part of [AccountSection.PUBLISHING] to show.
 */
@Serializable
data class AccountSectionKey(val section: String, val preferenceGroup: String? = null) : NavKey

/** A server-owned preference page on the active profile's back stack. */
@Serializable
data object AccountSettingsKey : NavKey

@Serializable
data class AccountGroupKey(val group: String) : NavKey
