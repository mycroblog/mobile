import Domain
import Foundation
import Testing

@testable import Features

@MainActor
struct VoiceCallTests {
    let account = SignedInAccount(
        origin: URL(string: "https://example.org")!, accountID: "me", username: "me", displayName: "Me")

    private func entry(_ session: String = "session") -> RoomJoin {
        var options = RoomOptions()
        options.name = "Book club"
        let me = RoomMember(
            id: "me", handle: "@me", speaker: true, host: false, cohost: false, hand: false, blocked: false,
            session: session)
        let room = RoomInfo(id: "room", options: options, host: "@host", count: 2, people: [me], canSpeak: true)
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
        let item = try #require(call.emoji.items.first)
        call.perform(.react(item.code))
        for _ in 0..<100 where call.busy { try await Task.sleep(for: .milliseconds(5)) }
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
        #expect(call.disconnected && call.failure != nil && !call.connected)
        #expect(engine.closed && calls.current == nil)
        let retry = VoiceModel(
            service: api, account: account, calls: calls, initialStateTimeout: .zero, factory: { TestVoiceMedia() })
        try await retry.enter { entry("retry") }
        retry.receive(.state(entry("retry").room), session: "retry")
        for _ in 0..<10 { await Task.yield() }
        #expect(retry.connected && calls.current === retry)
        retry.stop(notify: false)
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
        engine.mute?(false)
        await engine.waitForCapture()
        #expect(engine.capturing)
        engine.mute?(true)
        #expect(!engine.capturing)
        #expect(!call.mic)
        engine.hangUp?()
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
        let oldHangUp = engine.hangUp
        calls.keepSignedIn([])
        #expect(engine.closed && calls.current == nil)
        try await other.enter { entry("second") }
        oldHangUp?()
        #expect(calls.current === other)
        other.receive(.closed, session: "second")
        #expect(calls.current == nil)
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
        engine.send?("departed")
        engine.send?("current")
        for _ in 0..<100 where await api.signals.count < 2 {
            try await Task.sleep(for: .milliseconds(5))
        }
        #expect(await api.signals == ["departed", "current"])
        #expect(call.connected && calls.current === call && !engine.closed)
        engine.send?("expired")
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
        for _ in 0..<100 where await api.microphoneChanges.count < 2 {
            try await Task.sleep(for: .milliseconds(5))
        }
        engine.refuseCapture = true
        call.microphone(true)
        for _ in 0..<100 where await api.microphoneChanges.count < 4 {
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
}

@MainActor
private final class TestVoiceMedia: VoiceMedia {
    var closed = false
    var capturing = false
    var refuseCapture = false
    var mute: (@MainActor (Bool) -> Void)?
    var send: (@MainActor (String) -> Void)?
    var hangUp: (@MainActor () -> Void)?

    func start(
        name: String, session: String, grant: String, send: @escaping @MainActor (String) -> Void,
        renew: @escaping @MainActor () -> Void, failed: @escaping @MainActor () -> Void,
        setMuted: @escaping @MainActor (Bool) -> Void, ended: @escaping @MainActor () -> Void
    ) {
        self.send = send
        mute = setMuted
        hangUp = ended
    }

    func updateGrant(_ grant: String) {}
    func state(_ sessions: [String: String], blocked: [String], speakers: [String]) {}
    func receive(_ signal: String) {}
    func microphone(_ enabled: Bool) -> Bool {
        capturing = enabled && !refuseCapture
        return capturing
    }
    func close() { closed = true }

    func waitForCapture() async {
        for _ in 0..<100 where !capturing { try? await Task.sleep(for: .milliseconds(5)) }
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
        for _ in 0..<100 where departures.isEmpty { try? await Task.sleep(for: .milliseconds(5)) }
    }

    func leaveRoom(_ id: String, session: String, next: String?) async throws { departures.append(session) }
    func heartbeat(_ id: String, session: String) async throws {}
    var microphoneChanges: [Bool] = []
    func mic(_ id: String, session: String, on: Bool) async throws { microphoneChanges.append(on) }
    var signals: [String] = []
    func signal(_ id: String, json: String) async throws {
        signals.append(json)
        if json == "departed" { throw TimelineLoadError.problem(title: "Invalid recipient", status: 422) }
        if json == "expired" { throw TimelineLoadError.notFound }
    }
    func voiceStream(
        _ id: String, session: String, receive: @escaping @Sendable (VoiceEvent) async throws -> Void
    ) async throws { try await Task.sleep(for: .seconds(60)) }
    func rooms(history: Bool, tag: String, cursor: String?) async throws -> RoomPage { RoomPage() }
    func invitations(_ id: String, cursor: String?) async throws -> RoomPage { RoomPage() }
    func roomSummary(_ id: String) async throws -> RoomPage.Entry { throw TimelineLoadError.notFound }
    func room(_ id: String) async throws -> RoomInfo { throw TimelineLoadError.notFound }
    func startRoom(_ options: RoomOptions) async throws -> RoomJoin { throw TimelineLoadError.notFound }
    func editRoom(_ id: String, options: RoomOptions) async throws -> RoomInfo { throw TimelineLoadError.notFound }
    func joinRoom(_ id: String) async throws -> RoomJoin { throw TimelineLoadError.notFound }
    func renewGrant(_ id: String, session: String) async throws -> RoomGrant { throw TimelineLoadError.notFound }
    var sentReactions: [String] = []
    func perform(_ command: VoiceCommand, in id: String) async throws -> RoomInfo? {
        if case .react(let code) = command { sentReactions.append(code) }
        return nil
    }
}
