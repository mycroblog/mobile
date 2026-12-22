package dev.mycroblog.feature.notifications.api

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

/** The notifications. */
@Serializable
data object NotificationsKey : NavKey

/** One notification that has no other place to open. */
@Serializable
data class NotificationNoticeKey(val id: String) : NavKey
