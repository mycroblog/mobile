import Domain
import SwiftUI

/// The people who can speak, with a ring around those who make sound now.
struct SpeakerGrid: View {
    let speakers: [RoomMember]
    let model: VoiceModel
    let open: (RoomMember) -> Void
    @ScaledMetric(relativeTo: .body) private var width: CGFloat = 96

    var body: some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: width), alignment: .top)], spacing: 16) {
            ForEach(speakers) { member in
                Button {
                    open(member)
                } label: {
                    SpeakerTile(member: member, model: model)
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("speaker-\(member.id)")
            }
        }
        .padding(.vertical, 8)
    }
}

private struct SpeakerTile: View {
    let member: RoomMember
    let model: VoiceModel
    @ScaledMetric(relativeTo: .body) private var size: CGFloat = 72

    private var unmuted: Bool {
        member.id == model.account.accountID ? model.mic : model.unmuted.contains(member.id)
    }

    var body: some View {
        VStack(spacing: 4) {
            Avatar(url: member.account.avatar)
                .frame(width: size, height: size)
                .modifier(TalkingRing(talking: model.talking.contains(member.id)))
                .overlay(alignment: .bottomTrailing) {
                    if model.join != nil {
                        Image(systemName: unmuted ? "mic.fill" : "mic.slash.fill")
                            .font(.caption)
                            .padding(5)
                            .background(.regularMaterial, in: Circle())
                            .offset(x: 6, y: 6)
                            .accessibilityLabel(unmuted ? "Microphone on" : "Microphone off")
                    }
                }
                .overlay(alignment: .topTrailing) {
                    ReactionBadge(code: model.reactions[member.id], catalog: model.emoji).offset(x: 12, y: -8)
                }
            RunsText(runs: member.account.displayName, textStyle: .subheadline)
                .lineLimit(2).multilineTextAlignment(.center)
            if member.host || member.cohost {
                Text(member.roleLabel).font(.caption).foregroundStyle(.secondary)
            }
        }
        .frame(maxWidth: .infinity)
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
    }
}

private struct TalkingRing: ViewModifier {
    let talking: Bool

    func body(content: Content) -> some View {
        content.overlay {
            Circle()
                .stroke(.green, lineWidth: 3)
                .padding(-3)
                .opacity(talking ? 1 : 0)
                .animation(.easeOut(duration: 0.2), value: talking)
        }
    }
}

struct ListenerRow: View {
    let member: RoomMember
    let model: VoiceModel

    var body: some View {
        PersonRow(account: member.account) {
            ReactionBadge(code: model.reactions[member.id], catalog: model.emoji)
            if member.cohost { Text(member.roleLabel).font(.caption).foregroundStyle(.secondary) }
            if member.hand {
                Image(systemName: "hand.raised.fill").foregroundStyle(.orange).accessibilityLabel("Hand raised")
            }
        }
        .accessibilityElement(children: .combine)
    }
}

private struct ReactionBadge: View {
    let code: String?
    let catalog: EmojiCatalog

    var body: some View {
        if let code { EmojiGlyph(code: code, catalog: catalog) }
    }
}

/// A Unicode emoji, or the picture of the server's own that the code names.
struct EmojiGlyph: View {
    let code: String
    let catalog: EmojiCatalog

    var body: some View {
        if let emoji = catalog[code] {
            RunsText(runs: [ContentRun(content: .emoji(emoji))], textStyle: .title).lineLimit(1)
        } else {
            EmojiText(code).font(code.hasPrefix(":") ? .footnote : .title).lineLimit(1)
        }
    }
}

/// One participant: the way to the profile, and what a host may do with them.
struct ParticipantSheet: View {
    let model: VoiceModel
    let opened: RoomMember
    @State private var removing = false
    @State private var transfer: Transfer?
    @Environment(\.openSocial) private var openSocial
    @Environment(\.dismiss) private var dismiss

    private enum Transfer: Identifiable {
        case stay, leave
        var id: Self { self }
    }

    private var member: RoomMember { model.room?.people.first { $0.id == opened.id } ?? opened }
    private var present: Bool { model.room?.people.contains { $0.id == opened.id } == true }
    private var me: RoomMember? { model.room?.people.first { $0.id == model.account.accountID } }
    private var manages: Bool {
        model.join != nil && present && !member.host && member.id != me?.id && (me?.host == true || me?.cohost == true)
    }

    var body: some View {
        NavigationStack {
            AlignedList {
                Section {
                    PersonRow(account: member.account)
                    LabeledContent("Role") { Text(member.roleLabel) }
                    if member.hand { Label("Hand raised", systemImage: "hand.raised") }
                    Button("View Profile", systemImage: "person.crop.circle") {
                        dismiss()
                        openSocial?.open(.profile(member.id))
                    }
                }
                if manages {
                    speaking
                    if me?.host == true { hosting }
                    Section {
                        Button("Remove Participant", systemImage: "person.badge.minus", role: .destructive) {
                            removing = true
                        }
                        .confirmationDialog(
                            "Remove participant permanently?", isPresented: $removing, titleVisibility: .visible
                        ) {
                            Button("Remove Participant", role: .destructive) { perform(.remove(member.id)) }
                        } message: {
                            Text("\(member.account.handle ?? "") will no longer be able to see or join this room.")
                        }
                    }
                }
            }
            .disabled(model.busy)
            .navigationTitle("Participant")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } }
            }
        }
        .presentationDetents([.medium, .large])
    }

    private var speaking: some View {
        Section {
            if member.speaker {
                if model.unmuted.contains(member.id) {
                    Button("microphone.mute", systemImage: "mic.slash") { perform(.mute(member.id)) }
                }
                Button("Revoke Speaking", systemImage: "speaker.slash") { perform(.revoke(member.id)) }
            } else {
                Button("Allow Speaking", systemImage: "mic") { perform(.grant(member.id)) }
                if member.hand {
                    Button("Dismiss Hand", systemImage: "hand.raised.slash") { perform(.dismissHand(member.id)) }
                }
            }
        }
    }

    private var hosting: some View {
        Section {
            if member.cohost {
                Button("Remove Co-host", systemImage: "star.slash") { perform(.demote(member.id)) }
            } else {
                Button("Make Co-host", systemImage: "star") { perform(.promote(member.id)) }
            }
            Button("Transfer Host", systemImage: "crown") { transfer = .stay }
            Button("Transfer and Leave", systemImage: "rectangle.portrait.and.arrow.right") { transfer = .leave }
                .confirmationDialog(
                    "Transfer host privileges?",
                    isPresented: Binding(get: { transfer != nil }, set: { if !$0 { transfer = nil } }),
                    titleVisibility: .visible, presenting: transfer
                ) { kind in
                    switch kind {
                    case .stay: Button("Transfer Host") { perform(.handover(member.id)) }
                    case .leave:
                        Button("Transfer and Leave", role: .destructive) {
                            model.leave(handingOverTo: member.id)
                            dismiss()
                        }
                    }
                } message: { _ in
                    Text("\(member.account.handle ?? "") will control the room settings and can end the call.")
                }
        }
    }

    /// A failure shows in the room, under the sheet.
    private func perform(_ command: VoiceCommand) {
        model.perform(command)
        dismiss()
    }
}
