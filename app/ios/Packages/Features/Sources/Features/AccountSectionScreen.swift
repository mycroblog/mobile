import Domain
import SwiftUI

struct AccountSectionScreen: View {
    let section: AccountSection
    let tools: any AccountTools
    let origin: URL
    private var browserPath: String? {
        switch section {
        case .retention: "account/auto-delete"
        case .aliases: "account/aliases"
        case .membership, .plans: "supporter"
        case .tips: "supporter/tip"
        case .emojis, .emojiRequests: "custom-emojis"
        default: nil
        }
    }
    @State private var unavailable = false

    private struct Edit: Identifiable {
        let id = UUID()
        let item: AccountItem
        let action: AccountButton
    }

    @State private var rows: [AccountItem] = []
    @State private var cursor: String?
    @State private var busy = false
    @State private var failed = false
    @State private var pending: Edit?
    @State private var input = ""

    var body: some View {
        List {
            if busy { ProgressView() }
            if unavailable { Text("This section is unavailable to this account or app.") }
            if let browserPath {
                Link(
                    "Manage in Browser",
                    destination: origin.appending(path: "settings").appending(path: browserPath))
            }
            if failed {
                Text("Could not load or save changes.").foregroundStyle(.red)
                Button("Reload") { Task { await load() } }
            }
            if section == .domains { addButton(.mute) }
            if rows.isEmpty && !busy && !failed && !unavailable {
                ContentUnavailableView("Nothing to Show", systemImage: "tray")
            }
            ForEach(rows.indices, id: \.self) { index in
                let item = rows[index]
                VStack(alignment: .leading, spacing: 6) {
                    Text(verbatim: item.title).textSelection(.enabled)
                    if !item.detail.isEmpty {
                        Text(verbatim: item.detail).font(.subheadline).foregroundStyle(.secondary).textSelection(
                            .enabled)
                    }
                    if section == .about, let url = URL(string: item.target),
                        ["http", "https"].contains(url.scheme?.lowercased() ?? "")
                    {
                        Link("Open Link", destination: url)
                    }
                    ForEach(item.buttons, id: \.self) { button in
                        Button(button.rawValue) { edit(item, button) }
                            .buttonStyle(.borderless)
                    }
                }
            }
            if let cursor {
                Button("Load More") { Task { await load(cursor) } }
            }
        }
        .disabled(busy)
        .navigationTitle(section.rawValue)
        .task { await load() }
        .refreshable { await load() }
        .sheet(item: $pending) { edit in
            if edit.action == .requestEmoji || edit.action == .replaceImage {
                EmojiRequestForm(tools: tools, item: edit.item, replacing: edit.action == .replaceImage) {
                    pending = nil
                    Task { await load() }
                }
            } else {
                NavigationStack {
                    Form {
                        Section {
                            Text(verbatim: edit.item.title)
                            if [.mute, .alias, .edit].contains(edit.action) {
                                TextField(edit.action.rawValue, text: $input)
                                    .textInputAutocapitalization(.never)
                                    .autocorrectionDisabled()
                            } else if !edit.item.choices.isEmpty {
                                Picker(edit.item.title, selection: $input) {
                                    ForEach(edit.item.choices, id: \.self) { Text(verbatim: $0).tag($0) }
                                }
                                .pickerStyle(.inline)
                            } else if !edit.item.detail.isEmpty {
                                Text(verbatim: edit.item.detail)
                            }
                        }
                        let destructive = [.delete, .revoke, .remove, .withdraw].contains(edit.action)
                        Button(
                            edit.action == .edit ? "Save" : edit.action.rawValue, role: destructive ? .destructive : nil
                        ) {
                            let value = input.trimmingCharacters(in: .whitespacesAndNewlines)
                            pending = nil
                            Task { await load(edit: edit, value: value) }
                        }
                        .disabled(
                            [.mute, .alias].contains(edit.action)
                                && input.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    }
                    .navigationTitle(section.rawValue)
                    .toolbar {
                        ToolbarItem(placement: .cancellationAction) {
                            Button("Cancel") { pending = nil }
                        }
                    }
                }
                .presentationDetents([.medium, .large])
            }
        }
    }

    private func addButton(_ action: AccountButton) -> some View {
        Button(action.rawValue) { edit(AccountItem(action.rawValue), action) }
    }

    private func edit(_ item: AccountItem, _ action: AccountButton) {
        input = item.detail
        pending = Edit(item: item, action: action)
    }

    private func load(_ after: String? = nil, edit: Edit? = nil, value: String = "") async {
        guard !busy else { return }
        busy = true
        failed = false
        unavailable = false
        defer { busy = false }
        do {
            if let edit {
                try await tools.apply(section, target: edit.item.target, action: edit.action, input: value)
                if section == .publishing {
                    NotificationCenter.default.post(name: .displaySettingsChanged, object: nil)
                }
            }
            let page = try await tools.page(section, cursor: after)
            rows = after == nil ? page.items : rows + page.items
            cursor = page.cursor
        } catch TimelineLoadError.problem(_, 403), TimelineLoadError.notFound {
            unavailable = true
        } catch {
            if !Task.isCancelled { failed = true }
        }
    }
}
