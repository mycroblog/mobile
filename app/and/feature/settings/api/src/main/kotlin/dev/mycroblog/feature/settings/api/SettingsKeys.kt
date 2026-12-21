package dev.mycroblog.feature.settings.api

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

/** The settings. */
@Serializable
data object SettingsKey : NavKey

@Serializable
data object AppSettingsShortcutKey : NavKey

/** The screen that looks up a server by its address and shows its instance, the first step of adding an account. */
@Serializable
data object ChooseServerKey : NavKey

@Serializable
data class AccountSectionKey(val section: String, val preferenceGroup: String? = null) : NavKey

/** A server-owned preference page on the active profile's back stack. */
@Serializable
data object AccountSettingsKey : NavKey

@Serializable
data class AccountGroupKey(val group: String) : NavKey
