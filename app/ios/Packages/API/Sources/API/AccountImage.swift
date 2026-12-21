import Domain
import Foundation

extension APIClient {
    package static func accountImageBody(_ data: Data, mime: String, purpose: String, boundary key: String) throws
        -> Data
    {
        guard ["avatar", "header", "emoji"].contains(purpose), !data.isEmpty,
            ["image/jpeg", "image/png", "image/gif", "image/webp"].contains(mime)
        else { throw TimelineLoadError.invalidAnswer }
        var body = Data("--\(key)\r\nContent-Disposition: form-data; name=\"purpose\"\r\n\r\n\(purpose)\r\n".utf8)
        body.append(
            Data(
                "--\(key)\r\nContent-Disposition: form-data; name=\"file\"; filename=\"image\"\r\nContent-Type: \(mime)\r\n\r\n"
                    .utf8))
        body.append(data)
        body.append(Data("\r\n--\(key)--\r\n".utf8))
        return body
    }

    /// Upload only on confirmation. Keep the same multipart body and key across token refresh.
    public func uploadAccountImage(_ data: Data, mime: String, purpose: String) async throws -> String {
        guard let tokens else { throw AuthenticationError.signedOut }
        let key = UUID().uuidString
        var request = URLRequest(url: Self.baseURL(of: origin).appending(path: "media"), timeoutInterval: 90)
        request.httpMethod = "POST"
        request.setValue("multipart/form-data; boundary=" + key, forHTTPHeaderField: "Content-Type")
        request.setValue(key, forHTTPHeaderField: "Idempotency-Key")
        let body = try Self.accountImageBody(data, mime: mime, purpose: purpose, boundary: key)
        var token = try await tokens.accessToken()
        for attempt in 0...1 {
            request.setValue("Bearer " + token, forHTTPHeaderField: "Authorization")
            let (bytes, response) = try await session.upload(for: request, from: body, delegate: ImageRedirectGuard())
            guard let http = response as? HTTPURLResponse else { throw TimelineLoadError.invalidAnswer }
            if http.statusCode == 401 && attempt == 0 {
                token = try await tokens.accessToken(replacing: token)
                continue
            }
            let id = try Self.uploadedMediaID(response: http, data: bytes)
            let deadline = ContinuousClock.now.advanced(by: .seconds(90))
            while ContinuousClock.now < deadline {
                try Task.checkCancellation()
                if try await mediaIsReady(id) { return id }
                try await Task.sleep(for: .seconds(1))
            }
            throw TimelineLoadError.unreachable
        }
        throw AuthenticationError.signedOut
    }
}

private final class ImageRedirectGuard: NSObject, URLSessionTaskDelegate {
    func urlSession(
        _ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest, completionHandler: @escaping @Sendable (URLRequest?) -> Void
    ) {
        completionHandler(nil)
    }
}
