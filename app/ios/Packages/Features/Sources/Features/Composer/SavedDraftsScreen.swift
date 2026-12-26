import Domain
import SwiftUI

struct SavedDraftsScreen: View {
    let client: any DraftService
    let account: SignedInAccount
    let outbox: any PostOutbox
    let open: (PostDraft) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var rows = PagedRows<SavedDraft>()
    @State private var scheduled = false
    @State private var removing: SavedDraft?
    @State private var loading = false
    @State private var failure: String?

    var body: some View {
        NavigationStack {
            AlignedList {
                Section {
                    Picker("Show", selection: $scheduled) {
                        Text("Drafts").tag(false)
                        Text("Scheduled").tag(true)
                    }
                    .pickerStyle(.segmented)
                    .listFilter()
                } header: {
                    HandleText(address: account.address)
                        .textCase(nil)
                }
                ForEach(rows.items) { item in
                    Button {
                        perform { open(try await client.serverDraft(item.id).draft) }
                    } label: {
                        VStack(alignment: .leading, spacing: 4) {
                            item.draft.summary.lineLimit(3)
                            Text(
                                item.draft.scheduledAt ?? item.updated,
                                format: .dateTime.year().month().day().hour().minute()
                            )
                            .font(.subheadline).foregroundStyle(.secondary)
                            if let reason = item.failure {
                                Label(reason.explanation, systemImage: "exclamationmark.circle")
                                    .font(.subheadline)
                                    .foregroundStyle(.red)
                            }
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    .foregroundStyle(.primary)
                    .swipeActions(allowsFullSwipe: false) {
                        Button("Delete", role: .destructive) { removing = item }
                        if item.draft.scheduledAt != nil {
                            Button("Unschedule", systemImage: "calendar.badge.minus") {
                                perform {
                                    let shown = rows
                                    try await client.unscheduleDraft(item.id)
                                    shown.remove(item.id)
                                    reload()
                                }
                            }
                            .tint(.orange)
                        }
                    }
                }
                PageFooter(
                    rows: rows, empty: scheduled ? "No Scheduled Posts" : "No Drafts",
                    symbol: scheduled ? "calendar.badge.clock" : "doc", place: .below, load: load)
            }
            .disabled(loading)
            .overlay { if loading { ProgressView() } }
            .navigationTitle("Server Drafts")
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Close") { dismiss() } } }
            .task(id: scheduled) {
                rows = PagedRows()
                await load(false)
            }
            .refreshable { await load(false) }
            .confirmationDialog(
                "Delete draft and any schedule?",
                isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }),
                titleVisibility: .visible, presenting: removing
            ) { item in
                Button("Delete", role: .destructive) {
                    perform {
                        let shown = rows
                        try await client.deleteDraft(item.id)
                        shown.remove(item.id)
                        reload()
                        if let local = try outbox.draft(target: item.draft.storageTarget, in: account.context) {
                            try outbox.discard(local.id, in: account.context)
                        }
                    }
                }
            }
            .alert(
                "Could Not Complete Action",
                isPresented: Binding(get: { failure != nil }, set: { if !$0 { failure = nil } })
            ) {
                Button("OK", role: .cancel) {}
            } message: {
                Text(failure ?? "")
            }
        }
    }

    private func load(_ more: Bool) async {
        let filter = scheduled
        await rows.load(more: more) { try await client.drafts(scheduled: filter, cursor: $0) }
    }

    /// Reads the list again after a change of it. The next change does not wait for that.
    private func reload() {
        Task { await load(false) }
    }

    private func perform(_ action: @escaping () async throws -> Void) {
        loading = true
        Task {
            defer { loading = false }
            do { try await action() } catch { failure = socialError(error) }
        }
    }
}

extension ScheduleFailure {
    fileprivate var explanation: LocalizedStringKey {
        switch self {
        case .restricted: "Not published: your account was restricted."
        case .replyUnavailable: "Not published: the post it replies to is unavailable."
        case .quoteUnavailable: "Not published: the quoted post is unavailable."
        case .mediaUnavailable: "Not published: an attachment is unavailable."
        case .invalid: "Not published: the server no longer accepts this post as it is."
        case .rejected: "Not published: the server’s review refused it."
        case .unknown: "Not published at the scheduled time."
        }
    }
}

struct ArticlePreviewScreen: View {
    let client: any DraftService
    let draft: PostDraft
    @State private var preview: ArticlePreview?
    @State private var failure: String?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                EmojiText(draft.article?.title ?? "").font(.title)
                if let preview {
                    EmojiText(preview.summary).foregroundStyle(.secondary)
                    Text(
                        "\(preview.bytes) of \(preview.maxBytes) bytes · \(preview.images) of \(preview.maxImages) images"
                    )
                    .font(.caption)
                    .foregroundStyle(
                        preview.bytes > preview.maxBytes || preview.images > preview.maxImages ? Color.red : .secondary)
                    Divider()
                    PostContentView(blocks: preview.content)
                } else if let failure {
                    SocialFailure(message: failure) { Task { await load() } }
                } else {
                    ProgressView()
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding()
        }
        .navigationTitle("Article Preview")
        .task { await load() }
    }

    private func load() async {
        failure = nil
        do { preview = try await client.preview(draft) } catch { failure = socialError(error) }
    }
}
