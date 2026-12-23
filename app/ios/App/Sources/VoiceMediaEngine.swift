import AVFAudio
import Domain
import Foundation
@preconcurrency import LiveKitWebRTC
import Network

/// CallKit owns session activation. The selected room owns the WebRTC engine across window changes.
@MainActor final class VoiceMediaEngine: VoiceMedia {
    private static weak var active: VoiceMediaEngine?
    private static let initialized = LKRTCInitializeSSL()
    private let monitor = NWPathMonitor()
    private var interruption: NSObjectProtocol?
    private var routeChange: NSObjectProtocol?
    private var processing = VoiceProcessing()
    private var applied: VoiceProcessing?
    private var aloud = true
    private var networkKnown = false
    private var gate = VoiceAudioGate()
    private var nextGrant: String?
    private var events: VoiceMediaEvents?
    private var online = true
    private var nodeConnected = true
    private var levels: Task<Void, Never>?
    private(set) var joined = false
    private var factory: LKRTCPeerConnectionFactory?
    private var microphoneTrack: LKRTCAudioTrack?
    private var duplexRoute = false
    private var sockets: URLSession?
    private var socket: URLSessionWebSocketTask?
    private var peers: [String: VoicePeer] = [:]
    private var early: [MediaSignal] = []
    private var roster = VoiceRoster(session: "")
    private var current: MediaGrant?
    private let node = ""

    func start(name: String, session: String, grant: String, events: VoiceMediaEvents) {
        guard Self.active == nil, !session.isEmpty, Self.initialized else { return events.failed() }
        Self.active = self
        self.events = events
        roster = VoiceRoster(session: session)
        nextGrant = grant
        VoiceCall.shared.begin(self, name: name)
    }

    /// Configure audio during CXStartCallAction. Both hardware directions stay off until didActivate.
    func prepareMedia() throws {
        guard Self.active === self, let grant = nextGrant else { throw VoiceFailure.invalid }
        nextGrant = nil
        let audio = LKRTCAudioSession.sharedInstance()
        audio.useManualAudio = true
        audio.isAudioEnabled = false
        let factory = LKRTCPeerConnectionFactory(
            audioDeviceModuleType: .audioEngine, bypassVoiceProcessing: false,
            encoderFactory: nil, decoderFactory: nil, audioProcessingModule: nil)
        self.factory = factory
        try availability(input: false, output: false)
        try configureRoute(input: false)
        interruption = NotificationCenter.default.addObserver(
            forName: AVAudioSession.interruptionNotification, object: nil, queue: .main
        ) { [weak self] notification in
            guard let raw = notification.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt,
                let kind = AVAudioSession.InterruptionType(rawValue: raw)
            else { return }
            let options = notification.userInfo?[AVAudioSessionInterruptionOptionKey] as? UInt ?? 0
            let began = kind == .began
            let resume = AVAudioSession.InterruptionOptions(rawValue: options).contains(.shouldResume)
            Task { @MainActor in
                guard let self, Self.active === self else { return }
                let playing = self.gate.output
                self.gate.interruption(began: began, shouldResume: resume)
                if self.gate.output != playing { self.refreshAudio() }
            }
        }
        routeChange = NotificationCenter.default.addObserver(
            forName: AVAudioSession.routeChangeNotification, object: nil, queue: .main
        ) { [weak self] _ in
            Task { @MainActor in
                guard let self, Self.active === self else { return }
                self.followRoute()
            }
        }
        monitor.pathUpdateHandler = { [weak self] path in
            let online = path.status == .satisfied
            Task { @MainActor in
                guard let self else { return }
                self.online = online
                self.reportReachability()
                guard online else { return }
                if self.networkKnown { for peer in self.peers.values { peer.restart() } }
                self.networkKnown = true
            }
        }
        monitor.start(queue: .main)
        levels = Task { [weak self] in
            while await self?.measureLevels() == true {}
        }
        try applyGrant(grant)
    }

    func process(_ processing: VoiceProcessing) {
        self.processing = processing
        applyProcessing()
    }

    private func followRoute() {
        let aloud = playsAloud(AVAudioSession.sharedInstance().currentRoute.outputs.map(\.portType))
        guard aloud != self.aloud else { return }
        self.aloud = aloud
        events?.aloud(aloud)
        applyProcessing()
    }

    /// WebRTC passes the options of the track to the system's voice processing, also while it records.
    private func applyProcessing() {
        let next = processing.applied(aloud: aloud)
        guard let microphoneTrack, applied != next else { return }
        let result = microphoneTrack.setAudioProcessingOptions(
            LKRTCAudioProcessingOptions(
                echoCancellation: next.reduction, noiseSuppression: next.reduction,
                autoGainControl: next.automaticVolume, highPassFilter: true))
        if result.isSuccess { applied = next }
    }

    /// Losing one of several peers is that peer's outage. Losing the network or the media node is ours.
    private func reportReachability() {
        events?.reachable(online && (current?.kind != .sfu || nodeConnected))
    }

    /// The media node tells who speaks. Without one, the levels of the received audio and of the microphone do.
    private func measureLevels() async -> Bool {
        do { try await Task.sleep(for: .milliseconds(400)) } catch { return false }
        guard current?.kind == .p2p else { return true }
        var talking = Set<String>()
        for (session, peer) in peers {
            let sound = await peer.sound()
            if sound.received, let account = roster.sessions[session] { talking.insert(account) }
            if sound.sent, microphoneTrack?.isEnabled == true, let me = roster.sessions[roster.session] {
                talking.insert(me)
            }
        }
        guard !Task.isCancelled else { return false }
        events?.talking(talking)
        return true
    }

    var canCapture: Bool {
        gate.permitsMicrophone(
            speaker: roster.speaker, authorized: AVAudioApplication.shared.recordPermission == .granted)
    }

    func systemMute(_ value: Bool) {
        if value { microphone(false) }
        events?.setMuted(value)
    }

    func systemEnded() {
        let callback = events?.ended
        close()
        callback?()
    }

    func setAudioActive(_ active: Bool) {
        guard Self.active === self else { return }
        gate.activate(active)
        refreshAudio()
    }

    func hold(_ value: Bool) {
        guard Self.active === self else { return }
        gate.hold(value)
        refreshAudio()
    }

    private func refreshAudio() {
        let audio = LKRTCAudioSession.sharedInstance()
        if !gate.output {
            if roster.speaker || microphoneTrack?.isEnabled == true { systemMute(true) }
            try? availability(input: false, output: false)
            audio.isAudioEnabled = false
            return
        }
        let input = microphoneTrack?.isEnabled == true && canCapture
        do {
            try configureRoute(input: microphoneTrack != nil)
            try availability(input: input, output: true)
        } catch {
            // An input failure must not tear down the room or prevent playback.
            if microphoneTrack?.isEnabled == true { systemMute(true) }
            try? configureRoute(input: false)
            try? availability(input: false, output: true)
        }
        audio.isAudioEnabled = true
        followRoute()
    }

    private func availability(input: Bool, output: Bool) throws {
        let value = LKRTCAudioEngineAvailability(
            isInputAvailable: ObjCBool(input), isOutputAvailable: ObjCBool(output))
        guard factory?.audioDeviceModule.setEngineAvailability(value) == 0 else { throw VoiceFailure.invalid }
    }

    private func configureRoute(input: Bool) throws {
        let audio = LKRTCAudioSession.sharedInstance()
        audio.lockForConfiguration()
        defer { audio.unlockForConfiguration() }
        try audio.setCategory(
            input ? .playAndRecord : .playback, mode: input ? .voiceChat : .default,
            options: input ? [.defaultToSpeaker, .allowBluetoothHFP] : [])
        duplexRoute = input
    }

    func updateGrant(_ grant: String) {
        guard Self.active === self else { return }
        guard factory != nil else {
            nextGrant = grant
            return
        }
        do { try applyGrant(grant) } catch { fail() }
    }

    private func applyGrant(_ grant: String) throws {
        let next = try MediaGrant.parse(grant)
        if (current != nil && current?.kind != next.kind) || next.kind == .sfu { disconnect() }
        current = next
        if next.kind == .sfu {
            let config = URLSessionConfiguration.ephemeral
            config.httpCookieStorage = nil
            config.urlCredentialStorage = nil
            config.urlCache = nil
            let sockets = URLSession(configuration: config, delegate: NodeDelegate(), delegateQueue: nil)
            self.sockets = sockets
            let task = sockets.webSocketTask(with: try next.socketURL())
            socket = task
            peers[node] = try peer(node)
            task.resume()
            listen(task)
        } else {
            for peer in peers.values { try peer.configure(configuration()) }
            try reconcile(old: roster)
        }
    }

    private func configuration() throws -> LKRTCConfiguration {
        guard let current else { throw VoiceFailure.invalid }
        let result = LKRTCConfiguration()
        result.sdpSemantics = .unifiedPlan
        result.iceTransportPolicy = current.relayOnly ? .relay : .all
        result.iceServers = current.iceServers.map {
            LKRTCIceServer(urlStrings: $0.urls, username: $0.username, credential: $0.credential)
        }
        return result
    }

    func state(_ sessions: [String: String], blocked: [String], speakers: [String]) {
        guard Self.active === self else { return }
        let old = roster
        roster = VoiceRoster(session: old.session, sessions: sessions, blocked: blocked, speakers: speakers)
        joined = sessions[roster.session] != nil
        if joined { VoiceCall.shared.joined(self) }
        if !roster.speaker { microphone(false) }
        guard current != nil else { return }
        do {
            try reconcile(old: old)
        } catch {
            fail()
        }
    }

    private func reconcile(old: VoiceRoster) throws {
        if current?.kind == .sfu {
            try peers[node]?.route(roster, microphone: microphoneTrack)
            return
        }
        let remotes = roster.remotes
        for id in peers.keys where remotes[id] == nil { peers.removeValue(forKey: id)?.close() }
        for id in remotes.keys {
            let existing = peers[id]
            let connection = try existing ?? peer(id)
            peers[id] = connection
            try connection.route(roster, microphone: microphoneTrack)
            if existing == nil {
                if roster.offers(to: id) { connection.offer() }
            } else if old.speaker != roster.speaker {
                connection.restart()
            }
        }
        for message in early {
            if let from = message.from { peers[from]?.receive(message) }
        }
        early.removeAll()
    }

    func receive(_ signal: String) {
        guard Self.active === self, current?.kind != .sfu,
            let message = try? JSONDecoder().decode(MediaSignal.self, from: Data(signal.utf8)),
            let from = message.from, !from.isEmpty, message.kind != nil
        else { return }
        if let peer = peers[from] {
            peer.receive(message)
        } else if early.count < 64 {
            // A signal can race the stream's coalesced state. Hold it for at most one update.
            early.append(message)
        }
    }

    @discardableResult
    func microphone(_ enabled: Bool) -> Bool {
        guard Self.active === self else { return false }
        guard enabled, canCapture, let factory else {
            muteInput()
            return false
        }
        do {
            // Bind once per call. Muting gates capture without replacing the sender or changing the route.
            if !duplexRoute { try configureRoute(input: true) }
            if microphoneTrack == nil {
                let track = factory.audioTrack(withTrackId: "mic")
                track.isEnabled = false
                microphoneTrack = track
                applyProcessing()
                for peer in peers.values { peer.attachMicrophone(track) }
            }
            try availability(input: true, output: true)
            microphoneTrack?.isEnabled = true
            VoiceCall.shared.setMuted(false)
            return true
        } catch {
            microphoneTrack?.isEnabled = false
            try? availability(input: false, output: gate.output)
            VoiceCall.shared.setMuted(true)
            return false
        }
    }

    private func muteInput() {
        if microphoneTrack?.isEnabled == true {
            microphoneTrack?.isEnabled = false
            try? availability(input: false, output: gate.output)
        }
        VoiceCall.shared.setMuted(true)
    }

    private func peer(_ id: String) throws -> VoicePeer {
        guard let factory else { throw VoiceFailure.invalid }
        let peer = try VoicePeer(
            factory: factory, config: configuration(), roster: roster, remote: id,
            emit: { [weak self] message in
                guard let self else { return }
                if id == self.node {
                    guard let task = self.socket else { return }
                    task.send(.string(message)) { [weak self] error in
                        guard error != nil else { return }
                        Task { @MainActor in
                            if self?.socket === task { self?.reconnect() }
                        }
                    }
                } else {
                    self.events?.send(message)
                }
            },
            connected: { [weak self] value in
                guard let self, id == self.node, self.peers[id] != nil else { return }
                self.nodeConnected = value
                self.reportReachability()
            }, failed: { [weak self] in self?.fail() })
        try peer.route(roster, microphone: microphoneTrack)
        return peer
    }

    private func listen(_ task: URLSessionWebSocketTask) {
        Task { [weak self] in
            while self?.socket === task {
                do {
                    let frame = try await task.receive()
                    guard let self, self.socket === task else { return }
                    guard case .string(let text) = frame,
                        let message = try? JSONDecoder().decode(MediaSignal.self, from: Data(text.utf8)),
                        message.v == 1
                    else { return self.fail() }
                    switch message.type {
                    case "migrate": return self.reconnect()
                    case "error":
                        if message.code == "invalid_ticket" { return self.reconnect() }
                        return self.fail()
                    case "offer", "candidate": self.peers[self.node]?.receive(message)
                    case "speaking": self.events?.talking(Set(message.participants ?? []))
                    default: continue
                    }
                } catch {
                    if self?.socket === task { self?.reconnect() }
                    return
                }
            }
        }
    }

    private func reconnect() {
        disconnect()
        nodeConnected = false
        reportReachability()
        events?.renew()
    }

    private func disconnect() {
        socket?.cancel(with: .goingAway, reason: nil)
        socket = nil
        sockets?.invalidateAndCancel()
        sockets = nil
        for peer in peers.values { peer.close() }
        peers.removeAll()
        early.removeAll()
    }

    func fail() {
        let callback = events?.failed
        close(failed: true)
        callback?()
    }

    func close() { close(failed: false) }

    private func close(failed failure: Bool) {
        guard Self.active === self else { return }
        Self.active = nil
        events = nil
        levels?.cancel()
        levels = nil
        nextGrant = nil
        joined = false
        microphoneTrack?.isEnabled = false
        microphoneTrack = nil
        if let interruption { NotificationCenter.default.removeObserver(interruption) }
        interruption = nil
        if let routeChange { NotificationCenter.default.removeObserver(routeChange) }
        routeChange = nil
        monitor.cancel()
        if factory != nil {
            try? availability(input: false, output: false)
            LKRTCAudioSession.sharedInstance().isAudioEnabled = false
        }
        disconnect()
        factory = nil
        current = nil
        gate.activate(false)
        VoiceCall.shared.finish(self, failed: failure)
    }
}

/// A ticket belongs to a single node. Never follow a handshake redirect.
private nonisolated final class NodeDelegate: NSObject, URLSessionTaskDelegate {
    func urlSession(
        _ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest, completionHandler: @escaping @Sendable (URLRequest?) -> Void
    ) {
        completionHandler(nil)
    }
}
