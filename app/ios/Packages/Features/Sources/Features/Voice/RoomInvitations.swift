import Domain
import SwiftUI

struct RoomInvitations: View {
    let model: VoiceModel
    let session: ReaderSession
    @State private var search = PeopleSearch()
    @State private var asSpeaker = false
    @State private var revoking: RoomInvitation?
    @Environment(\.dismiss) private var dismiss

    private var client: (any SocialService)? { session.social(in: model.account.context)?.client }

    var body: some View {
        NavigationStack {
            List {
                if let failure = model.failure { Text(verbatim: failure).foregroundStyle(.red) }
                Picker("Invite As", selection: $asSpeaker) {
                    Text("Listener").tag(false)
                    Text("Speaker").tag(true)
                }
                .pickerStyle(.segmented)
                .listRowSeparator(.hidden)
                if search.request.text.isEmpty { invited } else { found }
            }
            .listStyle(.plain)
            .navigationTitle("Invitations")
            .navigationBarTitleDisplayMode(.inline)
            .searchable(text: $search.text, prompt: "Search local accounts")
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } }
            }
            .task { await model.loadInvites() }
            .task(id: search.request) {
                await search.run { term in
                    guard let client else { throw TimelineLoadError.unreachable }
                    // Only people of this server can join its rooms.
                    return try await client.page(.accounts(term), cursor: nil).entries.compactMap { entry in
                        guard case .account(let account) = entry, !account.isRemote,
                            account.id != model.account.accountID
                        else { return nil }
                        return account
                    }
                }
            }
            .confirmationDialog(
                "Revoke this invitation?",
                isPresented: Binding(get: { revoking != nil }, set: { if !$0 { revoking = nil } }),
                titleVisibility: .visible, presenting: revoking
            ) { invitation in
                Button("Revoke Invitation", role: .destructive) { model.perform(.uninvite(invitation.id)) }
            } message: { invitation in
                Text("\(invitation.account.handle ?? "") cannot be invited to this room again.")
            }
        }
    }

    private var found: some View {
        PeopleSearchResults(search: search) { account in
            HStack {
                AccountLabel(account: account)
                Spacer()
                if model.invites.items.contains(where: { $0.id == account.id }) {
                    Text("Invited").foregroundStyle(.secondary)
                } else if model.room?.people.contains(where: { $0.id == account.id }) == true {
                    Text("In the Room").foregroundStyle(.secondary)
                } else {
                    Button("Invite") { model.perform(.invite(account.id, speaker: asSpeaker)) }
                        .buttonStyle(.bordered)
                        .disabled(model.busy)
                }
            }
        }
    }

    private var invited: some View {
        Section("Invited") {
            ForEach(model.invites.items) { invitation in
                HStack {
                    AccountLabel(account: invitation.account)
                    Spacer()
                    Text(invitation.speaker ? "Speaker" : "Listener").foregroundStyle(.secondary)
                }
                .swipeActions(allowsFullSwipe: false) {
                    Button("Revoke") { revoking = invitation }.tint(.red)
                }
                .contextMenu {
                    Button("Revoke Invitation", systemImage: "xmark", role: .destructive) { revoking = invitation }
                }
            }
            PageFooter(rows: model.invites, empty: "Nobody is invited yet. Search for a name to invite someone.") {
                more in
                await model.loadInvites(more: more)
            }
        }
    }
}
