// The requests of a signed-in account: `Authorization: Bearer` with its access token, and, when the server refuses
// the token (401), one more try with a refreshed one.
import Foundation
import HTTPTypes
import OpenAPIRuntime

/// An access token that is never refreshed: the one a sign-in just got, before the account it acts as is known.
public struct FixedAccessToken: AccessTokenProvider {
    public let token: String

    public init(_ token: String) {
        self.token = token
    }

    public func accessToken() async throws -> String { token }

    public func accessToken(replacing rejected: String) async throws -> String {
        throw AuthenticationError.signInAgain
    }
}

struct AuthenticationMiddleware: ClientMiddleware {
    let tokens: any AccessTokenProvider

    @concurrent func intercept(
        _ request: HTTPRequest,
        body: HTTPBody?,
        baseURL: URL,
        operationID: String,
        next: @concurrent @Sendable (HTTPRequest, HTTPBody?, URL) async throws -> (HTTPResponse, HTTPBody?)
    ) async throws -> (HTTPResponse, HTTPBody?) {
        var request = request
        let token = try await tokens.accessToken()
        request.headerFields[.authorization] = "Bearer " + token
        let (response, responseBody) = try await next(request, body, baseURL)
        // A body that can be sent only once cannot be sent again.
        guard response.status == .unauthorized, body == nil || body?.iterationBehavior == .multiple else {
            return (response, responseBody)
        }
        let fresh = try await tokens.accessToken(replacing: token)
        request.headerFields[.authorization] = "Bearer " + fresh
        return try await next(request, body, baseURL)
    }
}
