import AVFAudio
import AVKit
import Domain
import SwiftUI

/// The controls of the call, at the bottom of its room while it runs.
struct VoiceControls: View {
    let model: VoiceModel
    let me: RoomMember?
    @Binding var ending: Bool
    @State private var reacting = false
    @ScaledMetric(relativeTo: .body) private var target: CGFloat = 44
    @State private var denied = false
    @State private var handingOver = false

    var body: some View {
        VStack(spacing: 8) {
            if !model.connected {
                status("Connecting…")
            } else if model.reconnecting {
                status("Reconnecting…")
            }
            HStack {
                voice
                Spacer(minLength: 4)
                Button("React", systemImage: "face.smiling") { reacting = true }.disabled(!model.connected)
                Spacer(minLength: 4)
                AudioOutputButton().frame(maxWidth: target, maxHeight: target)
                Spacer(minLength: 4)
                Button("Leave", systemImage: "phone.down.fill", role: .destructive, action: leave)
                    .buttonStyle(.borderedProminent)
                    .tint(.red)
            }
            .labelStyle(.iconOnly)
            .buttonStyle(.bordered)
            .buttonBorderShape(.circle)
            .controlSize(.large)
        }
        .padding(.horizontal, 24)
        .padding(.vertical, 12)
        .frame(maxWidth: 480)
        .frame(maxWidth: .infinity)
        .background(.bar)
        .sheet(isPresented: $reacting) {
            EmojiPicker(client: model.service, catalog: model.emoji, forReaction: true) { model.react($0) }
        }
        .alert("Microphone Access Is Off", isPresented: $denied) {
            Button("Open Settings") {
                if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Allow microphone access to speak. You can still listen.")
        }
        .hostLeavePrompt(isPresented: $handingOver, call: model)
    }

    private func status(_ title: LocalizedStringKey) -> some View {
        HStack(spacing: 8) {
            ProgressView()
            Text(title).font(.subheadline).foregroundStyle(.secondary)
        }
        .accessibilityElement(children: .combine)
    }

    @ViewBuilder private var voice: some View {
        Group {
            if model.startingToSpeak {
                Button {
                } label: {
                    ProgressView().accessibilityHidden(true)
                }
                .accessibilityLabel("Become a Speaker")
                .accessibilityValue("In progress")
                .disabled(true)
            } else if me?.speaker == true {
                Button(
                    model.mic ? "microphone.mute" : "Turn On Microphone",
                    systemImage: model.mic ? "mic.fill" : "mic.slash.fill",
                    action: toggleMicrophone
                )
                .tint(model.mic ? .green : nil)
            } else if model.room?.canSpeak == true {
                Button("Become a Speaker", systemImage: "mic.badge.plus") { model.speak(asking: askForMicrophone) }
            } else if me?.hand == true {
                Button("Lower Hand", systemImage: "hand.raised.slash") { model.perform(.lowerHand) }
            } else {
                Button("Raise Hand", systemImage: "hand.raised") { model.perform(.raiseHand) }
            }
        }
        .disabled(!model.connected || (model.busy && !model.mic))
    }

    private func leave() {
        if model.hostsOthers { handingOver = true } else { model.leave() }
    }

    private func toggleMicrophone() {
        guard !model.mic else { return model.microphone(false) }
        Task {
            if await askForMicrophone() { model.microphone(true) }
        }
    }

    /// Asks for the permission, and says why the microphone stays off without it. False once the call ended meanwhile.
    private func askForMicrophone() async -> Bool {
        let joining = model.join?.session
        let allowed = await AVAudioApplication.requestRecordPermission()
        guard model.join?.session == joining else { return false }
        denied = !allowed
        return allowed
    }
}

/// The system's picker of speakers and headphones. CallKit owns the audio session that it routes.
private struct AudioOutputButton: UIViewRepresentable {
    func makeUIView(context: Context) -> AVRoutePickerView {
        let view = AVRoutePickerView()
        view.prioritizesVideoDevices = false
        view.accessibilityLabel = String(localized: "Audio Output")
        return view
    }

    func updateUIView(_ view: AVRoutePickerView, context: Context) {}
}
