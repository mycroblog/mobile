import Domain
import Foundation
import Testing

@testable import Features

/// Each account keeps the posts it opened, apart from every other account and from the reader without an account; a
/// signed-out account's are dropped; the scene keeps them all through the end of the process (ADR-0007 §3).
@MainActor
struct ContextNavigationsTests {
    static let origin = URL(string: "https://my.example")!
    static let other = URL(string: "https://other.example")!
    static let yuki = ReaderContext(origin: origin, accountID: "1")
    static let sam = ReaderContext(origin: other, accountID: "1")
    static let reader = ReaderContext(origin: origin)

    static func opened(_ id: String, then reply: String? = nil) -> PostNavigation {
        var navigation = PostNavigation()
        navigation.open(id)
        if let reply { navigation.push(reply) }
        return navigation
    }

    @Test func aContextHasNothingOpenAtFirst() {
        let navigations = ContextNavigations()

        #expect(navigations[Self.yuki] == PostNavigation())
    }

    @Test func eachContextKeepsItsOwnPosts() {
        var navigations = ContextNavigations()

        navigations[Self.yuki] = Self.opened("y1", then: "y2")
        navigations[Self.sam] = Self.opened("s1")
        navigations[Self.reader] = Self.opened("r1")

        #expect(navigations[Self.yuki] == Self.opened("y1", then: "y2"))
        #expect(navigations[Self.sam] == Self.opened("s1"))
        #expect(navigations[Self.reader] == Self.opened("r1"))
    }

    /// Closing every post of a context leaves nothing of it, as if it had never opened one.
    @Test func settingNothingOpenRemovesTheContext() {
        var navigations = ContextNavigations()
        navigations[Self.yuki] = Self.opened("y1")

        navigations[Self.yuki] = PostNavigation()

        #expect(navigations == ContextNavigations())
        #expect(navigations.rawValue == ContextNavigations().rawValue)
    }

    @Test func keepingOnlySomeContextsDropsTheOthers() {
        var navigations = ContextNavigations()
        navigations[Self.yuki] = Self.opened("y1")
        navigations[Self.sam] = Self.opened("s1")
        navigations[Self.reader] = Self.opened("r1")

        navigations.keep(only: [Self.yuki, Self.reader])

        #expect(navigations[Self.yuki] == Self.opened("y1"))
        #expect(navigations[Self.sam] == PostNavigation())
        #expect(navigations[Self.reader] == Self.opened("r1"))
    }

    @Test func theNavigationsComeBackFromTheirRawValue() throws {
        var navigations = ContextNavigations()
        navigations[Self.yuki] = Self.opened("y1", then: "y2")
        navigations[Self.sam] = Self.opened("s1")

        let restored = try #require(ContextNavigations(rawValue: navigations.rawValue))

        #expect(restored == navigations)
        #expect(restored[Self.yuki] == Self.opened("y1", then: "y2"))
        #expect(restored[Self.sam] == Self.opened("s1"))
    }

    @Test func anEmptyRawValueIsNothingOpen() throws {
        let restored = try #require(ContextNavigations(rawValue: ""))

        #expect(restored == ContextNavigations())
    }
}
