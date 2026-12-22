import Domain
import SwiftUI
import UIKit

/// The one place to choose an emoji: for a reaction, a post, a reaction in a voice room and the icon of a room.
struct EmojiPicker: View {
    let client: any ServerEmojiSource
    var forReaction = false
    let choose: (String) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var model: EmojiPickerModel
    @State private var searching = false
    @State private var detent = PresentationDetent.medium
    @AppStorage(EmojiTone.key) private var tone = 0

    init(
        client: any ServerEmojiSource, catalog: EmojiCatalog, forReaction: Bool = false,
        choose: @escaping (String) -> Void
    ) {
        self.client = client
        self.forReaction = forReaction
        self.choose = choose
        _model = State(initialValue: EmojiPickerModel(catalog: catalog))
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                EmojiCategoryRow(model: model)
                EmojiPane(model: model, client: client) { value in
                    choose(value)
                    dismiss()
                }
            }
            .navigationTitle(forReaction ? LocalizedStringKey("React") : "Emoji")
            .navigationBarTitleDisplayMode(.inline)
            .searchable(
                text: $model.query, isPresented: $searching, placement: .navigationBarDrawer(displayMode: .always),
                prompt: "Search emoji"
            )
            .searchPresentationToolbarBehavior(.avoidHidingContent)
            .autocorrectionDisabled()
            .textInputAutocapitalization(.never)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Close") { dismiss() } }
                ToolbarItem(placement: .primaryAction) { EmojiToneMenu(tone: $tone) }
            }
        }
        .presentationDetents([.medium, .large], selection: $detent)
        .presentationDragIndicator(.visible)
        .presentationContentInteraction(.scrolls)
        // The keyboard leaves room for the results.
        .onChange(of: searching) { if searching { detent = .large } }
        .onChange(of: tone, initial: true) { model.tone = EmojiTone(rawValue: tone) ?? .none }
        .task { await model.open(from: client) }
    }
}

/// The grid under the name of the section at its top. Apart from the row, so that a scroll does not draw it again.
private struct EmojiPane: View {
    let model: EmojiPickerModel
    let client: any ServerEmojiSource
    let choose: (String) -> Void
    @ScaledMetric(relativeTo: .title) private var side: CGFloat = 46
    @ScaledMetric(relativeTo: .subheadline) private var header: CGFloat = 32

    var body: some View {
        let page = model.page
        VStack(spacing: 0) {
            if !page.isSearch { EmojiHeading(model: model).frame(minHeight: header) }
            EmojiGrid(
                model: model, page: page, tone: model.tone, jump: model.jump, side: max(44, side),
                header: max(32, header), choose: choose
            ) {
                Task { await model.load(from: client) }
            }
            .ignoresSafeArea(.container, edges: .bottom)
            .overlay {
                if page.isSearch, page.sections.first?.refs.isEmpty == true {
                    ContentUnavailableView.search(text: model.query)
                }
            }
        }
    }
}

private struct EmojiHeading: View {
    let model: EmojiPickerModel

    var body: some View {
        Text(verbatim: model.heading)
            .font(.subheadline)
            .foregroundStyle(.secondary)
            .lineLimit(1)
            .padding(.horizontal, 16)
            .frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityAddTraits(.isHeader)
    }
}

/// The way to each category, with a mark on the one in view.
private struct EmojiCategoryRow: View {
    let model: EmojiPickerModel
    @Environment(\.accessibilityReduceMotion) private var still
    @ScaledMetric(relativeTo: .body) private var target: CGFloat = 44

    var body: some View {
        ScrollViewReader { row in
            ScrollView(.horizontal) {
                HStack(spacing: 0) {
                    ForEach(model.categories, id: \.self) { category in
                        let selected = category == model.current && !model.page.isSearch
                        Button(category.title, systemImage: category.symbol) { model.go(to: category) }
                            .symbolVariant(selected ? .fill : .none)
                            .foregroundStyle(selected ? Color.accentColor : Color.secondary)
                            .frame(minWidth: max(44, target), minHeight: max(44, target))
                            .background(selected ? Color.accentColor.opacity(0.15) : Color.clear, in: Capsule())
                            .contentShape(Rectangle())
                            .accessibilityAddTraits(selected ? .isSelected : [])
                    }
                }
                .padding(.horizontal, 8)
            }
            .scrollIndicators(.hidden)
            .fixedSize(horizontal: false, vertical: true)
            .labelStyle(.iconOnly)
            .buttonStyle(.plain)
            .disabled(model.page.isSearch)
            .onChange(of: model.current) {
                withAnimation(still ? nil : .default) { row.scrollTo(model.current) }
            }
        }
    }
}

/// The tone for all emoji of people, kept on the device.
private struct EmojiToneMenu: View {
    @Binding var tone: Int
    @Environment(\.displayScale) private var scale
    @ScaledMetric(relativeTo: .body) private var side: CGFloat = 26

    var body: some View {
        Menu {
            Picker("Skin Tone", selection: $tone) {
                ForEach(EmojiTone.allCases, id: \.rawValue) { value in
                    Label {
                        Text(verbatim: value.title)
                    } icon: {
                        hand(value)
                    }
                    .tag(value.rawValue)
                }
            }
        } label: {
            hand(EmojiTone(rawValue: tone) ?? .none)
        }
        .accessibilityLabel("Skin Tone")
        .accessibilityValue(Text(verbatim: (EmojiTone(rawValue: tone) ?? .none).title))
    }

    private func hand(_ tone: EmojiTone) -> some View {
        Image(uiImage: EmojiPictures.shared.glyph(tone.hand, side: side, scale: scale)).renderingMode(.original)
    }
}

extension EmojiTone {
    nonisolated var hand: String { ["✋", "✋🏻", "✋🏼", "✋🏽", "✋🏾", "✋🏿"][rawValue] }

    nonisolated var title: String {
        switch self {
        case .none: String(localized: "Default Skin Tone")
        case .light: String(localized: "Light Skin Tone")
        case .mediumLight: String(localized: "Medium-Light Skin Tone")
        case .medium: String(localized: "Medium Skin Tone")
        case .mediumDark: String(localized: "Medium-Dark Skin Tone")
        case .dark: String(localized: "Dark Skin Tone")
        }
    }
}
