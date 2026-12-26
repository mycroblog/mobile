import AppData
import Domain
import Foundation
import OSLog
import SwiftUI
import Testing
import UIKit

@testable import Features

/// SwiftUI drops the third update of a view in one frame and logs a fault. What it drops is lost: the path of a
/// navigation stack, or the last geometry of a list (#200, #201).
@MainActor
@Suite(.serialized)
struct UpdateFaultTests {
    /// Shows `view` in a window of the app while `act` runs, and returns the faults of repeated updates.
    static func faults(showing view: some View, act: () async throws -> Void = {}) async throws -> [String] {
        let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        let start = Date.now
        window.rootViewController = UIHostingController(rootView: view)
        window.makeKeyAndVisible()
        defer { window.isHidden = true }
        try await Task.sleep(for: .seconds(1))
        try await act()
        try await Task.sleep(for: .seconds(1))
        let store = try OSLogStore(scope: .currentProcessIdentifier)
        return try store.getEntries(
            at: store.position(date: start), matching: NSPredicate(format: "subsystem == 'com.apple.SwiftUI'")
        )
        .filter { $0.date >= start && $0.composedMessage.contains("multiple times per frame") }
        .map(\.composedMessage)
    }

    /// Without this one, a change of what SwiftUI logs would let the others pass.
    @Test func aViewThatUpdatesItselfRepeatedlyIsFound() async throws {
        #expect(try await !Self.faults(showing: Repeating()).isEmpty)
    }

    /// The scene writes what it shows in several places when the account changes, and each makes the root again.
    @Test func changingTheAccountUpdatesEachStackOnce() async throws {
        let accounts = try OrderedAccounts()
        let session = ReaderSession(
            instanceLookup: StubLookup(answers: []), sync: nil,
            serverStore: ChosenServerStore(suiteName: DefaultsSuite().name), accountManager: accounts)

        let faults = try await Self.faults(showing: RemadeRoot(session: session)) {
            for name in ["mina", "yuki"] {
                accounts.putFirst(name)
                #expect(await eventually { session.shownContext(saved: "")?.accountID == name })
                try await Task.sleep(for: .seconds(1))
            }
        }

        #expect(faults.filter { $0.contains("Navigation") } == [])
    }

    @Test(arguments: [3, 30])
    func layingOutAListDoesNotFeedBackIntoItsGeometry(count: Int) async throws {
        let ids = (0..<count).map(String.init)
        let heights = Heights()

        let faults = try await Self.faults(
            showing: NavigationStack {
                PostList(ids: ids, saved: { nil }, save: { _ in }) { geometry, _ in
                    ForEach(ids, id: \.self) { Row(id: $0, heights: heights).measuredPost($0, in: geometry) }
                }
                .onScrollGeometryChange(for: CGFloat.self) {
                    $0.containerSize.height
                } action: {
                    heights.container = $1
                }
            })

        #expect(faults == [])
        #expect(heights.container > 0)
        #expect(heights.row == heights.container)
    }

    /// The offset at the end is the height of the content less the container, whose size leaves out its insets.
    @Test func theEndOfAListIsObservedOnlyNearIt() {
        let size = CGSize(width: 400, height: 800)
        #expect(Viewport(size: size, inset: 90, offset: 0, contentHeight: 5000).contentHeight == .infinity)
        #expect(
            Viewport(size: size, inset: 90, offset: 0, contentHeight: 5000)
                == Viewport(size: size, inset: 90, offset: 0, contentHeight: 5100))
        #expect(Viewport(size: size, inset: 90, offset: 3500, contentHeight: 5000).contentHeight == 5000)
        #expect(Viewport(size: size, inset: 90, offset: 0, contentHeight: 700).contentHeight == 700)
    }
}

private struct Repeating: View {
    @State private var count = 0

    var body: some View {
        Text("\(count)").onAppear { count = 1 }.onChange(of: count) { if count < 10 { count += 1 } }
    }
}

/// A scene that makes its root again several times more for each change of the context, as its own storage does and as a
/// busy app adds to the frame.
private struct RemadeRoot: View {
    let session: ReaderSession
    @State private var context: ReaderContext?
    @State private var again = 0

    var body: some View {
        RootView(
            session: session,
            windowContext: Binding {
                context
            } set: {
                context = $0
            }
        )
        .environment(\.scenePhase, .active)
        .onChange(of: context) { again += 1 }
        .onChange(of: again) { if !again.isMultiple(of: 6) { again += 1 } }
        .background { Text("\(again)").hidden() }
    }
}

private final class Heights {
    var row: CGFloat = 0
    var container: CGFloat = 0
}

/// A row as tall as media are, by the visible height.
private struct Row: View {
    let id: String
    let heights: Heights
    @Environment(\.visibleHeight) private var visibleHeight

    var body: some View {
        heights.row = visibleHeight
        return Text(id).frame(maxWidth: .infinity)
            .frame(height: visibleHeight.isFinite ? visibleHeight * 0.45 : 400)
    }
}

/// Two accounts whose servers offer other timelines, the first of which a window shows until its reader chooses.
private final class OrderedAccounts: ReaderAccounts {
    private let list: [SignedInAccount]
    private let syncs: [String: TimelineSync]
    private let changes = AsyncStream<[SignedInAccount]>.makeStream()

    @MainActor init() throws {
        list = [("yuki", [PublicTimeline.local, .federated]), ("mina", [.local])].map { name, timelines in
            SignedInAccount(
                origin: URL(string: "https://my.example")!, accountID: name, username: name, displayName: name,
                publicTimelines: timelines)
        }
        syncs = Dictionary(
            uniqueKeysWithValues: try list.map {
                ($0.id, TimelineSync(store: try .inMemory(), source: StubTimelineSource(list: postIDs(20))))
            })
    }

    /// Puts the account of the name first.
    func putFirst(_ name: String) {
        changes.continuation.yield(list.filter { $0.username == name } + list.filter { $0.username != name })
    }

    nonisolated func accounts() -> [SignedInAccount] { list }
    nonisolated func updates() -> AsyncStream<[SignedInAccount]> { changes.stream }
    nonisolated func sync(of account: SignedInAccount) -> TimelineSync? { syncs[account.id] }
    func beginSignIn(to origin: URL) async throws(SignInError) -> SignInRequest { throw .unreachable }
    nonisolated func isSignInCallback(_ url: URL) -> Bool { false }
    func finishSignIn(callback: URL) async throws(SignInError) -> SignedInAccount { throw .unreachable }
    func retrySignIn() async throws(SignInError) -> SignedInAccount { throw .unreachable }
    func abandonSignIn() async {}
    func signOut(_ account: SignedInAccount) async throws {}
    func sendPendingRevocations() async {}
    func refreshAccounts() async {}
}
