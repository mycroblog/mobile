import Domain
import Foundation
import Synchronization
import Testing

@testable import Features

#if DEBUG
    /// What the models of a session take from its accounts and its windows.
    @MainActor
    struct SessionModelsTests {
        static func account(_ id: String) -> SignedInAccount {
            SignedInAccount(
                origin: URL(string: "https://my.example")!, accountID: id, username: id, displayName: id)
        }

        private func session(_ accounts: ChangingAccounts) -> ReaderSession {
            ReaderSession(
                instanceLookup: StubLookup(answers: []), sync: nil, serverStore: NoServer(), accountManager: accounts)
        }

        @Test func anOpenScreenLearnsWhatItsAccountMayDoNow() async throws {
            var account = Self.account("one")
            account.remoteFollowing = true
            let accounts = ChangingAccounts([account])
            let session = session(accounts)
            let model = try #require(session.social(in: account.context))
            #expect(model.account.remoteFollowing == true)

            account.remoteFollowing = false
            accounts.list.withLock { [account] in $0 = [account] }
            await session.refreshAccounts()
            #expect(model.account.remoteFollowing == false)
            #expect(session.social(in: account.context) === model)

            account.startsVoiceRooms = true
            accounts.changes.yield([account])
            #expect(await eventually { model.account.startsVoiceRooms == true })
        }

        @Test func onlyTheUnreadNotificationsOfAnotherAccountMarkTheSwitcher() {
            let (one, two) = (Self.account("one"), Self.account("two"))
            var expired = Self.account("expired")
            expired.needsSignIn = true
            let session = session(ChangingAccounts([one, two, expired]))
            #expect(!session.hasUnreadElsewhere(than: one.context))
            session.countedUnread([one.context: 3, two.context: 0, expired.context: 4])
            #expect(!session.hasUnreadElsewhere(than: one.context))
            #expect(session.hasUnreadElsewhere(than: two.context))
            #expect(session.hasUnreadElsewhere(than: nil))
            session.countedUnread([one.context: 0, two.context: 1])
            #expect(session.hasUnreadElsewhere(than: one.context))
            #expect(!session.hasUnreadElsewhere(than: two.context))
        }

        @Test func theBadgeFollowsTheAccountsThatAreShown() async throws {
            let (one, two) = (Self.account("one"), Self.account("two"))
            let session = session(ChangingAccounts([one, two]))
            var window: ShownContext? = ShownContext()
            window?.context = one.context
            session.track(try #require(window))
            #expect(session.unreadNotifications(in: one.context) == nil)
            await session.notifications(in: one.context)?.observe()
            #expect(session.unreadNotifications(in: one.context) == [one.context: 7])

            let other = ShownContext()
            other.context = two.context
            session.track(other)
            #expect(session.unreadNotifications(in: two.context) == nil)
            await session.notifications(in: two.context)?.observe()
            #expect(session.unreadNotifications(in: two.context) == [one.context: 7, two.context: 7])

            // Both windows show one account, then the first one closes.
            window?.context = two.context
            #expect(session.unreadNotifications(in: two.context) == [two.context: 7])
            window?.context = one.context
            window = nil
            #expect(session.unreadNotifications(in: two.context) == [two.context: 7])
        }
    }

    private struct NoServer: ServerSelection {
        func load() -> ChosenServer? { nil }
        func save(_ server: ChosenServer?) {}
    }

    private nonisolated final class ChangingAccounts: ReaderAccounts, SocialAccounts {
        let list: Mutex<[SignedInAccount]>
        let service: StubSocial
        let (stream, changes) = AsyncStream<[SignedInAccount]>.makeStream()

        @MainActor init(_ list: [SignedInAccount]) {
            service = StubSocial()
            self.list = Mutex(list)
        }

        func accounts() -> [SignedInAccount] { list.withLock { $0 } }
        func updates() -> AsyncStream<[SignedInAccount]> { stream }
        func sync(of account: SignedInAccount) -> TimelineFixture? { .posts }
        func social(for account: SignedInAccount) -> SocialSession? {
            SocialSession(service: service, changed: { _ in })
        }
        func beginSignIn(to origin: URL) async throws(SignInError) -> SignInRequest { throw .unreachable }
        func isSignInCallback(_ url: URL) -> Bool { false }
        func finishSignIn(callback: URL) async throws(SignInError) -> SignedInAccount { throw .unreachable }
        func retrySignIn() async throws(SignInError) -> SignedInAccount { throw .unreachable }
        func abandonSignIn() async {}
        func signOut(_ account: SignedInAccount) async throws {}
        func sendPendingRevocations() async {}
        func refreshAccounts() async {}
    }
#endif
