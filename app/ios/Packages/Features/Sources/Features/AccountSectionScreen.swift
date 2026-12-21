import Domain
import SwiftUI

enum PreferenceGroup: String, CaseIterable, Hashable {
    case reading = "Reading"
    case writing = "Writing"
    case language = "Language and Region"

    static func group(for target: String) -> Self {
        switch target {
        case "languages", "insert", "cards": .reading
        case "zone", "locale": .language
        default: .writing
        }
    }

    static func isInteraction(_ target: String) -> Bool {
        ["reply", "announce", "quote"].contains(target)
    }
}

extension AccountItem {
    /// A fixed server rule supplies no button. Only true two-state controls can
    /// bypass confirmation. Other actions (including sign-out) still use the sheet.
    var switchAction: AccountButton? {
        buttons.first { [.enable, .disable, .display, .hide].contains($0) }
    }

    var switchValue: Bool? {
        switchAction.map { $0 == .disable || $0 == .hide }
    }

    func change(to value: Bool) -> AccountButton? {
        guard let previous = switchValue, previous != value else { return nil }
        return switchAction
    }

    /// The server supplies names, account handles and rule text. Translate only labels
    /// the app generated for a known control, even if those names match an English key.
    func labelKey(in section: AccountSection) -> String? {
        switch section {
        case .publishing:
            switch target {
            case "visibility": return "Default visibility"
            case "reply": return "Replies"
            case "announce": return "Boosts"
            case "quote": return "Quotes"
            case "language": return "Post language"
            case "languages": return "Timeline languages"
            case "alt": return "Require media descriptions"
            case "insert": return "Show new posts automatically"
            case "cards": return "Link previews"
            case "zone": return "Time zone"
            case "locale": return "Web display language"
            default: return nil
            }
        case .requests:
            switch target {
            case "following": return "People I do not follow"
            case "follower": return "People who do not follow me"
            case "new": return "New accounts"
            case "private": return "Unsolicited private mentions"
            case "limited": return "Limited accounts"
            default: return nil
            }
        case .delivery:
            switch target.split(separator: "/").first.map(String.init) ?? "" {
            case "mention": return "Mentions"
            case "follow": return "New followers"
            case "follow_request": return "Follow requests"
            case "follow_accepted": return "Follow approvals"
            case "boost": return "Boosts"
            case "favourite": return "Favourites"
            case "reaction": return "Reactions"
            case "quote": return "Quotes"
            case "interaction_request": return "Interaction requests"
            case "poll_closed": return "Poll results"
            case "account_moved": return "Account moves"
            case "voice": return "Voice rooms"
            case "event": return "Events"
            case "status": return "New posts from subscriptions"
            case "admin_report": return "Reports to moderators"
            case "admin_sign_up": return "New sign-ups"
            case "admin_appeal": return "Moderation appeals"
            case "admin_webhook_disabled": return "Disabled webhooks"
            case "admin_hook_failing": return "Hook failures"
            case "admin_hook_appeal": return "Hook appeals"
            case "admin_domain_list_failing": return "Domain list failures"
            case "admin_custom_emoji_request": return "Custom emoji requests"
            case "admin_account_moved": return "Account moves on this server"
            case "admin_service_closure_due": return "Upcoming server closure"
            case "admin_error_group": return "Server errors"
            case "moderation": return "Moderation notices"
            case "service_closure": return "Server closure"
            case "supporter": return "Supporter activity"
            case "announcement": return "Announcements"
            case "auto_delete_limit": return "Automatic deletion limits"
            case "scheduled_status_failed": return "Failed scheduled posts"
            default: return nil
            }
        case .retention: return title
        case .income, .finance:
            return title == "Includes tips" && detail.isEmpty ? title : nil
        case .listing where target == "listed": return "Show me in the supporter list"
        case .invites where buttons == [.create]: return "Invitation"
        case .emojis where target.isEmpty: return title
        case .about where !target.isEmpty && ["Terms", "Privacy", "Commerce", "Service status"].contains(title):
            return title
        case .tags where buttons == [.edit]: return "Hashtags (comma-separated)"
        default: return nil
        }
    }

    /// The wire format stays unmodified when the rendered language changes.
    func choiceKeys(_ value: String) -> [String]? {
        let parts = PreferenceGroup.isInteraction(target) ? value.components(separatedBy: " · approve ") : [value]
        let keys = parts.compactMap { part -> String? in
            switch part {
            case "public": return "Public"
            case "unlisted": return "Unlisted"
            case "local": return "This server"
            case "private": return "Followers"
            case "direct": return "Mentioned accounts"
            case "mentioned": return "Mentioned accounts"
            case "nobody": return "Nobody"
            case "everyone": return "Everyone"
            case "followers": return "Followers"
            case "large": return "Large"
            case "small": return "Small"
            case "accept": return "Accept"
            case "filter": return "Send to Requests"
            case "drop": return "Drop"
            default: return nil
            }
        }
        return keys.count == parts.count && (1...2).contains(keys.count) ? keys : nil
    }
}

struct AccountSectionScreen: View {
    @Environment(\.locale) private var locale
    let section: AccountSection
    let tools: any AccountTools
    let origin: URL
    var preferences: PreferenceGroup? = nil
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

    @State private var changing: Edit?
    @State private var proposed = ""

    private var title: LocalizedStringKey { LocalizedStringKey(preferences?.rawValue ?? section.rawValue) }

    var body: some View {
        List {
            if busy && rows.isEmpty { ProgressView() }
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
            if section == .publishing {
                publishing
            } else if section == .delivery {
                delivery
            } else if section == .requests {
                Section {
                    controls(rows)
                } header: {
                    Text("Who can notify you")
                } footer: {
                    Text("Filter sends notifications to Requests. Drop discards them.")
                }
            } else {
                controls(rows)
            }
            if let cursor {
                Button("Load More") { Task { await load(cursor) } }
            }
        }
        .disabled(busy || changing != nil)
        .navigationTitle(title)
        .toolbar {
            if busy && !rows.isEmpty {
                ToolbarItem(placement: .primaryAction) { ProgressView() }
            }
        }
        .task { await load() }
        .refreshable { if changing == nil { await load() } }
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
                            label(edit.item)
                            if [.mute, .alias, .edit].contains(edit.action) {
                                TextField(
                                    LocalizedStringKey(prompt(edit.item, fallback: edit.action.rawValue)), text: $input,
                                    axis: .vertical
                                )
                                .textInputAutocapitalization(.never)
                                .autocorrectionDisabled()
                                if edit.action == .edit, section == .publishing {
                                    editHints(edit.item)
                                }
                            } else if !edit.item.choices.isEmpty {
                                Picker(selection: $input) {
                                    ForEach(edit.item.choices, id: \.self) { choice($0, item: edit.item).tag($0) }
                                } label: {
                                    label(edit.item)
                                }
                                .pickerStyle(.inline)
                            } else if !edit.item.detail.isEmpty {
                                Text(verbatim: edit.item.detail)
                            }
                        }
                        let destructive = [.delete, .revoke, .remove, .withdraw].contains(edit.action)
                        Button(
                            edit.action == .edit ? "Save" : LocalizedStringKey(edit.action.rawValue),
                            role: destructive ? .destructive : nil
                        ) {
                            let value = input.trimmingCharacters(in: .whitespacesAndNewlines)
                            pending = nil
                            Task { await load(edit: edit, value: value) }
                        }
                        .disabled(cannotSave(edit))
                    }
                    .navigationTitle(title)
                    .navigationBarTitleDisplayMode(.inline)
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

    @ViewBuilder private var publishing: some View {
        if preferences == nil || preferences == .reading {
            let items = group(.reading)
            if !items.isEmpty {
                Section("Timeline") {
                    controls(items)
                }
            }
        }
        if preferences == nil || preferences == .writing {
            let items = group(.writing)
            let defaults = items.filter { !PreferenceGroup.isInteraction($0.target) }
            let rules = items.filter { PreferenceGroup.isInteraction($0.target) }
            if !defaults.isEmpty {
                Section("New Posts") { controls(defaults) }
            }
            if !rules.isEmpty {
                Section {
                    controls(rules)
                } header: {
                    Text("Who can interact")
                } footer: {
                    Text(
                        "The first group can interact immediately. When approval is required, you decide whether to accept each request."
                    )
                }
            }
        }
        if preferences == nil || preferences == .language {
            let items = group(.language)
            if !items.isEmpty {
                Section("Language and Time Zone") { controls(items) }
            }
        }
    }

    private func group(_ group: PreferenceGroup) -> [AccountItem] {
        rows.filter { PreferenceGroup.group(for: $0.target) == group }
    }

    @ViewBuilder private var delivery: some View {
        let app = rows.filter { $0.target.hasSuffix("/in_app") }
        let email = rows.filter { $0.target.hasSuffix("/email") }
        let other = rows.filter { !$0.target.hasSuffix("/in_app") && !$0.target.hasSuffix("/email") }
        if !app.isEmpty { Section("In the App") { controls(app) } }
        if !email.isEmpty { Section("Email") { controls(email) } }
        controls(other)
    }

    private func controls(_ items: [AccountItem]) -> some View {
        ForEach(Array(items.enumerated()), id: \.offset) { _, item in
            control(item)
        }
    }

    private func label(_ item: AccountItem) -> Text {
        if let key = item.labelKey(in: section) { return Text(LocalizedStringKey(key)) }
        if section == .emojis, item.target.hasPrefix("category/"), item.title.hasSuffix(" category") {
            return Text("\(String(item.title.dropLast(" category".count))) category")
        }
        if section == .emojis, item.target.hasPrefix("aliases/"), item.title.hasSuffix(" aliases") {
            return Text("\(String(item.title.dropLast(" aliases".count))) aliases")
        }
        if section == .about, !item.target.isEmpty, item.title.hasPrefix("Server software ") {
            return Text("Server software \(String(item.title.dropFirst("Server software ".count)))")
        }
        if section == .domains && item.target.isEmpty && item.title == AccountButton.mute.rawValue {
            return Text("Mute domain")
        }
        return Text(verbatim: item.title)
    }

    private func choice(_ value: String, item: AccountItem) -> Text {
        guard let keys = item.choiceKeys(value), let first = keys.first else { return Text(verbatim: value) }
        let immediate = Text(LocalizedStringKey(first))
        if keys.count == 1 { return immediate }
        let approval = Text(LocalizedStringKey(keys[1]))
        return Text("\(immediate) · \(approval) with approval")
    }

    @ViewBuilder private func control(_ item: AccountItem) -> some View {
        if let current = item.switchValue {
            Toggle(
                isOn: Binding(
                    get: { changing?.item == item ? !current : current },
                    set: { next in
                        guard let action = item.change(to: next) else { return }
                        apply(item, action: action)
                    })
            ) {
                if section == .emojis {
                    Text(verbatim: item.title)
                    Text("Show in emoji picker")
                } else {
                    label(item)
                }
            }
            if section == .emojis {
                extras(item)
            }
        } else if item.buttons == [.choose], !item.choices.isEmpty {
            let values = item.choices.contains(item.detail) ? item.choices : [item.detail] + item.choices
            Picker(
                selection: Binding(
                    get: { changing?.item == item ? proposed : item.detail },
                    set: { value in
                        guard value != item.detail, item.choices.contains(value) else { return }
                        apply(item, action: .choose, value: value)
                    })
            ) {
                ForEach(values, id: \.self) { value in
                    choice(value, item: item).tag(value)
                }
            } label: {
                label(item)
            }
            .pickerStyle(.menu)
        } else if item.buttons == [.edit] {
            Button {
                edit(item, .edit)
            } label: {
                HStack {
                    LabeledContent {
                        editValue(item)
                    } label: {
                        label(item)
                    }
                    Image(systemName: "chevron.forward").font(.caption.weight(.semibold)).foregroundStyle(.tertiary)
                        .accessibilityHidden(true)
                }.contentShape(Rectangle())
            }.foregroundStyle(.primary)
        } else if section == .delivery && item.buttons.isEmpty {
            LabeledContent {
                if item.detail == "On" || item.detail == "Off" {
                    Text(LocalizedStringKey(item.detail))
                } else {
                    Text(verbatim: item.detail)
                }
            } label: {
                label(item)
            }
        } else {
            VStack(alignment: .leading, spacing: 6) {
                label(item).textSelection(.enabled)
                extras(item)
            }
        }
    }

    private func retentionValue(_ value: String) -> String {
        switch value {
        case "Pinned": String(localized: "Pinned", locale: locale)
        case "Bookmarked": String(localized: "Bookmarked", locale: locale)
        case "Favourites": String(localized: "Favourites", locale: locale)
        case "Media": String(localized: "Media", locale: locale)
        case "Polls": String(localized: "Polls", locale: locale)
        case "Articles": String(localized: "Articles", locale: locale)
        case "public": String(localized: "Public", locale: locale)
        case "unlisted": String(localized: "Unlisted", locale: locale)
        case "private": String(localized: "Followers", locale: locale)
        case "direct": String(localized: "Mentioned accounts", locale: locale)
        case "local": String(localized: "This server", locale: locale)
        default: value
        }
    }

    /// Only split formats produced by the corresponding account tool.
    /// A free-form message or a plan name must stay verbatim.
    private func detail(_ item: AccountItem) -> Text {
        let value = item.detail
        if section == .retention {
            switch item.title {
            case "Automatic deletion" where value == "Disabled": return Text("Disabled")
            case "Automatic deletion" where value.hasPrefix("After ") && value.hasSuffix(" days"):
                return Text("After \(String(value.dropFirst(6).dropLast(5))) days")
            case "Server maximum" where value.hasSuffix(" days"):
                return Text("\(String(value.dropLast(5))) days")
            case "Keep":
                return Text(verbatim: value.components(separatedBy: ", ").map(retentionValue).joined(separator: ", "))
            default: break
            }
        }
        if section == .emojis, item.title == "Monthly usage", item.target.isEmpty {
            let parts = value.components(separatedBy: " · ")
            if parts.count == 3, parts[1].hasSuffix(" pending"), parts[2].hasPrefix("Resets ") {
                let counts = parts[0].components(separatedBy: " / ")
                if counts.count == 2 {
                    let maximum = counts[1] == "Unlimited" ? String(localized: "Unlimited", locale: locale) : counts[1]
                    let pending = String(parts[1].dropLast(" pending".count))
                    let reset = String(parts[2].dropFirst("Resets ".count))
                    return Text("\(counts[0]) / \(maximum) · \(pending) pending · Resets \(reset)")
                }
            }
        }
        return Text(verbatim: value)
    }

    @ViewBuilder private func extras(_ item: AccountItem) -> some View {
        if !item.detail.isEmpty {
            detail(item).font(.subheadline).foregroundStyle(.secondary).textSelection(.enabled)
        }
        if section == .about, let url = URL(string: item.target),
            ["http", "https"].contains(url.scheme?.lowercased() ?? "")
        {
            Link("Open Link", destination: url)
        }
        ForEach(item.buttons.filter { $0 != item.switchAction }, id: \.self) { button in
            Button(LocalizedStringKey(button.rawValue)) { edit(item, button) }.buttonStyle(.borderless)
        }
    }

    private func apply(_ item: AccountItem, action: AccountButton, value: String = "") {
        guard changing == nil, !busy else { return }
        let change = Edit(item: item, action: action)
        proposed = value
        changing = change
        Task {
            defer { changing = nil }
            await load(edit: change, value: value)
        }
    }

    private func editValue(_ item: AccountItem) -> Text {
        if !item.detail.isEmpty { return Text(verbatim: item.detail) }
        switch item.target {
        case "zone", "locale": return Text("Use Device Settings")
        case "languages": return Text("All Languages")
        default: return Text("None")
        }
    }

    private func prompt(_ item: AccountItem, fallback: String) -> String {
        guard section == .publishing else { return fallback }
        switch item.target {
        case "zone": return "Asia/Tokyo"
        case "locale": return "ja-JP"
        case "languages": return "ja, en"
        case "language": return "ja"
        default: return fallback
        }
    }

    @ViewBuilder private func editHints(_ item: AccountItem) -> some View {
        switch item.target {
        case "zone", "locale":
            Button("Use Device Settings") { input = "" }.disabled(input.isEmpty)
        case "languages":
            Text("Separate language codes with commas. Leave empty for all languages.").font(.footnote)
        case "language":
            Text("Use a language code such as ja or en. Use und for an unspecified language.").font(.footnote)
        default: EmptyView()
        }
    }

    private func cannotSave(_ edit: Edit) -> Bool {
        let value = input.trimmingCharacters(in: .whitespacesAndNewlines)
        if edit.action == .edit {
            if value == edit.item.detail { return true }
            if section == .publishing && edit.item.target == "language" { return value.isEmpty }
        }
        return [.mute, .alias].contains(edit.action) && value.isEmpty
    }

    private func addButton(_ action: AccountButton) -> some View {
        Button(LocalizedStringKey(action.rawValue)) { edit(AccountItem(action.rawValue), action) }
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
