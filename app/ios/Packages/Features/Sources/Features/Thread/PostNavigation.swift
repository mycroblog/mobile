import Domain
import Foundation

/// A selected timeline post or notification and the posts opened from its thread, pushed over it.
/// A scene keeps one per destination and restores it with the scene (ADR-0009 §3), so a width change and the end of
/// the process keep the open post.
public struct PostNavigation: Hashable, Sendable, RawRepresentable {
    /// The selected row ID, a post ID on timelines and a notification ID on Notifications.
    public private(set) var selection: String?
    /// A screen other than a post, opened from the list with what was opened over it.
    struct PageDetail: Hashable, Sendable, Codable {
        let root: SocialRoute
        var path: [SocialRoute] = []
    }

    private(set) var page: PageDetail?
    var pagePath: [SocialRoute] {
        get { page?.path ?? [] }
        set { page?.path = newValue }
    }
    /// The posts whose threads are open.
    var openPosts: Set<String> {
        Set([selection].compactMap { $0 } + openScreens.compactMap { if case .thread(let id) = $0 { id } else { nil } })
    }
    /// The screens that are open, but for the selection.
    var openScreens: [SocialRoute] { path + (page.map { [$0.root] + $0.path } ?? []) }
    /// Whether anything is open over the list.
    public var isOpen: Bool { selection != nil || page != nil }

    /// Opens a screen from the list, in place of what was open.
    mutating func openPage(_ route: SocialRoute) {
        close()
        page = PageDetail(root: route)
    }

    /// Opens a screen over what is open.
    mutating func push(_ route: SocialRoute) {
        if page != nil {
            pagePath.append(route)
        } else if selection != nil {
            path.append(route)
        } else {
            openPage(route)
        }
    }

    /// The screens opened from the thread, in the order they were opened; a post is a thread. The links of a screen add
    /// their own values to it, so it holds nothing but routes.
    var path: [SocialRoute]

    init(selection: String? = nil, path: [SocialRoute] = []) {
        self.selection = selection
        self.path = selection == nil ? [] : path
    }

    /// Opens the row in place of what was open.
    public mutating func open(_ rowID: String) {
        page = nil
        selection = rowID
        path = []
    }

    /// Opens the post `postID` over what is open.
    public mutating func push(_ postID: String) {
        guard isOpen else { return open(postID) }
        push(.thread(postID))
    }

    /// Closes every open post: the list alone is shown.
    public mutating func close() {
        page = nil
        selection = nil
        path = []
    }

    /// Closes the post on top: the last one opened from a thread, or the one opened from the list.
    public mutating func back() {
        if !pagePath.isEmpty {
            pagePath.removeLast()
        } else if !path.isEmpty {
            path.removeLast()
        } else {
            close()
        }
    }

    /// The screen on top other than a post, or nil when the list or a post is.
    var topRoute: SocialRoute? {
        if let page { return page.path.last ?? page.root }
        if case .thread = path.last { return nil }
        return path.last
    }

    /// What is open as the values of one stack over the list. The list of `notifications`
    /// selects notifications, a timeline selects posts.
    func routes(notifications: Bool) -> [SocialRoute] {
        if let page { return [page.root] + page.path }
        guard let selection else { return [] }
        return [notifications ? .notification(selection) : .thread(selection)] + path
    }

    /// Takes what the reader did to that stack: went back, or followed a link.
    mutating func show(_ routes: [SocialRoute], notifications: Bool) {
        guard let first = routes.first else { return close() }
        let current = self.routes(notifications: notifications).first
        if first != current { openPage(first) }
        if page != nil { pagePath = Array(routes.dropFirst()) } else { path = Array(routes.dropFirst()) }
    }

    /// What of the navigation the IDs of the open posts do not say.
    private struct Details: Codable {
        var page: PageDetail?
        /// The screens over the selection, when any of them is not a post.
        var path: [SocialRoute]?

        var isEmpty: Bool { page == nil && path == nil }
    }

    /// `+` when anything is open, else `-`, then the IDs of the open posts, separated by spaces,
    /// and after a tab the details, when there are any.
    public init?(rawValue: String) {
        let fields = rawValue.split(separator: "\t", maxSplits: 1)
        guard let stack = fields.first else { return nil }
        let parts = stack.split(separator: " ").map(String.init)
        guard let flag = parts.first, flag == "+" || flag == "-" else { return nil }
        let details =
            fields.count == 2
            ? Data(base64Encoded: String(fields[1])).flatMap { try? JSONDecoder().decode(Details.self, from: $0) } : nil
        guard flag == "+" else {
            self.init()
            return
        }
        let ids = parts.dropFirst()
        self.init(selection: ids.first, path: details?.path ?? ids.dropFirst().map(SocialRoute.thread))
        if selection == nil { page = details?.page }
    }

    public var rawValue: String {
        let posts = path.compactMap { if case .thread(let id) = $0 { id } else { nil } }
        let stack = ([isOpen ? "+" : "-"] + [selection].compactMap { $0 } + posts).joined(separator: " ")
        let details = Details(page: page, path: posts.count == path.count ? nil : path)
        // Values with a raw value are compared by it, so equal navigations need equal text.
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        guard !details.isEmpty, let data = try? encoder.encode(details) else { return stack }
        return stack + "\t" + data.base64EncodedString()
    }
}
