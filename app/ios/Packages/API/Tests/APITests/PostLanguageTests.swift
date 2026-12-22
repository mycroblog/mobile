import API
import Domain
import Foundation
import HTTPTypes
import OpenAPIRuntime
import Synchronization
import Testing

/// An edit that leaves the language out gives the post the account's default, so an edit always names it.
struct PostLanguageTests {
    private let origin = URL(string: "https://example.org")!

    private final class Recorder: ClientTransport {
        let languages = Mutex<[String?]>([])

        func send(_ request: HTTPRequest, body: HTTPBody?, baseURL: URL, operationID: String) async throws
            -> (HTTPResponse, HTTPBody?)
        {
            let data = try await Data(collecting: #require(body), upTo: 100_000)
            let payload = try #require(JSONSerialization.jsonObject(with: data) as? [String: Any])
            languages.withLock { $0.append(payload["language"] as? String) }
            throw URLError(.notConnectedToInternet)
        }
    }

    @Test(arguments: [("", "und"), ("und", "und"), ("fr", "fr")])
    func editingAPostNamesItsLanguage(language: String, sent: String) async {
        let transport = Recorder()
        let post = Post(id: "post", accountID: "account", createdAt: .now, content: [])
        let source = PostSource(text: "Edited", warning: "", language: language)
        _ = try? await APIClient(origin: origin, transport: transport).changePost(post, action: .edit(source))
        #expect(transport.languages.withLock { $0 } == [sent])
    }

    @Test(arguments: [("", "und"), ("und", "und"), ("fr", "fr")])
    func editingAnArticleNamesItsLanguage(language: String, sent: String) async {
        let transport = Recorder()
        var draft = PostDraft()
        draft.article = ArticleDraft(title: "Trip")
        draft.editingArticleID = "article"
        draft.text = "Text"
        draft.language = language
        _ = try? await APIClient(origin: origin, transport: transport)
            .publishArticle(draft, mediaIDs: [], key: "key")
        #expect(transport.languages.withLock { $0 } == [sent])
    }

    @Test func theSourceOfAPostWithoutALanguageHasNone() async throws {
        let transport = StubTransport(
            status: .ok, contentType: "application/json",
            body: Data(#"{"id":"post","text":"Text","spoiler_text":"","language":"und"}"#.utf8))
        #expect(try await APIClient(origin: origin, transport: transport).source("post").language.isEmpty)
    }
}
