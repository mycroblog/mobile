import Domain
import SwiftUI

/// The words for what the server names with identifiers.
enum VoiceLabels {
    static func audience(_ visibility: String) -> LocalizedStringKey {
        switch visibility {
        case "local": "Everyone on This Server"
        case "followers": "Followers"
        case "following": "Following"
        case "mutuals": "Mutuals"
        default: "Invited Only"
        }
    }

    static func speakers(_ policy: String) -> LocalizedStringKey {
        switch policy {
        case "everyone": "Everyone"
        case "followers": "Followers"
        case "following": "Following"
        case "mutuals": "Mutuals"
        default: "Ask to Speak"
        }
    }

    static func ending(_ reason: String?) -> LocalizedStringKey {
        switch reason {
        case "host": "Closed by the host"
        case "empty": "Everyone left"
        case "host_disconnected": "Host lost connection"
        case "host_ineligible": "Host access revoked"
        case "moderator": "Closed by a moderator"
        case "time_limit": "Duration limit reached"
        case "disabled": "Voice chat disabled"
        case "host_absent": "Host did not arrive"
        case "unattended": "No participants joined"
        default: "Room closed"
        }
    }
}

extension RoomMember {
    var roleLabel: LocalizedStringKey {
        if host { return "Host" }
        if cohost { return "Co-host" }
        return speaker ? "Speaker" : "Listener"
    }
}

extension RoomInfo {
    var title: [ContentRun] { roomTitle(icon: icon, name: options.name) }
}

extension RoomEntry {
    var title: [ContentRun] { roomTitle(icon: icon, name: name) }
}

private func roomTitle(icon: [ContentRun], name: String) -> [ContentRun] {
    icon + [ContentRun(content: .text(icon.isEmpty ? name : " " + name))]
}

extension RoomOptions {
    /// Takes an emoji of the picker. The server names its own without the colons that the picker writes.
    mutating func choose(icon code: String) {
        icon = code.trimmingCharacters(in: CharacterSet(charactersIn: ":"))
    }

    /// The icon as the picker writes it.
    var iconCode: String {
        icon.unicodeScalars.allSatisfy { $0.isASCII } && !icon.isEmpty ? ":\(icon):" : icon
    }
}
