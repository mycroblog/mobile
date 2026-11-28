import API
import Domain
import Foundation
import HTTPTypes
import OpenAPIRuntime
import Testing

/// `APIClient.post(id:)` and `context(of:)` fetch `GET /api/v1/statuses/{id}` and its `/context` without signing in,
/// and turn a post that is gone or not visible (404) and the rate limit (429, with `Retry-After`) into the errors a
/// thread's screen shows.
struct ThreadRequestTests {
    static let origin = URL(string: "https://example.social")!
    static let id = "01890a5d-ac96-774b-bcce-b30209970003"

    static func client(_ transport: StubTransport) -> APIClient {
        APIClient(origin: origin, transport: transport, middlewares: [])
    }

    static func answer(_ status: HTTPResponse.Status, headers: [HTTPField.Name: String] = [:], body: String)
        -> StubTransport
    {
        StubTransport {
            var fields = HTTPFields()
            fields[.contentType] = status == .ok ? "application/json" : "application/problem+json"
            for (name, value) in headers { fields[name] = value }
            return (HTTPResponse(status: status, headerFields: fields), HTTPBody(Data(body.utf8)))
        }
    }

    static func problem(_ status: Int) -> String {
        #"{"type": "about:blank", "title": "Problem", "status": \#(status)}"#
    }

    /// The URL a request was sent to: its path is relative to the base URL of the API.
    static func url(of sent: StubTransport.Sent) -> String {
        let base = sent.baseURL.absoluteString
        return (base.hasSuffix("/") ? String(base.dropLast()) : base) + (sent.request.path ?? "")
    }

    /// The error that `request` threw, or nil when it returned.
    static func error(of request: () async throws -> Void) async -> TimelineLoadError? {
        do {
            try await request()
            return nil
        } catch let error as TimelineLoadError {
            return error
        } catch {
            Issue.record("threw \(error), not a TimelineLoadError")
            return nil
        }
    }

    @Test func thePostIsReadFromItsPath() async throws {
        let transport = StubTransport(
            status: .ok,
            contentType: "application/json",
            body: try SharedFixture.data("thread/status.json")
        )

        let page = try await Self.client(transport).post(id: Self.id)

        #expect(page.entryIDs == [Self.id])
        let sent = try #require(transport.sent.first)
        #expect(sent.request.method == .get)
        #expect(Self.url(of: sent) == "https://example.social/api/v1/statuses/\(Self.id)")
        #expect(sent.request.headerFields[.authorization] == nil)
    }

    @Test func theContextIsReadFromItsPath() async throws {
        let transport = StubTransport(
            status: .ok,
            contentType: "application/json",
            body: try SharedFixture.data("thread/context.json")
        )

        let context = try await Self.client(transport).context(of: Self.id)

        #expect(context.ancestorIDs.count == 2)
        #expect(context.descendantIDs.count == 4)
        let sent = try #require(transport.sent.first)
        #expect(Self.url(of: sent) == "https://example.social/api/v1/statuses/\(Self.id)/context")
        #expect(sent.request.headerFields[.authorization] == nil)
    }

    @Test func aPostThatIsGoneIsNotFound() async {
        let transport = Self.answer(.notFound, body: Self.problem(404))

        #expect(await Self.error { _ = try await Self.client(transport).post(id: Self.id) } == .notFound)
        #expect(await Self.error { _ = try await Self.client(transport).context(of: Self.id) } == .notFound)
    }

    @Test func theRateLimitSaysWhenToRetry() async {
        let transport = Self.answer(.tooManyRequests, headers: [.retryAfter: "30"], body: Self.problem(429))

        #expect(
            await Self.error { _ = try await Self.client(transport).post(id: Self.id) }
                == .rateLimited(retryAfter: 30)
        )
        #expect(
            await Self.error { _ = try await Self.client(transport).context(of: Self.id) }
                == .rateLimited(retryAfter: 30)
        )
    }
}
