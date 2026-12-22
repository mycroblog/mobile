import Domain

/// What a row shows of a post: all of it, or a part of an opened article.
nonisolated enum PostPart: Hashable {
    case whole
    /// The author, the title and the summary.
    case opening
    /// The block of the body at an index.
    case block(Int)
    /// What follows the body, with the actions.
    case closing

    var isLast: Bool { self == .whole || self == .closing }
}

/// A row of a thread. The opened article has one row for each block of its body, so that the list lays out only those
/// near the screen and the reading position is kept to the block; any other post is one row.
struct ThreadRow: Identifiable {
    let item: ThreadItem
    let part: PostPart

    /// The first row of a post has the ID of the post, which opening its thread scrolls to.
    var id: String {
        switch part {
        case .whole, .opening: item.id
        case .block(let index): "\(item.id)#\(index)"
        case .closing: "\(item.id)#end"
        }
    }

    /// The rows of `items`, where `isOpen` and `isMediaShown` say what the reader revealed of a post.
    static func rows(
        of items: [ThreadItem], isOpen: (ThreadItem) -> Bool, isMediaShown: (ThreadItem) -> Bool
    ) -> [ThreadRow] {
        items.flatMap { item -> [ThreadRow] in
            let post = item.post
            let hidden = (item.timelineItem.isContentHidden || post.filterLabel != nil) && !isOpen(item)
            guard item.entry.role == .focus, post.article != nil, !hidden, !post.isSensitive || isMediaShown(item)
            else { return [ThreadRow(item: item, part: .whole)] }
            let parts = [.opening] + post.content.indices.map(PostPart.block) + [.closing]
            return parts.map { ThreadRow(item: item, part: $0) }
        }
    }
}
