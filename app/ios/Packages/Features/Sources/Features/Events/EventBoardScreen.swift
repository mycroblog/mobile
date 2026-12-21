import Domain
import SwiftUI

struct EventBoardScreen: View {
    let detail: EventDetail
    let session: ReaderSession
    let account: SignedInAccount
    @Environment(\.posting) private var posting
    @State private var rows = PagedRows<TimelineItem>()
    @State private var selected: String?

    var body: some View {
        List {
            if detail.event?.canWriteBoard != true { Text("This board is read-only.").foregroundStyle(.secondary) }
            ForEach(rows.items) { item in
                EventBoardRow(item: item, open: { selected = $0 })
            }
            PageFooter(rows: rows, empty: "No board posts yet.", load: load)
        }
        .listStyle(.plain)
        .navigationTitle("Event Board")
        .toolbar {
            if detail.event?.canWriteBoard == true, let posting, posting.account.id == account.id {
                Button("Post to Board", systemImage: "square.and.pencil") { posting.openBoard(detail.id) }
            }
        }
        .safeAreaInset(edge: .top, spacing: 0) {
            if let posting, posting.account.id == account.id {
                OutboxRows(context: account.context, threadID: nil, outbox: posting.outbox, eventID: detail.id) {
                    Task { await load(false) }
                }
            }
        }
        .navigationDestination(item: $selected) { id in
            EventBoardThread(session: session, account: account, id: id)
        }
        .task { await load(false) }
        .refreshable { await load(false) }
    }

    private func load(_ more: Bool) async {
        await rows.load(more: more) { cursor in
            let page = try await detail.client.board(detail.id, cursor: cursor)
            return ItemsPage(page.items, cursor: page.nextCursor)
        }
    }
}

private struct EventBoardRow: View {
    let item: TimelineItem
    let open: (String) -> Void
    @State private var content = false
    @State private var media = false

    var body: some View {
        PostView(
            item: item, isContentOpen: content, isMediaShown: media,
            toggleContent: { content.toggle() }, toggleMedia: { media.toggle() }, open: { open(item.post.id) },
            openRelated: open
        )
        .buttonStyle(.borderless)
    }
}

private struct EventBoardThread: View {
    let session: ReaderSession
    let account: SignedInAccount
    let id: String
    @State private var next: String?
    @State private var position: ReadingPosition?
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        if let thread = session.threadModel(of: id, in: account.context) {
            ThreadScreen(
                model: thread, open: { next = $0 }, back: { dismiss() },
                savedPosition: position, savePosition: { position = $0 }
            )
            .navigationDestination(item: $next) { selected in
                EventBoardThread(session: session, account: account, id: selected)
            }
        } else {
            ContentUnavailableView("Post Unavailable", systemImage: "eye.slash")
        }
    }
}

struct PollEditor: View {
    @Binding var poll: DraftPollSettings?

    var body: some View {
        Section("Poll") {
            if let value = Binding($poll) {
                ForEach(value.wrappedValue.options.indices, id: \.self) { index in
                    TextField("Choice \(index + 1)", text: value.options[index])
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
