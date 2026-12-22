import Domain
import Testing

@testable import Features

/// The opened article is a row for each block of its body, and every other post is one row.
@MainActor
struct ThreadRowTests {
    private func item(_ id: String, _ role: ThreadRole, article: Bool = true, sensitive: Bool = false) -> ThreadItem {
        var post = Post(
            id: id, accountID: "a", createdAt: .now,
            content: PostContentParser.blocks(html: "<p>One</p><p>Two</p>", emojis: []), isSensitive: sensitive)
        post.article = article ? PostArticle(title: "Title", summary: "Summary") : nil
        let author = Account(id: "a", displayName: [], handle: "@ann", avatar: nil)
        return ThreadItem(entry: ThreadEntry(id: id, role: role, depth: 0), post: post, author: author)
    }

    private func ids(_ items: [ThreadItem], open: Bool = false, media: Bool = false) -> [String] {
        ThreadRow.rows(of: items, isOpen: { _ in open }, isMediaShown: { _ in media }).map(\.id)
    }

    @Test func onlyTheOpenedArticleIsSplit() {
        let items = [item("a", .ancestor), item("f", .focus), item("d", .descendant)]
        #expect(ids(items) == ["a", "f", "f#0", "f#1", "f#end", "d"])
        #expect(ids([item("f", .focus, article: false)]) == ["f"])
    }

    @Test func aHiddenArticleIsOneRowUntilTheReaderShowsIt() {
        let article = item("f", .focus, sensitive: true)
        #expect(ids([article]) == ["f"])
        #expect(ids([article], media: true) == ["f", "f#0", "f#1", "f#end"])
        var filtered = item("f", .focus)
        filtered.post.filterTitles = ["word"]
        #expect(ids([filtered]) == ["f"])
        #expect(ids([filtered], open: true).count == 4)
    }
}
