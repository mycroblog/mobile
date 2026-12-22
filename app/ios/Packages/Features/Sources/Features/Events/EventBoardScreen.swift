import Domain
import SwiftUI

struct EventBoardScreen: View {
    let event: EventInfo
    let model: SocialModel
    @Environment(\.posting) private var posting

    /// The composer, when it writes for this account.
    private var writer: Posting? { posting?.account.id == model.account.id ? posting : nil }

    var body: some View {
        Group {
            if event.canReadBoard {
                SocialList(model: model, feed: .eventBoard(event.id)) { EmptyView() }
            } else {
                ContentUnavailableView("Board Unavailable", systemImage: "text.bubble")
            }
        }
        .navigationTitle("Event Board")
        .toolbar {
            if event.canWriteBoard, let writer {
                Button("Post to Board", systemImage: "square.and.pencil") { writer.openBoard(event.id) }
            }
        }
        .safeAreaInset(edge: .top, spacing: 0) {
            VStack(spacing: 0) {
                if event.canReadBoard && !event.canWriteBoard {
                    Text("This board is read-only.")
                        .font(.footnote).foregroundStyle(.secondary)
                        .frame(maxWidth: .infinity).padding(8).background(.bar)
                }
                if let writer {
                    OutboxRows(context: model.account.context, outbox: writer.outbox, eventID: event.id) {
                        model.touch(.eventBoard(event.id))
                    }
                }
            }
        }
    }
}

struct PollEditor: View {
    @Binding var poll: DraftPollSettings?

    var body: some View {
        Section("Poll") {
            if let value = Binding(lasting: $poll) {
                ForEach(Array(value.wrappedValue.options.enumerated()), id: \.offset) { index, option in
                    TextField("Choice \(index + 1)", text: value.options.lasting(at: index, option))
                }
                if value.wrappedValue.options.count < 4 {
                    Button("Add Choice", systemImage: "plus") { value.wrappedValue.options.append("") }
                }
                if value.wrappedValue.options.count > 2 {
                    Button("Remove Last Choice") { value.wrappedValue.options.removeLast() }
                }
                Picker("Duration", selection: value.expiresIn) {
                    Text("5 minutes").tag(300)
                    Text("1 hour").tag(3600)
                    Text("1 day").tag(86400)
                    Text("1 week").tag(604800)
                    Text("30 days").tag(2_592_000)
                }
                Toggle("Allow Multiple Choices", isOn: value.multiple)
                Toggle("Hide Results Until Closed", isOn: value.hideTotals)
                if !value.wrappedValue.isValid {
                    Text("Enter two to four distinct choices up to 50 characters each.").foregroundStyle(.secondary)
                }
                Button("Remove Poll", role: .destructive) { poll = nil }
            } else {
                Button("Add Poll", systemImage: "chart.bar") { poll = DraftPollSettings() }
            }
        }
    }
}

struct OpenEvent {
    let open: (String) -> Void
}

extension EnvironmentValues {
    @Entry var openEvent: OpenEvent?
}
