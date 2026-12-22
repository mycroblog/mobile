import Domain
import Foundation
import Observation

/// The profile of one person. The load, an edit and the store all bring it: they are put in the order they were made,
/// and the screen shows what the store has.
@Observable
final class ProfileModel {
    let id: String
    private(set) var profile: AccountProfile?
    /// The person as the posts show them, until the profile is here.
    private(set) var known: Account?
    private(set) var events: [EventInfo] = []
    private(set) var featuredTags: [ProfileTag] = []
    var error: String?
    private let model: SocialModel
    private var own: Bool { id == model.account.accountID }
    /// Grows with each change to the profile, which an earlier read must not undo.
    @ObservationIgnored private var changes = 0
    @ObservationIgnored private var loads = 0
    /// What this model wrote last, by which it knows its own writes when the store tells of them.
    @ObservationIgnored private var written: AccountProfile?
    /// The editable source, which comes only from the server.
    @ObservationIgnored private var editor: ProfileDraft?
    @ObservationIgnored private var observing = false
    @ObservationIgnored private var writing: Task<Void, Never>?

    init(id: String, model: SocialModel) {
        self.id = id
        self.model = model
    }

    /// The stored profile shows at once.
    func observe() async {
        guard let feeds = model.feeds else { return }
        observing = true
        defer { observing = false }
        known = await feeds.account(id)
        do {
            for try await records in feeds.records(.profile, id: id, as: AccountProfile.self) {
                guard !Task.isCancelled else { return }
                guard let stored = records.first?.value else { continue }
                if stored != written, profile != nil { changes += 1 }
                show(stored)
            }
        } catch {}
    }

    private func show(_ value: AccountProfile) {
        var value = value
        value.editor = editor
        if value != profile { profile = value }
    }

    /// Shows the profile as the server answered to an edit of it.
    func edited(_ value: AccountProfile) async {
        changes += 1
        await write(value)
    }

    /// Writes one after the other. The store then says what to show; without one the value is shown as it is.
    private func write(_ value: AccountProfile) async {
        editor = value.editor
        var record = value
        record.editor = nil
        written = record
        guard let feeds = model.feeds else { return show(value) }
        let before = writing
        let id = id
        let write = Task {
            await before?.value
            let saved: Void? = try? await feeds.save(
                [SocialRecord(id: id, value: record)], as: .profile, replacing: false)
            guard written == record else { return }
            // The store tells nothing when the record is the one it had, but the source may be new.
            if saved == nil || !observing { show(record) } else if let profile { show(profile) }
        }
        writing = write
        await write.value
    }

    /// Reads the parts side by side. The events and the hashtags are optional and stay as they were when they fail.
    func load() async {
        loads += 1
        let load = loads
        error = nil
        let client = model.client
        let id = id
        async let relationship: Void = loadRelationship()
        async let upcoming = try? client.organizedEvents(id)
        async let tags = try? client.featuredTags(id)
        do {
            if let loaded = try await read(during: load) { await write(loaded) }
        } catch {
            if !Task.isCancelled, load == loads { self.error = socialError(error) }
        }
        await relationship
        let (newEvents, newTags) = await (upcoming, tags)
        guard !Task.isCancelled, load == loads else { return }
        if let details = profile?.details, details.unavailable || details.moved != nil {
            events = []
        } else if let newEvents {
            events = newEvents
        }
        if let newTags { featuredTags = newTags }
    }

    /// The profile as the server has it after every change known here, or nil when a later load took over.
    private func read(during load: Int) async throws -> AccountProfile? {
        while true {
            let known = changes
            let loaded = try await model.client.profile(own ? nil : id)
            guard !Task.isCancelled, load == loads else { return nil }
            if changes == known { return loaded }
        }
    }

    private func loadRelationship() async {
        guard !own else { return }
        do { try await model.loadRelationships([id]) } catch {
            if !Task.isCancelled { self.error = socialError(error) }
        }
    }
}
