import Domain
import SwiftUI

/// The emoji the account made, and how many more it may ask for.
struct OwnEmojiScreen: View {
    let tools: any AccountTools
    let browser: URL
    @State private var rows = PagedRows<OwnEmoji>()
    @State private var quota: EmojiQuota?
    @State private var requesting = false

    var body: some View {
        SettingsRows(
            rows: rows, empty: "You Have Not Made Any Emoji", symbol: "face.smiling", browser: browser, load: page
        ) {
            if let quota { EmojiQuotaSection(quota: quota) }
        } row: { emoji in
            NavigationLink {
                OwnEmojiDetail(id: emoji.id, rows: rows, quota: quota, tools: tools)
            } label: {
                HStack(spacing: 12) {
                    EmojiThumbnail(image: emoji.image)
                    VStack(alignment: .leading) {
                        Text(verbatim: ":\(emoji.shortcode):")
                        Text(emoji.status).font(.subheadline).foregroundStyle(.secondary)
                    }
                }
            }
        }
        .navigationTitle("My emoji")
        .toolbar {
            Button("Request Emoji", systemImage: "plus") { requesting = true }.disabled(quota?.allowsRequest != true)
        }
        .sheet(isPresented: $requesting) {
            EmojiRequestForm(tools: tools, replacing: nil) { _ in reload() }
        }
    }

    private func page(_ cursor: String?) async throws -> ItemsPage<OwnEmoji> {
        let answer = try await tools.ownEmojis(cursor: cursor)
        quota = answer.quota
        return answer.page
    }

    private func reload() {
        Task { await rows.load(keepingLength: true, fetch: page) }
    }
}

private struct EmojiQuotaSection: View {
    let quota: EmojiQuota

    var body: some View {
        Section("Requests This Month") {
            LabeledContent("Used") {
                if let limit = quota.limit {
                    Text("\(quota.used) of \(limit)")
                } else {
                    Text("\(quota.used), no limit")
                }
            }
            LabeledContent("Waiting for a Decision") { Text(quota.pending, format: .number) }
            LabeledContent("Resets") { Text(quota.resetsAt, format: .dateTime.year().month().day()) }
        }
    }
}

extension OwnEmoji {
    fileprivate var status: LocalizedStringKey {
        if !enabled { return "Turned off by the server" }
        return visibleInPicker ? "Shown in the emoji picker" : "Hidden from the emoji picker"
    }
}

/// An emoji of the size of a row, or its place while it loads.
struct EmojiThumbnail: View {
    let image: URL?
    @ScaledMetric(relativeTo: .body) private var size: CGFloat = 36

    var body: some View {
        MotionImage(url: image, pixels: 180, mode: .fit) {
            Image(systemName: "face.dashed").resizable().scaledToFit().foregroundStyle(.tertiary)
        }
        .frame(width: size, height: size)
        .accessibilityHidden(true)
    }
}

private struct OwnEmojiDetail: View {
    let id: String
    let rows: PagedRows<OwnEmoji>
    let quota: EmojiQuota?
    let tools: any AccountTools
    @State private var visible: Bool?
    @State private var editing = false
    @State private var replacing = false
    @State private var asking = false
    @State private var deleting = false
    @State private var failure: String?
    @ScaledMetric(relativeTo: .title) private var size: CGFloat = 96
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        AlignedList {
            if let emoji = rows.items.first(where: { $0.id == id }) {
                Section {
                    VStack(spacing: 8) {
                        MotionImage(url: emoji.image, pixels: 360, mode: .fit) { ProgressView() }
                            .frame(width: size, height: size)
                            .accessibilityHidden(true)
                        Text(verbatim: ":\(emoji.shortcode):").font(.headline).textSelection(.enabled)
                        if !emoji.enabled { Text("Turned off by the server").foregroundStyle(.secondary) }
                    }
                    .frame(maxWidth: .infinity)
                }
                Section {
                    Toggle("Show in emoji picker", isOn: show(emoji)).disabled(visible != nil)
                    LabeledContent("Category") {
                        if emoji.category.isEmpty { Text("None") } else { Text(verbatim: emoji.category) }
                    }
                    LabeledContent("Aliases") {
                        if emoji.aliases.isEmpty {
                            Text("None")
                        } else {
                            Text(verbatim: emoji.aliases.joined(separator: ", "))
                        }
                    }
                    Button("Edit Category and Aliases") { editing = true }
                }
                Section {
                    Button("Request Image Change") { replacing = true }.disabled(quota?.allowsRequest == false)
                    Button(role: .destructive) {
                        asking = true
                    } label: {
                        HStack {
                            Text("Delete Emoji")
                            Spacer()
                            if deleting { ProgressView() }
                        }
                    }
                    .disabled(deleting)
                    .confirmationDialog(
                        "Delete :\(emoji.shortcode):?", isPresented: $asking, titleVisibility: .visible
                    ) {
                        Button("Delete Emoji", role: .destructive, action: delete)
                    } message: {
                        Text("Posts that use it show its name instead.")
                    }
                }
                .sheet(isPresented: $editing) {
                    EmojiNamesForm(emoji: emoji) { category, aliases in
                        rows.replace(try await tools.updateEmoji(id, .names(category: category, aliases: aliases)))
                    }
                }
                .sheet(isPresented: $replacing) {
                    EmojiRequestForm(tools: tools, replacing: emoji) { _ in }
                }
            }
        }
        .navigationTitle("Emoji")
        .navigationBarTitleDisplayMode(.inline)
        .savingFailure($failure)
    }

    private func show(_ emoji: OwnEmoji) -> Binding<Bool> {
        Binding(
            get: { visible ?? emoji.visibleInPicker },
            set: { value in
                guard visible == nil, value != emoji.visibleInPicker else { return }
                visible = value
                Task {
                    defer { visible = nil }
                    do {
                        rows.replace(try await tools.updateEmoji(id, .visibleInPicker(value)))
                    } catch { failure = socialError(error) }
                }
            })
    }

    private func delete() {
        deleting = true
        Task {
            defer { deleting = false }
            do {
                try await tools.deleteEmoji(id)
                rows.remove(id)
                dismiss()
            } catch { failure = socialError(error) }
        }
    }
}

private struct EmojiNamesForm: View {
    static let limit = 10
    let emoji: OwnEmoji
    let save: (String, [String]) async throws -> Void
    @State private var category: String
    @State private var aliases: [String]
    @State private var alias = ""

    init(emoji: OwnEmoji, save: @escaping (String, [String]) async throws -> Void) {
        self.emoji = emoji
        self.save = save
        _category = State(initialValue: emoji.category)
        _aliases = State(initialValue: emoji.aliases)
    }

    private var name: String { category.trimmingCharacters(in: .whitespacesAndNewlines) }
    /// The aliases with the one still in the field, so that Save does not lose it.
    private var all: [String] { alias.isEmpty ? aliases : aliases + [alias] }
    private var canAdd: Bool {
        EmojiSubmission.isShortcode(alias) && !aliases.contains(alias) && aliases.count < Self.limit
    }

    var body: some View {
        SettingsSheet(
            title: "Category and Aliases", changed: name != emoji.category || all != emoji.aliases,
            valid: name.count <= 64 && (alias.isEmpty || canAdd)
        ) {
            try await save(name, all)
        } fields: {
            Section {
                TextField("Category", text: $category)
            } header: {
                Text("Category")
            } footer: {
                Text("Up to 64 characters.")
            }
            Section {
                ForEach(aliases, id: \.self) { value in
                    Text(verbatim: value).contextMenu {
                        Button("Remove", systemImage: "trash", role: .destructive) { aliases.removeAll { $0 == value } }
                    }
                }
                .onDelete { aliases.remove(atOffsets: $0) }
                if aliases.count < Self.limit {
                    HStack {
                        TextField("New Alias", text: $alias)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                            .onSubmit(add)
                        Button("Add", action: add).buttonStyle(.borderless).disabled(!canAdd)
                    }
                }
            } header: {
                Text("Aliases")
            } footer: {
                Text("Use 2–30 letters A–Z, digits or underscores.")
            }
        }
    }

    private func add() {
        guard canAdd else { return }
        aliases.append(alias)
        alias = ""
    }
}

/// What the account asked the administrators for, and what they decided.
struct EmojiRequestsScreen: View {
    let tools: any AccountTools
    let browser: URL
    @State private var rows = PagedRows<EmojiRequest>()
    @State private var requesting = false

    var body: some View {
        SettingsRows(
            rows: rows, empty: "You Have Not Requested Any Emoji", symbol: "face.smiling", browser: browser,
            action: RowAction(
                title: "Withdraw", symbol: "arrow.uturn.backward",
                question: { Text("Withdraw the request for :\($0.shortcode):?") },
                applies: { $0.state == .pending }, send: { try await tools.withdrawEmojiRequest($0.id) }),
            load: { try await tools.emojiRequests(cursor: $0) }
        ) { request in
            HStack(spacing: 12) {
                EmojiThumbnail(image: request.image)
                VStack(alignment: .leading, spacing: 2) {
                    Text(verbatim: ":\(request.shortcode):")
                    HStack {
                        Text(request.state.title)
                        Text(request.createdAt, format: .dateTime.year().month().day())
                    }
                    .font(.subheadline).foregroundStyle(.secondary)
                    if request.replacesImage {
                        Text("Image change").font(.subheadline).foregroundStyle(.secondary)
                    }
                    if let reason = request.reason, !reason.isEmpty { Text(verbatim: reason).font(.subheadline) }
                }
            }
            .accessibilityElement(children: .combine)
        }
        .navigationTitle("Emoji requests")
        .toolbar { Button("Request Emoji", systemImage: "plus") { requesting = true } }
        .sheet(isPresented: $requesting) {
            EmojiRequestForm(tools: tools, replacing: nil) { rows.add($0) }
        }
    }
}

extension EmojiRequest.State {
    var title: LocalizedStringKey {
        switch self {
        case .pending: "Waiting for a Decision"
        case .approved: "Approved"
        case .rejected: "Rejected"
        case .withdrawn: "Withdrawn"
        case .lapsed: "Lapsed"
        }
    }
}

/// Every custom emoji of the server, by category.
struct EmojiDirectoryScreen: View {
    let tools: any AccountTools
    @State private var model = SettingsValue<[ComposerEmoji]>()
    @State private var query = ""
    @State private var opened: ComposerEmoji?
    @ScaledMetric(relativeTo: .body) private var size: CGFloat = 44

    var body: some View {
        SettingsForm(model: model, load: { try await tools.emojiDirectory() }) { emojis in
            let groups = Self.groups(emojis, matching: query)
            ForEach(groups, id: \.category) { group in
                Section {
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: size + 12))], spacing: 12) {
                        ForEach(group.emojis) { emoji in
                            Button {
                                opened = emoji
                            } label: {
                                MotionImage(url: emoji.image, pixels: 180, mode: .fit) {
                                    Image(systemName: "face.dashed").foregroundStyle(.tertiary)
                                }
                                .frame(width: size, height: size)
                                .contentShape(Rectangle())
                            }
                            .accessibilityLabel(Text(verbatim: emoji.shortcode))
                        }
                    }
                    .buttonStyle(.borderless)
                } header: {
                    if group.category.isEmpty { Text("No Category") } else { Text(verbatim: group.category) }
                }
            }
            if emojis.isEmpty {
                EmptyList(title: "This Server Has No Custom Emoji", symbol: "face.smiling")
            } else if groups.isEmpty {
                ContentUnavailableView.search(text: query).listState()
            }
        }
        .navigationTitle("Emoji directory")
        .searchable(text: $query, prompt: "Search emoji")
        .sheet(item: $opened) { emoji in EmojiCard(emoji: emoji).presentationDetents([.medium]) }
    }

    /// The emoji that `query` finds, by category; those without one come last.
    static func groups(_ emojis: [ComposerEmoji], matching query: String) -> [(
        category: String, emojis: [ComposerEmoji]
    )] {
        let term = query.trimmingCharacters(in: CharacterSet(charactersIn: ": "))
        let found = emojis.filter { emoji in
            term.isEmpty
                || ([emoji.shortcode, emoji.category ?? ""] + emoji.aliases)
                    .contains { $0.localizedCaseInsensitiveContains(term) }
        }
        return Dictionary(grouping: found) { $0.category ?? "" }
            .map { (category: $0.key, emojis: $0.value) }
            .sorted {
                if $0.category.isEmpty != $1.category.isEmpty { return $1.category.isEmpty }
                return $0.category.localizedStandardCompare($1.category) == .orderedAscending
            }
    }
}

private struct EmojiCard: View {
    let emoji: ComposerEmoji
    @ScaledMetric(relativeTo: .title) private var size: CGFloat = 96
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            AlignedList {
                MotionImage(url: emoji.image, pixels: 360, mode: .fit) { ProgressView() }
                    .frame(width: size, height: size)
                    .frame(maxWidth: .infinity)
                    .accessibilityHidden(true)
                LabeledContent("Shortcode") { Text(verbatim: emoji.code).textSelection(.enabled) }
                if !emoji.aliases.isEmpty {
                    LabeledContent("Aliases") { Text(verbatim: emoji.aliases.joined(separator: ", ")) }
                }
                if let category = emoji.category, !category.isEmpty {
                    LabeledContent("Category") { Text(verbatim: category) }
                }
            }
            .navigationTitle("Emoji")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
        }
    }
}
