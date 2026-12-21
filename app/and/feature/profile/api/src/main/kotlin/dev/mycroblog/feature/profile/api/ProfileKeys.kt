package dev.mycroblog.feature.profile.api

import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.model.SocialKind
import kotlinx.serialization.Serializable

/** The profile of the signed-in account. */
@Serializable
data object ProfileKey : NavKey

@Serializable
data class AccountProfileKey(val accountId: String) : NavKey

@Serializable
data class ConnectionsKey(val accountId: String, val followers: Boolean) : NavKey

@Serializable
data object ProfileToolsKey : NavKey

@Serializable
data class ProfileFeedKey(val kind: SocialKind, val value: String = "") : NavKey

@Serializable
data object ModerationKey : NavKey
