import Foundation

/// Names of languages in the language of the app, for the BCP 47 tags that posts carry.
public enum LanguageNames {
    public static func name(of tag: String) -> String {
        Locale.current.localizedString(forIdentifier: tag) ?? tag
    }

    /// The tag of the language that posts and translations use for the locale `identifier`: without a region, and with
    /// a script only for Chinese, whose readers tell the two apart.
    public static func tag(for identifier: String) -> String? {
        let language = Locale.Language(identifier: identifier)
        guard let code = language.languageCode?.identifier else { return nil }
        guard code == "zh" else { return code }
        return "zh-" + (language.script?.identifier ?? "Hans")
    }

    /// The languages of the device, the preferred one first.
    public static var preferred: [String] { unique(Locale.preferredLanguages.compactMap(tag(for:))) }

    /// Every language that the system names, sorted by name.
    public static var all: [String] {
        unique(Locale.availableIdentifiers.compactMap(tag(for:)))
            .map { ($0, name(of: $0)) }
            .sorted { $0.1.localizedCompare($1.1) == .orderedAscending }
            .map(\.0)
    }

    public static func unique(_ tags: [String]) -> [String] {
        var known = Set<String>()
        return tags.filter { known.insert($0).inserted }
    }
}
