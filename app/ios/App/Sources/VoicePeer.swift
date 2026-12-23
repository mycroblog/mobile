import Foundation
@preconcurrency import LiveKitWebRTC

/// The greater session ID offers, or the SFU node does. Serialize SDK operations across suspensions.
@MainActor final class VoicePeer: NSObject {
    /// Bits a second of the microphone. WebRTC's own choice for one channel is half of it.
    private static let bitrate = 64_000
    private let pc: LKRTCPeerConnection
    private let constraints = LKRTCMediaConstraints(mandatoryConstraints: nil, optionalConstraints: nil)
    private let remote: String
    private var node: Bool { remote.isEmpty }
    private var initiator: Bool { !node && roster.offers(to: remote) }
    private var roster: VoiceRoster
    private var track: LKRTCAudioTrack?
    private var speakers: [String: String] = [:]
    private let emit: (String) -> Void
    private let connected: (Bool) -> Void
    private let failed: () -> Void
    private var pending: [LKRTCIceCandidate] = []
    private var outgoing: [String] = []
    private var operations: [@MainActor () async throws -> Void] = []
    private var worker: Task<Void, Never>?
    private var watchdog: Task<Void, Never>?
    private var closed = false

    init(
        factory: LKRTCPeerConnectionFactory, config: LKRTCConfiguration, roster: VoiceRoster, remote: String,
        emit: @escaping (String) -> Void, connected: @escaping (Bool) -> Void, failed: @escaping () -> Void
    ) throws {
        guard let connection = factory.peerConnection(with: config, constraints: constraints, delegate: nil) else {
            throw VoiceFailure.invalid
        }
        pc = connection
        self.roster = roster
        self.remote = remote
        self.emit = emit
        self.connected = connected
        self.failed = failed
        super.init()
        pc.delegate = self
        if initiator, pc.addTransceiver(of: .audio) == nil { throw VoiceFailure.invalid }
        watch()
    }

    private func enqueue(_ operation: @escaping @MainActor () async throws -> Void) {
        guard !closed else { return }
        guard operations.count < 128 else { return failed() }
        operations.append(operation)
        guard worker == nil else { return }
        worker = Task {
            defer { worker = nil }
            do {
                while !closed, !operations.isEmpty { try await operations.removeFirst()() }
            } catch {
                if !closed { failed() }
            }
        }
    }

    func configure(_ config: LKRTCConfiguration) throws {
        guard pc.setConfiguration(config) else { throw VoiceFailure.invalid }
        if initiator { restart() }
    }

    private func uplink(in channels: [LKRTCRtpTransceiver]) -> LKRTCRtpTransceiver? {
        guard node else { return roster.speaker ? channels.first : nil }
        let unlisted = channels.filter { speakers[$0.mid] == nil }
        return unlisted.count == 1 ? unlisted.first : nil
    }

    func attachMicrophone(_ microphone: LKRTCAudioTrack) {
        track = microphone
        uplink(in: pc.transceivers.filter { !$0.isStopped })?.sender.track = microphone
    }

    func route(_ roster: VoiceRoster, microphone: LKRTCAudioTrack?) throws {
        self.roster = roster
        track = microphone
        let channels = pc.transceivers.filter { !$0.isStopped }
        let uplink = uplink(in: channels)
        for channel in channels {
            let sends = channel === uplink && (node || roster.speaker)
            let receives = node ? roster.audible(speakers[channel.mid]) : roster.hears(remote)
            channel.receiver.track?.isEnabled = receives
            channel.sender.track = sends ? microphone : nil
            let direction: LKRTCRtpTransceiverDirection = sends ? (node ? .sendOnly : .sendRecv) : .recvOnly
            if channel.direction != direction {
                var error: NSError?
                channel.setDirection(direction, error: &error)
                if let error { throw error }
            }
        }
    }

    func restart() {
        guard !closed else { return }
        if initiator {
            offer(restart: true)
        } else {
            send("restart")
            watch()
        }
    }

    private func watch() {
        watchdog?.cancel()
        watchdog = Task { [weak self] in
            do {
                try await Task.sleep(for: .seconds(31))
                self?.restart()
            } catch {}
        }
    }

    func offer(restart: Bool = false) {
        enqueue { [self] in
            if restart { pc.restartIce() }
            try await publish(offer: true)
            watch()
        }
    }

    func receive(_ message: MediaSignal) {
        enqueue { [self] in
            switch node ? message.type : message.kind {
            case "candidate":
                for ice in message.ice {
                    let candidate = LKRTCIceCandidate(
                        sdp: ice.candidate, sdpMLineIndex: ice.sdpMLineIndex ?? 0, sdpMid: ice.sdpMid)
                    if pc.remoteDescription != nil {
                        try? await pc.add(candidate)
                        try Task.checkCancellation()
                    } else if pending.count < 128 {
                        pending.append(candidate)
                    }
                }
            case "restart" where initiator: offer(restart: true)
            case "answer" where initiator && pc.signalingState == .haveLocalOffer:
                try await applyRemote(.answer, message)
            case "offer" where !initiator:
                if node {
                    guard let tracks = message.tracks else { throw VoiceFailure.invalid }
                    speakers = Dictionary(tracks.map { ($0.mid, $0.participant) }, uniquingKeysWith: { _, new in new })
                }
                try await applyRemote(.offer, message)
                try await publish(offer: false)
            default: break
            }
        }
    }

    private func applyRemote(_ type: LKRTCSdpType, _ message: MediaSignal) async throws {
        guard let sdp = message.sdp,
            sdp.split(whereSeparator: \.isNewline).allSatisfy({ !$0.hasPrefix("m=") || $0.hasPrefix("m=audio ") })
        else { throw VoiceFailure.invalid }
        try await pc.setRemoteDescription(LKRTCSessionDescription(type: type, sdp: sdp))
        try Task.checkCancellation()
        try route(roster, microphone: track)
        for candidate in pending {
            try? await pc.add(candidate)
            try Task.checkCancellation()
        }
        pending.removeAll()
        applyBitrate()
        if pc.iceConnectionState == .connected || pc.iceConnectionState == .completed { watchdog?.cancel() }
    }

    private func publish(offer: Bool) async throws {
        let description: LKRTCSessionDescription
        if offer {
            description = try await pc.offer(for: constraints)
        } else {
            description = try await pc.answer(for: constraints)
        }
        try Task.checkCancellation()
        try await pc.setLocalDescription(description)
        try Task.checkCancellation()
        applyBitrate()
        send(offer ? "offer" : "answer", sdp: description.sdp)
    }

    /// A sender has its encodings only once it is negotiated, and a new negotiation may bring new ones.
    private func applyBitrate() {
        for sender in pc.transceivers.filter({ !$0.isStopped }).map(\.sender) {
            let parameters = sender.parameters
            let encodings = parameters.encodings.filter { $0.maxBitrateBps?.intValue != Self.bitrate }
            guard !encodings.isEmpty else { continue }
            for encoding in encodings { encoding.maxBitrateBps = NSNumber(value: Self.bitrate) }
            sender.parameters = parameters
        }
    }

    private func send(_ kind: String, sdp: String? = nil, ice: [String]? = nil) {
        let message =
            node
            ? MediaSignal(v: 1, type: kind, sdp: sdp, candidate: ice?.first)
            : MediaSignal(kind: kind, sdp: sdp, candidates: ice, session: roster.session, to: remote)
        guard let data = try? JSONEncoder().encode(message) else { return failed() }
        emit(String(decoding: data, as: UTF8.self))
    }

    private func enqueueCandidate(_ value: MediaCandidate) {
        guard !closed, let data = try? JSONEncoder().encode(value) else { return }
        let raw = String(decoding: data, as: UTF8.self)
        if node { return send("candidate", ice: [raw]) }
        if outgoing.count == 32 || outgoing.reduce(data.count, { $0 + $1.utf8.count }) > 16_384 { flush() }
        outgoing.append(raw)
        if outgoing.count == 1 {
            Task { [weak self] in
                try? await Task.sleep(for: .milliseconds(80))
                self?.flush()
            }
        }
    }

    private func flush() {
        guard !closed, !outgoing.isEmpty else { return }
        send("candidate", ice: outgoing)
        outgoing.removeAll()
    }

    /// Whether the last moment of the received audio and of the microphone was more than room noise.
    func sound() async -> (received: Bool, sent: Bool) {
        await withCheckedContinuation { continuation in
            // WebRTC answers on its own thread.
            pc.statistics { @Sendable report in
                func loud(_ type: String) -> Bool {
                    report.statistics.values.contains { entry in
                        guard entry.type == type, let level = entry.values["audioLevel"] as? NSNumber else {
                            return false
                        }
                        return level.doubleValue > 0.02
                    }
                }
                continuation.resume(returning: (received: loud("inbound-rtp"), sent: loud("media-source")))
            }
        }
    }

    func close() {
        closed = true
        watchdog?.cancel()
        worker?.cancel()
        operations.removeAll()
        pc.delegate = nil
        pc.close()
    }
}

extension VoicePeer: LKRTCPeerConnectionDelegate {
    nonisolated func peerConnection(_ pc: LKRTCPeerConnection, didGenerate candidate: LKRTCIceCandidate) {
        let value = MediaCandidate(
            candidate: candidate.sdp, sdpMid: candidate.sdpMid, sdpMLineIndex: candidate.sdpMLineIndex,
            usernameFragment: candidate.usernameFragment)
        Task { @MainActor [weak self] in self?.enqueueCandidate(value) }
    }

    nonisolated func peerConnection(_ pc: LKRTCPeerConnection, didChange state: LKRTCIceConnectionState) {
        Task { @MainActor [weak self] in
            guard let self, !self.closed else { return }
            switch state {
            case .failed:
                self.connected(false)
                self.restart()
            case .disconnected:
                self.connected(false)
                self.watch()
            case .connected, .completed:
                self.connected(true)
                self.watchdog?.cancel()
            default: break
            }
        }
    }

    nonisolated func peerConnection(_ pc: LKRTCPeerConnection, didChange state: LKRTCSignalingState) {}
    nonisolated func peerConnection(_ pc: LKRTCPeerConnection, didChange state: LKRTCIceGatheringState) {}
    nonisolated func peerConnection(_ pc: LKRTCPeerConnection, didAdd stream: LKRTCMediaStream) {}
    nonisolated func peerConnection(_ pc: LKRTCPeerConnection, didRemove stream: LKRTCMediaStream) {}
    nonisolated func peerConnection(_ pc: LKRTCPeerConnection, didRemove candidates: [LKRTCIceCandidate]) {}
    nonisolated func peerConnection(_ pc: LKRTCPeerConnection, didOpen channel: LKRTCDataChannel) {}
    nonisolated func peerConnectionShouldNegotiate(_ pc: LKRTCPeerConnection) {}
}
