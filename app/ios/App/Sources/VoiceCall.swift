import AVFAudio
import CallKit
import Foundation
@preconcurrency import LiveKitWebRTC

/// One provider for the entire process, including when the window that joined the room closes.
/// All provider callbacks run on the main queue. An invitation by itself never starts a call.
@MainActor final class VoiceCall: NSObject, @preconcurrency CXProviderDelegate {
    static let shared = VoiceCall()

    private let provider: CXProvider
    private let controller = CXCallController()
    private var engine: VoiceMediaEngine?
    private var id: UUID?
    private var started = false
    private var connected = false
    private var activated = false
    private var muted = false
    private var localChanges = Set<UUID>()

    private override init() {
        let options = CXProviderConfiguration()
        options.supportedHandleTypes = [.generic]
        options.maximumCallsPerCallGroup = 1
        options.maximumCallGroups = 1
        options.includesCallsInRecents = false
        provider = CXProvider(configuration: options)
        super.init()
        provider.setDelegate(self, queue: nil)
    }

    func begin(_ engine: VoiceMediaEngine, name: String) {
        guard self.engine == nil else { return engine.fail() }
        self.engine = engine
        let uuid = UUID()
        id = uuid
        let handle = CXHandle(type: .generic, value: name.isEmpty ? "mycroblog" : name)
        let action = CXStartCallAction(call: uuid, handle: handle)
        controller.request(CXTransaction(action: action)) { [weak self] error in
            guard error != nil else { return }
            Task { @MainActor in
                guard let self, self.id == uuid else { return }
                self.engine?.fail()
            }
        }
    }

    func provider(_ provider: CXProvider, perform action: CXStartCallAction) {
        guard let engine, let id, action.callUUID == id, !started else { return action.fail() }
        do {
            try engine.prepareMedia()
        } catch {
            action.fail()
            engine.fail()
            return
        }
        started = true
        let update = CXCallUpdate()
        update.supportsHolding = true
        update.supportsGrouping = false
        update.supportsUngrouping = false
        update.supportsDTMF = false
        provider.reportCall(with: id, updated: update)
        provider.reportOutgoingCall(with: id, startedConnectingAt: .now)
        action.fulfill()
        setMuted(true)
        if engine.joined { joined(engine) }
    }

    func joined(_ engine: VoiceMediaEngine) {
        guard self.engine === engine, let id, started, !connected else { return }
        connected = true
        provider.reportOutgoingCall(with: id, connectedAt: .now)
    }

    /// Mirror app and server changes into the system controls without replaying them as user intent.
    func setMuted(_ value: Bool) {
        guard let id, started, muted != value else { return }
        muted = value
        let action = CXSetMutedCallAction(call: id, muted: value)
        let change = action.uuid
        localChanges.insert(change)
        controller.request(CXTransaction(action: action)) { [weak self] error in
            guard error != nil else { return }
            Task { @MainActor in
                guard let self, self.id == id, self.localChanges.remove(change) != nil else { return }
                if self.muted == value {
                    self.muted = !value
                    if !value { self.engine?.systemMute(true) }
                }
            }
        }
    }

    func provider(_ provider: CXProvider, perform action: CXSetMutedCallAction) {
        guard let engine, action.callUUID == id else { return action.fail() }
        if localChanges.remove(action.uuid) != nil {
            guard action.isMuted == muted else { return action.fail() }
        } else {
            guard action.isMuted || engine.canCapture else { return action.fail() }
            muted = action.isMuted
            engine.systemMute(muted)
        }
        action.fulfill()
    }

    func provider(_ provider: CXProvider, perform action: CXSetHeldCallAction) {
        guard let engine, action.callUUID == id else { return action.fail() }
        engine.hold(action.isOnHold)
        action.fulfill()
    }

    func provider(_ provider: CXProvider, didActivate audioSession: AVAudioSession) {
        guard let engine, started else { return }
        if !activated { LKRTCAudioSession.sharedInstance().audioSessionDidActivate(audioSession) }
        activated = true
        engine.setAudioActive(true)
    }

    func provider(_ provider: CXProvider, didDeactivate audioSession: AVAudioSession) {
        guard activated else { return }
        activated = false
        engine?.setAudioActive(false)
        LKRTCAudioSession.sharedInstance().audioSessionDidDeactivate(audioSession)
    }

    func provider(_ provider: CXProvider, perform action: CXEndCallAction) {
        guard let engine, action.callUUID == id else { return action.fail() }
        clear()
        engine.systemEnded()
        action.fulfill()
    }

    func providerDidReset(_ provider: CXProvider) {
        let previous = engine
        clear()
        previous?.systemEnded()
        if activated {
            activated = false
            LKRTCAudioSession.sharedInstance().audioSessionDidDeactivate(AVAudioSession.sharedInstance())
        }
    }

    func provider(_ provider: CXProvider, timedOutPerforming action: CXAction) {
        guard let action = action as? CXCallAction, action.callUUID == id else { return }
        if let mute = action as? CXSetMutedCallAction {
            if localChanges.remove(mute.uuid) != nil && mute.isMuted != muted { return }
            muted = true
            engine?.systemMute(true)
            return
        }
        engine?.fail()
    }

    func finish(_ engine: VoiceMediaEngine, failed: Bool) {
        guard self.engine === engine, let id else { return }
        let report = started
        clear()
        if report { provider.reportCall(with: id, endedAt: .now, reason: failed ? .failed : .remoteEnded) }
    }

    private func clear() {
        id = nil
        engine = nil
        started = false
        connected = false
        muted = false
        localChanges.removeAll()
    }
}
