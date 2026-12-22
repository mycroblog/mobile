import Domain
import Foundation

/// The host does not choose an identity. A file enters the draft only after the provider's copy is ours.
nonisolated struct ShareInput: Sendable {
    enum Failure: Error, Equatable {
        case unsupported
        case tooManyFiles
        case tooLarge
        case missing
    }

    let accounts: [SignedInAccount]
    var accountID: String? {
        didSet { if oldValue != accountID { applyDefaults(leaving: oldValue) } }
    }
    var draft = PostDraft()

    init(accounts: [SignedInAccount]) {
        self.accounts = accounts.filter { !$0.needsSignIn }
        accountID = self.accounts.count == 1 ? self.accounts[0].id : nil
        applyDefaults()
    }

    /// A language that the writer chose stays when the account changes.
    private mutating func applyDefaults(leaving previous: String? = nil) {
        let before = accounts.first { $0.id == previous }?.postingDefaults?.language
        let chosen = LanguageNames.chosen(draft.language).flatMap {
            $0 == LanguageNames.forNewPosts(before) ? nil : $0
        }
        let settings = account?.postingDefaults ?? PostingDefaults(visibility: .private)
        draft.apply(settings)
        if let chosen { draft.language = chosen }
        if !visibilities.contains(draft.visibility) { draft.visibility = visibilities.first ?? .direct }
    }

    var visibilities: [PostVisibility] {
        draft.allowedVisibilities(singleUser: account?.postingDefaults?.singleUser == true)
            .filter { account?.permittedVisibilities?.contains($0) != false }
    }

    var requiresDescriptions: Bool {
        account?.postingDefaults?.requireDescription == true && draft.needsDescriptions
    }

    var sharedLink: SharedLink? {
        guard draft.separateDraft != true, let account,
            let url = URL(string: draft.text, encodingInvalidCharacters: false)
        else { return nil }
        return SharedLink(url, for: account.origin)
    }

    var account: SignedInAccount? {
        accounts.first { $0.id == accountID }
    }

    var hasText: Bool {
        !draft.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    /// Why Post is off.
    enum Obstacle: Equatable {
        case account, empty, tooLong, descriptions, recipient, unsupported
    }

    /// The characters left, as the server counts them, or nil while its limit is not known.
    var remaining: Int? {
        account?.postingDefaults?.limit.map {
            $0 - draft.text.unicodeScalars.count - draft.spoilerText.unicodeScalars.count
        }
    }

    /// The first thing that keeps the post from being sent, or nil when it can be.
    var obstacle: Obstacle? {
        if account == nil { return .account }
        if !hasText && draft.media.isEmpty { return .empty }
        if let remaining, remaining < 0 { return .tooLong }
        if requiresDescriptions { return .descriptions }
        if draft.visibility == .direct, !namesRecipient { return .recipient }
        if draft.text.utf8.contains(0) || draft.language.count > 35 || draft.media.count > 4
            || !visibilities.contains(draft.visibility)
        {
            return .unsupported
        }
        return nil
    }

    private var namesRecipient: Bool {
        draft.text.split(whereSeparator: \.isWhitespace).contains { $0.hasPrefix("@") && $0.count > 1 }
    }

    var canPost: Bool { obstacle == nil }

    mutating func add(text: String) throws {
        guard !text.utf8.contains(0) else { throw Failure.unsupported }
        let text = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty, text != draft.text else { return }
        if !draft.text.isEmpty { draft.text.append("\n") }
        draft.text.append(text)
    }

    /// Browsers may supply the same address as both text and a URL attachment.
    mutating func add(link: URL) throws {
        guard let scheme = link.scheme?.lowercased(), scheme == "https" || scheme == "http",
            let host = link.host(), !host.isEmpty, link.user() == nil, link.password() == nil
        else { throw Failure.unsupported }
        let address = link.absoluteString
        if !draft.text.split(whereSeparator: \.isWhitespace).contains(where: { $0 == address }) {
            try add(text: address)
        }
    }

    /// A local staging budget for the entire share. Each server applies its own limits at upload.
    static func totalBytes(staged: Int, adding bytes: Int) throws -> Int {
        guard staged >= 0, bytes > 0 else { throw Failure.unsupported }
        guard bytes <= 512 * 1024 * 1024 - staged else { throw Failure.tooLarge }
        return staged + bytes
    }

    static func mimeType(forFileExtension suffix: String) throws -> String {
        switch suffix.lowercased() {
        case "jpg", "jpeg": "image/jpeg"
        case "png": "image/png"
        case "gif": "image/gif"
        case "webp": "image/webp"
        case "mov": "video/quicktime"
        case "mp4": "video/mp4"
        case "webm": "video/webm"
        case "mp3": "audio/mpeg"
        case "ogg", "oga": "audio/ogg"
        case "m4a": "audio/mp4"
        default: throw Failure.unsupported
        }
    }
}
