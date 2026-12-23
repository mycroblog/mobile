import Domain
import Foundation
import Testing

@testable import API

/// The number on the app icon, as the app and the notification service extension keep it between them.
struct UnreadCountsTests {
    private let folder = FileManager.default.temporaryDirectory.appending(path: "Unread-\(UUID().uuidString)")
    private var counts: UnreadCounts { UnreadCounts(directory: folder) }
    private let one = Self.account("one")
    private let two = Self.account("two")

    private static func account(_ id: String) -> SignedInAccount {
        SignedInAccount(origin: URL(string: "https://example.invalid")!, accountID: id, username: id, displayName: id)
    }

    private func unread(_ id: String, client: APIClient?) async -> Int? {
        await PushMessage.unread(
            with: .init(id: id, sentence: "Hello"), for: one, among: [one, two], counts: counts, client: client)
    }

    @Test func theCountsOfAllSignedInAccountsAddUp() throws {
        defer { try? FileManager.default.removeItem(at: folder) }
        #expect(counts.total(of: [one, two]) == nil)
        try counts.save(3, of: one)
        #expect(counts.total(of: [one, two]) == 3)
        try counts.save(4, of: two)
        #expect(counts.total(of: [one, two]) == 7)
        var signedOut = two
        signedOut.needsSignIn = true
        #expect(counts.total(of: [one, signedOut]) == 3)
        counts.prune(keeping: [one])
        #expect(counts.total(of: [one, two]) == 3)
    }

    @Test func thePushTakesTheServersCount() async throws {
        defer { try? FileManager.default.removeItem(at: folder) }
        try counts.save(4, of: two)
        try counts.save(9, of: one)
        let transport = StubTransport(
            status: .ok, contentType: "application/json", body: Data(#"{"unread_count":2}"#.utf8))
        let client = APIClient(origin: one.origin, transport: transport)
        #expect(await unread("n1", client: client) == 6)
        #expect(transport.sent.map(\.operationID) == ["getNotificationMarker"])
    }

    @Test func theCountInTheMessageNeedsNoToken() async throws {
        defer { try? FileManager.default.removeItem(at: folder) }
        try counts.save(4, of: two)
        let alert = PushMessage.Alert(id: "n1", sentence: "Hello", unread: 7)
        let total = await PushMessage.unread(
            with: alert, for: one, among: [one, two], counts: counts, client: nil)
        #expect(total == 11)
    }

    @Test func withoutATokenOrAnAnswerThePushIsOneMoreAndOneSentAgainIsNot() async throws {
        defer { try? FileManager.default.removeItem(at: folder) }
        #expect(await unread("n1", client: nil) == nil)
        try counts.save(4, of: two)
        try counts.save(1, of: one)
        #expect(await unread("n1", client: nil) == 6)
        #expect(await unread("n1", client: nil) == 6)
        let refusing = StubTransport(
            status: .unauthorized, contentType: "application/problem+json",
            body: Data(#"{"type":"about:blank","title":"Expired","status":401}"#.utf8))
        #expect(await unread("n2", client: APIClient(origin: one.origin, transport: refusing)) == 7)
        // What the server says next replaces the guess.
        try counts.save(0, of: one)
        #expect(counts.total(of: [one, two]) == 4)
    }
}
