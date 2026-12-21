import API
import AppData
import Domain
import Foundation
import XCTest

extension AccountIntegrationTests {
    func testEditScheduleAndPublishAnArticleDraft() async throws {
        let manager = manager()
        let (author, _) = try await signedIn(to: manager, person: "layla")
        let client = try XCTUnwrap(manager.social(for: author)?.service as? APIClient)
        var article = PostDraft()
        article.text = "# On a walk"
        article.article = ArticleDraft(title: "Walk", tags: "nature")
        article.visibility = .unlisted
        let preview = try await client.preview(article)
        XCTAssertFalse(preview.content.isEmpty)
        let id = try await client.saveDraft(article, mediaIDs: [], key: UUID().uuidString)
        do {
            var fetched = try await client.serverDraft(id).draft
            XCTAssertEqual(fetched.article?.title, "Walk")
            fetched.article?.title = "On a walk"
            _ = try await client.saveDraft(fetched, mediaIDs: [], key: UUID().uuidString)
            try await client.scheduleDraft(id, at: .now.addingTimeInterval(86400), key: UUID().uuidString)
            let scheduled = try await client.drafts(scheduled: true, cursor: nil)
            XCTAssertTrue(scheduled.items.contains { $0.id == id })
            try await client.unscheduleDraft(id)
            let published = try await client.publishDraft(id, key: UUID().uuidString)
            let post = try XCTUnwrap(published.items.first?.post)
            XCTAssertEqual(post.article?.title, "On a walk")
            do {
                var editing = try await client.articleSource(post)
                editing.text += "\n\nRevised"
                let changed = try await client.publishArticle(editing, mediaIDs: [], key: UUID().uuidString)
                XCTAssertEqual(changed.items.first?.post.id, post.id)
            } catch {
                try? await client.deletePost(post.id)
                throw error
            }
            try await client.deletePost(post.id)
        } catch {
            try? await client.deleteDraft(id)
            throw error
        }
    }
}
