import SwiftUI

/// A row that names the chosen time zone and opens a searchable list.
struct TimeZonePicker: View {
    @Binding var zone: String

    var body: some View {
        NavigationLink {
            TimeZoneList(zone: $zone)
        } label: {
            LabeledContent("Time Zone") { Text(verbatim: TimeZoneChoice(zone).name) }
        }
    }
}

/// A time zone as people know it: by its name, its city and its distance from Greenwich.
struct TimeZoneChoice: Identifiable, Equatable {
    let id: String
    let name: String
    let city: String
    let offset: String

    init(_ identifier: String, at date: Date = .now, locale: Locale = .current) {
        id = identifier
        let zone = TimeZone(identifier: identifier)
        name = zone?.localizedName(for: .generic, locale: locale) ?? identifier
        city = (identifier.split(separator: "/").last.map(String.init) ?? identifier)
            .replacingOccurrences(of: "_", with: " ")
        let minutes = (zone?.secondsFromGMT(for: date) ?? 0) / 60
        let sign = minutes < 0 ? "−" : "+"
        offset = "GMT\(sign)\(abs(minutes) / 60):" + String(format: "%02d", abs(minutes) % 60)
    }

    func matches(_ term: String) -> Bool {
        [name, city, id, offset].contains { $0.localizedStandardContains(term) }
    }
}

private struct TimeZoneList: View {
    @Binding var zone: String
    @Environment(\.dismiss) private var dismiss
    @State private var query = ""
    @State private var all: [TimeZoneChoice] = []

    private var shown: [TimeZoneChoice] {
        let term = query.trimmingCharacters(in: .whitespacesAndNewlines)
        return term.isEmpty ? all : all.filter { $0.matches(term) }
    }

    var body: some View {
        List {
            if query.isEmpty {
                Section {
                    row(TimeZoneChoice(zone))
                    if zone != TimeZone.current.identifier { row(TimeZoneChoice(TimeZone.current.identifier)) }
                }
            }
            Section { ForEach(shown) { row($0) } }
        }
        .overlay { if !query.isEmpty, shown.isEmpty { ContentUnavailableView.search(text: query) } }
        .searchable(text: $query)
        .navigationTitle("Time Zone")
        .navigationBarTitleDisplayMode(.inline)
        .onAppear {
            guard all.isEmpty else { return }
            all = TimeZone.knownTimeZoneIdentifiers.map { TimeZoneChoice($0) }
        }
    }

    private func row(_ choice: TimeZoneChoice) -> some View {
        Button {
            zone = choice.id
            dismiss()
        } label: {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text(verbatim: choice.name).foregroundStyle(Color.primary)
                    Text(verbatim: choice.city + " · " + choice.offset)
                        .font(.footnote).foregroundStyle(.secondary)
                }
                Spacer(minLength: 0)
                if choice.id == zone { Image(systemName: "checkmark").accessibilityHidden(true) }
            }
        }
        .accessibilityAddTraits(choice.id == zone ? .isSelected : [])
    }
}
