package dev.mycroblog.feature.notifications.impl

import androidx.compose.runtime.Immutable
import dev.mycroblog.core.model.NotificationItem

/** Notifications shown as one. Its [key] stays the same when others join it. */
@Immutable
internal data class NotificationGroup(val key: String, val items: List<NotificationItem>) {
    val latest = items.first()
    val read = items.all { it.read }
    val otherActors = (items.mapNotNull { it.account?.id }.distinct().size - 1).coerceAtLeast(0)
}

/** Whether it speaks to the reader. */
internal val NotificationItem.isMention get() = type == "mention" || type == "quote" || type == "status"

internal fun groupNotifications(rows: List<NotificationItem>, mentions: Boolean): List<NotificationGroup> =
    rows.asSequence()
        .filter { !mentions || it.isMention }
        .groupBy {
            val post = it.post?.post
            if (post != null && post.filterLabel == null && (it.type == "favourite" || it.type == "boost")) {
                "${it.type}:${post.id}"
            } else {
                it.id
            }
        }.map { (key, items) -> NotificationGroup(key, items) }
