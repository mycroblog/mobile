import Domain
import Foundation
import GeneratedAPI

extension APIClient {
    public func organizedEvents(_ id: String) async throws -> [EventInfo] {
        Array(try await events(organizer: id, ended: false, cursor: nil).items.prefix(3))
    }

    public func editProfile(_ original: ProfileDraft, changes: ProfileDraft) async throws -> AccountProfile {
        guard changes.valid else { throw TimelineLoadError.invalidAnswer }
        var request = changes.request(original)
        request.avatarMediaId = try await profileImage(changes.avatar, purpose: "avatar")
        request.headerMediaId = try await profileImage(changes.header, purpose: "header")
        switch try await generated.updateAccountCredentials(
            headers: .init(idempotencyKey: UUID().uuidString), body: .json(request))
        {
        case .ok(let response): return AccountProfile(try response.body.json)
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    private func profileImage(_ bytes: Data?, purpose: String) async throws -> String? {
        guard let bytes else { return nil }
        if bytes.isEmpty { return "" }
        return try await uploadAccountImage(bytes, mime: ProfileDraft.imageMIME(bytes), purpose: purpose)
    }
}

extension ProfileDraft {
    init(_ value: Components.Schemas.CredentialAccount) {
        self.init()
        let settings = value.value2
        name = value.value1.displayName
        bio = settings.source.note
        fields = settings.source.fields.map { ProfileFieldInput($0.name, $0.value) }
        bot = value.value1.bot
        locked = value.value1.locked
        discoverable = settings.discoverable
        indexable = settings.indexable
        aiOptOut = settings.aiOptOut
        feed = settings.feedFollowsIndexable ? nil : settings.feedEnabled
        follows = settings.followsVisibility.rawValue
        domains = settings.attributionDomains.joined(separator: "\n")
    }

    /// Only send changes. Setting feed_enabled even to its current value overrides inheritance.
    package func request(_ original: Self) -> Components.Schemas.UpdateCredentialsRequest {
        var request = Components.Schemas.UpdateCredentialsRequest()
        if name != original.name { request.displayName = name }
        if bio != original.bio { request.note = bio }
        if fields != original.fields { request.fields = fields.map { .init(name: $0.name, value: $0.value) } }
        if bot != original.bot { request.bot = bot }
        if locked != original.locked { request.locked = locked }
        if discoverable != original.discoverable { request.discoverable = discoverable }
        if indexable != original.indexable { request.indexable = indexable }
        if aiOptOut != original.aiOptOut { request.aiOptOut = aiOptOut }
        if feed != original.feed { request.feedEnabled = feed }
        if follows != original.follows { request.followsVisibility = .init(known: follows) }
        if websites != original.websites { request.attributionDomains = websites }
        return request
    }
}
