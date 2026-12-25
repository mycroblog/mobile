import Domain
import Foundation
import Testing

@testable import Features

@MainActor
struct RootNavigationTests {
    let compact = NavigationLayout(bar: [.home, .notifications], menu: [.profile, .bookmarks, .settings])
    let wide = NavigationLayout(bar: [.home, .notifications, .bookmarks], menu: [.profile, .settings])

    @Test func composerTracksTheVisibleReaderAndNeverLeavesAnEmptyBar() {
        let account = SignedInAccount(
            origin: URL(string: "https://one.example")!, accountID: "1", username: "alice", displayName: "Alice")
        let context = account.context
        var navigation = RootNavigation()
        func visible(_ context: ReaderContext, stack: PostNavigation? = PostNavigation()) -> Bool {
            navigation.composerContext(context) { _, _ in stack } != nil
        }
        #expect(visible(context))
        #expect(!visible(ReaderContext(origin: context.origin)))
        #expect(!visible(context, stack: nil))
        let thread = PostNavigation(selection: "post")
        #expect(!visible(context, stack: thread))
        for destination in [TopLevelDestination.profile, .directMessages, .settings, .bookmarks, .favourites, .voice] {
            navigation.openMenu(destination)
            #expect(!visible(context))
        }
        navigation.openMenu(nil)
        #expect(!visible(context))
        navigation.openMenu(.localTimeline)
        #expect(visible(context))
    }

    @Test func theCallBarShowsWhereverTheCallIsNotOnTheScreen() throws {
        let origin = try #require(URL(string: "https://one.example"))
        let caller = ReaderContext(origin: origin, accountID: "1")
        let other = ReaderContext(origin: origin, accountID: "2")
        #expect(!CallBar.isNeeded(for: nil, in: caller, at: .destination(.home)))
        #expect(!CallBar.isNeeded(for: caller, in: caller, at: .destination(.voice)))
        #expect(CallBar.isNeeded(for: caller, in: caller, at: .destination(.home)))
        #expect(CallBar.isNeeded(for: caller, in: caller, at: .overflowList))
        #expect(CallBar.isNeeded(for: caller, in: other, at: .destination(.voice)))
        #expect(CallBar.isNeeded(for: caller, in: nil, at: .destination(.home)))
        // Over the room itself there is nothing to return to.
        #expect(!CallBar.isNeeded(for: caller, room: "r", in: caller, at: .destination(.home), over: .voice("r")))
        #expect(CallBar.isNeeded(for: caller, room: "r", in: caller, at: .destination(.home), over: .voice("q")))
        #expect(CallBar.isNeeded(for: caller, room: "r", in: other, at: .destination(.home), over: .voice("r")))
    }

    @Test func onlyTheActiveDirectTabRequestsScrollingToTheTop() {
        var navigation = RootNavigation(selection: .destination(.home))
        #expect(navigation.reselectedDestination(.destination(.home), in: compact) == .home)
        #expect(navigation.reselectedDestination(.destination(.notifications), in: compact) == nil)
        navigation.openMenu(.bookmarks)
        #expect(navigation.reselectedDestination(.overflowList, in: compact) == nil)
        #expect(navigation.reselectedDestination(.destination(.bookmarks), in: compact) == nil)
        #expect(navigation.reselectedDestination(.destination(.bookmarks), in: wide) == .bookmarks)
    }

    @Test func accountChoicesUseTheWholeContextAndRecheckCurrentCredentials() {
        let first = SignedInAccount(
            origin: URL(string: "https://one.example")!, accountID: "1", username: "alice", displayName: "Alice")
        var second = first
        second.origin = URL(string: "https://one.example:8443")!
        let choice = AccountChoice.show(second.context)
        let guest = ReaderContext(origin: second.origin)
        #expect(first.id != second.id)
        #expect(choice.resolve(accounts: [first, second], guest: guest) == .show(second.id))
        #expect(choice.resolve(accounts: [first], guest: guest) == nil)
        second.needsSignIn = true
        #expect(choice.resolve(accounts: [first, second], guest: guest) == .signIn(second.origin))
        #expect(
            AccountChoice.show(guest).resolve(accounts: [first, second], guest: guest)
                == .show(ReaderSession.readerSelection))
        #expect(
            AccountChoice.show(guest).resolve(accounts: [first, second], guest: ReaderContext(origin: first.origin))
                == nil)
        #expect(AccountChoice.addHere(first.context).resolve(accounts: [first], guest: guest) == .signIn(first.origin))
        #expect(AccountChoice.addHere(first.context).resolve(accounts: [], guest: guest) == nil)
    }

    @Test func theOverflowTabKeepsItsDestinationAcrossTabSwitches() {
        var navigation = RootNavigation()
        navigation.select(tab: .overflowList, in: compact)
        navigation.openMenu(.profile)
        navigation.select(tab: .destination(.home), in: compact)
        #expect(navigation.tab(in: compact) == .destination(.home))
        #expect(navigation.overflowDestination == .profile)
        navigation.select(tab: .overflowList, in: compact)
        #expect(navigation.tab(in: compact) == .overflowList)
        #expect(navigation.selection == .destination(.profile))
        #expect(navigation.overflowDestination == .profile)
    }

    @Test func goingBackInTheOverflowTabReturnsToTheList() {
        var navigation = RootNavigation()
        navigation.openMenu(.settings)
        navigation.openMenu(nil)
        navigation.select(tab: .destination(.notifications), in: compact)
        navigation.select(tab: .overflowList, in: compact)
        #expect(navigation.selection == .overflowList)
        #expect(navigation.overflowDestination == nil)
    }

    @Test func anOverflowDestinationSelectedInTheSidebarOpensInTheOverflowTab() {
        var navigation = RootNavigation()
        navigation.select(tab: .destination(.bookmarks), in: wide)
        #expect(navigation.tab(in: wide) == .destination(.bookmarks))
        #expect(navigation.tab(in: compact) == .overflowList)
        #expect(navigation.resolved(in: compact).overflowDestination == .bookmarks)
        #expect(navigation.resolved(in: compact).resolved(in: wide) == navigation)
    }

    @Test func theSceneRestoresBothTheSelectionAndTheOverflowDestination() {
        var navigation = RootNavigation()
        navigation.openMenu(.profile)
        navigation.select(tab: .destination(.home), in: compact)
        #expect(RootNavigation(rawValue: navigation.rawValue) == navigation)
        #expect(RootNavigation(rawValue: "home ") == RootNavigation())
        #expect(RootNavigation(rawValue: "nowhere ") == nil)
    }

    @Test func aReaderInMoreRetainsSelectionWhenTabsMove() {
        var first = RootNavigation()
        var second = RootNavigation()
        first.select(tab: .destination(.notifications), in: compact)
        second.select(tab: .destination(.home), in: compact)
        let changed = NavigationLayout(bar: [.profile], menu: [.notifications, .home])
        #expect(first.resolved(in: changed).overflowDestination == .notifications)
        #expect(second.resolved(in: changed).overflowDestination == .home)
        #expect(first.resolved(in: changed).resolved(in: compact).selection == .destination(.notifications))
    }

    @Test func theServerOrderIsFilteredBeforeApplyingTheCompactLimit() throws {
        let file = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
            .appendingPathComponent("../../../../../../shared/fixtures/navigation/order.json")
        let example = try JSONDecoder().decode([String: [String]].self, from: Data(contentsOf: file))
        let bar = try #require(example["bar"])
        let menu = try #require(example["menu"])
        func layout(voice: Bool = true, compact: Bool = true, active: Bool = false) -> NavigationLayout {
            let server = ServerNavigation(bar: bar, menu: menu, voiceEnabled: voice, supporters: .signedIn)
            return NavigationOrder(server: server).layout(
                compact: compact, offered: [.local, .federated], metadata: server, signedIn: true, activeVoice: active)
        }
        #expect(layout().bar == [.events, .voice, .home, .notifications])
        #expect(layout().menu.prefix(2) == [.lists, .favourites])
        #expect(layout(voice: false).bar == [.events, .home, .notifications, .lists])
        #expect(layout(voice: false, active: true).bar == layout().bar)
        #expect(layout(compact: false).bar == [.events, .voice, .home, .notifications, .lists, .favourites])
        #expect(layout(compact: false).menu.first == .settings)
        let pinned = ServerNavigation(bar: ["settings"], menu: [], voiceEnabled: false, supporters: .off)
        let custom = NavigationOrder(server: pinned).layout(
            compact: true, offered: [], metadata: pinned, signedIn: true)
        #expect(custom.bar.first == .settings)
        #expect(!layout().contains(.funding))
        #expect(layout().contains(.supporters))
    }

    @Test func theMenuCanHoldEveryDestinationAndMissingPlacesFollowTheServerOrder() {
        let server = ServerNavigation(
            bar: [], menu: ["events", "future", "events", "home", "local"], voiceEnabled: false, supporters: .off)
        var order = NavigationOrder(server: server)
        #expect(order.rows.count == 16)
        let layout = order.layout(compact: true, offered: [], metadata: server, signedIn: false)
        #expect(layout.bar.isEmpty)
        #expect(layout.first == .events)
        #expect(!layout.contains(.settings))
        #expect(layout.firstTab == .overflowList)
        #expect(!layout.contains(.localTimeline))
        #expect(!layout.contains(.supporters))
        order.move(.divider, by: 1)
        #expect(order.layout(compact: true, offered: [], metadata: server, signedIn: false).bar == [.events])
    }

    @Test func aLaunchOpensTheFirstPlaceUnlessAScreenIsOpen() {
        let layout = NavigationLayout(bar: [.localTimeline, .home], menu: [.settings, .events])
        let home = RootNavigation(selection: .destination(.home), overflowDestination: .events)
        let launched = home.launched(in: layout, hasOpenScreen: false)
        #expect(launched.selection == .destination(.localTimeline))
        #expect(launched.overflowDestination == .events)
        #expect(home.launched(in: layout, hasOpenScreen: true) == home)
        #expect(
            RootNavigation(selection: .overflowList).launched(in: layout, hasOpenScreen: false).selection
                == .destination(.localTimeline))
        let allInMenu = NavigationLayout(bar: [], menu: [.localTimeline, .home])
        #expect(home.launched(in: allInMenu, hasOpenScreen: false).overflowDestination == .localTimeline)
    }

    @Test func theLastReaderCanBeMovedIntoMoreOrHiddenWhileOpen() {
        let allInMore = NavigationLayout(bar: [], menu: [.localTimeline, .notifications, .settings])
        var window = RootNavigation(selection: .destination(.localTimeline)).resolved(in: allInMore)
        #expect(window.tab(in: allInMore) == .overflowList)
        #expect(window.overflowDestination == .localTimeline)
        window.openMenu(nil)
        #expect(window.selection == .overflowList)
        window.select(tab: .destination(.notifications), in: allInMore)
        #expect(window.overflowDestination == .notifications)
        let noMore = NavigationLayout(bar: [.settings, .notifications], menu: [])
        window = window.resolved(in: noMore)
        #expect(window.overflowDestination == nil)
        #expect(window.tab(in: noMore) == .destination(.notifications))
        window.openMenu(.localTimeline)
        #expect(window.resolved(in: noMore).selection == .destination(.settings))
        window.openMenu(nil)
        #expect(window.resolved(in: noMore).selection == .destination(.settings))
    }

    @Test func supporterDirectoryRespectsAudienceWithoutOfferingPlansOrTips() {
        let server = ServerNavigation(
            bar: ["supporters"], menu: [], voiceEnabled: false, supporters: .signedIn,
            plansEnabled: true, tipsEnabled: true)
        #expect(!server.offersSupporters(signedIn: false))
        #expect(server.offersSupporters(signedIn: true))
    }

    @Test func theFundingIsNoDestinationEvenWhereTheServerOrTheReaderPutsIt() {
        let server = ServerNavigation(
            bar: ["funding", "home"], menu: [], voiceEnabled: false, supporters: .off,
            funding: FundingProgress(
                month: "2026-12", percent: 40, covered: false, estimated: true, income: nil, target: nil))
        for order in [NavigationOrder(server: server), NavigationOrder(rows: [.place(.funding), .place(.home)])] {
            #expect(!order.rows.contains(.place(.funding)))
            let layout = order.layout(compact: true, offered: [], metadata: server, signedIn: true)
            #expect(layout.first == .home)
        }
    }

    @Test func localOverridesAreIsolatedByAccountAndServerAndResetToTheCurrentDefault() throws {
        let suite = UUID().uuidString
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let first = ReaderContext(origin: URL(string: "https://one.example")!, accountID: "one")
        let second = ReaderContext(origin: first.origin, accountID: "two")
        let other = ReaderContext(origin: URL(string: "https://two.example")!, accountID: "one")
        let server = ServerNavigation(bar: ["home"], menu: ["search"], voiceEnabled: true, supporters: .off)
        let preferences = NavigationPreferences(defaults: defaults)
        var order = preferences.order(in: first, server: server)
        order.move(.place(.search), by: -2)
        preferences.save(order, in: first)
        let restored = NavigationPreferences(defaults: defaults)
        #expect(restored.order(in: first, server: server) == order)
        #expect(restored.order(in: second, server: server).rows.first == .place(.home))
        #expect(restored.order(in: other, server: server).rows.first == .place(.home))
        restored.save(nil, in: first)
        let changed = ServerNavigation(bar: ["settings"], menu: [], voiceEnabled: true, supporters: .off)
        #expect(restored.order(in: first, server: changed).rows.first == .place(.settings))
        #expect(!restored.customized(first))
    }
}
