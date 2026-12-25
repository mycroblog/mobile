import Domain
import Foundation
import SwiftUI
import Testing

@testable import Features

/// The compact layout of the lists of posts is a choice (#246): without it a post is what it was.
@MainActor
struct CompactPostsTests {
    private let item = TimelineItem(
        id: "1", post: Post(id: "1", accountID: "author", createdAt: Date(timeIntervalSince1970: 0), content: []),
        author: StubSocial.person("author"))

    private func post(compact: Bool? = nil) -> PostView {
        var post = PostView(
            item: item, isContentOpen: false, isMediaShown: false, toggleContent: {}, toggleMedia: {}, open: {})
        if let compact { post.isCompact = compact }
        return post
    }

    @Test func theChoiceIsKeptForTheDeviceUnderOneName() {
        #expect(CompactPosts.key == "display.compactPosts")
    }

    @Test func thePresentLayoutIsTheDefault() {
        #expect(!EnvironmentValues().compactPosts)
        #expect(!post().isCompact)
        let controls = SocialPostControls(
            model: StubSocial().model, presenter: PostPresenter(), item: item, open: { _ in }, contentVisible: true)
        #expect(controls.showsActions)
    }

    /// A row compares as SwiftUI does: one that compares equal is not drawn again.
    @Test func aChangeOfTheChoiceDrawsThePostAgain() {
        #expect(post() == post())
        #expect(post() == post(compact: false))
        #expect(post(compact: true) == post(compact: true))
        #expect(post() != post(compact: true))
    }
}
