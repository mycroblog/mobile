// The server of the store screenshots, in debug builds only: the app answers itself from a recording, so that a scene
// needs no server, no account and no tap.
#if DEBUG
    import API
    import Features
    import Foundation
    import SwiftUI

    /// Answers every request to `https://social.example` from a recording. The launch arguments name it:
    /// `-storeRecording <file>`, `-storeArt <folder of the pictures>`, `-storeScene <scene>` and
    /// `-storeUnrecorded <file>`, to which it adds a line for each request that has no recorded answer.
    nonisolated final class RecordedMy: URLProtocol, @unchecked Sendable {
        private struct Recording {
            let answers: RecordedAnswers
            let art: URL
            let unrecorded: URL
        }

        private static let recording: Recording? = {
            let arguments = UserDefaults.standard
            guard let file = arguments.string(forKey: "storeRecording"), let art = arguments.string(forKey: "storeArt"),
                let unrecorded = arguments.string(forKey: "storeUnrecorded")
            else { return nil }
            do {
                return Recording(
                    answers: try RecordedAnswers(Data(contentsOf: URL(filePath: file))), art: URL(filePath: art),
                    unrecorded: URL(filePath: unrecorded))
            } catch {
                fatalError("The recording \(file) cannot be read: \(error)")
            }
        }()

        static var isPlaying: Bool { recording != nil }

        /// Takes the requests of the shared session, before the app sends its first.
        static func start() {
            if isPlaying { URLProtocol.registerClass(RecordedMy.self) }
        }

        /// The screen of `-storeScene`.
        static var startScreen: StartScreen? {
            guard let recording, let scene = UserDefaults.standard.string(forKey: "storeScene") else { return nil }
            func id(_ name: String) -> String { recording.answers.ids[name] ?? "" }
            return switch scene {
            case "home": .home
            case "thread": .thread(id("thread"))
            case "voice": .voiceRoom(id("room"))
            case "event": .event(id("event"))
            case "notifications": .notifications
            case "profile": .profile
            default: fatalError("There is no scene \(scene).")
            }
        }

        /// Shows no window before the account of the scene is signed in: the launch before left one with the same ID, and
        /// a window that opens on it would stay where that one was. Once the scene has all it asked for, the identifier
        /// `store-scene-loaded` says so to the test.
        struct Curtain: ViewModifier {
            let launch: Task<Void, Never>
            @State private var isOpen = !RecordedMy.isPlaying
            @State private var isLoaded = false

            func body(content: Content) -> some View {
                if !RecordedMy.isPlaying {
                    content
                } else if isOpen {
                    content
                        .overlay {
                            if isLoaded {
                                Color.clear.allowsHitTesting(false)
                                    .accessibilityElement().accessibilityIdentifier("store-scene-loaded")
                            }
                        }
                        .task {
                            await RecordedMy.loaded()
                            isLoaded = true
                        }
                } else {
                    Color.clear.task {
                        await launch.value
                        isOpen = true
                    }
                }
            }
        }

        /// Every answer is there at once, and what it shows asks for the next, such as its pictures: when nothing has
        /// asked for two seconds, nothing more will.
        private static func loaded() async {
            let opened = ContinuousClock.now
            while !Task.isCancelled, max(opened, lock.withLock { lastRequest }).duration(to: .now) < .seconds(2) {
                try? await Task.sleep(for: .milliseconds(100))
            }
        }

        override class func canInit(with request: URLRequest) -> Bool { request.url?.host() == "social.example" }
        override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
        override func stopLoading() {}

        override func startLoading() {
            guard let recording = Self.recording, let url = request.url else { return }
            Self.lock.withLock { Self.lastRequest = .now }
            let path = url.path(percentEncoded: true)
            let method = request.httpMethod ?? "GET"
            if path.contains("/streaming") {
                // A stream that is open and says nothing.
                answer(200, "text/event-stream", Data(":\n\n".utf8), ends: false)
            } else if path.hasPrefix("/media/"),
                let picture = try? Data(contentsOf: recording.art.appending(path: url.lastPathComponent))
            {
                answer(200, "image/png", picture)
            } else if let body = recording.answers.answer(
                method: method, path: path, query: url.query(percentEncoded: true))
            {
                answer(200, "application/json", body)
            } else {
                Self.note("\(method) \(path)", in: recording.unrecorded)
                answer(404, "application/json", Data("{}".utf8))
            }
        }

        private func answer(_ status: Int, _ type: String, _ body: Data, ends: Bool = true) {
            guard let url = request.url,
                let response = HTTPURLResponse(
                    url: url, statusCode: status, httpVersion: "HTTP/1.1", headerFields: ["Content-Type": type])
            else { return }
            client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
            client?.urlProtocol(self, didLoad: body)
            if ends { client?.urlProtocolDidFinishLoading(self) }
        }

        private static let lock = NSLock()
        /// Guarded by `lock`.
        nonisolated(unsafe) private static var lastRequest = ContinuousClock.now

        private static func note(_ line: String, in file: URL) {
            lock.withLock {
                let known = (try? String(contentsOf: file, encoding: .utf8)) ?? ""
                try? Data((known + line + "\n").utf8).write(to: file)
            }
        }
    }
#endif
