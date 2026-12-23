import Domain
import SwiftUI

/// The call that goes on while another screen shows: its room, its microphone, and the ways back, to silence and out.
struct CallBar: View {
    let call: VoiceModel
    let open: () -> Void
    @State private var asking = false
    @Environment(\.verticalSizeClass) private var verticalSizeClass
    @ScaledMetric(relativeTo: .body) private var target: CGFloat = 44

    /// Whether the window needs the bar: its call is not the voice screen that it shows already.
    static func isNeeded(
        for call: ReaderContext?, room: String? = nil, in shown: ReaderContext?, at selection: RootSelection,
        over screen: SocialRoute? = nil
    ) -> Bool {
        guard let call else { return false }
        if shown == call, let room, screen == .voice(room) { return false }
        return selection != .destination(.voice) || shown != call
    }

    private var room: String { (call.room ?? call.join?.room)?.options.name ?? "" }
    private var status: LocalizedStringKey { call.reconnecting ? "Reconnecting…" : "Return to Voice Chat" }

    var body: some View {
        HStack(spacing: 0) {
            Button(action: open) {
                names
                    .frame(maxWidth: .infinity, minHeight: target, alignment: .leading)
                    .contentShape(Rectangle())
            }
            .accessibilityLabel(Text(status))
            .accessibilityValue(Text(verbatim: room))
            microphone
            Button("Leave", systemImage: "phone.down.fill", role: .destructive) {
                if call.hostsOthers { asking = true } else { call.leave() }
            }
            .foregroundStyle(.red)
            .frame(minWidth: target, minHeight: target)
            .contentShape(Rectangle())
            .hostLeavePrompt(isPresented: $asking, call: call)
        }
        .labelStyle(.iconOnly)
        .buttonStyle(.plain)
        .padding(.horizontal)
        .padding(.vertical, verticalSizeClass == .compact ? 0 : 4)
        // Like the bars of the system, it stops growing where it would take the screen, and a long press enlarges it.
        .dynamicTypeSize(...DynamicTypeSize.accessibility1)
        .accessibilityShowsLargeContentViewer()
        // The background reaches under the status bar.
        .background(.bar)
        .overlay(alignment: .bottom) { Divider() }
    }

    @ViewBuilder private var names: some View {
        let layout =
            verticalSizeClass == .compact
            ? AnyLayout(HStackLayout(spacing: 8)) : AnyLayout(VStackLayout(alignment: .leading, spacing: 0))
        HStack(spacing: 8) {
            Image(systemName: "phone.fill").foregroundStyle(.green)
            layout {
                if !room.isEmpty { EmojiText(room).font(.subheadline.bold()) }
                Text(status).font(.footnote).foregroundStyle(.secondary)
            }
            .lineLimit(1)
        }
    }

    @ViewBuilder private var microphone: some View {
        Group {
            if call.mic {
                Button("microphone.mute", systemImage: "mic.fill") { call.microphone(false) }.foregroundStyle(.green)
            } else {
                Image(systemName: "mic.slash.fill").foregroundStyle(.secondary).accessibilityLabel("Microphone off")
            }
        }
        .frame(minWidth: target, minHeight: target)
        .contentShape(Rectangle())
    }
}

extension View {
    /// Asks a host who would leave others behind: the room needs a host, so it is handed over first or it ends.
    func hostLeavePrompt(isPresented: Binding<Bool>, call: VoiceModel) -> some View {
        confirmationDialog("You are the host", isPresented: isPresented, titleVisibility: .visible) {
            Button("End Room for Everyone", role: .destructive) { call.perform(.end) }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("To leave without ending the room, open a participant and choose Transfer and Leave.")
        }
    }
}
