import API
import Domain
import Foundation
import HTTPTypes
import OpenAPIRuntime
import Testing

/// The recordings of shared/fixtures/store, which the scenes of the store screenshots play, answer what the scenes read
/// in every language of the app.
struct StoreRecordingTests {
    static let languages = ["de", "en", "es", "fr", "ja", "pt-BR", "zh-Hans", "zh-Hant"]
    /// A Wednesday.
    static let now = Date(timeIntervalSince1970: 1_798_020_000)

    /// Answers from the recording, and refuses what is not in it.
    struct Playback: ClientTransport {
        let answers: RecordedAnswers

        func send(_ request: HTTPRequest, body: HTTPBody?, baseURL: URL, operationID: String) async throws
            -> (HTTPResponse, HTTPBody?)
        {
            let parts = (request.path ?? "").split(separator: "?", maxSplits: 1).map(String.init)
            let query = parts.count > 1 ? parts[1] : nil
            guard
                let answer = answers.answer(
                    method: request.method.rawValue, path: baseURL.path() + (parts.first ?? ""), query: query)
            else { throw Unrecorded(request: "\(request.method) \(request.path ?? "")") }
            return (HTTPResponse(status: .ok, headerFields: [.contentType: "application/json"]), HTTPBody(answer))
        }
    }

    struct Unrecorded: Error { let request: String }

    @Test(arguments: languages)
    func theScenesReadTheirAnswers(_ language: String) async throws {
        let answers = try RecordedAnswers(SharedFixture.data("store/\(language).json"), now: Self.now)
        let ids = answers.ids
        let me = try #require(ids["me"])
        let origin = try #require(URL(string: "https://social.example"))
        let client = APIClient(origin: origin, transport: Playback(answers: answers))

        _ = try await client.instance()
        _ = try await client.preferences()
        _ = try await client.announcements()
        #expect(try await client.signedInAccount().accountID == me)

        let home = try await client.page(of: .home)
        #expect(home.items.first?.id == ids["sea"])
        #expect(home.items.first?.post.media.first?.preview?.absoluteString == "https://social.example/media/sea.png")

        let thread = try #require(ids["thread"])
        #expect(try await client.post(id: thread).items.first?.id == thread)
        #expect(try await client.context(of: thread).descendantIDs.contains(try #require(ids["reply"])))

        let room = try await client.room(try #require(ids["room"]))
        #expect(room.people.count == 3)

        let event = try await client.event(try #require(ids["event"]))
        #expect(event.dates.start == Date(timeIntervalSince1970: 1_798_311_600))

        #expect(try await client.notifications().items.contains { $0.id == ids["notification"] })
        _ = try await client.notificationMarker()

        let people = Array(Set(home.accounts.map(\.id)).subtracting([me]))
        #expect(try await client.relationships(people).count >= people.count)

        _ = try await client.profile(nil)
        _ = try await client.featuredTags(me)
        let posts = try await client.page(.accountPosts(me, .posts))
        #expect(posts.entries.map(\.id) == [try #require(ids["cake"])])
        #expect(posts.pinnedIDs.isEmpty)
        #expect(try await client.organizedEvents(me).isEmpty)
    }
}
