package dev.mycroblog.app.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.rememberNavBackStack
import dev.mycroblog.feature.settings.api.ChooseServerKey
import dev.mycroblog.feature.voice.api.VoiceRoomKey

/** Every destination has one saved stack, independent of where it appears in the current layout. */
class RootNavigationState(
    /** The back stack of each top-level destination, whose root is the destination's key. */
    val stacks: Map<TopLevelDestination, NavBackStack<NavKey>>,
    /** The back stack of the "More" list. */
    val moreStack: NavBackStack<NavKey>,
    selected: MutableState<TopLevelDestination>,
    showingMore: MutableState<Boolean>,
    moreDestination: MutableState<TopLevelDestination?>,
    barLayout: State<Boolean>,
    layout: State<NavigationLayout>,
) {
    /** The top-level destination shown, or the one under the "More" list when [showingMore]. */
    var selected by selected
        private set

    /** Whether the "More" list is shown. */
    var showingMore by showingMore
        private set

    /** The destination the "More" item reopens, or null for the list: the one it showed last over the list. */
    var moreDestination by moreDestination
        private set

    /** Whether the navigation is the bar (compact width) rather than the rail (ADR-0010 §4). */
    val barLayout by barLayout

    val layout by layout

    val items: List<TopLevelDestination>
        get() = if (barLayout) layout.compact else layout.bar

    val moreItems: List<TopLevelDestination>
        get() = if (barLayout) layout.overflow else layout.menu

    val moreSelected: Boolean
        get() = showingMore || selected in moreItems

    /** With an empty bar the list itself is the back root, so returning from its first item cannot loop. */
    val shownStacks: List<NavBackStack<NavKey>>
        get() = buildList {
            val first = items.firstOrNull()
            if (first != null) add(stacks.getValue(first))
            if (moreSelected) add(moreStack)
            if (!showingMore && selected != first) add(stacks.getValue(selected))
        }

    /**
     * Whether the last move was to another destination of the navigation, rather than deeper into the one shown or back
     * in it. The "More" list and what it opens are one destination.
     */
    var switched by mutableStateOf(false)
        private set

    val reselections = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    fun tap(destination: TopLevelDestination) {
        if (showingMore || selected != destination) {
            select(destination)
            return
        }
        val stack = stacks.getValue(destination)
        if (stack.size == 1) {
            reselections.tryEmit(Unit)
        } else {
            switched = false
            while (stack.size > 1) stack.removeAt(stack.lastIndex)
        }
    }

    fun select(destination: TopLevelDestination) {
        switched = (showingMore || selected != destination) && !(moreSelected && destination in moreItems)
        selected = destination
        showingMore = false
        if (destination in moreItems) moreDestination = destination
    }

    /** The "More" item: back to what it showed last, or to the list when it is already selected. */
    fun openMore() {
        if (moreItems.isEmpty()) return
        val destination = moreDestination?.takeIf { it in moreItems }
        if (moreSelected || destination == null) showMoreList() else select(destination)
    }

    /** Shows the "More" list, which the "More" item then reopens until a destination is opened from it. */
    private fun showMoreList() {
        switched = !moreSelected
        showingMore = true
        moreDestination = null
    }

    /**
     * What the Up button of the screen of [key] does, or null when it has none: a screen above the root of its
     * destination goes back, and so does the root of a destination opened from the "More" list. The answer does not
     * depend on what is selected, since a screen asks again while it leaves for another destination.
     */
    fun navigateUp(key: NavKey): (() -> Unit)? {
        val root = TopLevelDestination.entries.firstOrNull { it.key == key }
        val hasUp = key != MoreKey && (root == null || root in moreItems)
        return if (hasUp) ::back else null
    }

    /** Opens [key] over the screen shown, on the back stack of the selected destination. */
    fun navigate(key: NavKey) {
        switched = false
        showingMore = false
        stacks.getValue(selected).add(key)
    }

    /**
     * Opens [key] over the root of the selected destination, such as a post's thread over a timeline: in place of what
     * is over the root already, so that two quick taps in the list open one screen, and back returns to the list.
     */
    fun openDetail(key: NavKey) {
        switched = false
        showingMore = false
        val stack = stacks.getValue(selected)
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
        stack.add(key)
    }

    /** Shows the top-level destination whose root is [key]; any other key opens over the screen shown. */
    fun selectKey(key: NavKey) {
        TopLevelDestination.entries.firstOrNull { it.key == key }?.let(::select) ?: navigate(key)
    }

    /** Returns to the lobby, or to [room] over it, keeping the other destinations in place. */
    fun showVoice(room: String? = null) {
        val destination = TopLevelDestination.VOICE
        select(destination)
        val stack = stacks.getValue(destination)
        val key = room?.let(::VoiceRoomKey)
        if (key != null && stack.last() == key) return
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
        if (key != null) stack.add(key)
    }

    /** Back from a push detail returns to this account's list. Leave every other tab alone. */
    fun showNotifications() {
        select(TopLevelDestination.NOTIFICATIONS)
        val stack = stacks.getValue(selected)
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
    }

    /**
     * Opens the first destination when the app starts, unless a screen that was open over another one is restored, which
     * the reader returns to.
     */
    fun launch() {
        if (showingMore || stacks.getValue(selected).size == 1) select(layout.start)
        switched = false
    }

    /** Opens the first available destination after choosing a server or signing in. */
    fun showStart() {
        val stack = stacks.getValue(selected)
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
        stacks.getValue(layout.start).let { home -> while (home.size > 1) home.removeAt(home.lastIndex) }
        select(layout.start)
    }

    /**
     * Closes the server screen and what was opened over it, on every back stack, as after a sign-in started from it
     * finished: each stack is left as it was before the server screen opened, such as the settings.
     */
    fun closeServerChoice() {
        (stacks.values + listOf(moreStack)).forEach { stack ->
            val at = stack.indexOf(ChooseServerKey)
            if (at > 0) while (stack.size > at) stack.removeAt(stack.lastIndex)
        }
    }

    fun reconcile() {
        if (selected !in layout.visible) {
            val list = showingMore
            select(layout.start)
            showingMore = list
        }
        if (moreItems.isEmpty()) showingMore = false
        if (moreDestination !in moreItems) moreDestination = null
        if (!showingMore && selected in moreItems) moreDestination = selected
    }

    /** One step back, as the back gesture or button asks. */
    fun back() {
        switched = false
        val stack = stacks.getValue(selected)
        when {
            !showingMore && stack.size > 1 -> stack.removeAt(stack.lastIndex)
            !showingMore && selected in moreItems -> showMoreList()
            items.isNotEmpty() -> select(layout.start)
        }
    }
}

/**
 * The root's navigation state, saved across configuration changes and process death as keys, for the navigation bar's
 * layout when [barLayout] and the rail's otherwise, using the resolved [layout]. The app starts with it when
 * [launching] says so, which is asked once.
 */
@Composable
fun rememberRootNavigationState(
    barLayout: Boolean,
    layout: NavigationLayout,
    launching: () -> Boolean,
): RootNavigationState {
    val stacks = TopLevelDestination.entries.associateWith { rememberNavBackStack(it.key) }
    val moreStack = rememberNavBackStack(MoreKey)
    val selected = rememberSaveable { mutableStateOf(layout.start) }
    val showingMore = rememberSaveable { mutableStateOf(false) }
    val moreDestination = rememberSaveable { mutableStateOf<TopLevelDestination?>(null) }
    val bar = rememberUpdatedState(barLayout)
    val layoutState = rememberUpdatedState(layout)
    return remember {
        RootNavigationState(stacks, moreStack, selected, showingMore, moreDestination, bar, layoutState)
            .apply { if (launching()) launch() }
    }
}
