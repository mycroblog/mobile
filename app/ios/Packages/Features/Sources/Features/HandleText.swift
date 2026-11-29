import SwiftUI

/// An account's address, such as `@yuki@my.localhost:8791`, which wraps between any two characters and is never
/// hyphenated: a hyphen inside a host reads as part of it. VoiceOver reads the address itself.
///
/// SwiftUI's `Text` has no switch for hyphenation, which it applies at the largest text sizes; a zero-width space
/// between the characters gives it a break everywhere, so it never needs one.
struct HandleText: View {
    let address: String

    var body: some View {
        Text(verbatim: Self.breakable(address))
            .accessibilityLabel(Text(verbatim: address))
    }

    /// `address` with a zero-width space between every two characters, for an address inside a sentence.
    static func breakable(_ address: String) -> String {
        address.map(String.init).joined(separator: "\u{200B}")
    }
}
