// The thread around a post (`GET /statuses/{id}/context`): its ancestors, the post, and its descendants, in the order
// a client shows them with each one's role and reply depth. The order and depths are pinned by shared/fixtures/thread.
import Foundation

/// The place of a post in the thread shown around the opened post.
public enum ThreadRole: String, Sendable, Hashable, Codable {
    /// A post the opened post replies to, directly or through others.
    case ancestor
    /// The opened post.
    case focus
    /// A reply to the opened post, or to one of its replies.
    case descendant
}

/// One post of a thread as a client lists it: its ID, its role and its reply depth.
public struct ThreadEntry: Sendable, Hashable, Codable, Identifiable {
    public var id: String
    public var role: ThreadRole
    /// How deep the post is indented as a reply: 0 for the ancestors and the opened post, one more than the post a
    /// descendant replies to, and 1 when that post is not in the thread.
    public var depth: Int

    public init(id: String, role: ThreadRole, depth: Int) {
        self.id = id
        self.role = role
        self.depth = depth
    }

    /// The entries of the thread of the post `focus`: `ancestors` oldest first at depth 0, the post at depth 0, then
    /// `descendants` in the server's order, each one deeper by one than the post or descendant it replies to, and at
    /// depth 1 when that one is not in the thread.
    public static func entries(focus: Post, ancestors: [Post], descendants: [Post]) -> [ThreadEntry] {
        var entries = ancestors.map { ThreadEntry(id: $0.id, role: .ancestor, depth: 0) }
        entries.append(ThreadEntry(id: focus.id, role: .focus, depth: 0))
        var depths: [String: Int] = [focus.id: 0]
        for post in descendants {
            let depth = post.inReplyToID.flatMap { depths[$0] }.map { $0 + 1 } ?? 1
            depths[post.id] = depth
            entries.append(ThreadEntry(id: post.id, role: .descendant, depth: depth))
        }
        return entries
    }
}

/// The thread around a post as the server answers it: the records of its ancestors and descendants and their
/// authors, and the order of each.
public struct ThreadContext: Sendable, Hashable {
    public var posts: [Post]
    public var accounts: [Account]
    /// The IDs of the ancestors, oldest first.
    public var ancestorIDs: [String]
    /// The IDs of the descendants, in the server's order (depth first, in posting order).
    public var descendantIDs: [String]

    public init(posts: [Post], accounts: [Account], ancestorIDs: [String], descendantIDs: [String]) {
        self.posts = posts
        self.accounts = accounts
        self.ancestorIDs = ancestorIDs
        self.descendantIDs = descendantIDs
    }

    /// The entries of the thread of `focus` (see ``ThreadEntry/entries(focus:ancestors:descendants:)``); an ID whose
    /// post is missing from `posts` is left out.
    public func entries(focus: Post) -> [ThreadEntry] {
        let byID = Dictionary(posts.map { ($0.id, $0) }, uniquingKeysWith: { _, last in last })
        return ThreadEntry.entries(
            focus: focus,
            ancestors: ancestorIDs.compactMap { byID[$0] },
            descendants: descendantIDs.compactMap { byID[$0] })
    }
}

/// What a thread shows of one of its posts: the post with its author, its role and its reply depth.
public struct ThreadItem: Sendable, Hashable, Identifiable {
    public var entry: ThreadEntry
    public var post: Post
    public var author: Account

    public init(entry: ThreadEntry, post: Post, author: Account) {
        self.entry = entry
        self.post = post
        self.author = author
    }

    public var id: String { entry.id }

    /// The item as a list of posts shows it.
    public var timelineItem: TimelineItem { TimelineItem(id: post.id, post: post, author: author) }
}
