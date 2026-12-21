package dev.mycroblog.feature.notifications.api

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

/** The notifications. */
@Serializable
data object NotificationsKey : NavKey

/** Only the account ID travels in navigation state. The surrounding stack belongs to the reader. */
@Serializable
data class NotificationAccountKey(val accountId: String) : NavKey

@Serializable
data class NotificationNoticeKey(val id: String) : NavKey
