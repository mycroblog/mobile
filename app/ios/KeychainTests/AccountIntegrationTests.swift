import API
import AppData
import Domain
import Foundation
import XCTest

/// The accounts of the app against a local my (#44, ADR-0007 §3, §4, §6): a sign-in from the callback adds an account
/// that reads the timelines for signed-in accounts; signing out revokes its tokens at my, later when my cannot be
/// reached, and leaves nothing of it; a refresh token my refuses asks for sign-in again. The authorization page is
/// approved without a browser (LocalMySignIn), as `sam` of my's seed.
final class AccountIntegrationTests: XCTestCase {
    static let person = "sam"

    var origin: URL!
    var directory: URL!
    var configuration: OAuthConfiguration!
    var accounts: AccountDirectory!
    var credentials: CredentialStore!
    var revocations: CredentialStore!
    var lease: RefreshLease!
    var store: TimelineStore!
    var suite: String!

    override func setUp() async throws {
        // The accounts keep their credentials and pending revocations in the Keychain.
        try TestKeychain.require()
        origin = try LocalMySignIn.origin()
        directory = FileManager.default.temporaryDirectory.appending(path: "AccountIntegration-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        configuration = OAuthConfiguration(
            clientID: try await LocalMySignIn.shared.clientID(),
            redirectURI: LocalMySignIn.redirectURI,
            scope: LocalMySignIn.scope
        )
        let id = UUID().uuidString
        accounts = AccountDirectory(url: directory.appending(path: "Accounts/accounts.json"))
        credentials = CredentialStore(service: "dev.mycroblog.tests.credentials.\(id)", accessGroup: nil)
        revocations = CredentialStore(service: "dev.mycroblog.tests.revocations.\(id)", accessGroup: nil)
        lease = RefreshLease(directory: directory.appending(path: "Leases"))
        store = try TimelineStore.inMemory()
        suite = "dev.mycroblog.tests.\(id)"
    }

    override func tearDown() async throws {
        // A skipped test set up nothing.
        guard let credentials, let revocations, let suite, let directory else { return }
        for key in (try? credentials.keys()) ?? [] { try? credentials.delete(key) }
        for key in (try? revocations.keys()) ?? [] { try? revocations.delete(key) }
        UserDefaults.standard.removePersistentDomain(forName: suite)
        try? FileManager.default.removeItem(at: directory)
    }

    /// A manager of the accounts of this test, whose requests go through `session`.
    func manager(session: URLSession = LocalMySignIn.session) -> AccountManager {
        AccountManager(
            directory: accounts,
            credentials: credentials,
            revocations: revocations,
            lease: lease,
            configuration: configuration,
            session: session,
            sync: TimelineSync(store: store, source: RemoteTimelineSource()),
            defaultsSuite: suite
        )
    }

    /// An account signed in with tokens got without the manager, as the test seam signs one in.
    func signedIn(
        to manager: AccountManager, expiresAt: Date = .now.addingTimeInterval(3600),
        person: String = AccountIntegrationTests.person
    ) async throws -> (
        SignedInAccount, LocalMySignIn.Tokens
    ) {
        let tokens = try await LocalMySignIn.shared.tokens(of: person)
        do {
            let account = try await manager.signIn(
                to: origin, accessToken: tokens.accessToken, refreshToken: tokens.refreshToken,
                clientID: tokens.clientID, expiresAt: expiresAt
            )
            return (account, tokens)
        } catch {
            throw LocalMySignIn.Failure("the sign-in with tokens failed: \(error)")
        }
    }

    func testASignInFromTheCallbackAddsTheAccount() async throws {
        let manager = manager()
        let request: SignInRequest
        do { request = try await manager.beginSignIn(to: origin) } catch {
            throw LocalMySignIn.Failure("the sign-in did not begin: \(error)")
        }
        let callback = try await LocalMySignIn.shared.callback(approving: request.url, as: Self.person)
        XCTAssertTrue(manager.isSignInCallback(callback), "\(callback) is not taken as the sign-in's callback")

        let account: SignedInAccount
        do { account = try await manager.finishSignIn(callback: callback) } catch {
            throw LocalMySignIn.Failure("the sign-in did not finish: \(error)")
        }

        XCTAssertEqual(account.username, Self.person)
        XCTAssertEqual(account.origin, origin)
        XCTAssertFalse(account.needsSignIn)
        // The local my offers the local timeline to everyone and the federated one to signed-in accounts.
        XCTAssertEqual(account.publicTimelines, [.local, .federated])
        XCTAssertEqual(manager.accounts(), [account])
        XCTAssertEqual(accounts.load(), [account], "the account record does not hold the account")
        XCTAssertEqual(try credentials.keys(), [account.id])
        let token = try await manager.tokens(of: account).accessToken()
        let status = try await LocalMySignIn.shared.verifyStatus(of: token)
        XCTAssertEqual(status, 200)
    }

    /// A new manager on the same records, as after a relaunch, has the account.
    func testTheAccountComesBackInANewManager() async throws {
        let (account, _) = try await signedIn(to: manager())

        let relaunched = manager()

        XCTAssertEqual(relaunched.accounts().map(\.id), [account.id])
        let token = try await relaunched.tokens(of: account).accessToken()
        let status = try await LocalMySignIn.shared.verifyStatus(of: token)
        XCTAssertEqual(status, 200)
    }

    /// Real background uploads run in the hosted process, with a session isolated from the app's own outbox.
    func testPostingAndReplyingWithMedia() async throws {
        let manager = manager()
        let (account, tokens) = try await signedIn(to: manager)
        let context = account.context
        let queue = try PostingQueue(
            directory: directory.appending(path: "Outbox"), accounts: manager,
            sessionIdentifier: "dev.mycroblog.tests.posting.\(UUID().uuidString)")
        queue.start()

        func send(_ draft: PostDraft) async throws {
            try queue.save(draft, in: context)
            XCTAssertEqual(try queue.draft(replyTo: draft.replyTo, in: context), draft)
            try queue.send(draft, in: context)
            XCTAssertNil(try queue.draft(replyTo: draft.replyTo, in: context))
            try await withThrowingTaskGroup(of: Void.self) { group in
                group.addTask {
                    for try await posts in queue.observe(in: context) {
                        if let failure = posts.first(where: \.isUnsent) {
                            throw LocalMySignIn.Failure(failure.reason ?? "Post was not delivered")
                        }
                        if posts.isEmpty { return }
                    }
                    throw LocalMySignIn.Failure("Outbox observation ended")
                }
                group.addTask {
                    try await Task.sleep(for: .seconds(120))
                    throw LocalMySignIn.Failure("Timed out waiting for the post")
                }
                defer { group.cancelAll() }
                _ = try await group.next()
            }
        }

        var draft = PostDraft()
        draft.text = "A post from iOS"
        draft.visibility = .unlisted
        draft.language = "en"
        try await send(draft)
        let home = try await store.snapshot(of: .home, in: context)
        let parent = try XCTUnwrap(home.items.first)
        var reply = PostDraft(replyTo: parent.id)
        reply.text = "A reply with media"
        reply.spoilerText = "Test patterns"
        reply.visibility = .unlisted
        let fixtures = [("sky.png", "image/png"), ("pattern.mp4", "video/mp4"), ("tone.mp3", "audio/mpeg")]
        for (file, type) in fixtures {
            let source = try XCTUnwrap(
                Bundle(for: AccountIntegrationTests.self).url(
                    forResource: file, withExtension: nil, subdirectory: "posting"))
            var media = try await queue.stage(source, mimeType: type, in: context)
            media.description = file
            reply.media.append(media)
        }
        try await send(reply)
        let thread = try await store.thread(of: parent.id, in: context)
        let child = try XCTUnwrap(thread.items.first { $0.post.inReplyToID == parent.id })
        XCTAssertEqual(child.post.media.map(\.kind), [.image, .video, .audio])
        XCTAssertEqual(child.post.media.compactMap(\.description), fixtures.map { $0.0 })
        XCTAssertFalse(try queue.hasWork(in: context))
        _ = try await LocalMySignIn.changePost(token: tokens.accessToken, id: child.id)
        _ = try await LocalMySignIn.changePost(token: tokens.accessToken, id: parent.id)
    }

    func testSearchProfileEditAndSavedPosts() async throws {
        let manager = manager()
        let (account, tokens) = try await signedIn(to: manager)
        let client = try XCTUnwrap(manager.social(for: account)).service
        let results = try await client.page(.accounts("ren"), cursor: nil)
        let ren = try XCTUnwrap(
            results.entries.first {
                if case .account(let person) = $0 { return person.handle == "@ren" }
                return false
            })
        let profile = try await client.profile(ren.id)
        XCTAssertEqual(profile.account.id, ren.id)
        let id = try await LocalMySignIn.changePost(token: tokens.accessToken, text: "A saved post")
        do {
            let page = try await client.page(.accountPosts(account.accountID), cursor: nil)
            guard case .post(let item) = page.entries.first(where: { $0.id == id }) else {
                throw LocalMySignIn.Failure("The profile did not include its new post")
            }
            var source = try await client.source(id)
            XCTAssertEqual(source.text, "A saved post")
            source.text = "Edited"
            _ = try await client.changePost(item.post, action: .edit(source))
            let edited = try await client.source(id)
            XCTAssertEqual(edited.text, "Edited")
            _ = try await client.changePost(item.post, action: .bookmark)
            let saved = try await client.page(.bookmarks, cursor: nil)
            XCTAssertTrue(saved.entries.contains { $0.id == id })
            _ = try await client.changePost(item.post, action: .favourite)
            let favourites = try await client.page(.favourites, cursor: nil)
            XCTAssertTrue(favourites.entries.contains { $0.id == id })
            _ = try await client.changePost(item.post, action: .unfavourite)
            _ = try await client.changePost(item.post, action: .unbookmark)
            let remaining = try await client.page(.bookmarks, cursor: nil)
            XCTAssertFalse(remaining.entries.contains { $0.id == id })
            try await client.deletePost(id)
        } catch {
            _ = try? await LocalMySignIn.changePost(token: tokens.accessToken, id: id)
            throw error
        }
    }

    func testDirectConversationCanBeReadAndHidden() async throws {
        let manager = manager()
        let (account, _) = try await signedIn(to: manager, person: "layla")
        let client = try XCTUnwrap(manager.social(for: account)).service
        let other = try await LocalMySignIn.shared.tokens(of: "ren").accessToken
        let id = try await LocalMySignIn.changePost(token: other, text: "@layla A direct message", visibility: "direct")
        do {
            let page = try await client.page(.conversations, cursor: nil)
            let messages = page.entries.compactMap { entry -> Conversation? in
                guard case .conversation(let message) = entry, message.latest.id == id else { return nil }
                return message
            }
            let message = try XCTUnwrap(messages.first)
            XCTAssertTrue(message.unread)
            let read = try await client.conversation(message.id, markRead: true)
            XCTAssertFalse(read.unread)
            try await client.hideConversation(message.id)
            let remaining = try await client.page(.conversations, cursor: nil)
            XCTAssertFalse(remaining.entries.contains { $0.id == message.id })
        } catch {
            _ = try? await LocalMySignIn.changePost(token: other, id: id)
            throw error
        }
        _ = try await LocalMySignIn.changePost(token: other, id: id)
    }

    func testNotificationsArriveLiveAndOpeningOneOnlyReadsThatOne() async throws {
        let manager = manager()
        let (account, tokens) = try await signedIn(to: manager, person: "layla")
        let other = try await LocalMySignIn.shared.tokens(of: "ren").accessToken
        let follow = "accounts/\(account.accountID)/follow"
        try await LocalMySignIn.interact(token: other, path: follow, remove: true)
        let sync = try XCTUnwrap(manager.sync(of: account))
        let context = account.context
        let stream = Task { try await sync.follow(.home, in: context) }
        defer { stream.cancel() }

        func waitFor(_ change: String, until matches: (NotificationSnapshot) -> Bool) async throws
            -> NotificationSnapshot
        {
            for _ in 0..<150 {
                let snapshot = try await sync.store.notifications(in: context)
                if matches(snapshot) { return snapshot }
                try await Task.sleep(for: .milliseconds(200))
            }
            throw LocalMySignIn.Failure("Notifications did not reflect \(change)")
        }

        let initial = try await waitFor("the initial page") { $0.wasLoaded }
        let before = Set(initial.items.map(\.id))
        let post = try await LocalMySignIn.changePost(token: tokens.accessToken, text: "A post for notifications")
        let mention = try await LocalMySignIn.changePost(token: other, text: "@layla See this")
        do {
            try await LocalMySignIn.interact(token: other, path: "statuses/\(post)/favourite")
            try await LocalMySignIn.interact(token: other, path: "statuses/\(post)/boost")
            try await LocalMySignIn.interact(token: other, path: follow)
            let kinds: Set<String> = ["mention", "favourite", "boost", "follow"]
            let page = try await waitFor("four new interactions") { snapshot in
                let new = snapshot.items.filter { !before.contains($0.id) }
                return kinds.isSubset(of: Set(new.map(\.kind))) && snapshot.unreadCount >= initial.unreadCount + 4
            }
            let new = page.items.filter { !before.contains($0.id) }
            let item = try XCTUnwrap(new.first { $0.kind == "mention" })
            XCTAssertFalse(item.isRead)
            XCTAssertEqual(item.status?.post.id, mention)
            XCTAssertEqual(new.first { $0.kind == "favourite" }?.status?.post.id, post)
            XCTAssertEqual(new.first { $0.kind == "boost" }?.status?.post.id, post)
            XCTAssertEqual(new.first { $0.kind == "follow" }?.account?.handle, "@ren")
            let failed = try await sync.readNotifications([item.id], in: context)
            XCTAssertTrue(failed.isEmpty)
            _ = try await waitFor("individual read") { snapshot in
                snapshot.unreadCount == page.unreadCount - 1
                    && snapshot.items.contains { $0.id == item.id && $0.isRead }
            }
        } catch {
            _ = try? await LocalMySignIn.changePost(token: other, id: mention)
            _ = try? await LocalMySignIn.changePost(token: tokens.accessToken, id: post)
            try? await LocalMySignIn.interact(token: other, path: follow, remove: true)
            throw error
        }
        _ = try await LocalMySignIn.changePost(token: other, id: mention)
        _ = try await LocalMySignIn.changePost(token: tokens.accessToken, id: post)
        try await LocalMySignIn.interact(token: other, path: follow, remove: true)
    }

    /// Observe the stored Home through insert, edit and removal, with no refresh by the reader.
    func testHomeFollowsChangesMadeByAnotherClient() async throws {
        let manager = manager()
        let (account, tokens) = try await signedIn(to: manager)
        let sync = try XCTUnwrap(manager.sync(of: account))
        let context = account.context
        let stream = Task { try await sync.follow(.home, in: context) }
        defer { stream.cancel() }

        func waitFor(_ change: String, until matches: (TimelineSnapshot) -> Bool) async throws {
            for _ in 0..<100 {
                if matches(try await sync.store.snapshot(of: .home, in: context)) { return }
                try await Task.sleep(for: .milliseconds(200))
            }
            throw LocalMySignIn.Failure("Home did not reflect \(change)")
        }
        try await waitFor("the initial page") { $0.wasLoaded }
        let token = tokens.accessToken
        let id = try await LocalMySignIn.changePost(token: token, text: "A post for the reader")
        do {
            try await waitFor("a new post") { $0.items.first?.id == id }
            _ = try await LocalMySignIn.changePost(token: token, id: id, text: "A revised post for the reader")
            try await waitFor("the edit") { $0.items.contains { $0.id == id && $0.post.isEdited } }
        } catch {
            _ = try? await LocalMySignIn.changePost(token: token, id: id)
            throw error
        }
        _ = try await LocalMySignIn.changePost(token: token, id: id)
        try await waitFor("deletion") { !$0.items.contains { $0.id == id } }
        stream.cancel()
        _ = await stream.result
    }

    /// The account reads the federated timeline, which my refuses to a reader without an account.
    func testTheAccountReadsTheTimelineForSignedInAccounts() async throws {
        let manager = manager()
        let (account, _) = try await signedIn(to: manager)
        let sync = try XCTUnwrap(manager.sync(of: account), "the account has no sync")

        try await sync.refresh(.federated, in: account.context)

        let snapshot = try await sync.store.snapshot(of: .federated, in: account.context)
        XCTAssertTrue(snapshot.wasLoaded, "the federated timeline of the account was not loaded")
    }

    /// Signing out revokes the tokens at my and leaves nothing of the account: no account, no credential, no pending
    /// revocation, no stored timeline, no sync (ADR-0007 §6).
    func testSigningOutRevokesTheTokensAndLeavesNothing() async throws {
        let manager = manager()
        let (account, tokens) = try await signedIn(to: manager)
        let sync = try XCTUnwrap(manager.sync(of: account))
        try await sync.refresh(.local, in: account.context)
        let stored = try await store.entryIDs(of: .local, in: account.context)
        XCTAssertFalse(stored.isEmpty, "the account's local timeline was not stored")

        try await manager.signOut(account)

        XCTAssertEqual(manager.accounts(), [])
        XCTAssertEqual(accounts.load(), [])
        XCTAssertNil(try credentials.credential(of: account.id))
        XCTAssertEqual(try credentials.keys(), [])
        XCTAssertEqual(manager.pendingRevocationCount(), 0)
        XCTAssertNil(manager.sync(of: account), "a signed-out account still has a sync")
        let left = try await store.entryIDs(of: .local, in: account.context)
        XCTAssertEqual(left, [], "the signed-out account's timeline is still stored")
        let status = try await LocalMySignIn.shared.verifyStatus(of: tokens.accessToken)
        XCTAssertEqual(status, 401, "the access token still works after signing out")
        do {
            _ = try await OAuthClient(configuration: configuration, session: LocalMySignIn.session).refresh(
                Credential(
                    server: try await OAuthClient(configuration: configuration, session: LocalMySignIn.session)
                        .authorizationServer(at: origin),
                    configuration: configuration,
                    tokens: TokenSet(
                        accessToken: tokens.accessToken, refreshToken: tokens.refreshToken, expiresAt: .now)
                )
            )
            XCTFail("the refresh token still refreshes after signing out")
        } catch {
            XCTAssertEqual(error, .invalidGrant)
        }
    }

    /// When my cannot be reached, signing out still leaves nothing of the account here and keeps the revocation, which
    /// is sent later.
    func testARevocationThatCannotBeSentIsSentLater() async throws {
        let online = manager()
        let (account, tokens) = try await signedIn(to: online)
        let offline = manager(session: URLSession(configuration: Offline.configuration()))
        XCTAssertEqual(offline.accounts().map(\.id), [account.id])

        try await offline.signOut(account)

        XCTAssertEqual(offline.accounts(), [])
        XCTAssertNil(try credentials.credential(of: account.id))
        XCTAssertEqual(offline.pendingRevocationCount(), 1)
        let before = try await LocalMySignIn.shared.verifyStatus(of: tokens.accessToken)
        XCTAssertEqual(before, 200, "the token stopped working without a revocation")

        await online.sendPendingRevocations()

        XCTAssertEqual(online.pendingRevocationCount(), 0)
        let after = try await LocalMySignIn.shared.verifyStatus(of: tokens.accessToken)
        XCTAssertEqual(after, 401, "the pending revocation was not sent")
    }

    /// A refresh token my no longer accepts, as after 30 days unused, keeps the account and asks it to sign in again.
    func testARefusedRefreshTokenAsksTheAccountToSignInAgain() async throws {
        let manager = manager()
        let (account, tokens) = try await signedIn(to: manager, expiresAt: .now)
        try await LocalMySignIn.shared.revoke(tokens.refreshToken)

        do {
            let token = try await manager.tokens(of: account).accessToken()
            XCTFail("an expired access token with a refused refresh token gave \(token)")
        } catch {
            XCTAssertEqual(error as? AuthenticationError, .signInAgain)
        }

        var needsSignIn = false
        for _ in 0..<50 where !needsSignIn {
            needsSignIn = manager.accounts().first { $0.id == account.id }?.needsSignIn ?? false
            if !needsSignIn { try await Task.sleep(for: .milliseconds(100)) }
        }
        XCTAssertTrue(needsSignIn, "the account does not ask to sign in again")
        XCTAssertEqual(manager.accounts().map(\.id), [account.id], "the account was removed")
        XCTAssertNil(try credentials.credential(of: account.id), "the refused credential is kept")
    }
}

/// A network that never answers: every request fails as if the device were offline.
final class Offline: URLProtocol, @unchecked Sendable {
    static func configuration() -> URLSessionConfiguration {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [Offline.self]
        return configuration
    }

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() { client?.urlProtocol(self, didFailWithError: URLError(.notConnectedToInternet)) }
    override func stopLoading() {}
}
