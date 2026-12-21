import Domain
import Foundation

/// A selected timeline post or notification and the posts opened from its thread, pushed over it.
/// A scene keeps one per destination above its split view and restores it with the scene (ADR-0009 §3), so a width
/// change and the end of the process keep the open post.
public struct PostNavigation: Hashable, Sendable, RawRepresentable {
    /// The selected row ID, a post ID on timelines and a notification ID on Notifications.
    public private(set) var selection: String?
    /// The posts opened from the thread, in the order they were opened.
    public var path: [OpenedPost] {
        didSet {
            for post in oldValue where !path.contains(post) {
                positions[post.id] = nil
            }
        }
    }
    /// Belongs to this scene and destination. Updating an offset never changes a navigation path element.
    var positions: [String: ReadingPosition] = [:]
    /// Whether the open post is shown over the list in compact width; going back to the list in compact width keeps
    /// the post open beside the list for when the width grows again.
    public var isPostOnTop: Bool

    public init(selection: String? = nil, path: [OpenedPost] = [], isPostOnTop: Bool = true) {
        self.selection = selection
        self.path = selection == nil ? [] : path
        self.isPostOnTop = selection != nil && isPostOnTop
    }

    /// Opens the row in place of what was open.
    public mutating func open(_ rowID: String) {
        selection = rowID
        positions.removeAll()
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
        positions.removeAll()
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
        let fields = rawValue.split(separator: "\t", maxSplits: 1)
        guard let stack = fields.first else { return nil }
        let parts = stack.split(separator: " ").map(String.init)
        guard let flag = parts.first, flag == "+" || flag == "-" else { return nil }
        let ids = parts.dropFirst()
        self.init(
            selection: ids.first, path: ids.dropFirst().map(OpenedPost.init(id:)), isPostOnTop: flag == "+")
        if selection != nil, fields.count == 2, let data = Data(base64Encoded: String(fields[1])),
            let decoded = try? JSONDecoder().decode([String: ReadingPosition].self, from: data)
        {
            positions = decoded
        }
    }

    public var rawValue: String {
        let stack = ([isPostOnTop ? "+" : "-"] + [selection].compactMap { $0 } + path.map(\.id)).joined(separator: " ")
        guard !positions.isEmpty else { return stack }
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        guard let data = try? encoder.encode(positions) else { return stack }
        return stack + "\t" + data.base64EncodedString()
    }
}

/// A post opened from a thread, as a value of a navigation stack.
public struct OpenedPost: Hashable, Sendable, Codable {
    public var id: String

    public init(id: String) {
        self.id = id
    }
}
