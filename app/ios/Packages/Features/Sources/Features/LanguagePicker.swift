import Domain
import SwiftUI

/// A row that names the chosen language and opens a searchable list, with the languages used before and those of the
/// device first.
struct LanguagePicker: View {
    let title: LocalizedStringKey
    @Binding var language: String
    /// What no language means, where that can be chosen.
    var unset: LocalizedStringKey?

    var body: some View {
        NavigationLink {
            LanguageList(title: title, language: $language, unset: unset)
        } label: {
            LabeledContent(title) {
                if language.isEmpty, let unset {
                    Text(unset)
                } else {
                    Text(verbatim: LanguageNames.name(of: language))
                }
            }
        }
    }
}

private struct LanguageList: View {
    let title: LocalizedStringKey
    @Binding var language: String
    let unset: LocalizedStringKey?

    @Environment(\.dismiss) private var dismiss
    /// The tags chosen before, the latest first, separated by spaces.
    @AppStorage("recentLanguages") private var recent = ""
    @State private var query = ""
    @State private var all: [String] = []

    private var suggested: [String] {
        let known = language.isEmpty ? [] : [language]
        return LanguageNames.unique(known + recent.split(separator: " ").map(String.init) + LanguageNames.preferred)
    }

    private var matches: [String] {
        let term = query.trimmingCharacters(in: .whitespacesAndNewlines)
        return all.filter {
            LanguageNames.name(of: $0).localizedStandardContains(term)
                || $0.localizedCaseInsensitiveCompare(term) == .orderedSame
        }
    }

    var body: some View {
        AlignedList {
            if query.isEmpty {
                Section {
                    if let unset { row("", Text(unset)) }
                    ForEach(suggested, id: \.self) { row($0, Text(verbatim: LanguageNames.name(of: $0))) }
                }
                Section("All Languages") { rows(all) }
            } else {
                rows(matches)
            }
        }
        .overlay { if !query.isEmpty, matches.isEmpty { ContentUnavailableView.search(text: query) } }
        .searchable(text: $query)
        .navigationTitle(title)
        .navigationBarTitleDisplayMode(.inline)
        .onAppear { if all.isEmpty { all = LanguageNames.all } }
    }

    private func rows(_ tags: [String]) -> some View {
        ForEach(tags, id: \.self) { row($0, Text(verbatim: LanguageNames.name(of: $0))) }
    }

    private func row(_ tag: String, _ name: Text) -> some View {
        Button {
            language = tag
            if !tag.isEmpty {
                let past = recent.split(separator: " ").map(String.init)
                recent = LanguageNames.unique([tag] + past).prefix(5).joined(separator: " ")
            }
            dismiss()
        } label: {
            HStack {
                name.foregroundStyle(Color.primary)
                Spacer(minLength: 0)
                if tag == language { Image(systemName: "checkmark").accessibilityHidden(true) }
            }
        }
        .accessibilityAddTraits(tag == language ? .isSelected : [])
    }
}

extension Binding where Value == String? {
    /// No language as the empty tag that `LanguagePicker` takes for it.
    var orEmpty: Binding<String> {
        Binding<String> {
            wrappedValue ?? ""
        } set: {
            wrappedValue = $0.isEmpty ? nil : $0
        }
    }
}

extension TimeZone {
    /// The name of a zone other than the device's, which is the one people expect; nil for that one.
    func nameWhenForeign(device: TimeZone = .current) -> String? {
        // UTC has two names, and which one a system gives its own zone differs.
        let utc = ["UTC", "GMT"]
        guard identifier != device.identifier, !(utc.contains(identifier) && utc.contains(device.identifier))
        else { return nil }
        return localizedName(for: .generic, locale: .current) ?? identifier
    }
}
