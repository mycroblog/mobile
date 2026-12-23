import Foundation
import Testing

@testable import Features

/// The terms are asked before the first sign-in on a device, and not again.
@MainActor
struct TermsConsentTests {
    @Test func theFirstSignInWaitsForTheAnswerAndGoesOnOnceTheQuestionClosed() throws {
        let suite = UUID().uuidString
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let origin = try #require(URL(string: "https://my.example"))
        var terms = TermsConsent(defaults: defaults)

        // A mutating call cannot stand inside #expect.
        let starts = terms.allowsSignIn(to: origin)
        #expect(!starts)
        #expect(terms.request?.origin == origin)
        terms.agree()
        #expect(terms.request == nil)
        let next = [terms.closed(), terms.closed()]
        #expect(next == [origin, nil])

        var relaunched = TermsConsent(defaults: defaults)
        let later = [terms.allowsSignIn(to: origin), relaunched.allowsSignIn(to: origin)]
        #expect(later == [true, true])
        #expect(relaunched.request == nil)
    }

    @Test func aReaderWhoDoesNotAgreeIsAskedAgainAndNoSignInStarts() throws {
        let suite = UUID().uuidString
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let origin = try #require(URL(string: "https://my.example"))
        var terms = TermsConsent(defaults: defaults)

        let first = terms.allowsSignIn(to: origin)
        // The sheet writes nil when it is dismissed.
        terms.request = nil
        let next = terms.closed()
        let second = terms.allowsSignIn(to: origin)
        #expect(!first && next == nil && !second)
    }
}
