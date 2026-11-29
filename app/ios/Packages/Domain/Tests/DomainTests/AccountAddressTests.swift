import Domain
import Foundation
import Testing

/// An account's address names its server's port when the port is not the scheme's default, so that two servers on one
/// host stay apart (#44).
struct AccountAddressTests {
    struct Case: CustomTestStringConvertible, Sendable {
        let origin: String
        let address: String

        var testDescription: String { origin }
    }

    static let cases: [Case] = [
        Case(origin: "https://example.social", address: "@yuki@example.social"),
        Case(origin: "https://example.social:443", address: "@yuki@example.social"),
        Case(origin: "https://my.localhost:8791", address: "@yuki@my.localhost:8791"),
        Case(origin: "http://localhost:8790", address: "@yuki@localhost:8790"),
        Case(origin: "http://localhost:80", address: "@yuki@localhost"),
        Case(origin: "https://localhost:80", address: "@yuki@localhost:80"),
    ]

    @Test(arguments: cases)
    func theAddressKeepsAPortThatIsNotTheDefault(_ testCase: Case) throws {
        let origin = try #require(URL(string: testCase.origin))
        let account = SignedInAccount(origin: origin, accountID: "1", username: "yuki", displayName: "Yuki")

        #expect(account.address == testCase.address)
    }

    @Test func twoServersOnOneHostHaveTwoAddresses() throws {
        let first = SignedInAccount(
            origin: try #require(URL(string: "https://my.localhost:8791")), accountID: "1", username: "yuki",
            displayName: "Yuki")
        let second = SignedInAccount(
            origin: try #require(URL(string: "https://my.localhost:8792")), accountID: "1", username: "yuki",
            displayName: "Yuki")

        #expect(first.address != second.address)
    }
}
