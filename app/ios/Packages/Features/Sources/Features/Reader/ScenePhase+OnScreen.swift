import SwiftUI

extension ScenePhase {
    /// Whether the window shows, also while Control Center or a prompt of the system covers it. Only the background ends
    /// a stream: what it missed has to be read again.
    var isOnScreen: Bool { self != .background }
}
