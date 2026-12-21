import Domain
import Foundation
import GeneratedAPI

extension APIClient: VoiceService {
    public func rooms(history: Bool, tag: String, cursor: String?) async throws -> RoomPage {
        if history {
            switch try await generated.listVoiceHistory(query: .init(cursor: cursor)) {
            case .ok(let response):
                let page = try response.body.json
                return RoomPage(
                    page.value2.items.map {
                        .init(
                            id: $0.id, title: $0.name, subtitle: "", available: $0.endedAt == nil,
                            openedAt: $0.openedAt,
                            endedAt: $0.endedAt, endReason: $0.endReason?.value1.rawValue)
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
            return RoomPage(
                page.value2.items.map {
                    .init(
                        id: $0.id, title: $0.name,
                        subtitle: "@\($0.host.acct) · \($0.participantsCount)/\($0.maxParticipants)")
                }, cursor: page.value1.nextCursor)
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func invitations(_ id: String, cursor: String?) async throws -> RoomPage {
        switch try await generated.listVoiceInvitations(path: .init(id: id), query: .init(cursor: cursor)) {
        case .ok(let response):
            let page = try response.body.json
            return RoomPage(
                page.value2.items.map {
                    .init(id: $0.account.id, title: "@" + $0.account.acct, subtitle: $0.role.rawValue)
                }, cursor: page.value1.nextCursor)
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func roomSummary(_ id: String) async throws -> RoomPage.Entry {
        switch try await generated.getVoiceRoomSummary(path: .init(id: id)) {
        case .ok(let response):
            let value = try response.body.json
            let detail = [value.host.map { "@" + $0.acct }, value.description].compactMap { $0 }.joined(
                separator: " · ")
            return .init(id: id, title: value.name ?? "", subtitle: detail, available: value.state == .open)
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
            visibility: .init(rawValue: options.visibility), speakers: .init(rawValue: options.speakers),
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
        switch try await generated.sendVoiceHeartbeat(
            path: .init(id: id), headers: .init(idempotencyKey: UUID().uuidString), body: .json(.init(session: session))
        ) {
        case .noContent: return
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func renewGrant(_ id: String, session: String) async throws -> RoomGrant {
        switch try await generated.refreshVoiceGrant(path: .init(id: id), body: .json(.init(session: session))) {
        case .ok(let response): return try RoomGrant(response.body.json)
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func mic(_ id: String, session: String, on: Bool) async throws {
        switch try await generated.setVoiceMic(
            path: .init(id: id), headers: .init(idempotencyKey: UUID().uuidString),
            body: .json(.init(session: session, on: on)))
        {
        case .noContent: return
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func signal(_ id: String, json: String) async throws {
        let value = try JSONDecoder().decode(Components.Schemas.VoiceSignal.self, from: Data(json.utf8))
        let key = UUID().uuidString
        while true {
            try Task.checkCancellation()
            switch try await generated.sendVoiceSignal(
                path: .init(id: id), headers: .init(idempotencyKey: key), body: .json(value))
            {
            case .noContent: return
            case .default(429, let problem):
                try await Task.sleep(for: .seconds(max(problem.headers.retryAfter ?? 1, 1)))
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
                id: $0.account.id, handle: "@" + $0.account.acct, speaker: $0.role == .speaker, host: $0.hosting,
                cohost: $0.cohosting, hand: $0.handRaised, blocked: $0.blocked, session: $0.session)
        }
        self.init(
            id: value.id, options: options, host: "@" + value.host.acct, count: value.participantsCount, people: people,
            canSpeak: value.canSpeak, hostID: value.host.id)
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
