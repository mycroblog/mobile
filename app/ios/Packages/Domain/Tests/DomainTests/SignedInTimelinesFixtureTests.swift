import Domain
import Foundation
import Testing

/// A signed-in account is offered the server-provided timelines whose audience is `everyone` or `signed_in`, unless the
/// server is `single_user` (shared/fixtures/signed-in-timelines/cases.json, ADR-0002 §6); an account's reader context
/// is its own, apart from the server's reader without an account.
struct SignedInTimelinesFixtureTests {
    typealias Case = PublicTimelinesFixtureTests.Case

    static let cases: [Case] =
        (try? SharedFixture.decode(PublicTimelinesFixtureTests.Fixture.self, from: "signed-in-timelines/cases.json"))?
        .cases ?? []

    @Test func theFixtureHasCases() {
        #expect(!Self.cases.isEmpty, "shared/fixtures/signed-in-timelines/cases.json did not decode")
    }

    @Test(arguments: cases)
    func eachCaseOffersTheTimelinesOfTheFixture(_ testCase: Case) throws {
        let timelines = try #require(testCase.instanceTimelines, "an audience of the fixture is unknown")

        let offered = PublicTimeline.offeredToAccounts(timelines: timelines, isSingleUser: testCase.singleUser)

        #expect(offered.map(\.rawValue) == testCase.offered)
    }

    @Test(arguments: cases)
    func anInstanceOffersTheSameTimelines(_ testCase: Case) throws {
        let timelines = try #require(testCase.instanceTimelines)
        let instance = Instance(name: "a server", timelines: timelines, isSingleUser: testCase.singleUser)

        #expect(instance.publicTimelinesForAccounts.map(\.rawValue) == testCase.offered)
    }

    static let origin = URL(string: "https://my.example")!

    @Test func anAccountsContextIsKeyedByTheAccountAndTheOrigin() {
        let account = SignedInAccount(origin: Self.origin, accountID: "42", username: "yuki", displayName: "Yuki")

        #expect(account.context == ReaderContext(origin: Self.origin, accountID: "42"))
        #expect(account.context.isSignedIn)
        #expect(account.id == "account:42@https://my.example")
        #expect(ReaderContext(origin: Self.origin).key == "reader:https://my.example")
        #expect(!ReaderContext(origin: Self.origin).isSignedIn)
    }

    /// The same account ID on two servers is two accounts.
    @Test func theSameAccountIDOnTwoServersIsTwoAccounts() {
        let other = URL(string: "https://other.example")!
        let here = SignedInAccount(origin: Self.origin, accountID: "1", username: "a", displayName: "A")
        let there = SignedInAccount(origin: other, accountID: "1", username: "a", displayName: "A")

        #expect(here.id != there.id)
        #expect(here.context != there.context)
        #expect(here.address == "@a@my.example")
    }
}
