import Foundation

public struct ProfileFieldInput: Sendable, Equatable {
    public var name: String
    public var value: String
    public init(_ name: String = "", _ value: String = "") {
        self.name = name
        self.value = value
    }
}

public struct ProfileDraft: Sendable, Equatable {
    public var name = ""
    public var bio = ""
    public var fields = [ProfileFieldInput]()
    public var locked = false
    public var bot = false
    public var discoverable = false
    public var indexable = false
    public var aiOptOut = false
    /// nil leaves the feed coupled to search indexing.
    public var feed: Bool?
    public var follows = "public"
    public var domains = ""
    public var aiPolicy: String?
    /// nil keeps the image. Empty removes it.
    public var avatar: Data?
    public var header: Data?

    public init() {}

    public static func imageMIME(_ bytes: Data) -> String {
        switch String(decoding: bytes.prefix(6), as: UTF8.self) {
        case "GIF87a", "GIF89a": "image/gif"
        default: "image/jpeg"
        }
    }

    public var websites: [String] {
        domains.components(separatedBy: .newlines).map { $0.trimmingCharacters(in: .whitespaces) }.filter {
            !$0.isEmpty
        }
    }

    public var valid: Bool {
        name.unicodeScalars.count <= 30 && bio.unicodeScalars.count <= 500 && websites.count <= 100 && fields.count <= 4
            && fields.allSatisfy { $0.name.unicodeScalars.count <= 255 && $0.value.unicodeScalars.count <= 255 }
    }
}

public struct ProfileField: Codable, Equatable, Sendable {
    public let name: String
    public let value: [ContentBlock]

    public init(name: String, value: [ContentBlock]) {
        self.name = name
        self.value = value
    }
}

/// The voice room the account is in now.
public struct ProfileRoom: Codable, Equatable, Sendable {
    public let id: String
    public let name: String
    public let role: String
    public let participants: Int

    public init(id: String, name: String, role: String, participants: Int) {
        self.id = id
        self.name = name
        self.role = role
        self.participants = participants
    }
}

public struct ProfileDetails: Codable, Equatable, Sendable {
    public var header: URL?
    public var joined: Date?
    public var bot = false
    public var badges = [String]()
    public var fields = [ProfileField]()
    public var moved: Account?
    public var unavailable = false
    public var room: ProfileRoom?
    public var posts: Int64?
    public var requests: Int64?

    public init() {}
}

public struct ProfileTag: Identifiable, Sendable {
    public let name: String
    public let count: Int64
    public let lastUsed: Date?
    public var id: String { name }

    public init(name: String, count: Int64, lastUsed: Date?) {
        self.name = name
        self.count = count
        self.lastUsed = lastUsed
    }
}
