import Domain
import Foundation
import Testing

@testable import Features

@MainActor
struct VoiceCallTests {
    let account = SignedInAccount(
        origin: URL(string: "https://example.org")!, accountID: "me", username: "me", displayName: "Me")

    private func person(_ id: String) -> Account {
        Account(id: id, displayName: [ContentRun(content: .text(id))], handle: "@" + id, avatar: nil)
    }

    private func entry(_ session: String = "session") -> RoomJoin {
        var options = RoomOptions()
        options.name = "Book club"
        let me = RoomMember(
            account: person("me"), speaker: true, session: session)
        let peer = RoomMember(account: person("peer"), speaker: true, session: "peer")
        let room = RoomInfo(
            id: "room", options: options, host: person("host"), count: 2, people: [me, peer], canSpeak: true)
        return RoomJoin(
            room: room, session: session, grant: .init(json: "{}", expiry: Date.now.addingTimeInterval(3600)))
    }

    @Test func reactionsUseTheRoomCatalogEvenBeforeOpeningThePicker() async throws {
        let calls = VoiceCalls()
        let api = TestVoiceService()
        let call = VoiceModel(service: api, account: account, calls: calls, factory: { TestVoiceMedia() })
        try await call.enter { entry() }
        call.receive(.state(entry().room), session: "session")
        call.receive(.reaction("me", ":wave_cat:"), session: "session")
        let code = try #require(call.reactions["me"])
        await call.emoji.load(from: api)
        let image = try #require(call.emoji[code])
        #expect(image.url.lastPathComponent == "wave.gif")
        #expect(image.staticURL.lastPathComponent == "wave.png")
        #expect(call.emoji[":missing:"] == nil && call.emoji["👏"] == nil)
        await call.emoji.load(from: api)
        #expect(await api.emojiLoads == 1)
        let item = try #require(call.emoji.book.items.first)
        call.react(item.code)
        #expect(!call.busy)
        for _ in 0..<2_000 where await api.sentReactions.isEmpty { try await Task.sleep(for: .milliseconds(5)) }
        #expect(await api.sentReactions == [":wave_cat:"])
        call.stop(notify: false)
        #expect(call.reactions.isEmpty)
    }

    @Test func missingInitialStateReleasesTheRoomAndAllowsRetry() async throws {
        let calls = VoiceCalls()
        let engine = TestVoiceMedia()
        let api = TestVoiceService()
        let call = VoiceModel(
            service: api, account: account, calls: calls, initialStateTimeout: .zero, factory: { engine })
        try await call.enter { entry() }
        call.receive(.state(entry("stale").room), session: "stale")
        await api.waitForLeave()
        #expect(await api.departures == ["session"])
        guard case .lost = call.end else { return #expect(Bool(false), "The call did not break") }
        #expect(calls.interrupted?.room.id == "room" && !call.connected)
        #expect(engine.closed && calls.current == nil)
        let retry = VoiceModel(
            service: api, account: account, calls: calls, initialStateTimeout: .zero, factory: { TestVoiceMedia() })
        try await retry.enter { entry("retry") }
        retry.receive(.state(entry("retry").room), session: "retry")
        for _ in 0..<10 { await Task.yield() }
        #expect(retry.connected && calls.current === retry)
        retry.stop(notify: false)
    }

    @Test func theProcessingOfTheMicrophoneReachesTheCallAndIsRemembered() async throws {
        let suite = "voice-processing-\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let calls = VoiceCalls(defaults: defaults)
        #expect(calls.processing == VoiceProcessing(automaticVolume: true, reduction: true))
        let engine = TestVoiceMedia()
        let call = VoiceModel(service: TestVoiceService(), account: account, calls: calls, factory: { engine })
        try await call.enter { entry() }
        #expect(engine.processing == calls.processing)
        let quiet = VoiceProcessing(automaticVolume: true, reduction: false)
        calls.process(quiet)
        #expect(engine.processing == quiet)
        #expect(call.aloud)
        engine.events?.aloud(false)
        #expect(!call.aloud)
        call.stop(notify: false)

        let later = VoiceCalls(defaults: defaults)
        #expect(later.processing == quiet)
        let next = TestVoiceMedia()
        let again = VoiceModel(service: TestVoiceService(), account: account, calls: later, factory: { next })
        try await again.enter { entry("again") }
        #expect(next.processing == quiet)
        again.stop(notify: false)
    }

    @Test func aCallThatPlaysAloudAlwaysReducesTheEcho() {
        let raw = VoiceProcessing(automaticVolume: false, reduction: false)
        #expect(raw.applied(aloud: false) == raw)
        #expect(raw.applied(aloud: true) == VoiceProcessing(automaticVolume: false, reduction: true))
    }

    @Test func aScreenCanDisappearAndSystemControlsStillReachTheSameCall() async throws {
        let calls = VoiceCalls()
        let engine = TestVoiceMedia()
        let api = TestVoiceService()
        var screen: VoiceModel? = VoiceModel(service: api, account: account, calls: calls, factory: { engine })
        try await screen?.enter { entry() }
        screen = nil
        let call = try #require(calls.current)
        #expect(call.join?.session == "session")
        #expect(!engine.closed)
        #expect(!engine.capturing)
        call.receive(.state(entry().room), session: "session")
        engine.events?.setMuted(false)
        await engine.waitForCapture()
        #expect(engine.capturing)
        engine.events?.setMuted(true)
        #expect(!engine.capturing)
        #expect(!call.mic)
        engine.events?.ended()
        #expect(calls.current == nil)
        #expect(engine.closed)
        #expect(call.join == nil)
        await api.waitForLeave()
        #expect(await api.departures == ["session"])
    }

    @Test func changingWindowsCannotReplaceACallAndSignOutClosesIt() async throws {
        let calls = VoiceCalls()
        let engine = TestVoiceMedia()
        let api = TestVoiceService()
        let call = VoiceModel(service: api, account: account, calls: calls, factory: { engine })
        let other = VoiceModel(service: api, account: account, calls: calls, factory: { TestVoiceMedia() })
        try await call.enter { entry() }
        do {
            try await other.enter { entry("second") }
            Issue.record("A second call replaced the first")
        } catch TimelineLoadError.invalidAnswer {}
        calls.keepSignedIn([account])
        #expect(calls.current === call)
        let oldHangUp = engine.events?.ended
        calls.keepSignedIn([])
        #expect(engine.closed && calls.current == nil)
        try await other.enter { entry("second") }
        oldHangUp?()
        #expect(calls.current === other)
        other.receive(.closed(.ended), session: "second")
        #expect(calls.current == nil)
        #expect(other.end == .closed(.ended) && calls.interrupted?.end == .closed(.ended))
        calls.dismissInterrupted()
        #expect(calls.interrupted == nil)
    }

    @Test func switchRequiresCurrentConsentAndReleasesOldMediaOnFailure() async throws {
        let calls = VoiceCalls()
        let engine = TestVoiceMedia()
        let api = TestVoiceService()
        let first = VoiceModel(service: api, account: account, calls: calls, factory: { engine })
        let second = VoiceModel(service: api, account: account, calls: calls, factory: { TestVoiceMedia() })
        try await first.enter { entry() }
        do {
            try await second.move(from: "stale", to: "next")
            Issue.record("Stale consent allowed a switch")
        } catch TimelineLoadError.invalidAnswer {}
        #expect(calls.current === first && !engine.closed)
        do {
            try await second.move(from: "session", to: "next")
            Issue.record("An unavailable room allowed joining")
        } catch TimelineLoadError.notFound {}
        await api.waitForLeave()
        #expect(engine.closed && calls.current == nil)
        #expect(await api.departures == ["session"])
    }

    @Test func aRejectedPeerSignalDoesNotEndTheRoomOrBlockOtherPeers() async throws {
        let calls = VoiceCalls()
        let api = TestVoiceService()
        let engine = TestVoiceMedia()
        let call = VoiceModel(service: api, account: account, calls: calls, factory: { engine })
        try await call.enter { entry() }
        call.receive(.state(entry().room), session: "session")
        engine.events?.send("departed")
        engine.events?.send("current")
        for _ in 0..<2_000 where await api.signals.count < 2 {
            try await Task.sleep(for: .milliseconds(5))
        }
        #expect(await api.signals == ["departed", "current"])
        #expect(call.connected && calls.current === call && !engine.closed)
        engine.events?.send("expired")
        await api.waitForLeave()
        #expect(engine.closed && calls.current == nil)
    }

    @Test func failedUnmuteKeepsTheSameSessionAndCanRetry() async throws {
        let calls = VoiceCalls()
        let engine = TestVoiceMedia()
        let api = TestVoiceService()
        let call = VoiceModel(service: api, account: account, calls: calls, factory: { engine })
        try await call.enter { entry() }
        call.receive(.state(entry().room), session: "session")
        call.microphone(true)
        await engine.waitForCapture()
        #expect(call.mic)
        call.microphone(false)
        for _ in 0..<2_000 where await api.microphoneChanges.count < 2 {
            try await Task.sleep(for: .milliseconds(5))
        }
        engine.refuseCapture = true
        call.microphone(true)
        for _ in 0..<2_000 where await api.microphoneChanges.count < 4 {
            try await Task.sleep(for: .milliseconds(5))
        }
        #expect(await api.microphoneChanges == [true, false, true, false])
        #expect(!engine.capturing && !call.mic && call.failure != nil)
        #expect(call.connected && calls.current === call && !engine.closed)
        engine.refuseCapture = false
        call.microphone(true)
        await engine.waitForCapture()
        #expect(call.mic && call.failure == nil && call.join?.session == "session")
        #expect(await api.departures.isEmpty)
        call.stop(notify: false)
    }

    @Test func revocationDuringAnUnmutePreventsCapture() async throws {
        let calls = VoiceCalls()
        let engine = TestVoiceMedia()
        let api = TestVoiceService()
        let call = VoiceModel(service: api, account: account, calls: calls, factory: { engine })
        try await call.enter { entry() }
        call.receive(.state(entry().room), session: "session")
        call.microphone(true)
        call.receive(.muted, session: "session")
        for _ in 0..<10 { await Task.yield() }
        #expect(!engine.capturing && !call.mic)
        call.stop(notify: false)
    }

    private func joined(
        _ api: TestVoiceService, _ engine: TestVoiceMedia, calls: VoiceCalls
    ) async throws -> VoiceModel {
        let call = VoiceModel(
            service: api, account: account, calls: calls, backoff: { _ in .milliseconds(20) }, factory: { engine })
        try await call.enter { entry() }
        call.receive(.state(entry().room), session: "session")
        return call
    }

    /// The room as an operation answers it, without sessions, or with them as a state tells it.
    private func room(speaker: Bool, sessions: Bool, microphones: [String: Bool]? = nil) -> RoomInfo {
        let people = ["me", "peer"].map { id in
            RoomMember(
                account: person(id), speaker: id == "peer" || speaker,
                session: sessions ? (id == "me" ? "session" : id) : nil,
                microphone: microphones.map { $0[id] ?? false })
        }
        return RoomInfo(
            id: "room", options: RoomOptions(), host: person("host"), count: 2, people: people, canSpeak: true)
    }

    @Test func anAnswerWithoutSessionsKeepsTheMicrophoneAndTheSignals() async throws {
        let calls = VoiceCalls()
        let (api, engine) = (TestVoiceService(), TestVoiceMedia())
        let call = try await joined(api, engine, calls: calls)
        call.receive(.state(room(speaker: false, sessions: true)), session: "session")
        await api.answer(room(speaker: true, sessions: false))
        call.perform(.speak)
        try await settled { !call.busy }
        #expect(call.room?.people.map(\.session) == ["session", "peer"])
        call.microphone(true)
        await engine.waitForCapture()
        #expect(call.mic)
        engine.events?.send(#"{"to":"peer"}"#)
        try await settled { await !api.signals.isEmpty }
        #expect(await api.signals == [#"{"to":"peer"}"#])
        call.stop(notify: false)
    }

    @Test func anAnswerThatAStateOvertookIsDropped() async throws {
        let calls = VoiceCalls()
        let (api, engine) = (TestVoiceService(), TestVoiceMedia())
        let call = try await joined(api, engine, calls: calls)
        call.receive(.state(room(speaker: false, sessions: true)), session: "session")
        let newer = room(speaker: true, sessions: true)
        await api.answer(room(speaker: false, sessions: false)) {
            await call.receive(.state(newer), session: "session")
        }
        call.perform(.raiseHand)
        try await settled { !call.busy }
        #expect(call.room == newer)
        call.microphone(true)
        await engine.waitForCapture()
        #expect(call.mic)
        engine.events?.send(#"{"to":"peer"}"#)
        try await settled { await !api.signals.isEmpty }
        #expect(await api.signals == [#"{"to":"peer"}"#])
        call.stop(notify: false)
    }

    /// A call of a listener, whose press makes them a speaker as `answer` tells.
    private func listening(
        _ api: TestVoiceService, _ engine: TestVoiceMedia, calls: VoiceCalls
    ) async throws -> VoiceModel {
        let call = try await joined(api, engine, calls: calls)
        call.receive(.state(room(speaker: false, sessions: true)), session: "session")
        await api.answer(room(speaker: true, sessions: false))
        return call
    }

    @Test func onePressMakesASpeakerWithTheMicrophoneOn() async throws {
        let calls = VoiceCalls()
        let (api, engine) = (TestVoiceService(), TestVoiceMedia())
        let call = try await listening(api, engine, calls: calls)
        call.speak { true }
        #expect(call.startingToSpeak && !call.mic)
        try await settled { !call.busy }
        #expect(call.mic && engine.capturing && !call.startingToSpeak)
        #expect(await api.microphoneChanges == [true])
        call.stop(notify: false)
    }

    @Test func onePressWaitsForTheStateWhenAnOlderOneOvertookTheAnswer() async throws {
        let calls = VoiceCalls()
        let (api, engine) = (TestVoiceService(), TestVoiceMedia())
        let call = try await listening(api, engine, calls: calls)
        let older = room(speaker: false, sessions: true)
        await api.answer(room(speaker: true, sessions: false)) {
            await call.receive(.state(older), session: "session")
        }
        call.speak { true }
        try await settled { await api.answered }
        #expect(call.startingToSpeak && !call.mic)
        call.receive(.state(room(speaker: true, sessions: true)), session: "session")
        try await settled { !call.busy }
        #expect(call.mic && engine.capturing)
        call.stop(notify: false)
    }

    @Test func aRefusedPermissionMakesASpeakerWithTheMicrophoneOff() async throws {
        let calls = VoiceCalls()
        let (api, engine) = (TestVoiceService(), TestVoiceMedia())
        let call = try await listening(api, engine, calls: calls)
        call.speak { false }
        try await settled { !call.busy }
        #expect(call.room?.people.first { $0.id == "me" }?.speaker == true)
        #expect(!call.mic && !engine.capturing && !call.startingToSpeak)
        #expect(await api.microphoneChanges.isEmpty)
        call.stop(notify: false)
    }

    @Test func aRefusedRequestLeavesTheMicrophoneOff() async throws {
        let calls = VoiceCalls()
        let (api, engine) = (TestVoiceService(), TestVoiceMedia())
        let call = try await listening(api, engine, calls: calls)
        await api.refuseCommands()
        call.speak { true }
        try await settled { !call.busy }
        #expect(!call.mic && !engine.capturing && call.failure != nil && !call.startingToSpeak)
        // A host's permission alone never turns it on, also after a press that failed.
        call.receive(.state(room(speaker: true, sessions: true)), session: "session")
        for _ in 0..<10 { await Task.yield() }
        #expect(!call.mic && !engine.capturing && call.connected)
        #expect(await api.microphoneChanges.isEmpty)
        call.stop(notify: false)
    }

    @Test func aCallThatEndedMeanwhileLeavesTheMicrophoneOff() async throws {
        let calls = VoiceCalls()
        let (api, engine) = (TestVoiceService(), TestVoiceMedia())
        let call = try await listening(api, engine, calls: calls)
        await api.answer(room(speaker: true, sessions: false)) { await call.stop(notify: false) }
        call.speak { true }
        try await settled { !call.busy }
        #expect(!call.mic && !engine.capturing && !call.startingToSpeak && call.join == nil)
        #expect(await api.microphoneChanges.isEmpty)
    }

    @Test func aHostsPermissionAloneLeavesTheMicrophoneOff() async throws {
        let calls = VoiceCalls()
        let (api, engine) = (TestVoiceService(), TestVoiceMedia())
        let call = try await listening(api, engine, calls: calls)
        call.receive(.state(room(speaker: true, sessions: true)), session: "session")
        for _ in 0..<10 { await Task.yield() }
        #expect(!call.mic && !engine.capturing)
        #expect(await api.microphoneChanges.isEmpty)
        call.stop(notify: false)
    }

    @Test func aStateSetsTheMicrophonesAndALaterEventChangesThem() async throws {
        let calls = VoiceCalls()
        let (api, engine) = (TestVoiceService(), TestVoiceMedia())
        let call = try await joined(api, engine, calls: calls)
        call.receive(
            .state(room(speaker: true, sessions: true, microphones: ["peer": true])), session: "session")
        #expect(call.unmuted == ["peer"])
        call.receive(.mic("peer", false), session: "session")
        #expect(call.unmuted.isEmpty)
        // What changed while the stream was away comes with its first state.
        call.receive(.mic("me", true), session: "session")
        call.receive(.interrupted, session: "session")
        call.receive(
            .state(room(speaker: true, sessions: true, microphones: ["peer": true])), session: "session")
        #expect(call.unmuted == ["peer"])
        call.stop(notify: false)
    }

    @Test func noMicrophoneIsToldBeforeTheFirstState() async throws {
        let calls = VoiceCalls()
        let (api, engine) = (TestVoiceService(), TestVoiceMedia())
        let call = VoiceModel(service: api, account: account, calls: calls, factory: { engine })
        try await call.enter { entry() }
        let state = room(speaker: true, sessions: true, microphones: ["peer": true])
        #expect(state.people.map { call.microphone(of: $0) } == [nil, nil])
        call.receive(.state(state), session: "session")
        #expect(state.people.map { call.microphone(of: $0) } == [false, true])
        call.stop(notify: false)
        #expect(calls.current == nil)
    }

    @Test func aStateWithoutMicrophonesKeepsWhatTheEventsTold() async throws {
        let calls = VoiceCalls()
        let (api, engine) = (TestVoiceService(), TestVoiceMedia())
        let call = try await joined(api, engine, calls: calls)
        call.receive(.mic("me", true), session: "session")
        call.receive(.mic("peer", true), session: "session")
        call.receive(.state(room(speaker: false, sessions: true)), session: "session")
        #expect(call.unmuted == ["peer"])
        call.stop(notify: false)
    }

    private func settled(_ condition: () async -> Bool) async throws {
        for _ in 0..<200 {
            if await condition() { return }
            try await Task.sleep(for: .milliseconds(5))
        }
    }

    @Test func aSignalSurvivesAnOutageOfTheServerWithOneKey() async throws {
        let calls = VoiceCalls()
        let (api, engine) = (TestVoiceService(), TestVoiceMedia())
        let call = try await joined(api, engine, calls: calls)
        await api.setOutages(3)
        engine.events?.send(#"{"to":"peer"}"#)
        try await settled { call.reconnecting }
        #expect(call.reconnecting && call.connected)
        try await settled { await !api.signals.isEmpty && !call.reconnecting }
        #expect(await api.signals == [#"{"to":"peer"}"#])
        let keys = await api.keys
        #expect(keys.count == 4 && Set(keys).count == 1)
        #expect(!call.reconnecting && calls.current === call && !engine.closed)
        call.stop(notify: false)
    }

    @Test func aRenewalSurvivesAnOutageOfTheServer() async throws {
        let calls = VoiceCalls()
        let (api, engine) = (TestVoiceService(), TestVoiceMedia())
        let call = try await joined(api, engine, calls: calls)
        await api.grant(.init(json: "new", expiry: .now.addingTimeInterval(3600)))
        await api.setOutages(2)
        engine.events?.renew()
        try await settled { !engine.grants.isEmpty }
        #expect(engine.grants == ["new"] && call.connected && calls.current === call)
        call.stop(notify: false)
    }

    @Test func aRefusedRenewalEndsTheCall() async throws {
        let calls = VoiceCalls()
        let (api, engine) = (TestVoiceService(), TestVoiceMedia())
        let call = try await joined(api, engine, calls: calls)
        engine.events?.renew()
        try await settled { call.join == nil }
        #expect(engine.closed && calls.current == nil && calls.interrupted?.accountID == account.id)
    }

    @Test func aSignalForAPeerThatLeftIsNotSent() async throws {
        let calls = VoiceCalls()
        let (api, engine) = (TestVoiceService(), TestVoiceMedia())
        let call = try await joined(api, engine, calls: calls)
        engine.events?.send(#"{"to":"gone"}"#)
        engine.events?.send(#"{"to":"peer"}"#)
        try await settled { await !api.signals.isEmpty }
        #expect(await api.signals == [#"{"to":"peer"}"#])
        call.stop(notify: false)
    }

    @Test func lostPartsShowAsReconnectingUntilTheyAreBack() async throws {
        let calls = VoiceCalls()
        let (api, engine) = (TestVoiceService(), TestVoiceMedia())
        let call = try await joined(api, engine, calls: calls)
        #expect(!call.reconnecting)
        call.receive(.interrupted, session: "session")
        engine.events?.reachable(false)
        call.receive(.state(entry().room), session: "session")
        #expect(call.reconnecting)
        engine.events?.reachable(true)
        #expect(!call.reconnecting && call.connected)
        call.stop(notify: false)
    }

    @Test func leavingEndsTheCallAtOnceWithoutTheServer() async throws {
        let calls = VoiceCalls()
        let (api, engine) = (TestVoiceService(), TestVoiceMedia())
        let call = try await joined(api, engine, calls: calls)
        await api.setOutages(100)
        call.leave()
        #expect(call.end == .left && engine.closed && calls.current == nil && calls.interrupted == nil)
    }

    @Test func anotherHashtagEmptiesTheLobbyAndTheSameOneKeepsIt() async throws {
        let api = TestVoiceService()
        func room(_ id: String) -> RoomEntry { RoomEntry(id: id, name: id, open: true) }
        await api.open([
            "": ItemsPage([room("one"), room("two")]),
            "books": ItemsPage([room("two")]),
        ])
        let lobby = VoiceLobby(service: api)
        await lobby.load()
        #expect(lobby.rows.items.map(\.id) == ["one", "two"])
        lobby.choose(.init())
        #expect(lobby.rows.items.count == 2)
        lobby.choose(.init(tag: "books"))
        #expect(lobby.rows.items.isEmpty && lobby.rows.pages == 0)
        await lobby.load()
        #expect(lobby.rows.items.map(\.id) == ["two"])
    }

    @Test func theLobbyShowsTheStoredRoomsUntilTheServerAnswers() async throws {
        let api = TestVoiceService()
        let feeds = StubFeeds()
        var books = RoomEntry(id: "two", name: "two", open: true)
        books.hashtags = ["Books"]
        await api.open(["": ItemsPage([RoomEntry(id: "one", name: "one", open: true), books])])
        await VoiceLobby(service: api, feeds: feeds).load()

        await api.setOutages(100)
        let later = VoiceLobby(service: api, feeds: feeds)
        await later.load()
        #expect(later.rows.items.map(\.id) == ["one", "two"])
        #expect(later.rows.error != nil)
        // The rooms of a hashtag are among the stored ones, and do not take their place.
        later.choose(.init(tag: "books"))
        await later.load()
        #expect(later.rows.items == [books])
        later.choose(.init(history: true))
        await later.load()
        #expect(later.rows.items.isEmpty)
        #expect(feeds.values(.voiceRooms, as: RoomEntry.self).count == 2)
    }
}

@MainActor
private final class TestVoiceMedia: VoiceMedia {
    var closed = false
    var capturing = false
    var refuseCapture = false
    var events: VoiceMediaEvents?
    var grants: [String] = []
    var processing: VoiceProcessing?

    func process(_ processing: VoiceProcessing) { self.processing = processing }
    func start(name: String, session: String, grant: String, events: VoiceMediaEvents) { self.events = events }

    func updateGrant(_ grant: String) { grants.append(grant) }
    /// Like the real audio, it captures only while the roster has this account as a speaker.
    private var speaks = false
    func state(_ sessions: [String: String], blocked: [String], speakers: [String]) {
        speaks = sessions["session"] == "me" && speakers.contains("me")
    }
    func receive(_ signal: String) {}
    func microphone(_ enabled: Bool) -> Bool {
        capturing = enabled && speaks && !refuseCapture
        return capturing
    }
    func close() { closed = true }

    func waitForCapture() async {
        for _ in 0..<2_000 where !capturing { try? await Task.sleep(for: .milliseconds(5)) }
    }
}

private actor TestVoiceService: VoiceService {
    var departures: [String] = []
    var emojiLoads = 0
    func composerEmojis() async throws -> [ComposerEmoji] {
        emojiLoads += 1
        return [
            ComposerEmoji(
                shortcode: "wave_cat", aliases: ["hello"], category: "Cats",
                image: URL(string: "https://example.org/wave.gif"),
                staticImage: URL(string: "https://example.org/wave.png"))
        ]
    }
    func waitForLeave() async {
        for _ in 0..<2_000 where departures.isEmpty { try? await Task.sleep(for: .milliseconds(5)) }
    }

    func leaveRoom(_ id: String, session: String, next: String?) async throws { departures.append(session) }
    func heartbeat(_ id: String, session: String) async throws {}
    /// Requests that fail before the server is reachable.
    var outages = 0
    func setOutages(_ count: Int) { outages = count }
    private func reach() throws {
        guard outages > 0 else { return }
        outages -= 1
        throw TimelineLoadError.unreachable
    }
    var microphoneChanges: [Bool] = []
    func mic(_ id: String, session: String, on: Bool) async throws { microphoneChanges.append(on) }
    var signals: [String] = []
    var keys: [String] = []
    func signal(_ id: String, json: String, key: String) async throws {
        keys.append(key)
        try reach()
        signals.append(json)
        if json == "departed" { throw TimelineLoadError.problem(title: "Invalid recipient", status: 422) }
        if json == "expired" { throw TimelineLoadError.notFound }
    }
    func voiceStream(
        _ id: String, session: String, receive: @escaping @Sendable (VoiceEvent) async throws -> Void
    ) async throws { try await Task.sleep(for: .seconds(60)) }
    func rooms(history: Bool, tag: String, cursor: String?) async throws -> ItemsPage<RoomEntry> {
        try reach()
        return lobbies[tag] ?? ItemsPage([])
    }
    func invitations(_ id: String, cursor: String?) async throws -> ItemsPage<RoomInvitation> {
        ItemsPage([])
    }
    func roomSummary(_ id: String) async throws -> RoomEntry { throw TimelineLoadError.notFound }
    func room(_ id: String) async throws -> RoomInfo { throw TimelineLoadError.notFound }
    func startRoom(_ options: RoomOptions) async throws -> RoomJoin { throw TimelineLoadError.notFound }
    func editRoom(_ id: String, options: RoomOptions) async throws -> RoomInfo { throw TimelineLoadError.notFound }
    func joinRoom(_ id: String) async throws -> RoomJoin { throw TimelineLoadError.notFound }
    var lobbies: [String: ItemsPage<RoomEntry>] = [:]
    func open(_ rooms: [String: ItemsPage<RoomEntry>]) { lobbies = rooms }
    var grant: RoomGrant?
    func grant(_ value: RoomGrant) { grant = value }
    func renewGrant(_ id: String, session: String) async throws -> RoomGrant {
        try reach()
        guard let grant else { throw TimelineLoadError.notFound }
        return grant
    }
    var sentReactions: [String] = []
    private var answer: RoomInfo?
    private(set) var answered = false
    private var refuses = false
    func refuseCommands() { refuses = true }
    private var beforeAnswer: @Sendable () async -> Void = {}
    /// Answers the operations with `room`, after what happens while they are on their way.
    func answer(_ room: RoomInfo, after meanwhile: @escaping @Sendable () async -> Void = {}) {
        answer = room
        beforeAnswer = meanwhile
    }
    func perform(_ command: VoiceCommand, in id: String) async throws -> RoomInfo? {
        if case .react(let code) = command { sentReactions.append(code) }
        await beforeAnswer()
        if refuses { throw TimelineLoadError.problem(title: "Not allowed", status: 409) }
        answered = true
        return answer
    }
}
