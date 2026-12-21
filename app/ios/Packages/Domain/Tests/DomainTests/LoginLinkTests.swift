import Domain
import Foundation
import Testing

struct LoginLinkTests {
    struct Example: Decodable, Sendable {
        let url: String
        let origin: String?
        let username: String?
    }

    @Test func sharedLoginLinks() throws {
        let examples = try SharedFixture.decode([Example].self, from: "login-link/cases.json")
        #expect(!examples.isEmpty)
        for example in examples {
            let link = LoginLink(parsing: example.url)
            #expect(link?.address.origin.absoluteString == example.origin, "\(example.url)")
            #expect(link?.username == example.username, "\(example.url)")
        }
    }

    @Test func onlyAnExactActiveLocalAccountCanBeSuggested() throws {
        let link = try #require(LoginLink(parsing: "mycroblog://Sam@example.social:8443/login"))
        let account = SignedInAccount(
            origin: link.address.origin, accountID: "one", username: "Sam", displayName: "Sam")
        var expired = account
        expired.needsSignIn = true
        var other = account
        other.origin = URL(string: "https://example.social")!
        var lowercase = account
        lowercase.username = "sam"
        #expect(link.signedInAccount(in: [expired, other, lowercase]) == nil)
        #expect(link.signedInAccount(in: [other, account]) == account)
        #expect(link.signedInAccount(in: [account, account]) == nil)
        let noHint = try #require(LoginLink(parsing: "mycroblog://example.social:8443/login"))
        #expect(noHint.signedInAccount(in: [account]) == nil)
    }
}
