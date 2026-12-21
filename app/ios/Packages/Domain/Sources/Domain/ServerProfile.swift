import Foundation

/// Server-provided prose stays separate from app-owned labels and from actionable URLs.
public struct ServerProfile: Sendable {
    public let name: String
    public let domain: String
    public let version: String
    public var introduction: String?
    public var image: URL?
    public var imageAlt: String?
    public var members: Int?
    public var startedAt: Date?
    public var closure: (message: String?, closesAt: Date, exportUntil: Date)?
    public var rules: [(text: String, hint: String?)] = []
    public var contact: String?
    public var email: String?
    public var terms: URL?
    public var privacy: URL?
    public var commerce: URL?
    public var status: URL?
    public var source: URL?

    public init(name: String, domain: String, version: String) {
        self.name = name
        self.domain = domain
        self.version = version
    }

    public static func webURL(_ raw: String?) -> URL? {
        guard let raw, let url = URL(string: raw), ["https", "http"].contains(url.scheme?.lowercased() ?? ""),
            url.host?.isEmpty == false, url.user == nil, url.password == nil
        else { return nil }
        return url
    }
}
