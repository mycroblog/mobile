import Domain
import Foundation
import Observation

/// One room for one account: what the room's screen shows before joining, and the call after. Either lives on when its
/// screen goes away.
@MainActor @Observable
final class VoiceModel {
    /// The parts of a call that can be lost and found again without leaving the room.
    private enum Link {
        case stream, media, heartbeat, signal, grant
    }

    @ObservationIgnored private weak var calls: VoiceCalls?
    let service: any VoiceService
    let account: SignedInAccount
    private let initialStateTimeout: Duration
    private let backoff: (Int) -> Duration
    @ObservationIgnored private var waitingForState: Task<Void, Never>?
    private let factory: @MainActor () -> any VoiceMedia
    private var media: (any VoiceMedia)?
    private(set) var join: RoomJoin?
    private(set) var connected = false
    private var lost: Set<Link> = []
    private(set) var mic = false
    /// The accounts whose microphone is on.
    private(set) var unmuted: Set<String> = []
    /// The accounts that make sound now.
    private(set) var talking: Set<String> = []
    /// Whether the call plays where others hear it, rather than in headphones.
    private(set) var aloud = true
    let emoji: EmojiCatalog
    @ObservationIgnored private var reactionTimers: [String: Task<Void, Never>] = [:]
    private(set) var reactions: [String: String] = [:]
    private(set) var busy = false
    /// Whether the press on "Become a Speaker" is still turning the microphone on.
    private(set) var startingToSpeak = false
    var failure: String?
    private(set) var room: RoomInfo?
    /// How many states of the room arrived: an answer to a request from before the last one can be older than it.
    @ObservationIgnored private var states = 0
    /// What the server tells of a room that this account cannot open.
    private(set) var summary: RoomEntry?
    let invites = PagedRows<RoomInvitation>()
    /// How the last call of this model ended, or nil before one did.
    private(set) var end: VoiceCallEnd?

    @ObservationIgnored private var work: Task<Void, Never>?
    @ObservationIgnored private var heartbeat: Task<Void, Never>?
    @ObservationIgnored private var stream: Task<Void, Never>?
    @ObservationIgnored private var renewal: Task<Void, Never>?
    @ObservationIgnored private var renewedAt: ContinuousClock.Instant?
    @ObservationIgnored private var quickRenewals = 0
    @ObservationIgnored private var signaling: Task<Void, Never>?
    @ObservationIgnored private var signals: AsyncStream<String>.Continuation?
    @ObservationIgnored private var revision = 0
    @ObservationIgnored private var micChange: Task<Void, Never>?

    init(
        service: any VoiceService, account: SignedInAccount, calls: VoiceCalls,
        emoji: EmojiCatalog = EmojiCatalog(),
        initialStateTimeout: Duration = .seconds(60),
        backoff: @escaping (Int) -> Duration = { .seconds(min(15, 1 << min($0, 4))) },
        factory: @escaping @MainActor () -> any VoiceMedia
    ) {
        self.service = service
        self.account = account
        self.calls = calls
        self.emoji = emoji
        self.initialStateTimeout = initialStateTimeout
        self.backoff = backoff
        self.factory = factory
    }

    /// Whether the microphone of `member` is on, or nil while no state of the call told it.
    func microphone(of member: RoomMember) -> Bool? {
        guard connected else { return nil }
        return member.id == account.accountID ? mic : unmuted.contains(member.id)
    }

    /// Whether the call goes on while a part of it is being connected again.
    var reconnecting: Bool { connected && !lost.isEmpty }

    // MARK: The room

    /// Reads the room again. During a call the stream does it.
    func show(_ id: String) async {
        guard join == nil else { return }
        do {
            let value = try await service.room(id)
            guard join == nil, !Task.isCancelled else { return }
            room = value
            summary = nil
            failure = nil
        } catch TimelineLoadError.notFound, TimelineLoadError.problem(_, 403), TimelineLoadError.problem(_, 410) {
            do {
                let value = try await service.roomSummary(id)
                guard join == nil, !Task.isCancelled else { return }
                summary = value
                room = nil
                failure = nil
            } catch { showFailure(error) }
        } catch { showFailure(error) }
    }

    private func showFailure(_ error: any Error) {
        guard join == nil, !Task.isCancelled else { return }
        failure = socialError(error)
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

    func loadInvites(more: Bool = false) async {
        guard let room else { return }
        await invites.load(more: more) { try await service.invitations(room.id, cursor: $0) }
    }

    func perform(_ command: VoiceCommand) {
        guard let room else { return }
        run { [self] in
            if case .listen = command { silence() }
            let asked = states
            let updated = try await service.perform(command, in: room.id)
            try Task.checkCancellation()
            if let updated { take(updated, asked: asked) }
            switch command {
            case .end: stop(notify: false)
            case .invite, .uninvite: await loadInvites()
            default: break
            }
        }
    }

    /// Makes the account a speaker and turns its microphone on, or leaves it off without the permission.
    func speak(asking permission: @escaping @MainActor () async -> Bool) {
        guard let join, !busy else { return }
        startingToSpeak = true
        run { [self] in
            defer { startingToSpeak = false }
            let allowed = await permission()
            try Task.checkCancellation()
            let asked = states
            let answer = try await service.perform(.speak, in: join.room.id)
            try Task.checkCancellation()
            if let answer { take(answer, asked: asked) }
            // A state that overtook the answer can be older than the change: the next one tells it. A later permission
            // of a host must not turn the microphone on, so nothing waits longer.
            let seen = states
            for _ in 0..<50 where !speaking && states == seen { try await Task.sleep(for: .milliseconds(100)) }
            guard allowed, speaking else { return }
            microphone(true)
            await micChange?.value
        }
    }

    func edit(_ options: RoomOptions) async throws {
        guard let id = room?.id else { return }
        let asked = states
        take(try await service.editRoom(id, options: options), asked: asked)
    }

    /// Shows the room as an operation answered it, unless a state arrived after the request was sent.
    private func take(_ answer: RoomInfo, asked: Int) {
        guard states == asked else { return }
        let spoke = speaking
        room = room.map(answer.keepingSessions) ?? answer
        guard connected, speaking != spoke else { return }
        // The audio lets only a speaker talk, and the next state can take a second.
        if !speaking { silence() }
        route()
    }

    /// Whether the account may talk in the call.
    private var speaking: Bool {
        guard let join else { return false }
        return room?.people.contains { $0.session == join.session && $0.speaker } == true
    }

    /// A reaction leaves the controls of the call usable while it is on its way.
    func react(_ emoji: String) {
        guard connected, let join else { return }
        Task {
            do { _ = try await service.perform(.react(emoji), in: join.room.id) } catch {
                if self.join?.session == join.session { failure = socialError(error) }
            }
        }
    }

    // MARK: The call

    /// Whether the account hosts others here, whom it would leave without a host.
    var hostsOthers: Bool {
        guard join != nil, let room else { return false }
        return room.host.id == account.accountID && room.count > 1
    }

    var movableSession: String? {
        guard let join, !busy, room?.host.id != account.accountID,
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
        states += 1
        summary = nil
        end = nil
        lost.removeAll()
        aloud = true
        if let calls { engine.process(calls.processing) }
        let session = entry.session
        let id = entry.room.id
        let pipe = AsyncStream<String>.makeStream()
        signals = pipe.continuation
        signaling = Task { [weak self] in
            do {
                for await signal in pipe.stream {
                    try Task.checkCancellation()
                    try await self?.relay(signal, in: id)
                }
            } catch { self?.failed(error, session: session) }
        }
        engine.start(
            name: entry.room.options.name, session: session, grant: entry.grant.json,
            events: mediaEvents(of: entry, signals: pipe.continuation))
        guard join?.session == session else { return }
        renew(entry, after: entry.grant.expiry.timeIntervalSinceNow - 600)
        heartbeat = Task { [weak self] in
            while await self?.beat(entry) == true {}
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

    private func mediaEvents(of entry: RoomJoin, signals: AsyncStream<String>.Continuation) -> VoiceMediaEvents {
        let session = entry.session
        return VoiceMediaEvents(
            send: { signals.yield($0) },
            renew: { [weak self] in self?.renew(entry, after: 0) },
            failed: { [weak self] in self?.failed(TimelineLoadError.unreachable, session: session) },
            setMuted: { [weak self] muted in
                guard let self, join?.session == session else { return }
                microphone(!muted)
            },
            ended: { [weak self] in
                guard let self, join?.session == session else { return }
                stop(notify: true)
            },
            reachable: { [weak self] in self?.mark(.media, lost: !$0, session: session) },
            talking: { [weak self] accounts in
                guard let self, join?.session == session, talking != accounts else { return }
                talking = accounts
            },
            aloud: { [weak self] in
                guard let self, join?.session == session else { return }
                aloud = $0
            })
    }

    func process(_ processing: VoiceProcessing) { media?.process(processing) }

    private func mark(_ link: Link, lost missing: Bool, session: String) {
        guard join?.session == session else { return }
        if missing { lost.insert(link) } else { lost.remove(link) }
    }

    /// One heartbeat after its wait; whether there is a next one. The server lets go of a session after 45 seconds
    /// without any, so a missed one is repeated soon.
    private func beat(_ entry: RoomJoin) async -> Bool {
        do {
            try await Task.sleep(for: .seconds(lost.contains(.heartbeat) ? 5 : 15))
        } catch { return false }
        do {
            try await service.heartbeat(entry.room.id, session: entry.session)
            mark(.heartbeat, lost: false, session: entry.session)
        } catch {
            guard VoiceRequestFailure(error) != .over else {
                failed(error, session: entry.session)
                return false
            }
            mark(.heartbeat, lost: true, session: entry.session)
        }
        return !Task.isCancelled
    }

    /// Repeats a request of the call through an outage while it is still `needed`; nil once it is not.
    private func retrying<Value>(
        _ link: Link, needed: () -> Bool = { true }, _ request: () async throws -> Value
    ) async throws -> Value? {
        var attempt = 0
        defer { lost.remove(link) }
        while needed() {
            do {
                return try await request()
            } catch {
                try Task.checkCancellation()
                guard case .outage(let seconds) = VoiceRequestFailure(error) else { throw error }
                lost.insert(link)
                try await Task.sleep(for: max(backoff(attempt), .seconds(seconds ?? 0)))
                attempt += 1
            }
        }
        return nil
    }

    /// A signal waits for the ones before it. One for a peer that left meanwhile is dropped, and a refused one does not
    /// invalidate our session or other peers.
    private func relay(_ signal: String, in id: String) async throws {
        struct Target: Decodable { let to: String? }
        let peer = (try? JSONDecoder().decode(Target.self, from: Data(signal.utf8)))?.to
        let key = UUID().uuidString
        do {
            _ = try await retrying(
                .signal,
                needed: { peer == nil || room?.people.contains { $0.session == peer } == true },
                { try await service.signal(id, json: signal, key: key) })
        } catch  where VoiceRequestFailure(error) == .refused {
            return
        }
    }

    /// The old grant stays valid while a planned renewal is repeated. Audio that keeps asking at once, as a media node
    /// that is down makes it do, waits longer each time.
    private func renew(_ entry: RoomJoin, after seconds: TimeInterval) {
        guard join?.session == entry.session else { return }
        renewal?.cancel()
        var wait = Duration.seconds(max(15, seconds))
        if seconds == 0 {
            let repeated = renewedAt.map { $0.duration(to: .now) < .seconds(30) } ?? false
            quickRenewals = repeated ? quickRenewals + 1 : 0
            wait = repeated ? backoff(quickRenewals) : .zero
        }
        renewal = Task { [weak self, wait] in
            do {
                if wait > .zero { try await Task.sleep(for: wait) }
                try await self?.renewNow(entry)
            } catch { self?.failed(error, session: entry.session) }
        }
    }

    private func renewNow(_ entry: RoomJoin) async throws {
        let grant = try await retrying(.grant) {
            try await service.renewGrant(entry.room.id, session: entry.session)
        }
        try Task.checkCancellation()
        guard let grant else { return }
        renewedAt = .now
        // Planned first, so that a connection that breaks at once can replace the plan.
        renew(entry, after: max(15, grant.expiry.timeIntervalSinceNow - 600))
        media?.updateGrant(grant.json)
    }

    private func failed(_ error: any Error, session: String) {
        guard join?.session == session, !Task.isCancelled else { return }
        stop(notify: true, as: .lost(socialError(error)))
    }

    func receive(_ event: VoiceEvent, session: String) {
        guard join?.session == session else { return }
        switch event {
        case .state(let state): update(state, session: session)
        case .signal(let signal): media?.receive(signal)
        case .mic(let id, let on):
            if on { unmuted.insert(id) } else { unmuted.remove(id) }
        case .muted: silence()
        case .interrupted: lost.insert(.stream)
        case .closed(let reason): stop(notify: false, as: .closed(reason))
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

    private func update(_ state: RoomInfo, session: String) {
        let people = state.people
        guard let me = people.first(where: { $0.session == session && $0.id == account.accountID }) else {
            stop(notify: false, as: .closed(.removed))
            return
        }
        if !me.speaker { silence() }
        lost.remove(.stream)
        room = state
        states += 1
        waitingForState?.cancel()
        waitingForState = nil
        connected = true
        if people.contains(where: { $0.microphone != nil }) {
            unmuted = Set(people.filter { $0.microphone == true }.map(\.id))
        } else {
            unmuted.formIntersection(people.filter { $0.speaker && !$0.blocked }.map(\.id))
        }
        route()
    }

    /// Tells the audio who is here and who may talk.
    private func route() {
        guard let people = room?.people else { return }
        var sessions = [String: String]()
        for user in people where !user.blocked {
            if let key = user.session { sessions[key] = user.id }
        }
        let speakers = people.filter { $0.speaker && !$0.blocked }.map(\.id)
        media?.state(sessions, blocked: people.filter(\.blocked).map(\.id), speakers: speakers)
    }

    private func silence() {
        revision += 1
        mic = false
        media?.microphone(false)
    }

    func microphone(_ on: Bool) {
        guard let join else { return }
        if on {
            guard connected, speaking else { return }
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

    // MARK: Leaving

    /// Leaves at once and tells the server in the background, which lets go of a silent session by itself.
    func leave() { stop(notify: true) }

    /// Waits for the server, which can refuse the next host.
    func leave(handingOverTo next: String) {
        guard let join else { return }
        silence()
        run { [self] in
            try await service.leaveRoom(join.room.id, session: join.session, next: next)
            stop(notify: false)
        }
    }

    func stop(notify: Bool, as end: VoiceCallEnd = .left) {
        work?.cancel()
        calls?.release(self)
        guard let entry = join else { return }
        self.end = end
        if end != .left { calls?.ended(EndedCall(accountID: account.id, room: room ?? entry.room, end: end)) }
        join = nil
        connected = false
        silence()
        micChange?.cancel()
        micChange = nil
        signals?.finish()
        signals = nil
        for task in [signaling, heartbeat, stream, renewal, waitingForState] { task?.cancel() }
        media?.close()
        media = nil
        lost.removeAll()
        unmuted.removeAll()
        talking.removeAll()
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
