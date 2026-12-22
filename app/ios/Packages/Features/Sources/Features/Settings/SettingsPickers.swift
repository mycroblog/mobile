import Domain
import SwiftUI

/// A language by its BCP 47 tag, named in the language of the reader and in its own.
nonisolated struct LanguageName: Hashable, Identifiable, Sendable {
    let tag: String
    let name: String
    let ownName: String
    var id: String { tag }

    init(_ tag: String, in locale: Locale) {
        self.tag = tag
        name = Self.name(of: tag, in: locale)
        ownName = Self.name(of: tag, in: Locale(identifier: tag))
    }

    static func name(of tag: String, in locale: Locale) -> String {
        locale.localizedString(forIdentifier: tag) ?? tag
    }

    func matches(_ query: String) -> Bool {
        query.isEmpty
            || [name, ownName, tag].contains { $0.localizedStandardContains(query) }
    }

    /// The languages the system can name and those already `chosen`, by their names.
    @concurrent static func all(in locale: Locale, chosen: [String]) async -> [Self] {
        let known = Locale.availableIdentifiers.compactMap { Locale(identifier: $0).language.languageCode?.identifier }
        return Set(known).subtracting(["und", "mul"]).union(chosen)
            .map { Self($0, in: locale) }
            .sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
    }
}

struct LanguagePicker: View {
    let title: LocalizedStringKey
    /// What choosing no language means.
    let none: LocalizedStringKey
    @Binding var selection: String?
    @State private var languages: [LanguageName] = []
    @State private var query = ""
    @Environment(\.locale) private var locale
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        List {
            if query.isEmpty { ChoiceRow(chosen: selection == nil, choose: { choose(nil) }) { Text(none) } }
            ForEach(languages.filter { $0.matches(query) }) { language in
                ChoiceRow(chosen: selection == language.tag, choose: { choose(language.tag) }) {
                    LanguageLabel(language: language)
                }
            }
        }
        .navigationTitle(title)
        .navigationBarTitleDisplayMode(.inline)
        .searchable(text: $query, prompt: "Search languages")
        .overlay {
            if languages.isEmpty {
                ProgressView()
            } else if !languages.contains(where: { $0.matches(query) }) {
                ContentUnavailableView.search(text: query)
            }
        }
        .task { languages = await LanguageName.all(in: locale, chosen: selection.map { [$0] } ?? []) }
    }

    private func choose(_ tag: String?) {
        selection = tag
        dismiss()
    }
}

/// The languages of the timelines. They are saved together when the reader is done, not one by one.
struct LanguageSelection: View {
    /// How many the server takes.
    static let limit = 64
    @Binding var selection: [String]
    @State private var chosen: [String]
    @State private var languages: [LanguageName] = []
    @State private var query = ""
    @Environment(\.locale) private var locale

    init(selection: Binding<[String]>) {
        _selection = selection
        _chosen = State(initialValue: selection.wrappedValue)
    }

    var body: some View {
        List {
            if query.isEmpty {
                Section {
                    ChoiceRow(chosen: chosen.isEmpty, choose: { chosen = [] }) { Text("All Languages") }
                } footer: {
                    Text("Posts in other languages are left out. Posts without a language always appear.")
                }
            }
            Section {
                ForEach(languages.filter { $0.matches(query) }) { language in
                    let isChosen = chosen.contains(language.tag)
                    ChoiceRow(chosen: isChosen, choose: { toggle(language.tag) }) {
                        LanguageLabel(language: language)
                    }
                    .disabled(!isChosen && chosen.count >= Self.limit)
                }
            }
        }
        .navigationTitle("Timeline languages")
        .navigationBarTitleDisplayMode(.inline)
        .searchable(text: $query, prompt: "Search languages")
        .overlay {
            if languages.isEmpty {
                ProgressView()
            } else if !languages.contains(where: { $0.matches(query) }) {
                ContentUnavailableView.search(text: query)
            }
        }
        .task { languages = await LanguageName.all(in: locale, chosen: chosen) }
        .onDisappear { selection = chosen }
    }

    private func toggle(_ tag: String) {
        if let index = chosen.firstIndex(of: tag) { chosen.remove(at: index) } else { chosen.append(tag) }
    }
}

private struct LanguageLabel: View {
    let language: LanguageName

    var body: some View {
        VStack(alignment: .leading) {
            Text(verbatim: language.name)
            if language.ownName != language.name {
                Text(verbatim: language.ownName).font(.subheadline).foregroundStyle(.secondary)
            }
        }
    }
}

/// A time zone by the city that names it.
nonisolated struct ZoneChoice: Hashable, Identifiable, Sendable {
    let id: String
    let city: String
    let name: String

    init(_ id: String, in locale: Locale) {
        self.id = id
        city = Self.city(of: id, in: locale)
        let zone = TimeZone(identifier: id)
        name = [zone?.localizedName(for: .generic, locale: locale), zone.map(Self.offset)].compactMap(\.self)
            .joined(separator: " · ")
    }

    /// The city of an IANA name in the language of the reader.
    static func city(of id: String, in locale: Locale) -> String {
        guard let zone = TimeZone(identifier: id) else { return id }
        return Date.now.formatted(
            Date.FormatStyle(locale: locale, timeZone: zone).timeZone(.exemplarLocation))
    }

    private static func offset(_ zone: TimeZone) -> String {
        Date.now.formatted(
            Date.FormatStyle(locale: Locale(identifier: "en_US_POSIX"), timeZone: zone).timeZone(.localizedGMT(.short)))
    }

    func matches(_ query: String) -> Bool {
        query.isEmpty
            || [city, name, id.replacing("_", with: " "), id].contains { $0.localizedStandardContains(query) }
    }

    @concurrent static func all(in locale: Locale) async -> [Self] {
        TimeZone.knownTimeZoneIdentifiers.map { Self($0, in: locale) }
            .sorted { $0.city.localizedStandardCompare($1.city) == .orderedAscending }
    }
}

struct TimeZonePicker: View {
    @Binding var selection: String?
    @State private var zones: [ZoneChoice] = []
    @State private var query = ""
    @Environment(\.locale) private var locale
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        List {
            if query.isEmpty {
                ChoiceRow(chosen: selection == nil, choose: { choose(nil) }) { Text("Use Device Settings") }
            }
            ForEach(zones.filter { $0.matches(query) }) { zone in
                ChoiceRow(chosen: selection == zone.id, choose: { choose(zone.id) }) {
                    VStack(alignment: .leading) {
                        Text(verbatim: zone.city)
                        Text(verbatim: zone.name).font(.subheadline).foregroundStyle(.secondary)
                    }
                }
            }
        }
        .navigationTitle("Time zone")
        .navigationBarTitleDisplayMode(.inline)
        .searchable(text: $query, prompt: "Search cities and time zones")
        .overlay {
            if zones.isEmpty {
                ProgressView()
            } else if !zones.contains(where: { $0.matches(query) }) {
                ContentUnavailableView.search(text: query)
            }
        }
        .task { zones = await ZoneChoice.all(in: locale) }
    }

    private func choose(_ zone: String?) {
        selection = zone
        dismiss()
    }
}

/// A row of a list of choices, with a check mark on what is chosen.
struct ChoiceRow<Content: View>: View {
    let chosen: Bool
    let choose: () -> Void
    @ViewBuilder let label: () -> Content

    var body: some View {
        Button(action: choose) {
            HStack {
                label()
                Spacer()
                if chosen {
                    Image(systemName: "checkmark").fontWeight(.semibold).foregroundStyle(.tint)
                        .accessibilityHidden(true)
                }
            }
            .contentShape(Rectangle())
        }
        .foregroundStyle(.primary)
        .accessibilityAddTraits(chosen ? .isSelected : [])
        .menuRowSeparator()
    }
}
