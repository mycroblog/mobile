// The secrets of the signed-in accounts (ADR-0007 §4): one Keychain item per account, in the access group the app
// shares with its extensions, readable after the first unlock, of this device only, and never synchronized.
import Foundation
import Security

/// Why the Keychain refused.
public struct KeychainError: Error, Sendable, Hashable {
    /// The `OSStatus` of the Security framework, such as -34018 (`errSecMissingEntitlement`).
    public var status: Int32
}

/// The Keychain items of one service: a `Credential` per account key.
public struct CredentialStore: Sendable {
    /// The App Group the app shares with its extensions, used as the Keychain access group.
    public static let appGroup = "group.dev.mycroblog.app"

    public let service: String
    public let accessGroup: String?

    /// The items of `service` in `accessGroup`; nil takes the default group of the process (a test bundle has no
    /// entitlements to name one).
    public init(service: String = "dev.mycroblog.app.credentials", accessGroup: String? = CredentialStore.appGroup) {
        self.service = service
        self.accessGroup = accessGroup
    }

    private func query(_ key: String?) -> [String: Any] {
        var query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecUseDataProtectionKeychain as String: true,
        ]
        if let key { query[kSecAttrAccount as String] = key }
        if let accessGroup { query[kSecAttrAccessGroup as String] = accessGroup }
        return query
    }

    /// The credential of `key`, or nil when there is none.
    public func credential(of key: String) throws(KeychainError) -> Credential? {
        guard let data = try item(key) else { return nil }
        return try? JSONDecoder().decode(Credential.self, from: data)
    }

    func item(_ key: String) throws(KeychainError) -> Data? {
        var query = query(key)
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &result)
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess, let data = result as? Data else { throw KeychainError(status: status) }
        return data
    }

    /// Saves `credential` as the one of `key`, replacing what was there.
    public func save(_ credential: Credential, as key: String) throws(KeychainError) {
        guard let data = try? JSONEncoder().encode(credential) else { throw KeychainError(status: errSecParam) }
        try saveItem(data, as: key)
    }

    func saveItem(_ data: Data, as key: String) throws(KeychainError) {
        let update: [String: Any] = [kSecValueData as String: data]
        var status = SecItemUpdate(query(key) as CFDictionary, update as CFDictionary)
        if status == errSecItemNotFound {
            var add = query(key)
            add[kSecValueData as String] = data
            add[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            add[kSecAttrSynchronizable as String] = false
            status = SecItemAdd(add as CFDictionary, nil)
        }
        guard status == errSecSuccess else { throw KeychainError(status: status) }
    }

    /// A refresh may update an existing item but must not recreate one deleted during sign-out.
    func replace(_ credential: Credential, as key: String) throws {
        let data = try JSONEncoder().encode(credential)
        let update: [String: Any] = [kSecValueData as String: data]
        let status = SecItemUpdate(query(key) as CFDictionary, update as CFDictionary)
        if status == errSecItemNotFound { throw AuthenticationError.signedOut }
        guard status == errSecSuccess else { throw KeychainError(status: status) }
    }

    /// Deletes the credential of `key`, if there is one.
    public func delete(_ key: String) throws(KeychainError) {
        let status = SecItemDelete(query(key) as CFDictionary)
        guard status == errSecSuccess || status == errSecItemNotFound else { throw KeychainError(status: status) }
    }

    /// The keys of every credential of the service.
    public func keys() throws(KeychainError) -> [String] {
        var query = query(nil)
        query[kSecReturnAttributes as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitAll
        var result: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &result)
        if status == errSecItemNotFound { return [] }
        guard status == errSecSuccess, let items = result as? [[String: Any]] else {
            throw KeychainError(status: status)
        }
        return items.compactMap { $0[kSecAttrAccount as String] as? String }.sorted()
    }
}
