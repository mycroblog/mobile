package dev.mycroblog.feature.profile.api

import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.model.SocialKind
import kotlinx.serialization.Serializable

/** The profile of the signed-in account. */
@Serializable
data object ProfileKey : NavKey

@Serializable
data class AccountProfileKey(val accountId: String, val tag: String? = null) : NavKey

@Serializable
data class ConnectionsKey(val accountId: String, val followers: Boolean) : NavKey

@Serializable
data object ProfileToolsKey : NavKey

@Serializable
data class ProfileFeedKey(
    val kind: SocialKind,
    val value: String = "",
    // The same feed can also be stacked over Profile. These are separate Navigation 3 content keys.
    val topLevel: Boolean = false,
) : NavKey

@Serializable
data object ModerationKey : NavKey
