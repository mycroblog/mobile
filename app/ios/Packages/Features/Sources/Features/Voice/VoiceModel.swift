import Domain
import Foundation
import Observation

/// Shared by all windows. Reserving before the request prevents two concurrent joins, including
/// across accounts. A screen can disappear without dropping the room, heartbeat or signaling tasks.
@MainActor @Observable
final class VoiceCalls {
    private(set) var current: VoiceModel?

    func reserve(_ model: VoiceModel) throws {
        guard current == nil else { throw TimelineLoadError.invalidAnswer }
        current = model
    }

    func release(_ model: VoiceModel) {
        if current === model { current = nil }
    }

    func keepSignedIn(_ accounts: [SignedInAccount]) {
        guard let current, !accounts.contains(where: { $0.id == current.account.id && !$0.needsSignIn }) else { return }
        current.stop(notify: true)
    }
}

@MainActor @Observable
final class VoiceModel {
    @ObservationIgnored private weak var calls: VoiceCalls?
    let service: any VoiceService
    let account: SignedInAccount
    private let initialStateTimeout: Duration
    @ObservationIgnored private var waitingForState: Task<Void, Never>?
    private let factory: @MainActor () -> any VoiceMedia
    private var media: (any VoiceMedia)?
    private(set) var join: RoomJoin?
    private(set) var connected = false
    private(set) var mic = false
    private(set) var speaking: Set<String> = []
    let emoji = EmojiCatalog()
    @ObservationIgnored private var reactionTimers: [String: Task<Void, Never>] = [:]
    private(set) var reactions: [String: String] = [:]
    private(set) var busy = false
    var failure: String?
    var room: RoomInfo?
    var summary: RoomPage.Entry?

    func show(_ id: String) {
        run { [self] in
            room = nil
            summary = nil
            do {
                room = try await service.room(id)
            } catch let error as TimelineLoadError {
                switch error {
                case .notFound, .problem(_, 403), .problem(_, 410):
                    summary = try await service.roomSummary(id)
                default: throw error
                }
            }
        }
    }
    var page = RoomPage()
    var invites = RoomPage()
    var people: [Account] = []
    var disconnected = false

    @ObservationIgnored private var work: Task<Void, Never>?
    @ObservationIgnored private var heartbeat: Task<Void, Never>?
    @ObservationIgnored private var stream: Task<Void, Never>?
    @ObservationIgnored private var renewal: Task<Void, Never>?
    @ObservationIgnored private var signaling: Task<Void, Never>?
    @ObservationIgnored private var signals: AsyncStream<String>.Continuation?
    @ObservationIgnored private var revision = 0
    @ObservationIgnored private var micChange: Task<Void, Never>?

    init(
        service: any VoiceService, account: SignedInAccount, calls: VoiceCalls,
        initialStateTimeout: Duration = .seconds(60),
        factory: @escaping @MainActor () -> any VoiceMedia
    ) {
        self.service = service
        self.account = account
        self.calls = calls
        self.initialStateTimeout = initialStateTimeout
        self.factory = factory
    }

    func run(_ operation: @escaping @MainActor () async throws -> Void) {
        guard !busy else { return }
        busy = true
        failure = nil
        work = Task {
            defer { busy = false }
            do { try await operation() } catch {
                if !Task.isCancelled { failure = socialError(error) }
            }
        }
    }

    func load(history: Bool, tag: String, more: Bool = false) {
        run { [self] in
            let value = try await service.rooms(history: history, tag: tag, cursor: more ? page.cursor : nil)
            page = more ? page.appending(value) : value
        }
    }

    func loadInvites(more: Bool = false) {
        guard let room else { return }
        run { [self] in
            let value = try await service.invitations(room.id, cursor: more ? invites.cursor : nil)
            invites = more ? invites.appending(value) : value
        }
    }

    func perform(_ command: VoiceCommand) {
        guard let room else { return }
        run { [self] in
            if case .listen = command { silence() }
            let updated = try await service.perform(command, in: room.id)
            try Task.checkCancellation()
            if let updated { self.room = updated }
            switch command {
            case .end: stop(notify: false)
            case .invite, .uninvite:
                people = []
                invites = try await service.invitations(room.id, cursor: nil)
            default: break
            }
        }
    }

    var movableSession: String? {
        guard let join, !busy, room?.hostID != account.accountID,
            room?.people.first(where: { $0.session == join.session })?.host == false
        else { return nil }
        return join.session
    }

    /// Only an explicit confirmation for this exact call can replace it. The server joins and
    /// leaves atomically. Stop local capture first, then retire the old session on a failed join.
    func move(from session: String, to id: String) async throws {
        guard let previous = calls?.current, previous !== self, previous.account.id == account.id,
            previous.movableSession == session, let old = previous.join, old.room.id != id
        else { throw TimelineLoadError.invalidAnswer }
        previous.stop(notify: false)
        do {
            try await enter { try await service.joinRoom(id) }
        } catch {
            Task { [service] in
                try? await service.leaveRoom(old.room.id, session: session, next: nil)
            }
            throw error
        }
    }

    func enter(_ request: @MainActor () async throws -> RoomJoin) async throws {
        guard let calls else { throw CancellationError() }
        try calls.reserve(self)
        defer { if join == nil { calls.release(self) } }
        let entry = try await request()
        guard !Task.isCancelled, calls.current === self else {
            try? await service.leaveRoom(entry.room.id, session: entry.session, next: nil)
            throw CancellationError()
        }
        connect(entry)
    }

    private func connect(_ entry: RoomJoin) {
        let engine = factory()
        media = engine
        join = entry
        room = entry.room
        disconnected = false
        let session = entry.session
        let id = entry.room.id
        let pipe = AsyncStream<String>.makeStream()
        signals = pipe.continuation
        signaling = Task { [weak self, service] in
            do {
                for await signal in pipe.stream {
                    try Task.checkCancellation()
                    do {
                        try await service.signal(id, json: signal)
                    } catch TimelineLoadError.problem(_, 422) {
                        // A peer may have left before its queued signal reached the server.
                        // A rejected signal does not invalidate our session or other peers.
                        continue
                    }
                }
            } catch { self?.failed(error, session: session) }
        }
        engine.start(
            name: entry.room.options.name, session: session, grant: entry.grant.json,
            send: { signal in
                pipe.continuation.yield(signal)
            },
            renew: { [weak self] in
                self?.renew(entry, after: 0)
            },
            failed: { [weak self] in
                self?.failed(TimelineLoadError.unreachable, session: session)
            },
            setMuted: { [weak self] muted in
                guard let self, self.join?.session == session else { return }
                self.microphone(!muted)
            },
            ended: { [weak self] in
                guard let self, self.join?.session == session else { return }
                self.stop(notify: true)
            })
        guard join?.session == session else { return }
        renew(entry, after: entry.grant.expiry.timeIntervalSinceNow - 600)
        heartbeat = Task { [weak self, service] in
            while !Task.isCancelled {
                do {
                    try await Task.sleep(for: .seconds(15))
                    try await service.heartbeat(id, session: session)
                } catch TimelineLoadError.problem(_, 401), TimelineLoadError.problem(_, 403), TimelineLoadError.notFound
                {
                    self?.failed(TimelineLoadError.notFound, session: session)
                    return
                } catch {
                    // The server keeps the session through two missed heartbeats.
                }
            }
        }
        // Heartbeats and retries can continue indefinitely without confirming our session.
        waitingForState = Task { [weak self, initialStateTimeout] in
            do { try await Task.sleep(for: initialStateTimeout) } catch { return }
            self?.failed(TimelineLoadError.unreachable, session: session)
        }
        stream = Task { [weak self, service] in
            do {
                try await service.voiceStream(id, session: session) { [weak self] event in
                    await self?.receive(event, session: session)
                }
                self?.failed(TimelineLoadError.unreachable, session: session)
            } catch { self?.failed(error, session: session) }
        }
    }

    private func renew(_ entry: RoomJoin, after seconds: TimeInterval) {
        guard join?.session == entry.session else { return }
        renewal?.cancel()
        renewal = Task { [weak self, service] in
            do {
                if seconds != 0 { try await Task.sleep(for: .seconds(max(15, seconds))) }
                let grant = try await service.renewGrant(entry.room.id, session: entry.session)
                try Task.checkCancellation()
                self?.media?.updateGrant(grant.json)
                self?.renew(entry, after: grant.expiry.timeIntervalSinceNow - 600)
            } catch { self?.failed(error, session: entry.session) }
        }
    }

    private func failed(_ error: any Error, session: String) {
        guard join?.session == session, !Task.isCancelled else { return }
        failure = socialError(error)
        stop(notify: true)
    }

    func receive(_ event: VoiceEvent, session: String) {
        guard join?.session == session else { return }
        switch event {
        case .state(let state):
            let people = state.people
            guard let me = people.first(where: { $0.session == session && $0.id == account.accountID }) else {
                stop(notify: false)
                return
            }
            if !me.speaker { silence() }
            room = state
            waitingForState?.cancel()
            waitingForState = nil
            connected = true
            var sessions = [String: String]()
            for user in people where !user.blocked {
                if let key = user.session { sessions[key] = user.id }
            }
            let speakers = people.filter { $0.speaker && !$0.blocked }.map(\.id)
            speaking.formIntersection(speakers)
            media?.state(sessions, blocked: people.filter(\.blocked).map(\.id), speakers: speakers)
        case .signal(let signal): media?.receive(signal)
        case .mic(let id, let on):
            if on { speaking.insert(id) } else { speaking.remove(id) }
        case .muted: silence()
        case .closed: stop(notify: false)
        case .reaction(let id, let emoji):
            reactions[id] = emoji
            reactionTimers[id]?.cancel()
            reactionTimers[id] = Task { [weak self] in
                do { try await Task.sleep(for: .seconds(4)) } catch { return }
                guard let self, join?.session == session else { return }
                reactions[id] = nil
                reactionTimers[id] = nil
            }
        }
    }

    private func silence() {
        revision += 1
        mic = false
        media?.microphone(false)
    }

    func microphone(_ on: Bool) {
        guard let join else { return }
        if on {
            guard connected, room?.people.contains(where: { $0.session == join.session && $0.speaker }) == true else {
                return
            }
        } else {
            silence()
        }
        revision += 1
        let ticket = revision
        let previous = micChange
        micChange = Task { [weak self, service] in
            await previous?.value
            guard let self, revision == ticket, self.join?.session == join.session else { return }
            do {
                try await service.mic(join.room.id, session: join.session, on: on)
                guard revision == ticket, self.join?.session == join.session, on else { return }
                guard media?.microphone(true) == true else {
                    guard revision == ticket, self.join?.session == join.session else { return }
                    silence()
                    failure = socialError(TimelineLoadError.unreachable)
                    try? await service.mic(join.room.id, session: join.session, on: false)
                    return
                }
                guard revision == ticket, self.join?.session == join.session else { return }
                failure = nil
                mic = true
            } catch {
                if revision == ticket, self.join?.session == join.session {
                    silence()
                    failure = socialError(error)
                }
            }
        }
    }

    func leave(next: String? = nil) {
        guard let join else { return }
        silence()
        run { [self] in
            try await service.leaveRoom(join.room.id, session: join.session, next: next)
            stop(notify: false)
        }
    }

    func stop(notify: Bool) {
        work?.cancel()
        calls?.release(self)
        guard let entry = join else { return }
        join = nil
        connected = false
        disconnected = true
        silence()
        micChange?.cancel()
        micChange = nil
        signals?.finish()
        signals = nil
        for task in [signaling, heartbeat, stream, renewal, waitingForState] { task?.cancel() }
        media?.close()
        media = nil
        speaking.removeAll()
        for task in reactionTimers.values { task.cancel() }
        reactionTimers.removeAll()
        reactions.removeAll()
        if notify {
            Task { [service] in
                try? await service.leaveRoom(entry.room.id, session: entry.session, next: nil)
            }
        }
    }
}

extension RoomPage {
    fileprivate func appending(_ next: RoomPage) -> RoomPage {
        var known = Set(entries.map(\.id))
        return RoomPage(entries + next.entries.filter { known.insert($0.id).inserted }, cursor: next.cursor)
    }
}
