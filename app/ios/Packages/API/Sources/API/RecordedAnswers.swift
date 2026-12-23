#if DEBUG
    import Foundation

    /// The answers of a my that tools/shots/record.mjs recorded in shared/fixtures/store, for the store screenshots.
    public struct RecordedAnswers: Sendable {
        /// What the scenes open, by name.
        public let ids: [String: String]
        private let answers: [String: Data]

        /// The recording `file`, with its times (`{{-240}}`, `{{saturday 19:00}}`) as they are `now`.
        public init(_ file: Data, now: Date = .now) throws {
            let text = Self.timed(String(decoding: file, as: UTF8.self), now: now)
            guard let root = try JSONSerialization.jsonObject(with: Data(text.utf8)) as? [String: Any],
                let ids = root["ids"] as? [String: String], let answers = root["answers"] as? [String: Any]
            else { throw CocoaError(.fileReadCorruptFile) }
            self.ids = ids
            self.answers = try answers.mapValues { try JSONSerialization.data(withJSONObject: $0) }
        }

        /// The answer to a request, or nil when it is not recorded. An answer recorded with a query is only for the
        /// requests that have it; the others stand for every query of their path. Reading the notifications moves the
        /// marker, which answers as it was.
        public func answer(method: String, path: String, query: String?) -> Data? {
            guard method == "GET" || path == "/api/v1/notifications/marker" else { return nil }
            let asked = (query ?? "").split(separator: "&").map { "\(path)?\($0)" }
            return asked.lazy.compactMap { answers[$0] }.first ?? answers[path]
        }

        private static func timed(_ text: String, now: Date) -> String {
            text.replacing(/\{\{(?:(-?\d+)|saturday (\d\d):(\d\d))\}\}/) { match in
                if let seconds = match.output.1.flatMap({ TimeInterval($0) }) {
                    return now.addingTimeInterval(seconds).formatted(.iso8601)
                }
                var utc = Calendar(identifier: .gregorian)
                utc.timeZone = .gmt
                let hour = match.output.2.flatMap { Int($0) } ?? 0
                let minute = match.output.3.flatMap { Int($0) } ?? 0
                let tomorrow = utc.startOfDay(for: now.addingTimeInterval(86_400))
                let days = 7 - utc.component(.weekday, from: tomorrow)
                let seconds = days * 86_400 + hour * 3_600 + minute * 60
                return tomorrow.addingTimeInterval(TimeInterval(seconds)).formatted(.iso8601)
            }
        }
    }
#endif
