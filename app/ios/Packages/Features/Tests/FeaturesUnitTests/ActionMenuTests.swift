import Domain
import Foundation
import Testing

@testable import Features

/// An open menu is replaced, and scrolled back to its top, when its items differ. They may only when the post does.
@MainActor struct ActionMenuTests {
    private let post: Post = {
        var post = Post(id: "p", accountID: "a", url: URL(string: "https://a.example/p"), createdAt: .now, content: [])
        post.actions = PostActions(
            favourited: false, boosted: false, bookmarked: false, allowsBoost: true, allowsReply: true, mentions: [:])
        return post
    }()

    private func items(
        _ post: Post, viewer: String = "me", pending: Bool = false, mutesServers: Bool = true
    ) -> [[ActionMenuItem<PostChoice>]] {
        PostMenu(
            post: post, author: Account(id: "a", displayName: [], handle: "@a@other.example", avatar: nil),
            viewerID: viewer, contentVisible: true, writes: true, pending: pending, mutesServers: mutesServers
        ).groups
    }

    private func choices(_ groups: [[ActionMenuItem<PostChoice>]]) -> [PostChoice] { groups.joined().map(\.choice) }

    @Test func whatOthersDoWithAPostLeavesItsMenuAlone() {
        var counted = post
        counted.counts = PostCounts(replies: 3, boosts: 4, favourites: 5)
        counted.actions?.favourited = true
        counted.actions?.boosted = true
        for viewer in ["me", "a"] {
            #expect(items(counted, viewer: viewer) == items(post, viewer: viewer))
            #expect(items(post, viewer: viewer, pending: true) == items(post, viewer: viewer))
        }
    }

    @Test func whatTheReaderChangedShowsInTheMenu() {
        var changed = post
        changed.actions?.bookmarked = true
        changed.actions?.muted = true
        #expect(choices(items(post)).contains(.bookmark(true)))
        #expect(choices(items(changed)).contains(.bookmark(false)))
        #expect(choices(items(changed)).contains(.muteThread(false)))
    }

    @Test func offersEditingToTheAuthorAndModerationToOthers() {
        let own = choices(items(post, viewer: "a"))
        #expect(own.contains(.edit) && own.contains(.delete) && own.contains(.pin(true)))
        #expect(!own.contains(.report))
        let other = choices(items(post))
        #expect(other.contains(.report) && other.contains(.muteServer("other.example")))
        #expect(!other.contains(.delete))
        #expect(!choices(items(post, mutesServers: false)).contains(.muteServer("other.example")))
    }

    @Test func offersTheHistoryOfAnEditedPostAndTheBoardOfAnEvent() {
        #expect(!choices(items(post)).contains(.history))
        var edited = post
        edited.editedAt = .now
        #expect(choices(items(edited)).contains(.history))

        #expect(!choices(items(post)).contains(.board("e")))
        var onBoard = post
        onBoard.eventID = "e"
        for viewer in ["me", "a"] { #expect(choices(items(onBoard, viewer: viewer)).contains(.board("e"))) }
    }

    @Test func theMenuOfAProfileFollowsTheRelationship() {
        func choices(_ relationship: Relationship) -> [ProfileChoice] {
            ProfileMenu(relationship: relationship, server: nil, pending: false).groups.joined().map(\.choice)
        }
        let stranger = Relationship(
            following: false, requested: false, followsYou: false, muting: false, blocking: false)
        let blocked = Relationship(
            following: false, requested: false, followsYou: true, muting: true, blocking: true)
        #expect(choices(stranger) == [.note, .change(.subscribe), .mute, .block, .report])
        #expect(choices(blocked) == [.note, .removeFollower, .change(.unmute), .change(.unblock), .report])
    }
}
