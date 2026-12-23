import API
import Domain
import Foundation
import HTTPTypes
import OpenAPIRuntime
import Synchronization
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

    /// Answers from the recording of `language`, for what goes through a URL session.
    final class Server: URLProtocol, @unchecked Sendable {
        static let language = Mutex("")

        override class func canInit(with request: URLRequest) -> Bool { true }
        override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
        override func stopLoading() {}

        override func startLoading() {
            guard let url = request.url,
                let answers = try? RecordedAnswers(
                    SharedFixture.data("store/\(Self.language.withLock { $0 }).json")),
                let body = answers.answer(method: request.httpMethod ?? "GET", path: url.path(), query: url.query()),
                let response = HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)
            else {
                client?.urlProtocol(self, didFailWithError: URLError(.resourceUnavailable))
                return
            }
            client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
            client?.urlProtocol(self, didLoad: body)
            client?.urlProtocolDidFinishLoading(self)
        }
    }

    /// Without it no scene has an account: signing in begins with the authorization server.
    @Test func theAppCanSignIn() async throws {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [Server.self]
        let client = OAuthClient(session: URLSession(configuration: configuration))
        let origin = try #require(URL(string: "https://social.example"))
        for language in Self.languages {
            Server.language.withLock { $0 = language }
            #expect(try await client.authorizationServer(at: origin).issuer == origin.absoluteString, "\(language)")
        }
    }

    @Test(arguments: languages)
    func theScenesReadTheirAnswers(_ language: String) async throws {
        let answers = try RecordedAnswers(SharedFixture.data("store/\(language).json"), now: Self.now)
        let ids = answers.ids
        let me = try #require(ids["me"])
        let origin = try #require(URL(string: "https://social.example"))
        let client = APIClient(origin: origin, transport: Playback(answers: answers))

        _ = try await client.instance()
        _ = try await client.preferences()
        _ = try await client.emojiDirectory()
        _ = try await client.page(.conversations)
        _ = try await client.notificationRequestSummary()
        _ = try await client.announcements()
        #expect(try await client.signedInAccount().accountID == me)

        let home = try await client.page(of: .home)
        #expect(home.items.first?.id == ids["sea"])
        #expect(home.items.first?.post.media.first?.preview?.absoluteString == "https://social.example/media/sea.png")

        let thread = try #require(ids["thread"])
        #expect(try await client.post(id: thread).items.first?.id == thread)
        #expect(try await client.context(of: thread).descendantIDs.contains(try #require(ids["reply"])))

        #expect(try await client.rooms(history: false, tag: "", cursor: nil).items.count == 2)
        let room = try await client.room(try #require(ids["room"]))
        #expect(room.people.contains { $0.id == ids["listener"] && !$0.speaker })

        #expect(try await client.events(organizer: nil, ended: false, cursor: nil).items.count == 1)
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
