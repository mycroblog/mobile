import Domain
import Observation
import SwiftUI

/// Settings that the server keeps and answers as one value. A change shows at once and gives way to what the server
/// answers; one that fails is taken back alone. Changes are sent in order, and outlive the screen that made them.
@Observable
final class SettingsValue<Value: Sendable> {
    private struct Change {
        let id: UUID
        let apply: (inout Value) -> Void
    }

    private var stored: Value?
    private var changes: [Change] = []
    private(set) var loadFailure: SettingsFailure?
    /// Why the last change was refused, until the reader has seen it.
    var failure: String?
    @ObservationIgnored private var last: Task<Void, Never>?
    @ObservationIgnored private var revision = 0

    /// What the server holds, with the changes that it has not answered yet.
    var value: Value? {
        stored.map { stored in changes.reduce(into: stored) { value, change in change.apply(&value) } }
    }

    func load(_ fetch: () async throws -> Value) async {
        let started = revision
        do {
            let value = try await fetch()
            // A change that was answered in the meantime is newer than this.
            guard started == revision, !Task.isCancelled else { return }
            stored = value
            loadFailure = nil
        } catch {
            guard !Task.isCancelled else { return }
            if stored == nil { loadFailure = SettingsFailure(error) } else { failure = socialError(error) }
        }
    }

    func change(_ apply: @escaping (inout Value) -> Void, send: @escaping () async throws -> Value) {
        let change = Change(id: UUID(), apply: apply)
        changes.append(change)
        let previous = last
        last = Task {
            await previous?.value
            do {
                stored = try await send()
            } catch {
                failure = socialError(error)
            }
            revision += 1
            changes.removeAll { $0.id == change.id }
        }
    }

    /// Saves what a form holds. The form shows the failure, and keeps what was typed.
    func save(_ send: () async throws -> Value) async throws {
        await last?.value
        stored = try await send()
        revision += 1
    }

    /// Returns when every change was answered.
    func settled() async { await last?.value }
}

/// Why a section shows nothing. One the server does not offer to this account has no Try Again.
enum SettingsFailure: Equatable {
    case unavailable
    case failed(String)

    init(_ error: any Error) {
        switch error {
        case TimelineLoadError.problem(_, 403), TimelineLoadError.notFound: self = .unavailable
        default: self = .failed(socialError(error))
        }
    }
}

/// A list over one value of the settings, with its loading, its failures and the page that manages it on the web.
struct SettingsForm<Value: Sendable, Content: View>: View {
    let model: SettingsValue<Value>
    var browser: URL?
    let load: () async throws -> Value
    @ViewBuilder let content: (Value) -> Content

    var body: some View {
        AlignedList {
            if let value = model.value {
                content(value)
                if let browser { ManageInBrowser(url: browser) }
            }
        }
        .overlay {
            if model.value == nil {
                switch model.loadFailure {
                case .unavailable: SettingsUnavailable(browser: browser)
                case .failed(let message): FailureView(message: message) { await model.load(load) }
                case nil: ProgressView()
                }
            }
        }
        .task { await model.load(load) }
        .refreshable { await model.load(load) }
        .savingFailure(Binding(get: { model.failure }, set: { model.failure = $0 }))
    }
}

struct SettingsUnavailable: View {
    let browser: URL?

    var body: some View {
        ContentUnavailableView {
            Label("Not Available", systemImage: "nosign")
        } description: {
            Text("This section is unavailable to this account or app.")
        } actions: {
            if let browser { Link("Manage in Browser", destination: browser) }
        }
    }
}

struct ManageInBrowser: View {
    let url: URL

    var body: some View {
        Section { WebRow(title: "Manage in Browser", url: url) }
    }
}

/// A row that opens a page of the server in the browser.
struct WebRow: View {
    let title: LocalizedStringKey
    let url: URL

    var body: some View {
        Link(destination: url) {
            HStack {
                Text(title)
                Spacer()
                Image(systemName: "arrow.up.right.square").accessibilityLabel("Open in Browser")
            }
        }
        .menuRowSeparator()
    }
}

/// What a row of a list can be asked to do, after a confirmation.
struct RowAction<Item: Sendable> {
    let title: LocalizedStringKey
    let symbol: String
    let question: (Item) -> Text
    var applies: (Item) -> Bool = { _ in true }
    /// Answers with what the row holds from then on, or nil when it leaves the list.
    let send: (Item) async throws -> Item?
}

/// A paged list of the settings. An action changes its own row alone and leaves the loaded pages in place.
struct SettingsRows<Item: Identifiable & Sendable, Header: View, Row: View>: View where Item.ID: Sendable {
    let rows: PagedRows<Item>
    let empty: LocalizedStringKey
    let symbol: String
    var browser: URL?
    var action: RowAction<Item>?
    let load: (String?) async throws -> ItemsPage<Item>
    @ViewBuilder let header: () -> Header
    @ViewBuilder let row: (Item) -> Row
    @State private var unavailable = false

    var body: some View {
        AlignedList {
            if !unavailable {
                header()
                Section {
                    ForEach(rows.items) { item in
                        if let action, action.applies(item) {
                            ActionRow(item: item, action: action, rows: rows) { row(item) }
                        } else {
                            row(item).menuRowSeparator()
                        }
                    }
                    PageFooter(rows: rows, empty: empty, symbol: symbol, place: .below, load: fetch)
                }
                if let browser { ManageInBrowser(url: browser) }
            }
        }
        .overlay { if unavailable { SettingsUnavailable(browser: browser) } }
        .task { if rows.pages == 0 { await fetch(false) } }
        .refreshable { await fetch(false) }
    }

    private func fetch(_ more: Bool) async {
        await rows.load(more: more, keepingLength: true) { cursor in
            do {
                let page = try await load(cursor)
                unavailable = false
                return page
            } catch {
                if SettingsFailure(error) == .unavailable, !Task.isCancelled { unavailable = true }
                throw error
            }
        }
    }
}

extension SettingsRows where Header == EmptyView {
    init(
        rows: PagedRows<Item>, empty: LocalizedStringKey, symbol: String, browser: URL? = nil,
        action: RowAction<Item>? = nil,
        load: @escaping (String?) async throws -> ItemsPage<Item>, @ViewBuilder row: @escaping (Item) -> Row
    ) {
        self.init(
            rows: rows, empty: empty, symbol: symbol, browser: browser, action: action, load: load,
            header: { EmptyView() }, row: row)
    }
}

private struct ActionRow<Item: Identifiable & Sendable, Content: View>: View {
    let item: Item
    let action: RowAction<Item>
    let rows: PagedRows<Item>
    @ViewBuilder let content: () -> Content
    @State private var asking = false
    @State private var sending = false
    @State private var failure: String?

    var body: some View {
        HStack {
            content().frame(maxWidth: .infinity, alignment: .leading)
            if sending { ProgressView() }
        }
        .disabled(sending)
        .menuRowSeparator()
        .swipeActions(allowsFullSwipe: false) {
            // Without the destructive role, which takes the row away before the question is answered.
            Button(action.title, systemImage: action.symbol) { asking = true }.tint(.red)
        }
        .contextMenu {
            Button(action.title, systemImage: action.symbol, role: .destructive) { asking = true }
        }
        .confirmationDialog(action.question(item), isPresented: $asking, titleVisibility: .visible) {
            Button(action.title, role: .destructive, action: send)
        }
        .savingFailure($failure)
    }

    private func send() {
        guard !sending else { return }
        sending = true
        Task {
            defer { sending = false }
            do {
                if let changed = try await action.send(item) { rows.replace(changed) } else { rows.remove(item.id) }
            } catch { failure = socialError(error) }
        }
    }
}

/// A form in a sheet that closes only once the server took what it holds; a failure keeps the input and says why.
struct SettingsSheet<Fields: View>: View {
    let title: LocalizedStringKey
    var confirm: LocalizedStringKey = "Save"
    let changed: Bool
    let valid: Bool
    let save: () async throws -> Void
    @ViewBuilder let fields: () -> Fields
    @State private var asking = false
    @State private var saving = false
    @State private var failure: String?
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            AlignedForm {
                fields()
                if let failure { Text(verbatim: failure).foregroundStyle(.red) }
            }
            .disabled(saving)
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { if changed { asking = true } else { dismiss() } }.disabled(saving)
                }
                ToolbarItem(placement: .confirmationAction) {
                    if saving {
                        ProgressView()
                    } else {
                        Button(confirm, action: send).disabled(!changed || !valid)
                    }
                }
            }
            .discardGuard(changed: changed, sending: saving, asking: $asking) { dismiss() }
        }
    }

    private func send() {
        saving = true
        failure = nil
        Task {
            defer { saving = false }
            do {
                try await save()
                dismiss()
            } catch { failure = socialError(error) }
        }
    }
}

extension View {
    func savingFailure(_ message: Binding<String?>) -> some View {
        alert(
            "Could Not Save",
            isPresented: Binding(get: { message.wrappedValue != nil }, set: { if !$0 { message.wrappedValue = nil } }),
            presenting: message.wrappedValue
        ) { _ in
            Button("OK") {}
        } message: { text in
            Text(verbatim: text)
        }
    }
}
