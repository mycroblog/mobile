// `GET /api/v1/accounts/verify_credentials`: the account an access token acts as.
import Domain
import Foundation
import GeneratedAPI
import OpenAPIRuntime

extension APIClient {
    /// The account this client's access token acts as, with nothing yet known of what its server offers it.
    ///
    /// - Throws: An ``AuthenticationError`` when the account has to sign in again, a ``TimelineLoadError`` when the
    ///   server could not answer, or `CancellationError` when the task was cancelled.
    public func signedInAccount() async throws -> SignedInAccount {
        do {
            switch try await generated.verifyAccountCredentials() {
            case .ok(let ok):
                let account = try ok.body.json.value1
                return SignedInAccount(
                    origin: origin,
                    accountID: account.id,
                    username: account.username,
                    displayName: account.displayName.isEmpty ? account.username : account.displayName,
                    avatar: account.avatar.flatMap { URL(string: $0.small.url) }
                )
            case .default(let status, let answer):
                if status == 401 { throw AuthenticationError.signInAgain }
                throw Self.timelineError(status: status, answer)
            }
        } catch let error as TimelineLoadError {
            throw error
        } catch let error as AuthenticationError {
            throw error
        } catch {
            throw try Self.timelineError(error)
        }
    }
}
