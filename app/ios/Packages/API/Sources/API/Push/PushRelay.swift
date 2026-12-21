import Foundation

/// The relay's management secret never travels to a user's server.
public struct RelayRegistration: Codable, Sendable {
    public let id: String
    public let secret: String
    public let endpoint: String
}

public struct PushRelay: Sendable {
    private let origin: URL
    private let session: URLSession

    public init(origin: URL = URL(string: "https://mobile.mycroblog.dev")!, session: URLSession = .shared) {
        self.origin = origin
        self.session = session
    }

    func request(
        _ method: String, registration: RelayRegistration? = nil, body: [String: String]? = nil
    ) throws -> URLRequest {
        var url = origin.appending(path: "push/registrations")
        if let registration { url.append(component: registration.id) }
        var request = URLRequest(url: url, timeoutInterval: 15)
        request.httpMethod = method
        request.httpShouldHandleCookies = false
        if let registration { request.setValue("Bearer " + registration.secret, forHTTPHeaderField: "Authorization") }
        if let body {
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
            request.httpBody = try JSONEncoder().encode(body)
        }
        return request
    }

    public func register(token: String, vapidKey: String) async throws -> RelayRegistration {
        let request = try request("POST", body: ["platform": "apns", "token": token, "vapidKey": vapidKey])
        let (data, response) = try await session.data(for: request, delegate: RejectRedirects())
        guard (response as? HTTPURLResponse)?.statusCode == 201 else { throw URLError(.badServerResponse) }
        let registration = try JSONDecoder().decode(RelayRegistration.self, from: data)
        guard !registration.secret.isEmpty, !registration.id.isEmpty,
            registration.id.allSatisfy({ $0.isASCII && ($0.isLetter || $0.isNumber || $0 == "-" || $0 == "_") }),
            registration.endpoint
                == origin.appending(path: "push/send").appending(component: registration.id).absoluteString
        else { throw URLError(.badServerResponse) }
        return registration
    }

    /// False means the relay has lost the registration. Other failures leave it intact for retry.
    public func update(_ registration: RelayRegistration, token: String, vapidKey: String? = nil) async throws -> Bool {
        var fields = ["token": token]
        fields["vapidKey"] = vapidKey
        let (_, response) = try await session.data(
            for: request("PATCH", registration: registration, body: fields), delegate: RejectRedirects())
        switch (response as? HTTPURLResponse)?.statusCode {
        case 204: return true
        case 404, 410: return false
        default: throw URLError(.badServerResponse)
        }
    }

    public func remove(_ registration: RelayRegistration) async throws {
        let (_, response) = try await session.data(
            for: request("DELETE", registration: registration), delegate: RejectRedirects())
        switch (response as? HTTPURLResponse)?.statusCode {
        case 204, 404, 410: return
        default: throw URLError(.badServerResponse)
        }
    }
}
