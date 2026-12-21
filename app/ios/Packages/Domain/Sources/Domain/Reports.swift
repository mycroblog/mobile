import Foundation

public enum ReportReason: String, Sendable, CaseIterable {
    case spam, legal, violation, other
}

public struct ReportRule: Sendable, Identifiable {
    public let id: String
    public let text: String
    public let hint: String?

    public init(id: String, text: String, hint: String?) {
        self.id = id
        self.text = text
        self.hint = hint
    }
}

public enum ReportTarget: Sendable, Equatable {
    case person(Account)
    case event(organizer: String, id: String, title: String)
    case voice(host: String, id: String, title: String)

    public var accountID: String {
        switch self {
        case .person(let account): account.id
        case .event(let organizer, _, _): organizer
        case .voice(let host, _, _): host
        }
    }

    public var remote: String? {
        guard case .person(let account) = self, let name = account.handle else { return nil }
        let parts = name.split(separator: "@")
        return parts.count == 2 ? String(parts[1]) : nil
    }
}

public struct ReportDraft: Sendable, Equatable {
    public let target: ReportTarget
    public var reason = ReportReason.other
    public var posts = Set<String>()
    public var rules = Set<String>()
    public var comment = ""
    public var forward = false

    public init(_ target: ReportTarget, post: Post? = nil) {
        self.target = target
        if let post, post.accountID == target.accountID { posts.insert(post.id) }
    }

    public var valid: Bool {
        if !posts.isEmpty {
            guard case .person = target, posts.count <= 20 else { return false }
        }
        return (!forward || target.remote != nil)
            && (reason == .violation ? (1...20).contains(rules.count) : rules.isEmpty)
            && comment.unicodeScalars.count <= 1000
    }
}
