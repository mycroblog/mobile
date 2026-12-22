import Foundation

/// Names of languages in the language of the app, for the BCP 47 tags that posts carry.
public enum LanguageNames {
    /// What the server takes and gives for a text whose language nobody named. It is never shown.
    public static let undetermined = "und"

    /// The name of the language of `tag`, in words also where the tag names none.
    public static func name(of tag: String, in locale: Locale = .current) -> String {
        guard isKnown(tag) else { return String(localized: "Unknown language") }
        return locale.localizedString(forIdentifier: tag) ?? tag
    }

    /// Whether `tag` names one language: not when it is blank, undetermined or stands for several languages.
    public static func isKnown(_ tag: String) -> Bool {
        guard let code = code(of: tag) else { return false }
        return code != undetermined && code != "mul"
    }

    /// `tag` when it was chosen, or nil when it is blank or undetermined.
    public static func chosen(_ tag: String?) -> String? {
        guard let tag, let code = code(of: tag), code != undetermined else { return nil }
        return tag
    }

    /// The language of a new post: the first one chosen among `choices`, or the first language of the device.
    public static func forNewPosts(_ choices: String?..., device: [String] = Locale.preferredLanguages) -> String {
        choices.lazy.compactMap(chosen).first ?? device.lazy.compactMap(tag(for:)).first ?? undetermined
    }

    private static func code(of tag: String) -> String? {
        tag.trimmingCharacters(in: .whitespacesAndNewlines).split { $0 == "-" || $0 == "_" }.first?.lowercased()
    }

    /// The tag of the language that posts and translations use for the locale `identifier`: without a region, and with
    /// a script only for Chinese, whose readers tell the two apart.
    public static func tag(for identifier: String) -> String? {
        let language = Locale.Language(identifier: identifier)
        guard let code = language.languageCode?.identifier, isKnown(code) else { return nil }
        switch code {
        case "zh":
            let traditional = ["TW", "HK", "MO"].contains(language.region?.identifier)
            return "zh-" + (language.script?.identifier ?? (traditional ? "Hant" : "Hans"))
        // The codes that ISO 639 replaced.
        case "iw": return "he"
        case "in": return "id"
        default: return code
        }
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

extension PostDraft {
    /// The language that the draft shows and is sent with. A new post without one takes that of `defaults` or of the
    /// device; nil only for an edited article without a language, which keeps none until the writer chooses one.
    public func shownLanguage(_ defaults: PostingDefaults?) -> String? {
        guard editingArticleID == nil else { return LanguageNames.chosen(language) }
        return LanguageNames.forNewPosts(language, defaults?.language)
    }

    /// Writes the shown language into a draft that is about to be posted or scheduled.
    public mutating func settleLanguage(_ defaults: PostingDefaults?) {
        language = shownLanguage(defaults) ?? LanguageNames.undetermined
    }
}
