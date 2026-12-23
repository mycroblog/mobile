import CryptoKit
import Foundation

/// The relay registration selects the account. The web client's path is never a destination.
public struct WebPushPayload: Decodable, Sendable {
    public let notificationID: String
    public let title: String
    public let type: String?
    public let lang: String?
    /// How many notifications are unread now, this one included. An older server does not say.
    public let unreadCount: Int?

    private enum CodingKeys: String, CodingKey {
        case notificationID = "notification_id"
        case title, type, lang
        case unreadCount = "unread_count"
    }

    public init(from decoder: any Decoder) throws {
        let fields = try decoder.container(keyedBy: CodingKeys.self)
        notificationID = try fields.decode(String.self, forKey: .notificationID)
        title = try fields.decode(String.self, forKey: .title)
        type = try fields.decodeIfPresent(String.self, forKey: .type)
        lang = try fields.decodeIfPresent(String.self, forKey: .lang)
        unreadCount = try fields.decodeIfPresent(Int.self, forKey: .unreadCount)
        guard !notificationID.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
            !title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        else { throw PushFormat.invalid }
    }
}

/// What the user read on another device, as the server tells a subscription that asked for it.
public struct ReadElsewhere: Decodable, Sendable {
    private let lastReadID: String?
    private let ids: Set<String>
    public let unreadCount: Int

    private enum CodingKeys: String, CodingKey {
        case type, ids
        case lastReadID = "last_read_id"
        case unreadCount = "unread_count"
    }

    public init(from decoder: any Decoder) throws {
        let fields = try decoder.container(keyedBy: CodingKeys.self)
        guard try fields.decode(String.self, forKey: .type) == "notifications_read" else { throw PushFormat.invalid }
        lastReadID = try fields.decodeIfPresent(String.self, forKey: .lastReadID)?.lowercased()
        ids = Set((try fields.decodeIfPresent([String].self, forKey: .ids) ?? []).map { $0.lowercased() })
        unreadCount = try fields.decode(Int.self, forKey: .unreadCount)
    }

    /// The IDs are UUIDs of version 7, whose text is in the order of their time.
    public func covers(_ id: String) -> Bool {
        let id = id.lowercased()
        return lastReadID.map { id <= $0 } == true || ids.contains(id)
    }
}

/// One subscription's Keychain item. Only the public point and auth secret go to its server.
public struct WebPushKeys: Codable, Sendable {
    private let privateKey: Data
    private let publicKey: Data
    private let authSecret: Data

    public var p256dh: String { publicKey.pushBase64 }
    public var auth: String { authSecret.pushBase64 }

    public init() throws {
        try self.init(
            privateKey: P256.KeyAgreement.PrivateKey().rawRepresentation,
            authSecret: SymmetricKey(size: .bits128).withUnsafeBytes { Data($0) })
    }

    package init(privateKey: Data, authSecret: Data) throws {
        guard authSecret.count == 16 else { throw PushFormat.invalid }
        publicKey = try P256.KeyAgreement.PrivateKey(rawRepresentation: privateKey).publicKey.x963Representation
        self.privateKey = privateKey
        self.authSecret = authSecret
    }

    private enum CodingKeys: CodingKey { case privateKey, authSecret }

    public init(from decoder: any Decoder) throws {
        let fields = try decoder.container(keyedBy: CodingKeys.self)
        try self.init(
            privateKey: fields.decode(Data.self, forKey: .privateKey),
            authSecret: fields.decode(Data.self, forKey: .authSecret))
    }

    public func encode(to encoder: any Encoder) throws {
        var fields = encoder.container(keyedBy: CodingKeys.self)
        try fields.encode(privateKey, forKey: .privateKey)
        try fields.encode(authSecret, forKey: .authSecret)
    }

    /// One authenticated record per delivery, RFC 8291 §§3–4 and draft-ietf-webpush-encryption-04 §§3–4.
    public func decrypt(body: String, encoding: String, encryption: String?, cryptoKey: String?) throws -> Data {
        let body = try Data(pushBase64: body)
        let encoding = encoding.lowercased()
        let salt: Data
        let sender: Data
        let record: Data
        let info: Data
        let context: Data
        let receiver = publicKey
        switch encoding {
        case "aes128gcm":
            // RFC 8188 §2.1. The header carries the salt, big-endian record size and uncompressed sender key.
            guard body.count >= 86 + 17, body[20] == 65 else { throw PushFormat.invalid }
            let size = body[16..<20].reduce(0) { ($0 << 8) | Int($1) }
            guard size > body.count - 86 else { throw PushFormat.invalid }
            salt = body.prefix(16)
            sender = Data(body[21..<86])
            record = body.dropFirst(86)
            info = Data("WebPush: info\0".utf8) + receiver + sender
            context = Data()
        case "aesgcm":
            guard body.count >= 18 else { throw PushFormat.invalid }
            salt = try parameter("salt", in: encryption)
            sender = try parameter("dh", in: cryptoKey)
            record = body
            info = Data("Content-Encoding: auth\0".utf8)
            let length = Data([0, 65])
            context = Data("P-256\0".utf8) + length + receiver + length + sender
        default:
            throw PushFormat.invalid
        }
        guard salt.count == 16, sender.count == 65, sender.first == 4 else { throw PushFormat.invalid }
        let peer = try P256.KeyAgreement.PublicKey(x963Representation: sender)
        let key = try P256.KeyAgreement.PrivateKey(rawRepresentation: privateKey)
        let shared = try key.sharedSecretFromKeyAgreement(with: peer)
        let material = shared.hkdfDerivedSymmetricKey(
            using: SHA256.self, salt: authSecret, sharedInfo: info, outputByteCount: 32)
        func derive(_ label: String, bytes: Int) -> SymmetricKey {
            HKDF<SHA256>.deriveKey(
                inputKeyMaterial: material, salt: salt,
                info: Data("Content-Encoding: \(label)\0".utf8) + context, outputByteCount: bytes)
        }
        let nonce = try derive("nonce", bytes: 12).withUnsafeBytes { try AES.GCM.Nonce(data: Data($0)) }
        let box = try AES.GCM.SealedBox(nonce: nonce, ciphertext: record.dropLast(16), tag: record.suffix(16))
        let plaintext = try AES.GCM.open(box, using: derive(encoding, bytes: 16))
        if encoding == "aes128gcm" {
            guard let end = plaintext.lastIndex(where: { $0 != 0 }), plaintext[end] == 2 else {
                throw PushFormat.invalid
            }
            return Data(plaintext[..<end])
        }
        let padding = plaintext.prefix(2).reduce(0) { ($0 << 8) | Int($1) }
        guard 2 + padding <= plaintext.count, plaintext.dropFirst(2).prefix(padding).allSatisfy({ $0 == 0 })
        else { throw PushFormat.invalid }
        return Data(plaintext.dropFirst(2 + padding))
    }

    private func parameter(_ name: String, in header: String?) throws -> Data {
        let parts = (header ?? "").split { $0 == "," || $0 == ";" }.compactMap { part -> String? in
            let fields = part.split(separator: "=", maxSplits: 1)
            guard fields.count == 2, fields[0].trimmingCharacters(in: .whitespaces).lowercased() == name else {
                return nil
            }
            let value = fields[1].trimmingCharacters(in: .whitespaces)
            if value.first == "\"", value.last == "\"" { return String(value.dropFirst().dropLast()) }
            return value
        }
        guard parts.count == 1 else { throw PushFormat.invalid }
        return try Data(pushBase64: parts[0])
    }
}

enum PushFormat: Error { case invalid }

extension Data {
    package var pushBase64: String {
        base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }

    package init(pushBase64 value: String) throws {
        var encoded = value.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        while !encoded.utf8.count.isMultiple(of: 4) { encoded.append("=") }
        guard let decoded = Data(base64Encoded: encoded) else { throw PushFormat.invalid }
        self = decoded
    }
}
