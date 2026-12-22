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
                let credentials = try ok.body.json
                let account = credentials.value1
                var result = SignedInAccount(
                    origin: origin,
                    accountID: account.id,
                    username: account.username,
                    displayName: account.displayName.isEmpty ? account.username : account.displayName,
                    avatar: account.avatar.flatMap { URL(string: $0.animated?.small.url ?? $0.small.url) }
                )
                result.followsNobody = account.followingCount.map { $0 == 0 }
                result.articlePermission = credentials.value2.permissions.contains(.createArticles)
                result.createsEvents = credentials.value2.permissions.contains(.createEvents)
                result.startsVoiceRooms = credentials.value2.permissions.contains(.startVoiceRooms)
                result.permittedVisibilities = credentials.value2.posting.visibilities.compactMap {
                    PostVisibility(rawValue: $0.rawValue)
                }
                return result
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
