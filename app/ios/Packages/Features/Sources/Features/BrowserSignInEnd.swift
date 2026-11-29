import AppData
import AuthenticationServices
import Foundation

/// How the system's browser session of a sign-in ended without bringing back the server's redirect: the user closed it,
/// or it failed and the user has to be told.
///
/// ASWebAuthenticationSession reports both a user closing its sheet and the system refusing to start it with the code
/// `canceledLogin`: an https callback whose host the system has not yet verified as associated with the app (the
/// `webcredentials` service, fetched after an install or update) also arrives as that code, before any sheet is shown,
/// with the system's description of the failure. A user's cancel carries no such description.
enum BrowserSignInEnd: Equatable {
    /// The user closed the sheet: nothing to tell.
    case cancelledByUser
    /// The session failed: the user is told, as `error`.
    case failed(SignInError)

    init(_ error: any Error) {
        let error = error as NSError
        guard error.domain == ASWebAuthenticationSessionError.errorDomain,
            error.code == ASWebAuthenticationSessionError.Code.canceledLogin.rawValue
        else {
            self = .failed(.browserFailed)
            return
        }
        let described = [NSLocalizedDescriptionKey, NSLocalizedFailureReasonErrorKey, NSUnderlyingErrorKey]
            .contains { error.userInfo[$0] != nil }
        self = described ? .failed(.browserFailed) : .cancelledByUser
    }
}
