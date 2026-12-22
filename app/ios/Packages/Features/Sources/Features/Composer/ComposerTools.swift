import Domain
import SwiftUI

struct RecipientPicker: View {
    let client: any SocialService
    let model: PostComposer
    @Environment(\.dismiss) private var dismiss
    @State private var query = ""
    @State private var matches = [Account]()
    @State private var loading = false
    @State private var error: String?
    @State private var attempt = 0

    private struct Search: Hashable {
        let query: String
        let attempt: Int
    }

    var body: some View {
        AlignedList {
            if loading { ProgressView() }
            if let error { SocialFailure(message: error) { attempt += 1 } }
            if !loading && !query.isEmpty && matches.isEmpty && error == nil {
                ContentUnavailableView.search(text: query)
            }
            ForEach(matches) { account in
                Button {
                    model.addRecipient(account)
                    dismiss()
                } label: {
                    PersonRow(account: account)
                }
                .buttonStyle(.plain)
                .menuRowSeparator()
            }
        }
        .listStyle(.plain)
        .navigationTitle("Add Recipient")
        .searchable(text: $query, prompt: "Name or @name@server")
        .task(id: Search(query: query, attempt: attempt)) {
            matches = []
            error = nil
            let text = query.trimmingCharacters(in: .whitespacesAndNewlines)
            loading = !text.isEmpty
            guard !text.isEmpty else { return }
            defer { if !Task.isCancelled { loading = false } }
            do {
                try await Task.sleep(for: .milliseconds(300))
                let page = try await client.page(.accounts(text), cursor: nil)
                try Task.checkCancellation()
                matches = page.entries.compactMap {
                    guard case .account(let account) = $0, account.id != model.account.accountID, account.handle != nil
                    else { return nil }
                    return account
                }
            } catch {
                if !Task.isCancelled { self.error = socialError(error) }
            }
        }
    }
}

struct InteractionEditor: View {
    @Binding var draft: PostDraft

    var body: some View {
        AlignedForm {
            setting("reply", title: "Replies")
            if draft.visibility != .direct && draft.visibility != .private {
                setting("announce", title: "Boosts")
                setting("quote", title: "Quotes")
            }
            Text("Mentioned accounts can always reply. Visibility still limits who can see the post.")
        }
        .navigationTitle("Interaction Settings")
    }

    private func setting(_ kind: String, title: LocalizedStringKey) -> some View {
        let rule = Binding<PostRule>(
            get: {
                draft.rules[kind] ?? PostRule(automatic: .everyone)
            },
            set: { value in
                var updated = value
                if let manual = value.manual, !value.wider.contains(manual) { updated.manual = nil }
                draft.rules[kind] = updated
            })
        return Section(title) {
            if draft.rules[kind] == nil {
                Button("Customize Account Default") { rule.wrappedValue = PostRule(automatic: .everyone) }
            } else {
                Picker("Automatic", selection: rule.automatic) {
                    ForEach(PostRule.Audience.allCases, id: \.self) { Text($0.title).tag($0) }
                }
                if !rule.wrappedValue.wider.isEmpty {
                    Picker("With Approval", selection: rule.manual) {
                        Text("Nobody Else").tag(nil as PostRule.Audience?)
                        ForEach(rule.wrappedValue.wider, id: \.self) { Text($0.title).tag(Optional($0)) }
                    }
                }
                Button("Use Account Default") { draft.rules[kind] = nil }
            }
        }
    }
}

struct EmojiPicker: View {
    let client: any ServerEmojiSource
    var sharedCatalog: EmojiCatalog? = nil
    var forReaction = false
    let choose: (String) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var localCatalog = EmojiCatalog()
    private var catalog: EmojiCatalog { sharedCatalog ?? localCatalog }
    @State private var query = ""
    @State private var tone = ""
    @State private var attempt = 0
    @ScaledMetric private var size: CGFloat = 32

    private var columns: [GridItem] { [GridItem(.adaptive(minimum: max(48, size + 12)))] }

    private var matching: [ComposerEmoji] {
        let term = query.trimmingCharacters(in: CharacterSet(charactersIn: ": "))
        return catalog.items.filter { item in
            term.isEmpty
                || ([item.shortcode, item.category ?? ""] + item.aliases)
                    .contains { $0.localizedCaseInsensitiveContains(term) }
        }
    }

    var body: some View {
        NavigationStack {
            AlignedList {
                if forReaction, query.isEmpty {
                    LazyVGrid(columns: columns) {
                        ForEach(["👍", "❤️", "😂", "🎉", "🙏", "🔥", "🥰", "😭"], id: \.self) { glyph in
                            Button {
                                select(
                                    glyph.unicodeScalars.first?.properties.isEmojiModifierBase == true
                                        ? glyph + tone : glyph)
                            } label: {
                                Text(verbatim: glyph).font(.system(size: size)).frame(
                                    minWidth: max(44, size), minHeight: max(44, size))
                            }
                            .accessibilityIdentifier("quick-reaction-\(glyph)")
                        }
                    }.buttonStyle(.borderless)
                }
                if query.count == 1 && query.unicodeScalars.contains(where: { $0.properties.isEmoji }) {
                    Button("Use \(query)") { select(query) }
                }
                Picker("Skin Tone", selection: $tone) {
                    ForEach(["", "🏻", "🏼", "🏽", "🏾", "🏿"], id: \.self) { modifier in
                        Text(verbatim: "👋" + modifier).tag(modifier)
                    }
                }
                if catalog.failed {
                    Button("Retry Server Emoji") { attempt += 1 }
                }
                let sections = Dictionary(grouping: matching) { $0.category ?? String(localized: "Server Emoji") }
                ForEach(sections.keys.sorted(), id: \.self) { name in
                    Section(name) {
                        LazyVGrid(columns: columns) {
                            ForEach(sections[name] ?? []) { item in
                                Button {
                                    select(item.code)
                                } label: {
                                    MotionImage(url: item.image, pixels: 120, mode: .fit) {
                                        Text(verbatim: item.shortcode).font(.caption2)
                                    }
                                    .frame(width: size, height: size)
                                    .accessibilityLabel(Text(verbatim: item.shortcode))
                                }
                            }
                        }
                        .buttonStyle(.borderless)
                    }
                }
                ForEach(EmojiCategory.allCases, id: \.self) { category in
                    let glyphs = category.values.filter { value in
                        query.isEmpty || value.localizedCaseInsensitiveContains(query)
                            || value.unicodeScalars.first?.properties.name?.localizedCaseInsensitiveContains(query)
                                == true
                    }
                    if !glyphs.isEmpty {
                        Section(LocalizedStringKey(category.rawValue)) {
                            LazyVGrid(columns: columns) {
                                ForEach(glyphs, id: \.self) { value in
                                    let variant =
                                        value.unicodeScalars.first?.properties.isEmojiModifierBase == true
                                        ? value + tone : value
                                    Button(variant) { select(variant) }.font(.system(size: size))
                                }
                            }
                            .buttonStyle(.borderless)
                        }
                    }
                }
            }
            .navigationTitle(forReaction ? LocalizedStringKey("React") : "Emoji")
            .navigationBarTitleDisplayMode(.inline)
            .searchable(text: $query, prompt: "Search or enter emoji")
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Close") { dismiss() } } }
            .task(id: attempt) { await catalog.load(from: client) }
        }
    }

    private func select(_ emoji: String) {
        choose(emoji)
        dismiss()
    }
}

private enum EmojiCategory: String, CaseIterable {
    case faces = "Faces"
    case hands = "People"
    case nature = "Nature"
    case food = "Food"
    case travel = "Travel"
    case activities = "Activities"
    case symbols = "Symbols"

    var values: [String] {
        let characters: String =
            switch self {
            case .faces: "😀😃😄😁😆😅🤣😂🙂🙃😉😊😇🥰😍🤩😘😋😜🤪🤔🤫😐😑😶😏😬😌😔😪😴😷🤒🤢🥳😎🤓😕😯😲😳🥺😢😭😱😤😡🤯😈💀🤖"
            case .hands: "👋🤚🖐✋🖖👌🤌🤏✌🤞🫰🤟🤘🤙👈👉👆👇👍👎✊👊🤛🤜👏🙌🫶👐🤲🙏✍💪👂👃👶🧒👦👧🧑👨👩👴👵🙋🤷🤦"
            case .nature: "🐶🐱🐭🐹🐰🦊🐻🐼🐨🐯🦁🐮🐷🐸🐵🐔🐧🐦🐣🦆🦉🐺🐴🦄🐝🦋🐞🐢🐙🦀🐡🐬🐳🌵🌲🌴🌱🌿🍀🍁🌼🌷🌹🌸🌞🌙⭐🌈🔥💧"
            case .food: "🍏🍎🍐🍊🍋🍌🍉🍇🍓🍒🍑🥝🍅🥑🥦🍞🥐🍔🍟🍕🌮🍛🍜🍝🍣🍙🍱🍰🎂🍮🍩🍪🍫☕🍵🍺🍷"
            case .travel: "🚗🚕🚌🚎🚲🚂🚅🚆✈️🚀🛸⛵🚢🚦🏰🏕️🏝️🏠🏢🌇🌃🌍🌎🌏"
            case .activities: "⚽🏀🏈⚾🎾🏐🎱🏓🏸🎣🥊🎯⛳🎮🎲🎹🎤🎸🎵🎶🎨🎭🎬📷📚🏆🥇🎉🎊🎁"
            case .symbols: "❤️🧡💛💚💙💜🖤🤍🤎💔💕💞💖💗💯✨💫💥💬💭⚡✅❌⭕❗❓⚠️♻️🔔🔒🔑💡📌🔍"
            }
        return characters.map(String.init)
    }
}
