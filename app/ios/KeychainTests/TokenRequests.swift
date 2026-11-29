import Foundation
import Synchronization

/// A session to the local my that counts the requests it sends to the token endpoint, and passes every request on.
final class TokenRequests: Sendable {
    let id = UUID().uuidString
    let session: URLSession

    init() {
        let configuration = LocalMySignIn.configuration()
        configuration.protocolClasses = [Forwarding.self]
        configuration.httpAdditionalHeaders?[Forwarding.tag] = id
        session = URLSession(configuration: configuration)
    }

    /// The requests sent to `/oauth/token` so far.
    var count: Int { Forwarding.counts.withLock { $0[id, default: 0] } }

    /// Passes a request on to the local my, counting it by the session's tag when it goes to the token endpoint.
    private final class Forwarding: URLProtocol, @unchecked Sendable {
        static let tag = "X-Test-Session"
        static let counts = Mutex<[String: Int]>([:])

        override class func canInit(with request: URLRequest) -> Bool { true }
        override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }

        override func startLoading() {
            var forwarded = request
            let id = forwarded.value(forHTTPHeaderField: Self.tag) ?? ""
            forwarded.setValue(nil, forHTTPHeaderField: Self.tag)
            if forwarded.url?.path() == "/oauth/token" {
                Self.counts.withLock { $0[id, default: 0] += 1 }
            }
            // The body of a request that reaches a URLProtocol comes as a stream.
            if forwarded.httpBody == nil, let stream = forwarded.httpBodyStream {
                forwarded.httpBodyStream = nil
                forwarded.httpBody = Self.read(stream)
            }
            LocalMySignIn.session.dataTask(with: forwarded) { [self] data, response, error in
                if let response {
                    client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
                }
                if let data { client?.urlProtocol(self, didLoad: data) }
                if let error {
                    client?.urlProtocol(self, didFailWithError: error)
                } else {
                    client?.urlProtocolDidFinishLoading(self)
                }
            }.resume()
        }

        override func stopLoading() {}

        private static func read(_ stream: InputStream) -> Data {
            var data = Data()
            stream.open()
            defer { stream.close() }
            var buffer = [UInt8](repeating: 0, count: 4096)
            while stream.hasBytesAvailable {
                let read = stream.read(&buffer, maxLength: buffer.count)
                guard read > 0 else { break }
                data.append(buffer, count: read)
            }
            return data
        }
    }
}
