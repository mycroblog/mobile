/// The posts open from a list of posts (#43): the post opened from the list, which the detail column shows at regular
/// width and the stack shows over the list at compact width, and the posts opened from its thread, pushed over it.
/// A scene keeps one per destination above its split view and restores it with the scene (ADR-0009 §3), so a width
/// change and the end of the process keep the open post.
public struct PostNavigation: Hashable, Sendable, RawRepresentable {
    /// The post opened from the list, or nil when none is open.
    public private(set) var selection: String?
    /// The posts opened from the thread, in the order they were opened.
    public var path: [OpenedPost]
    /// Whether the open post is shown over the list in compact width; going back to the list in compact width keeps
    /// the post open beside the list for when the width grows again.
    public var isPostOnTop: Bool

    public init(selection: String? = nil, path: [OpenedPost] = [], isPostOnTop: Bool = true) {
        self.selection = selection
        self.path = selection == nil ? [] : path
        self.isPostOnTop = selection != nil && isPostOnTop
    }

    /// Opens the post `postID` from the list, in place of what was open.
    public mutating func open(_ postID: String) {
        selection = postID
        path = []
        isPostOnTop = true
    }

    /// Opens the post `postID` from a thread, over it.
    public mutating func push(_ postID: String) {
        guard selection != nil else { return open(postID) }
        path.append(OpenedPost(id: postID))
    }

    /// Closes every open post: the list alone is shown.
    public mutating func close() {
        selection = nil
        path = []
        isPostOnTop = false
    }

    /// Closes the post on top: the last one opened from a thread, or the one opened from the list.
    public mutating func back() {
        if path.isEmpty { close() } else { path.removeLast() }
    }

    /// The post on top, or nil when none is open.
    public var top: String? { path.last?.id ?? selection }

    /// `+` when the post is on top in compact width, else `-`, then the IDs of the open posts, separated by spaces.
    public init?(rawValue: String) {
        let parts = rawValue.split(separator: " ").map(String.init)
        guard let flag = parts.first, flag == "+" || flag == "-" else { return nil }
        let ids = parts.dropFirst()
        self.init(
            selection: ids.first, path: ids.dropFirst().map(OpenedPost.init(id:)), isPostOnTop: flag == "+")
    }

    public var rawValue: String {
        ([isPostOnTop ? "+" : "-"] + [selection].compactMap { $0 } + path.map(\.id)).joined(separator: " ")
    }
}

/// A post opened from a thread, as a value of a navigation stack.
public struct OpenedPost: Hashable, Sendable, Codable {
    public var id: String

    public init(id: String) {
        self.id = id
    }
}
