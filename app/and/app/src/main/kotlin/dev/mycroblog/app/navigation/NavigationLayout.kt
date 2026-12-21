package dev.mycroblog.app.navigation

import dev.mycroblog.core.model.NavigationOrder
import dev.mycroblog.core.model.PublicTimeline
import dev.mycroblog.core.model.ShownContext
import dev.mycroblog.core.model.navigation

/** The divider is one moveable row. Hidden places stay in the stored order and never consume a slot. */
class NavigationLayout private constructor(
    private val rows: List<TopLevelDestination?>,
    private val hidden: Set<TopLevelDestination>,
) {
    val visible = rows.filterNot { it in hidden }
    val bar = visible.takeWhile { it != null }.filterNotNull()
    val menu = visible.drop(bar.size + 1).filterNotNull()
    val start = bar.firstOrNull() ?: menu.first()
    val compact = bar.take(BAR_DESTINATIONS)
    val overflow = bar.drop(BAR_DESTINATIONS) + menu

    fun order() = move(null, 0)

    fun move(row: TopLevelDestination?, offset: Int): NavigationOrder {
        val index = visible.indexOf(row)
        val destination = (index + offset).coerceIn(visible.indices)
        val reordered = rows.toMutableList()
        if (index >= 0 && destination != index) {
            val target = rows.indexOf(visible[destination])
            reordered.remove(row)
            reordered.add(target, row)
        }
        val divider = reordered.indexOf(null)
        return NavigationOrder(
            reordered.take(divider).mapNotNull { it?.place },
            reordered.drop(divider + 1).mapNotNull { it?.place },
        )
    }

    companion object {
        const val BAR_DESTINATIONS = 4

        private val places = TopLevelDestination.entries.associateBy { it.place }
        private val fallback = NavigationOrder(
            listOf("home", "local", "federated", "notifications", "search", "direct_messages"),
            listOf("profile", "bookmarks", "settings"),
        )

        fun resolve(
            shown: ShownContext,
            inCall: Boolean,
            override: NavigationOrder? = (shown as? ShownContext.SignedIn)?.account?.navigationOrder,
        ): NavigationLayout {
            val server = shown.navigation
            val order = override ?: server?.order ?: fallback
            val remaining = places.toMutableMap()
            val rows = buildList {
                addAll(order.bar.mapNotNull(remaining::remove))
                add(null)
                addAll(order.menu.mapNotNull(remaining::remove))
                addAll(remaining.values)
            }
            val hidden = buildSet {
                if (shown !is ShownContext.SignedIn) add(TopLevelDestination.SETTINGS)
                if (PublicTimeline.LOCAL !in shown.timelines) add(TopLevelDestination.LOCAL)
                if (PublicTimeline.FEDERATED !in shown.timelines) add(TopLevelDestination.FEDERATED)
                if (server?.voice != true && !inCall) add(TopLevelDestination.VOICE)
                if (server?.funding == null) add(TopLevelDestination.FUNDING)
                if (server?.supporters != true) {
                    add(TopLevelDestination.SUPPORTERS)
                }
            }
            return NavigationLayout(rows, hidden)
        }
    }
}
