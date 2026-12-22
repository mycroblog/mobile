import Foundation

public struct PostingDefaults: Sendable, Hashable, Codable {
    public let visibility: PostVisibility
    public let language: String
    public let requireDescription: Bool
    public let singleUser: Bool
    public var restrictedArticles: Bool?
    public let limit: Int?
    public let rules: [String: PostRule]
    public let locale: String?
    public let timeZone: String?

    public init(
        visibility: PostVisibility, language: String = "", requireDescription: Bool = false,
        singleUser: Bool = false, limit: Int? = nil, rules: [String: PostRule] = [:],
        locale: String? = nil, timeZone: String? = nil
    ) {
        self.visibility = visibility == .local && singleUser ? .private : visibility
        self.language = language
        self.requireDescription = requireDescription
        self.singleUser = singleUser
        self.limit = limit
        self.rules = rules
        self.locale = locale
        self.timeZone = timeZone
    }

    public func visibility(for requested: PostVisibility?, constrainedBy parent: PostVisibility?) -> PostVisibility {
        let value = requested ?? visibility
        let preferred = value == .local && singleUser ? PostVisibility.private : value
        if parent == .direct || preferred == .direct { return .direct }
        if parent == .private || preferred == .private { return .private }
        if let parent, parent != .public {
            if parent == .local && singleUser { return .private }
            if preferred != .public && preferred != parent { return .private }
            return parent
        }
        return preferred
    }
}

extension PostDraft {
    public var rules: [String: PostRule] {
        get { policyJSON.flatMap { try? JSONDecoder().decode([String: PostRule].self, from: $0) } ?? [:] }
        set { policyJSON = newValue.isEmpty ? nil : try? JSONEncoder().encode(newValue) }
    }

    public var needsDescriptions: Bool {
        media.contains { $0.description.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
            || savedMedia?.contains { $0.description.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty } == true
    }

    public mutating func apply(_ defaults: PostingDefaults, requested: PostVisibility? = nil) {
        guard eventID == nil, serverID == nil, editingArticleID == nil else { return }
        visibility = defaults.visibility(for: requested, constrainedBy: quoteVisibility ?? replyVisibility)
        language = LanguageNames.forNewPosts(defaults.language)
        rules = defaults.rules
    }
}

public struct ComposerEmoji: Identifiable, Sendable {
    public var id: String { shortcode }
    public let shortcode: String
    public let aliases: [String]
    public let category: String?
    public let image: URL?
    public let staticImage: URL?
    public var code: String { ":" + shortcode + ":" }
    public var custom: CustomEmoji? {
        guard let image else { return nil }
        return CustomEmoji(shortcode: shortcode, url: image, staticURL: staticImage ?? image)
    }

    public init(shortcode: String, aliases: [String], category: String?, image: URL?, staticImage: URL? = nil) {
        self.shortcode = shortcode
        self.aliases = aliases
        self.category = category
        self.image = image
        self.staticImage = staticImage
    }
}

/// Only an explicit share link on the chosen account's server may supply a server-local post ID.
public struct SharedLink: Sendable {
    public let text: String
    public let visibility: PostVisibility?
    public let target: String?
    public let isURI: Bool
    public let isReply: Bool

    public init?(_ url: URL, for origin: URL) {
        guard url.scheme?.lowercased() == "https", origin.scheme?.lowercased() == "https",
            url.host()?.lowercased() == origin.host()?.lowercased(), (url.port ?? 443) == (origin.port ?? 443),
            url.user() == nil, url.password() == nil, url.path == "/share",
            var parts = URLComponents(url: url, resolvingAgainstBaseURL: false)
        else { return nil }
        parts.percentEncodedQuery = parts.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%20")
        var fields: [String: String] = [:]
        for item in parts.queryItems ?? [] {
            fields[item.name] = (item.value ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        }
        let body = fields["text"] ?? ""
        let title = fields["title"] ?? ""
        text = [body.hasPrefix(title) ? "" : title, body, fields["url"] ?? ""].filter { !$0.isEmpty }.joined(
            separator: "\n")
        visibility = fields["visibility"].flatMap(PostVisibility.init(rawValue:))
        let key = ["replyId", "replyUri", "quoteId", "quoteUri", "renoteId", "renoteUri"].first {
            fields[$0]?.isEmpty == false
        }
        target = key.flatMap { fields[$0] }
        isURI = key?.hasSuffix("Uri") == true
        isReply = key?.hasPrefix("reply") == true
    }
}

extension PostDraft {
    /// A remote quote has to federate. Keep an incompatible default for the user to resolve explicitly.
    public var quoteVisibilities: [PostVisibility] {
        guard quoteID != nil else { return PostVisibility.allCases }
        let source = quoteVisibility ?? replyVisibility
        guard source != .direct else { return [] }
        return Self.audiences(for: source).filter {
            Self.audiences(for: replyVisibility).contains($0)
                && (quoteIsRemote != true || $0 == .public || $0 == .unlisted)
        }
    }

    public var hasValidQuoteVisibility: Bool {
        quoteID == nil || (eventID == nil && quoteVisibilities.contains(visibility))
    }

    private static func audiences(for replyVisibility: PostVisibility?) -> [PostVisibility] {
        let allowed: [PostVisibility] =
            switch replyVisibility {
            case .direct: [.direct]
            case .private: [.private, .direct]
            case .local: [.local, .private, .direct]
            case .unlisted: [.unlisted, .private, .direct]
            case .public, nil: PostVisibility.allCases
            }
        return allowed
    }

    public func allowedVisibilities(singleUser: Bool) -> [PostVisibility] {
        Self.audiences(for: replyVisibility).filter {
            (!singleUser || $0 != .local) && (article == nil || $0 != .direct) && quoteVisibilities.contains($0)
        }
    }
}

public struct DeliveredMessage: Sendable {
    public static let notification = Notification.Name("mycroblog.messageDelivered")
    public let context: ReaderContext
    public let draftID: String
    public let postID: String

    public init(context: ReaderContext, draftID: String, postID: String) {
        self.context = context
        self.draftID = draftID
        self.postID = postID
    }
}
