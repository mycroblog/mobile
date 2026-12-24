import Domain
import Foundation
import GeneratedAPI

extension APIClient: VoiceService {
    /// Tells the failures of a call apart, so that it goes on through an outage and ends when the server says so.
    /// An account that has to sign in again reads as a 401.
    private func answering<Value>(_ request: () async throws -> Value) async throws -> Value {
        do {
            return try await request()
        } catch let error as TimelineLoadError {
            throw error
        } catch {
            do {
                throw try Self.timelineError(error)
            } catch is AuthenticationError {
                throw TimelineLoadError.problem(title: String(localized: "Sign In Required"), status: 401)
            }
        }
    }

    public func rooms(history: Bool, tag: String, cursor: String?) async throws -> ItemsPage<RoomEntry> {
        if history {
            switch try await generated.listVoiceHistory(query: .init(cursor: cursor)) {
            case .ok(let response):
                let page = try response.body.json
                return ItemsPage(
                    page.value2.items.map { room in
                        var entry = RoomEntry(id: room.id, name: room.name, open: room.endedAt == nil)
                        entry.openedAt = room.openedAt
                        entry.endedAt = room.endedAt
                        entry.endReason = room.endReason?.value1.rawValue
                        return entry
                    }, cursor: page.value1.nextCursor)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        }
        let normalized = tag.trimmingCharacters(in: .whitespacesAndNewlines.union(CharacterSet(charactersIn: "#")))
        switch try await generated.listVoiceRooms(
            query: .init(tag: normalized.isEmpty ? nil : normalized, cursor: cursor))
        {
        case .ok(let response):
            let page = try response.body.json
            return ItemsPage(
                page.value2.items.map { room in
                    var entry = RoomEntry(id: room.id, name: room.name, open: true)
                    entry.icon = room.icon?.runs ?? []
                    entry.description = room.description
                    entry.hashtags = room.hashtags
                    entry.host = Account(room.host)
                    entry.count = room.participantsCount
                    entry.capacity = room.maxParticipants
                    entry.openedAt = room.openedAt
                    return entry
                }, cursor: page.value1.nextCursor)
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func invitations(_ id: String, cursor: String?) async throws -> ItemsPage<RoomInvitation> {
        switch try await generated.listVoiceInvitations(path: .init(id: id), query: .init(cursor: cursor)) {
        case .ok(let response):
            let page = try response.body.json
            return ItemsPage(
                page.value2.items.map { RoomInvitation(account: Account($0.account), speaker: $0.role == .speaker) },
                cursor: page.value1.nextCursor)
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func roomSummary(_ id: String) async throws -> RoomEntry {
        switch try await generated.getVoiceRoomSummary(path: .init(id: id)) {
        case .ok(let response):
            let value = try response.body.json
            var entry = RoomEntry(id: id, name: value.name ?? "", open: value.state == .open)
            entry.icon = value.icon?.runs ?? []
            entry.description = value.description ?? ""
            entry.host = value.host.map { Account($0) }
            return entry
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func room(_ id: String) async throws -> RoomInfo {
        switch try await generated.getVoiceRoom(path: .init(id: id)) {
        case .ok(let response): return RoomInfo(try response.body.json)
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func startRoom(_ options: RoomOptions) async throws -> RoomJoin {
        guard let visibility = Components.Schemas.VoiceRoomVisibility(rawValue: options.visibility),
            let speakers = Components.Schemas.VoiceRoomSpeakers(rawValue: options.speakers)
        else { throw TimelineLoadError.invalidAnswer }
        let language = options.postLanguage.trimmingCharacters(in: .whitespacesAndNewlines)
        let settings = Components.Schemas.VoiceRoomSettings(
            name: options.name, icon: options.icon, description: options.description,
            hashtags: options.hashtags, visibility: .init(value1: visibility), speakers: .init(value1: speakers),
            maxParticipants: options.capacity,
            post: options.allowsPost
                ? options.post.map { .init(text: $0, language: language.isEmpty ? nil : language) } : nil)
        switch try await generated.openVoiceRoom(body: .json(settings)) {
        case .created(let response): return try RoomJoin(response.body.json)
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func editRoom(_ id: String, options: RoomOptions) async throws -> RoomInfo {
        let changes = Components.Schemas.VoiceRoomUpdate(
            name: options.name, icon: options.icon, description: options.description, hashtags: options.hashtags,
            // A value that this version does not know stays as the server has it.
            visibility: .init(known: options.visibility), speakers: .init(known: options.speakers),
            maxParticipants: options.capacity)
        switch try await generated.updateVoiceRoom(
            path: .init(id: id), headers: .init(idempotencyKey: UUID().uuidString), body: .json(changes))
        {
        case .ok(let response): return RoomInfo(try response.body.json)
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func joinRoom(_ id: String) async throws -> RoomJoin {
        switch try await generated.joinVoiceRoom(path: .init(id: id)) {
        case .ok(let response): return try RoomJoin(response.body.json)
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func leaveRoom(_ id: String, session: String, next: String?) async throws {
        switch try await generated.leaveVoiceRoom(
            path: .init(id: id), query: .init(session: session, nextHostId: next),
            headers: .init(idempotencyKey: UUID().uuidString))
        {
        case .noContent: return
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func heartbeat(_ id: String, session: String) async throws {
        try await answering {
            switch try await generated.sendVoiceHeartbeat(
                path: .init(id: id), headers: .init(idempotencyKey: UUID().uuidString),
                body: .json(.init(session: session))
            ) {
            case .noContent: return
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        }
    }

    public func renewGrant(_ id: String, session: String) async throws -> RoomGrant {
        try await answering {
            switch try await generated.refreshVoiceGrant(path: .init(id: id), body: .json(.init(session: session))) {
            case .ok(let response): return try RoomGrant(response.body.json)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        }
    }

    public func mic(_ id: String, session: String, on: Bool) async throws {
        try await answering {
            switch try await generated.setVoiceMic(
                path: .init(id: id), headers: .init(idempotencyKey: UUID().uuidString),
                body: .json(.init(session: session, on: on)))
            {
            case .noContent: return
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        }
    }

    public func signal(_ id: String, json: String, key: String) async throws {
        let value = try JSONDecoder().decode(Components.Schemas.VoiceSignal.self, from: Data(json.utf8))
        try await answering {
            switch try await generated.sendVoiceSignal(
                path: .init(id: id), headers: .init(idempotencyKey: key), body: .json(value))
            {
            case .noContent: return
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        }
    }

    public func perform(_ command: VoiceCommand, in id: String) async throws -> RoomInfo? {
        let key = UUID().uuidString
        switch command {
        case .speak:
            switch try await generated.becomeVoiceSpeaker(path: .init(id: id), headers: .init(idempotencyKey: key)) {
            case .ok(let response): return RoomInfo(try response.body.json)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .listen:
            switch try await generated.becomeVoiceListener(path: .init(id: id), headers: .init(idempotencyKey: key)) {
            case .ok(let response): return RoomInfo(try response.body.json)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .raiseHand:
            switch try await generated.raiseVoiceHand(path: .init(id: id), headers: .init(idempotencyKey: key)) {
            case .ok(let response): return RoomInfo(try response.body.json)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .lowerHand:
            switch try await generated.lowerVoiceHand(path: .init(id: id), headers: .init(idempotencyKey: key)) {
            case .ok(let response): return RoomInfo(try response.body.json)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .end:
            switch try await generated.endVoiceRoom(path: .init(id: id), headers: .init(idempotencyKey: key)) {
            case .noContent: return nil
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .promote(let value):
            switch try await generated.assignVoiceCohost(
                path: .init(id: id, accountId: value), headers: .init(idempotencyKey: key))
            {
            case .ok(let response): return RoomInfo(try response.body.json)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .demote(let value):
            switch try await generated.removeVoiceCohost(
                path: .init(id: id, accountId: value), headers: .init(idempotencyKey: key))
            {
            case .ok(let response): return RoomInfo(try response.body.json)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .handover(let value):
            switch try await generated.handOverVoiceRoom(
                path: .init(id: id), headers: .init(idempotencyKey: key), body: .json(.init(accountId: value)))
            {
            case .ok(let response): return RoomInfo(try response.body.json)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .grant(let value):
            switch try await generated.grantVoiceSpeaking(
                path: .init(id: id, accountId: value), headers: .init(idempotencyKey: key))
            {
            case .ok(let response): return RoomInfo(try response.body.json)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .revoke(let value):
            switch try await generated.revokeVoiceSpeaking(
                path: .init(id: id, accountId: value), headers: .init(idempotencyKey: key))
            {
            case .ok(let response): return RoomInfo(try response.body.json)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .mute(let value):
            switch try await generated.muteVoiceParticipant(
                path: .init(id: id, accountId: value), headers: .init(idempotencyKey: key))
            {
            case .noContent: return nil
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .remove(let value):
            switch try await generated.removeVoiceParticipant(
                path: .init(id: id, accountId: value), headers: .init(idempotencyKey: key))
            {
            case .ok(let response): return RoomInfo(try response.body.json)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .dismissHand(let value):
            switch try await generated.dismissVoiceHand(
                path: .init(id: id, accountId: value), headers: .init(idempotencyKey: key))
            {
            case .ok(let response): return RoomInfo(try response.body.json)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .invite(let value, let speaker):
            switch try await generated.inviteToVoiceRoom(
                path: .init(id: id), headers: .init(idempotencyKey: key),
                body: .json(.init(accountId: value, role: speaker ? .speaker : .listener)))
            {
            case .created: return nil
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .uninvite(let value):
            switch try await generated.revokeVoiceInvitation(
                path: .init(id: id, accountId: value), headers: .init(idempotencyKey: key))
            {
            case .noContent: return nil
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .react(let value):
            switch try await generated.reactInVoiceRoom(
                path: .init(id: id), headers: .init(idempotencyKey: key), body: .json(.init(emoji: value)))
            {
            case .noContent: return nil
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        }
    }
}

extension RoomOptions {
    fileprivate var hashtags: [String] { tags.split { $0 == "," || $0.isWhitespace }.map(String.init) }
}

extension Components.Schemas.VoiceRoomIcon {
    fileprivate var runs: [ContentRun] {
        [ContentRun(content: emoji.flatMap { CustomEmoji($0) }.map { .emoji($0) } ?? .text(name))]
    }
}

extension RoomInfo {
    init(_ value: Components.Schemas.VoiceRoom) {
        var options = RoomOptions()
        options.name = value.name
        options.icon = value.icon?.name ?? ""
        options.description = value.description
        options.tags = value.hashtags.joined(separator: " ")
        options.visibility = value.visibility.rawValue
        options.speakers = value.speakers.rawValue
        options.capacity = value.maxParticipants
        let people = value.participants.map {
            RoomMember(
                account: Account($0.account), speaker: $0.role == .speaker, host: $0.hosting, cohost: $0.cohosting,
                hand: $0.handRaised, blocked: $0.blocked, session: $0.session, microphone: $0.microphoneOn)
        }
        self.init(
            id: value.id, options: options, icon: value.icon?.runs ?? [], host: Account(value.host),
            count: value.participantsCount, people: people, canSpeak: value.canSpeak)
    }
}

extension RoomGrant {
    fileprivate init(_ value: Components.Schemas.VoiceGrant) throws {
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .iso8601
        self.init(json: String(decoding: try encoder.encode(value), as: UTF8.self), expiry: value.expiresAt)
    }
}

extension RoomJoin {
    fileprivate init(_ value: Components.Schemas.VoiceRoomJoin) throws {
        self.init(room: RoomInfo(value.room), session: value.session, grant: try RoomGrant(value.grant))
    }
}
