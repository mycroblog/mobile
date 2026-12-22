/// The generated enums read a value that a newer server added as `unrecognized`, so that one such value does not fail
/// the whole answer around it. This file is written by hand; the generated ones are next to its directory.
extension RawRepresentable where Self: Decodable & CaseIterable, RawValue == String {
    package init(from decoder: any Decoder) throws {
        let container = try decoder.singleValueContainer()
        let value = try container.decode(String.self)
        guard let known = Self(rawValue: value) ?? Self(rawValue: "UNRECOGNIZED") else {
            throw DecodingError.dataCorruptedError(in: container, debugDescription: "unknown value \(value)")
        }
        self = known
    }

    /// The value to send for `value`, or nil for one that the server would not know.
    package init?(known value: String) {
        guard value != "UNRECOGNIZED" else { return nil }
        self.init(rawValue: value)
    }
}
