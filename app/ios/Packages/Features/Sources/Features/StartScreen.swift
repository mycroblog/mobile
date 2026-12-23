/// A screen that a window opens on in place of the one it had: a scene of the store screenshots.
public enum StartScreen: Hashable, Sendable {
    case home
    case thread(String)
    case voiceRoom(String)
    case event(String)
    case notifications
    case profile

    var destination: TopLevelDestination {
        switch self {
        case .home, .thread: .home
        case .voiceRoom: .voice
        case .event: .events
        case .notifications: .notifications
        case .profile: .profile
        }
    }

    /// What is open over the root of the destination.
    var route: SocialRoute? {
        switch self {
        case .home, .notifications, .profile: nil
        case .thread(let id): .thread(id)
        case .voiceRoom(let id): .voice(id)
        case .event(let id): .event(id)
        }
    }
}
