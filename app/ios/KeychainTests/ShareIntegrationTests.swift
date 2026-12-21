import API
import AppData
import Domain
import Foundation
import XCTest

extension AccountIntegrationTests {
    /// Only the small account directory, Keychain and file inbox are available to the sender.
    /// The reader opens its own outbox after the share has handed the transfer to URLSession.
    func testShareSendsALinkAndTheAppFinishesAPhotoAfterTheSheetCloses() async throws {
        let manager = manager()
        let (account, tokens) = try await signedIn(to: manager)
        let inbox = ShareInbox(directory: directory.appending(path: "Shares"), appGroup: nil)
        let sender = ShareDelivery(
            inbox: inbox, directory: accounts, credentials: credentials, lease: lease, session: LocalMySignIn.session,
            finishInExtension: false)
        XCTAssertEqual(sender.accounts().map(\.context), [account.context])
        let client = APIClient(
            origin: account.origin, session: LocalMySignIn.session, tokens: manager.tokens(of: account))
        let marker = UUID().uuidString
        var link = PostDraft()
        link.text = "A shared link \(marker) https://example.org/"
        link.visibility = .unlisted
        let sent = try await sender.send(link, as: account)
        XCTAssertEqual(sent, .posted)
        XCTAssertTrue(inbox.pending().isEmpty)
        let first = try await client.page(of: .home)
        let posted = try XCTUnwrap(first.items.first { $0.post.content.plainText.contains(marker) })
        XCTAssertTrue(posted.post.content.plainText.contains("example.org"))
        _ = try await LocalMySignIn.changePost(token: tokens.accessToken, id: posted.post.id)

        let fixture = try XCTUnwrap(
            Bundle(for: AccountIntegrationTests.self).url(
                forResource: "sky.png", withExtension: nil, subdirectory: "posting"))
        let temporary = directory.appending(path: "Incoming.png")
        try FileManager.default.copyItem(at: fixture, to: temporary)
        var attachment = try sender.stage(temporary, mimeType: "image/png")
        try FileManager.default.removeItem(at: temporary)
        attachment.description = "A blue square"
        var photo = PostDraft()
        photo.text = "A shared photo \(marker)"
        photo.visibility = .unlisted
        photo.media = [attachment]
        let started = try await sender.send(photo, as: account)
        XCTAssertEqual(started, .uploading)
        sender.stop()
        let pending = try XCTUnwrap(inbox.pending().first)
        // Wait for the real transfer without relying on a system relaunch of the hosted test process.
        for _ in 0..<240 {
            if !inbox.uploaded(pending).isEmpty || inbox.failed(pending) { break }
            try await Task.sleep(for: .milliseconds(250))
        }
        XCTAssertEqual(inbox.uploaded(pending).count, 1)
        let queue = try PostingQueue(
            directory: directory.appending(path: "Outbox"), accounts: manager,
            sessionIdentifier: "dev.mycroblog.tests.handoff.\(UUID().uuidString)", shareInbox: inbox)
        await queue.resumeShares()
        for _ in 0..<240 {
            if try !queue.hasWork(in: account.context), inbox.pending().isEmpty { break }
            try await Task.sleep(for: .milliseconds(250))
        }
        XCTAssertFalse(try queue.hasWork(in: account.context))
        XCTAssertTrue(inbox.pending().isEmpty)
        let page = try await client.page(of: .home)
        let matches = page.items.filter { $0.post.content.plainText.contains(photo.text) }
        XCTAssertEqual(matches.count, 1)
        let result = try XCTUnwrap(matches.first)
        XCTAssertEqual(result.post.media.map(\.kind), [.image])
        XCTAssertEqual(result.post.media.first?.description, attachment.description)
        _ = try await LocalMySignIn.changePost(token: tokens.accessToken, id: result.post.id)
    }

    func testRejectedShareRemainsUnsentInTheApp() async throws {
        let manager = manager()
        let (account, _) = try await signedIn(to: manager)
        let inbox = ShareInbox(directory: directory.appending(path: "Shares"), appGroup: nil)
        let sender = ShareDelivery(
            inbox: inbox, directory: accounts, credentials: credentials, lease: lease, session: LocalMySignIn.session)
        var draft = PostDraft()
        draft.text = "A rejected share"
        draft.language = String(repeating: "x", count: 36)
        let result = try await sender.send(draft, as: account)
        XCTAssertEqual(result, .unsent)
        sender.stop()
        let queue = try PostingQueue(
            directory: directory.appending(path: "Outbox"), accounts: manager,
            sessionIdentifier: "dev.mycroblog.tests.rejected.\(UUID().uuidString)", shareInbox: inbox)
        await queue.resumeShares()
        for _ in 0..<40 {
            if inbox.pending().isEmpty { break }
            try await Task.sleep(for: .milliseconds(250))
        }
        let rows = try await queue.observe(in: account.context).first { _ in true }
        let unsent = try XCTUnwrap(rows?.first)
        XCTAssertTrue(unsent.isUnsent)
        XCTAssertEqual(unsent.draft, draft)
        try queue.discard(unsent.id, in: account.context)
        XCTAssertFalse(try queue.hasWork(in: account.context))
    }
}
