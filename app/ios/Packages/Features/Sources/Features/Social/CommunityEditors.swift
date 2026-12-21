import Domain
import SwiftUI

struct AccountListsScreen: View {
    let model: SocialModel
    @State private var editing: AccountList?
    @State private var deleting: AccountList?
    @State private var failure: String?

    var body: some View {
        CommunityList(model: model, load: { _ in ItemsPage(try await model.client.lists()) }) { list in
            NavigationLink(value: SocialRoute.community(.list(list.id))) {
                VStack(alignment: .leading) {
                    Text(verbatim: list.name).font(.headline)
                    Text("\(list.count) members").foregroundStyle(.secondary)
                }
            }
            .swipeActions {
                Button("Delete", role: .destructive) { deleting = list }
                Button("Rename") { editing = list }
            }
            .contextMenu {
                Button("Rename", systemImage: "pencil") { editing = list }
                Button("Delete", systemImage: "trash", role: .destructive) { deleting = list }
            }
        }
        .navigationTitle("Lists")
        .toolbar {
            Button("New List", systemImage: "plus") { editing = AccountList(id: "", name: "", count: 0) }
        }
        .sheet(item: $editing) { list in
            AccountListEditor(model: model, list: list)
        }
        .alert(
            "Delete this list?", isPresented: Binding(get: { deleting != nil }, set: { if !$0 { deleting = nil } }),
            presenting: deleting
        ) { list in
            Button("Delete", role: .destructive) { remove(list.id) }
            Button("Cancel", role: .cancel) {}
        } message: { list in
            Text(verbatim: list.name)
        }
        .alert(
            "Could Not Delete List", isPresented: Binding(get: { failure != nil }, set: { if !$0 { failure = nil } })
        ) {
            Button("OK") {}
        } message: {
            Text(verbatim: failure ?? "")
        }
    }

    private func remove(_ id: String) {
        Task {
            do { try await model.perform(.deleteList(id)) } catch { failure = socialError(error) }
        }
    }
}

private struct AccountListEditor: View {
    let model: SocialModel
    let list: AccountList
    @State private var name: String
    @State private var saving = false
    @State private var failure: String?
    @Environment(\.dismiss) private var dismiss

    init(model: SocialModel, list: AccountList) {
        self.model = model
        self.list = list
        _name = State(initialValue: list.name)
    }

    private var trimmed: String { name.trimmingCharacters(in: .whitespacesAndNewlines) }

    var body: some View {
        NavigationStack {
            Form {
                TextField("List name", text: $name)
                if let failure { Text(verbatim: failure).foregroundStyle(.red) }
            }
            .navigationTitle(list.id.isEmpty ? LocalizedStringKey("New List") : "Rename List")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save", action: save).disabled(!(1...50).contains(trimmed.count))
                }
            }
            .disabled(saving)
        }
        .interactiveDismissDisabled(saving)
    }

    private func save() {
        saving = true
        Task {
            defer { saving = false }
            do {
                try await model.perform(.saveList(id: list.id.isEmpty ? nil : list.id, name: trimmed))
                dismiss()
            } catch { failure = socialError(error) }
        }
    }
}

struct KeywordFiltersScreen: View {
    let model: SocialModel
    @State private var editing: KeywordRule?
    @State private var failure: String?

    var body: some View {
        CommunityList(model: model, load: { _ in ItemsPage(try await model.client.filters()) }) { filter in
            Button {
                editing = filter
            } label: {
                VStack(alignment: .leading, spacing: 6) {
                    Text(verbatim: filter.title).font(.headline)
                    Text(filter.hide ? LocalizedStringKey("Hide") : "Warn").font(.subheadline)
                    if let expiry = filter.expires {
                        if expiry <= Date.now {
                            Text("Expired").foregroundStyle(.secondary)
                        } else {
                            Text("Expires \(expiry, style: .date)")
                        }
                    }
                }
            }
            .swipeActions {
                Button("Delete", role: .destructive) { remove(filter.id) }
            }
            .contextMenu {
                Button("Edit", systemImage: "pencil") { editing = filter }
                Button("Delete", systemImage: "trash", role: .destructive) { remove(filter.id) }
            }
        }
        .navigationTitle("Keyword Filters")
        .toolbar {
            Button("New Filter", systemImage: "plus") { editing = KeywordRule() }
        }
        .sheet(item: $editing) { filter in KeywordEditor(model: model, filter: filter) }
        .alert(
            "Could Not Delete Filter", isPresented: Binding(get: { failure != nil }, set: { if !$0 { failure = nil } })
        ) {
            Button("OK") {}
        } message: {
            Text(verbatim: failure ?? "")
        }
    }

    private func remove(_ id: String) {
        Task {
            do { try await model.perform(.deleteFilter(id)) } catch { failure = socialError(error) }
        }
    }
}

private struct KeywordEditor: View {
    let model: SocialModel
    @State private var rule: KeywordRule
    @State private var saving = false
    @State private var failure: String?
    @Environment(\.dismiss) private var dismiss

    init(model: SocialModel, filter: KeywordRule) {
        self.model = model
        _rule = State(initialValue: filter)
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("Filter name", text: $rule.title)
                    Picker("Matching Posts", selection: $rule.hide) {
                        Text("Show Warning").tag(false)
                        Text("Hide").tag(true)
                    }
                    Toggle(
                        "Expires",
                        isOn: Binding(
                            get: { rule.expires != nil },
                            set: { enabled in
                                rule.expires = enabled ? Date.now.addingTimeInterval(86400) : nil
                            }))
                    if let expires = Binding($rule.expires) { DatePicker("Expiry", selection: expires) }
                }
                Section("Apply To") {
                    ForEach(KeywordRule.Context.allCases, id: \.self) { context in
                        Toggle(
                            context.label,
                            isOn: Binding(
                                get: { rule.contexts.contains(context) },
                                set: { enabled in
                                    if enabled { rule.contexts.insert(context) } else { rule.contexts.remove(context) }
                                }))
                    }
                }
                Section("Words and Phrases") {
                    ForEach($rule.words) { $word in
                        VStack(alignment: .leading) {
                            TextField("Word or phrase", text: $word.text)
                            Toggle("Whole Word", isOn: $word.whole)
                        }
                    }
                    .onDelete { rule.words.remove(atOffsets: $0) }
                    if rule.words.count < 100 {
                        Button("Add Word", systemImage: "plus") { rule.words.append(.init()) }
                    }
                    if !rule.valid {
                        Text("Name the filter, choose where it applies and add at least one distinct word or phrase.")
                            .foregroundStyle(.secondary)
                    }
                }
                if let failure { Text(verbatim: failure).foregroundStyle(.red) }
            }
            .navigationTitle(rule.id.isEmpty ? LocalizedStringKey("New Filter") : "Edit Filter")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) { Button("Save", action: save).disabled(!rule.valid) }
            }
            .disabled(saving)
        }
        .interactiveDismissDisabled(saving)
    }

    private func save() {
        saving = true
        Task {
            defer { saving = false }
            do {
                try await model.perform(.saveFilter(rule))
                dismiss()
            } catch { failure = socialError(error) }
        }
    }
}

extension KeywordRule.Context {
    fileprivate var label: LocalizedStringKey {
        switch self {
        case .home: "Home"
        case .notifications: "Notifications"
        case .public: "Public Timelines"
        case .thread: "Threads"
        case .account: "Profiles"
        }
    }
}
