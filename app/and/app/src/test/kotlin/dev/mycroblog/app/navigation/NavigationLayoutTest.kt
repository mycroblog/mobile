package dev.mycroblog.app.navigation

import androidx.compose.runtime.mutableStateOf
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.model.FundingProgress
import dev.mycroblog.core.model.NavigationOrder
import dev.mycroblog.core.model.PublicTimeline
import dev.mycroblog.core.model.ServerNavigation
import dev.mycroblog.core.model.ShownContext
import dev.mycroblog.core.model.SignedInAccount
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.feature.profile.api.ProfileFeedKey
import dev.mycroblog.feature.settings.api.AppSettingsShortcutKey
import dev.mycroblog.feature.voice.api.VoiceKey
import dev.mycroblog.feature.voice.api.VoiceRoomKey
import java.io.File
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationLayoutTest {
    private val order = Json.decodeFromString<NavigationOrder>(
        File(System.getProperty("mycroblog.navigation"), "order.json").readText(),
    )
    private val server = ServerNavigation(
        order,
        true,
        true,
        true,
        true,
        FundingProgress("2026-11", 74, false, false, null, null, false),
    )
    private val account = SignedInAccount(
        "https://example.social",
        "1",
        "first",
        "First",
        timelines = PublicTimeline.entries,
        navigation = server,
    )

    private fun resolve(order: NavigationOrder? = null) =
        NavigationLayout.resolve(ShownContext.SignedIn(account.copy(navigationOrder = order)), false)

    @Test
    fun theSharedOrderSeparatesCompactOverflowFromTheRailMenu() {
        val layout = resolve()
        assertEquals(order.bar.take(4), layout.compact.map { it.place })
        assertEquals(order.bar.drop(4) + order.menu, layout.overflow.map { it.place })
        assertEquals(order.bar, layout.bar.map { it.place })
        assertEquals(order.menu, layout.menu.map { it.place })
        assertEquals(16, (layout.bar + layout.menu).distinctBy { it.key }.size)
        assertEquals(TopLevelDestination.EVENTS, layout.start)
    }

    @Test
    fun requestsAndAppSettingsReturnToTheInboxWithoutReplacingTheProfileStack() {
        val state = RootNavigationState(
            TopLevelDestination.entries.associateWith { NavBackStack<NavKey>(it.key) },
            NavBackStack<NavKey>(MoreKey),
            mutableStateOf(TopLevelDestination.PROFILE),
            mutableStateOf(false),
            mutableStateOf(null),
            mutableStateOf(true),
            mutableStateOf(resolve()),
        )
        val profileDetail = ProfileFeedKey(SocialKind.FOLLOW_REQUESTS)
        state.navigate(profileDetail)
        state.select(TopLevelDestination.NOTIFICATIONS)
        val requests = ProfileFeedKey(SocialKind.NOTIFICATION_REQUESTS)
        state.openDetail(requests)
        state.navigate(ProfileFeedKey(SocialKind.REQUEST_ITEMS, "id"))
        state.back()
        assertEquals(requests, state.shownStacks.last().last())
        state.back()
        state.navigate(AppSettingsShortcutKey)
        state.back()
        assertEquals(TopLevelDestination.NOTIFICATIONS, state.selected)
        assertEquals(TopLevelDestination.NOTIFICATIONS.key, state.shownStacks.last().single())
        state.select(TopLevelDestination.PROFILE)
        assertEquals(profileDetail, state.shownStacks.last().last())
    }

    @Test
    fun aLaunchOpensTheFirstPlaceUnlessAScreenIsOpen() {
        fun restored(more: Boolean = false) = RootNavigationState(
            TopLevelDestination.entries.associateWith { NavBackStack<NavKey>(it.key) },
            NavBackStack<NavKey>(MoreKey),
            mutableStateOf(TopLevelDestination.HOME),
            mutableStateOf(more),
            mutableStateOf(null),
            mutableStateOf(true),
            mutableStateOf(resolve(NavigationOrder(listOf("local", "home"), listOf("settings")))),
        )
        for (more in listOf(false, true)) {
            val state = restored(more)
            state.launch()
            assertEquals(TopLevelDestination.LOCAL, state.selected)
            assertFalse(state.showingMore)
            assertFalse(state.switched)
        }
        val reading = restored()
        reading.navigate(ProfileFeedKey(SocialKind.FOLLOW_REQUESTS))
        reading.launch()
        assertEquals(TopLevelDestination.HOME, reading.selected)
        assertEquals(2, reading.shownStacks.last().size)
    }

    @Test
    fun movingBetweenDestinationsIsToldFromMovingInOneAndLeavesTheirBarsAsTheyAre() {
        val layout = resolve()
        val state = RootNavigationState(
            TopLevelDestination.entries.associateWith { NavBackStack<NavKey>(it.key) },
            NavBackStack<NavKey>(MoreKey),
            mutableStateOf(layout.compact[0]),
            mutableStateOf(false),
            mutableStateOf(null),
            mutableStateOf(true),
            mutableStateOf(layout),
        )
        state.tap(layout.compact[1])
        assertTrue(state.switched)
        assertNull(state.navigateUp(layout.compact[0].key))
        assertNull(state.navigateUp(layout.compact[1].key))
        val detail = ProfileFeedKey(SocialKind.FOLLOW_REQUESTS)
        state.navigate(detail)
        assertNotNull(state.navigateUp(detail))
        assertFalse(state.switched)
        state.back()
        assertFalse(state.switched)
        state.openMore()
        assertTrue(state.switched)
        state.select(layout.overflow[0])
        assertFalse(state.switched)
        state.back()
        assertTrue(state.showingMore)
        assertFalse(state.switched)
        state.back()
        assertTrue(state.switched)
        state.select(layout.overflow[0])
        assertNotNull(state.navigateUp(layout.overflow[0].key))
        state.select(layout.compact[0])
        assertNotNull(state.navigateUp(layout.overflow[0].key))
    }

    @Test
    fun plansAndTipsDoNotExposeAHiddenSupporterDirectory() {
        val shown = ShownContext.SignedIn(account.copy(navigation = server.copy(supporters = false)))
        val layout = NavigationLayout.resolve(shown, false)
        assertFalse(TopLevelDestination.SUPPORTERS in layout.bar + layout.menu)
    }

    @Test
    fun unavailablePlacesAreSkippedBeforeLimitingAndRetainedInTheSavedOrder() {
        val shown = ShownContext.SignedIn(
            account.copy(
                timelines = emptyList(),
                navigation = server.copy(
                    voice = false,
                    tips = false,
                    plans = false,
                    supporters = false,
                    funding = null,
                ),
            ),
        )
        val layout = NavigationLayout.resolve(shown, false)
        assertEquals(listOf("events", "home", "notifications", "lists"), layout.compact.map { it.place })
        assertEquals(11, layout.bar.size + layout.menu.size)
        assertEquals(order.bar.take(4), NavigationLayout.resolve(shown, true).compact.map { it.place })
        val moved = layout.move(TopLevelDestination.EVENTS, 1)
        assertEquals("home", NavigationLayout.resolve(shown, false, moved).start.place)
        assertEquals(16, (moved.bar + moved.menu).distinct().size)
    }

    @Test
    fun movingAcrossTheDividerWorksInBothDirectionsAndResetUsesTheCurrentServerOrder() {
        val down = resolve().move(TopLevelDestination.FAVOURITES, 1)
        assertEquals(order.bar.dropLast(1), down.bar)
        assertEquals("favourites", down.menu.first())
        assertEquals(order, resolve(down).move(null, 1))
        assertEquals(order, resolve(down).move(TopLevelDestination.FAVOURITES, -1))
        val custom = resolve().move(TopLevelDestination.HOME, -2)
        assertEquals(TopLevelDestination.HOME, resolve(custom).start)
        assertEquals(TopLevelDestination.EVENTS, resolve(null).start)
    }

    @Test
    fun unknownAndRepeatedPlacesDoNotDisplaceKnownOnes() {
        val layout = resolve(NavigationOrder(listOf("unknown", "search", "search"), listOf("search")))
        assertEquals(listOf(TopLevelDestination.SEARCH), layout.bar)
        assertEquals(15, layout.menu.size)
    }

    @Test
    fun switchingPreservesTheStackAndOnlyReselectingItsRootRequestsTheTop() = runBlocking {
        val layout = resolve()
        val state = RootNavigationState(
            TopLevelDestination.entries.associateWith { NavBackStack<NavKey>(it.key) },
            NavBackStack<NavKey>(MoreKey),
            mutableStateOf(TopLevelDestination.HOME),
            mutableStateOf(false),
            mutableStateOf(null),
            mutableStateOf(true),
            mutableStateOf(layout),
        )
        val event = async(start = CoroutineStart.UNDISPATCHED) { state.reselections.first() }
        state.navigate(NavigationEditorKey)
        state.tap(TopLevelDestination.NOTIFICATIONS)
        state.tap(TopLevelDestination.HOME)
        assertEquals(NavigationEditorKey, state.shownStacks.last().last())
        state.tap(TopLevelDestination.HOME)
        assertEquals(1, state.shownStacks.last().size)
        kotlinx.coroutines.yield()
        assertFalse(event.isCompleted)
        state.tap(TopLevelDestination.HOME)
        withTimeout(1000) { event.await() }
    }

    @Test
    fun stacksSurviveMovingAnOpenDestinationIntoAndOutOfMoreAndSwitchingWidths() {
        val layout = mutableStateOf(resolve())
        val compact = mutableStateOf(true)
        val state = RootNavigationState(
            TopLevelDestination.entries.associateWith { NavBackStack<NavKey>(it.key) },
            NavBackStack<NavKey>(MoreKey),
            mutableStateOf(layout.value.start),
            mutableStateOf(false),
            mutableStateOf(null),
            compact,
            layout,
        )
        state.select(TopLevelDestination.SETTINGS)
        state.navigate(NavigationEditorKey)
        assertTrue(state.moreSelected)
        layout.value = resolve(layout.value.move(TopLevelDestination.SETTINGS, -1))
        compact.value = false
        state.reconcile()
        assertFalse(state.moreSelected)
        assertEquals(NavigationEditorKey, state.shownStacks.last().last())
        compact.value = true
        state.reconcile()
        assertTrue(state.moreSelected)
        state.back()
        state.back()
        assertTrue(state.showingMore)
        state.back()
        assertEquals(TopLevelDestination.EVENTS, state.selected)

        layout.value = resolve(NavigationOrder(emptyList(), order.bar + order.menu))
        state.reconcile()
        assertTrue(state.items.isEmpty())
        assertEquals(16, state.moreItems.size)
        state.showVoice("room")
        state.showVoice("room")
        assertEquals(TopLevelDestination.VOICE, state.selected)
        assertEquals(listOf(VoiceKey, VoiceRoomKey("room")), state.shownStacks.last().toList())
        state.back()
        assertEquals(listOf(VoiceKey), state.shownStacks.last().toList())
        state.back()
        assertEquals(listOf(state.moreStack), state.shownStacks)
        state.showNotifications()
        assertEquals(TopLevelDestination.NOTIFICATIONS, state.selected)
        state.back()
        compact.value = false
        layout.value = resolve(NavigationOrder(order.bar + order.menu, emptyList()))
        state.reconcile()
        assertFalse(state.showingMore)
        assertFalse(state.moreSelected)
        assertTrue(state.moreItems.isEmpty())
        assertEquals(16, state.items.size)
        state.showVoice()
        layout.value =
            NavigationLayout.resolve(
                ShownContext.SignedIn(account.copy(navigation = server.copy(voice = false))),
                false,
            )
        state.reconcile()
        assertEquals(TopLevelDestination.EVENTS, state.selected)
    }
}
