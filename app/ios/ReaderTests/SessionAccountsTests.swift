import AppData
import Domain
import Foundation
import Synchronization
import Testing

@testable import Features

/// The accounts of a session: how often they are read again, and what a tapped notification of one that its server
/// signed out does.
@MainActor
struct SessionAccountsTests {
    static let account = SignedInAccount(
        origin: URL(string: "https://my.example")!, accountID: UUID().uuidString, username: "yuki", displayName: "Yuki")

    static func session(_ accounts: StubAccounts) throws -> ReaderSession {
        ReaderSession(
            instanceLookup: StubLookup(answers: []), sync: nil,
            serverStore: ChosenServerStore(suiteName: DefaultsSuite().name), accountManager: accounts)
    }

    @Test func theAccountsAreReadAgainOnlyAfterAWhile() async throws {
        let accounts = StubAccounts([Self.account])
        let session = try Self.session(accounts)
        let start = Date(timeIntervalSince1970: 1_000_000)

        await session.refreshIfStale(now: start)
        await session.refreshIfStale(now: start.addingTimeInterval(ReaderSession.refreshInterval - 1))
        #expect(accounts.refreshes.withLock { $0 } == 1)

        await session.refreshIfStale(now: start.addingTimeInterval(ReaderSession.refreshInterval))
        #expect(accounts.refreshes.withLock { $0 } == 2)
    }

    @Test func aTappedNotificationOfASignedOutAccountAsksToSignInAgain() throws {
        var account = Self.account
        account.needsSignIn = true
        let session = try Self.session(StubAccounts([account]))
        session.postponeSignIn(of: account)
        #expect(session.accountsToSignInAgain.isEmpty)

        session.openNotification(in: account.context, id: "1")

        #expect(session.accountsToSignInAgain == [account])
        #expect(session.pendingNotification == nil)
        session.postponeSignIn(of: account)
        #expect(session.accountsToSignInAgain.isEmpty)
    }

    @Test func displayPreferencesLastUntilTheAccountSignsOut() async throws {
        let session = try Self.session(StubAccounts([Self.account]))
        let options = DisplayOptions(zone: "Asia/Tokyo", autoInsert: false, languages: ["ja"])
        session.displayPreferences[Self.account.context] = options
        #expect(DisplayPreferences()[Self.account.context] == options)

        try await session.signOut(Self.account)

        #expect(DisplayPreferences()[Self.account.context] == nil)
    }

    @Test func anAccountThatCannotBeRemovedKeepsItsPreferences() async throws {
        let accounts = StubAccounts([Self.account], failsToSignOut: true)
        let session = try Self.session(accounts)
        session.displayPreferences[Self.account.context] = DisplayOptions(smallCards: true)
        defer { session.displayPreferences[Self.account.context] = nil }

        await #expect(throws: CocoaError.self) { try await session.signOut(Self.account) }

        #expect(session.displayPreferences[Self.account.context] == DisplayOptions(smallCards: true))
    }
}

/// Accounts without a server or a Keychain.
final class StubAccounts: ReaderAccounts {
    let list: [SignedInAccount]
    let failsToSignOut: Bool
    let refreshes = Mutex(0)

    init(_ list: [SignedInAccount], failsToSignOut: Bool = false) {
        self.list = list
        self.failsToSignOut = failsToSignOut
    }

    func accounts() -> [SignedInAccount] { list }
    func updates() -> AsyncStream<[SignedInAccount]> { AsyncStream { $0.finish() } }
    func sync(of account: SignedInAccount) -> TimelineSync? { nil }
    func beginSignIn(to origin: URL) async throws(SignInError) -> SignInRequest { throw .unreachable }
    func isSignInCallback(_ url: URL) -> Bool { false }
    func finishSignIn(callback: URL) async throws(SignInError) -> SignedInAccount { throw .unreachable }
    func retrySignIn() async throws(SignInError) -> SignedInAccount { throw .unreachable }
    func abandonSignIn() async {}
    func signOut(_ account: SignedInAccount) async throws {
        if failsToSignOut { throw CocoaError(.fileWriteOutOfSpace) }
    }
    func sendPendingRevocations() async {}
    func refreshAccounts() async { refreshes.withLock { $0 += 1 } }
}
