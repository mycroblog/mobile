import API
import Domain
import Foundation
import Testing

/// The account list on the device outlives what cannot be read of it: no change writes over an entry it did not
/// understand, and the list that earlier versions wrote still loads.
struct AccountDirectoryTests {
    /// A directory of its own, removed when the test ends.
    final class Place {
        let folder = FileManager.default.temporaryDirectory.appending(path: "Accounts-\(UUID().uuidString)")
        var file: URL { folder.appending(path: "accounts.json") }
        var directory: AccountDirectory { AccountDirectory(url: file) }

        func write(_ text: String) throws {
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            try Data(text.utf8).write(to: file)
        }

        /// The files kept next to the list.
        func kept() throws -> [String] {
            try FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)
                .filter { $0.lastPathComponent.hasPrefix("accounts.unreadable-") }
                .map { try String(contentsOf: $0, encoding: .utf8) }
        }

        deinit { try? FileManager.default.removeItem(at: folder) }
    }

    static let stored =
        #"{"accountID":"1","displayName":"Yuki","needsSignIn":false,"origin":"https://one.example","#
        + #""publicTimelines":["local"],"username":"yuki"}"#

    static func account(_ id: String) -> SignedInAccount {
        SignedInAccount(origin: URL(string: "https://two.example")!, accountID: id, username: id, displayName: id)
    }

    @Test func aMissingListIsEmptyAndTakesTheFirstAccount() throws {
        let place = Place()
        #expect(place.directory.load().isEmpty)

        let accounts = try place.directory.change { $0.append(Self.account("a")) }

        #expect(accounts == [Self.account("a")])
        #expect(place.directory.load() == accounts)
        #expect(try place.kept().isEmpty)
    }

    @Test func theListOfAnEarlierVersionLoads() throws {
        let place = Place()
        try place.write("[\(Self.stored)]")

        let account = try #require(place.directory.load().first)

        #expect(account.address == "@yuki@one.example")
        #expect(account.publicTimelines == [.local])
        #expect(!account.needsSignIn)
        #expect(account.navigation == nil)
    }

    @Test func oneUnreadableEntryLosesNeitherItselfNorTheOthers() throws {
        let place = Place()
        try place.write(#"[{"username":"broken"},\#(Self.stored)]"#)
        #expect(place.directory.load().map(\.username) == ["yuki"])

        let accounts = try place.directory.change { $0.append(Self.account("a")) }

        #expect(accounts.map(\.username) == ["yuki", "a"])
        #expect(place.directory.load() == accounts)
        #expect(try place.kept() == [#"[{"username":"broken"}]"#])
    }

    @Test func aListThatIsNotOneIsKeptBeforeTheNextAccountIsSaved() throws {
        let place = Place()
        try place.write("[{\"accountID\"")
        #expect(place.directory.load().isEmpty)

        _ = try place.directory.change { $0.append(Self.account("a")) }

        #expect(place.directory.load() == [Self.account("a")])
        #expect(try place.kept() == ["[{\"accountID\""])
    }

    /// A folder in the place of the file stands for a file the system refuses to read, as before the first unlock.
    @Test func aListTheSystemRefusesToReadIsNotReplaced() throws {
        let place = Place()
        try FileManager.default.createDirectory(at: place.file, withIntermediateDirectories: true)

        #expect(throws: (any Error).self) { try place.directory.change { $0.append(Self.account("a")) } }

        var isFolder: ObjCBool = false
        #expect(FileManager.default.fileExists(atPath: place.file.path, isDirectory: &isFolder))
        #expect(isFolder.boolValue)
    }

    @Test func aChangeOfNothingWritesNothing() throws {
        let place = Place()
        try place.write("not a list")

        _ = try place.directory.change { _ in }

        #expect(try String(contentsOf: place.file, encoding: .utf8) == "not a list")
        #expect(try place.kept().isEmpty)
    }
}
