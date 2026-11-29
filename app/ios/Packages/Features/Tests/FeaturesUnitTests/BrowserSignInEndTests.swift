import AuthenticationServices
import Foundation
import Testing

@testable import Features

/// A sign-in that the browser's session ends without a redirect stays silent only when the user closed the sheet;
/// every failure the user did not cause is told (#44).
struct BrowserSignInEndTests {
    static let domain = ASWebAuthenticationSessionError.errorDomain
    static let canceledLogin = ASWebAuthenticationSessionError.Code.canceledLogin.rawValue

    @Test func theUserClosingTheSheetIsSilent() {
        let error = NSError(domain: Self.domain, code: Self.canceledLogin)

        #expect(BrowserSignInEnd(error) == .cancelledByUser)
    }

    @Test func aCallbackHostNotYetAssociatedIsTold() {
        let error = NSError(
            domain: Self.domain, code: Self.canceledLogin,
            userInfo: [
                NSLocalizedFailureReasonErrorKey:
                    "Application with identifier dev.mycroblog.app is not associated with domain mobile.mycroblog.dev."
            ])

        #expect(BrowserSignInEnd(error) == .failed(.browserFailed))
    }

    @Test(arguments: [
        ASWebAuthenticationSessionError.Code.presentationContextNotProvided,
        .presentationContextInvalid,
    ])
    func aSessionThatCouldNotBePresentedIsTold(_ code: ASWebAuthenticationSessionError.Code) {
        let error = NSError(domain: Self.domain, code: code.rawValue)

        #expect(BrowserSignInEnd(error) == .failed(.browserFailed))
    }

    @Test func aCancelledTaskIsTold() {
        #expect(BrowserSignInEnd(CancellationError()) == .failed(.browserFailed))
    }

    @Test func anotherErrorIsTold() {
        #expect(BrowserSignInEnd(URLError(.notConnectedToInternet)) == .failed(.browserFailed))
    }

    @Test func aHandleBreaksBetweenAnyTwoCharacters() {
        let breakable = HandleText.breakable("@yuki@my.localhost:8791")

        #expect(breakable.replacingOccurrences(of: "\u{200B}", with: "") == "@yuki@my.localhost:8791")
        #expect(breakable.split(separator: "\u{200B}").allSatisfy { $0.count == 1 })
    }
}
