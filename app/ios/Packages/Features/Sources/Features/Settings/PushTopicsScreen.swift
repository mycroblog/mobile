import Domain
import SwiftUI

/// The notifications this device shows, by topic, for every account on it.
struct PushTopicsScreen: View {
    let session: ReaderSession
    private let topics = PushTopics()
    @State private var muted: Set<PushTopic> = []

    var body: some View {
        AlignedList {
            Section {
                ForEach(PushTopic.allCases, id: \.self) { topic in
                    Toggle(topic.title, isOn: shows(topic))
                }
            } footer: {
                Text("Applies to every account on this device. The app itself still lists all notifications.")
            }
        }
        .navigationTitle("Kinds of Notifications")
        .navigationBarTitleDisplayMode(.inline)
        .onAppear { muted = topics.muted }
    }

    private func shows(_ topic: PushTopic) -> Binding<Bool> {
        Binding(
            get: { !muted.contains(topic) },
            set: { shown in
                topics.mute(topic, !shown)
                muted = topics.muted
                session.pushTopicsChanged?()
            })
    }
}

extension PushTopic {
    fileprivate var title: LocalizedStringKey {
        switch self {
        case .mentions: "Mentions and Quotes"
        case .reactions: "Favourites, Boosts and Reactions"
        case .follows: "Follows"
        case .posts: "New Posts, Polls and Requests"
        case .events: "Events"
        case .voice: "Voice rooms"
        case .notices: "From the Server"
        }
    }
}
