import API
import Domain
import Foundation
import Testing

struct QuoteTests {
    private func status() throws -> [String: Any] {
        let bytes = try SharedFixture.data("thread/status.json")
        var result = try #require(JSONSerialization.jsonObject(with: bytes) as? [String: Any])
        result["boosted"] = false
        return result
    }

    private func decode(_ value: [String: Any]) throws -> Post {
        let data = try JSONSerialization.data(withJSONObject: value)
        return try #require(try PostPage(decodingStatusJSON: data).items.first?.post)
    }

    private func quoting(_ source: [String: Any], state: String) throws -> Post {
        var outer = try status()
        outer["id"] = "quote"
        outer["quote"] = ["state": state, "quoted_status": source]
        return try decode(outer)
    }

    @Test(arguments: ["accepted", "legacy", "muted_account", "blocked_domain"])
    func previewsShowOneLevelAndKeepDisclosureReasons(state: String) throws {
        var original = try status()
        original["quote"] = ["state": "accepted", "quoted_status": try status()]
        let post = try quoting(original, state: state)
        let quote = try #require(post.quote)
        #expect(quote.isAvailable)
        #expect(quote.requiresReveal == ["muted_account", "blocked_domain"].contains(state))
        #expect(quote.author?.handle == "@carol")
        #expect(quote.content.plainText == "the post")
        #expect(post.actions?.quotedPostID == quote.postID)
        #expect(!post.hasUnshownParts)
        #expect(try JSONDecoder().decode(Post.self, from: JSONEncoder().encode(post)) == post)
        original["spoiler_text"] = "Warning"
        original["filtered"] = [["filter": ["id": "id", "title": "Sports"], "keyword_matches": ["cup"]]]
        let folded = try #require(try quoting(original, state: state).quote)
        #expect(folded.requiresReveal)
        #expect(folded.filterLabel == "Sports")
        #expect(folded.contentWarning?.plainText == "Warning")
    }

    @Test(arguments: ["pending", "rejected", "revoked", "deleted", "unauthorized", "blocked_account"])
    func unavailableStateDropsEvenUnexpectedEmbeddedContent(state: String) throws {
        let post = try quoting(status(), state: state)
        let quote = try #require(post.quote)
        #expect(quote.state == state)
        #expect(!quote.isAvailable)
        #expect(quote.author == nil)
        #expect(quote.content.isEmpty)
        #expect(post.actions?.quotedPostID == nil)
    }

    @Test func supportsLegacyCacheAndRejectsIneligibleSources() throws {
        var json = try status()
        json["visibility"] = "private"
        let post = try decode(json)
        #expect(post.canQuote(by: post.accountID))
        #expect(!post.canQuote(by: "someone-else"))
        #expect(try JSONDecoder().decode(Post.self, from: JSONEncoder().encode(post)).quote == nil)
        for field in ["direct", "private"] {
            json["visibility"] = field
            json["event_board"] = ["event_id": "board"]
            #expect(try !decode(json).canQuote(by: post.accountID))
        }
        var blocked = post
        blocked.actions?.allowsQuote = false
        #expect(!blocked.canQuote(by: post.accountID))
    }

    @Test func remoteQuotesNeverWidenAPrivateDefault() throws {
        var draft = PostDraft()
        draft.quoteID = "remote"
        draft.quoteVisibility = .unlisted
        draft.quoteIsRemote = true
        draft.apply(PostingDefaults(visibility: .private))
        #expect(draft.visibility == .private)
        #expect(!draft.hasValidQuoteVisibility)
        #expect(draft.allowedVisibilities(singleUser: false) == [.unlisted])
        draft.visibility = .unlisted
        #expect(draft.hasValidQuoteVisibility)
        draft.replyVisibility = .private
        #expect(draft.quoteVisibilities.isEmpty)
        draft.quoteIsRemote = false
        #expect(draft.quoteVisibilities == [.private, .direct])
        #expect(try JSONDecoder().decode(PostDraft.self, from: JSONEncoder().encode(draft)) == draft)
    }
}
