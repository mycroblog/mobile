import Domain
import SwiftUI

struct ProfileScreen: View {
    let model: SocialModel
    let id: String
    @State private var profile: AccountProfile?
    @State private var relationship: Relationship?
    @State private var editing = false
    @State private var reporting = false
    @State private var blocking = false
    @State private var removingFollower = false
    @State private var showingNote = false
    @State private var featuredTags: [String] = []
    @State private var updating = false
    @State private var error: String?

    private var own: Bool { id == model.account.accountID }

    var body: some View {
        SocialList(model: model, feed: .accountPosts(id)) {
            if own {
                NavigationLink(value: SocialRoute.community(.overview)) {
                    Label("Lists, Requests and Filters", systemImage: "person.2")
                }
                ForEach(model.pending.filter(\.failed)) { item in
                    PendingActionRow(model: model, item: item)
                }
            }
            if let profile {
                VStack(alignment: .leading, spacing: 12) {
                    AccountLabel(account: profile.account)
                    if profile.locked { Label("Locked", systemImage: "lock") }
                    if !profile.bio.isEmpty { PostContentView(blocks: profile.bio) }
                    if own {
                        Button("Edit Profile") { editing = true }
                    } else if let relationship {
                        controls(relationship)
                    }
                }
                .buttonStyle(.bordered)
                .padding(.vertical)
                if !featuredTags.isEmpty {
                    DisclosureGroup("Featured Hashtags") {
                        ForEach(featuredTags, id: \.self) { name in
                            NavigationLink(value: SocialRoute.hashtag(name)) { Text(verbatim: "#" + name) }
                        }
                    }
                }
                NavigationLink(value: SocialRoute.followers(id)) {
                    LabeledContent("Followers") {
                        if let count = profile.followers { Text(count, format: .number) }
                    }
                }
                NavigationLink(value: SocialRoute.following(id)) {
                    LabeledContent("Following") {
                        if let count = profile.following { Text(count, format: .number) }
                    }
                }
            } else if error == nil {
                ProgressView()
            }
            if let error {
                SocialFailure(message: error) { Task { await load() } }
            }
        }
        .task(id: model.revision) { await load() }
        .confirmationDialog("Block this account?", isPresented: $blocking) {
            Button("Block", role: .destructive) { change(.block) }
        }
        .confirmationDialog("Remove this follower?", isPresented: $removingFollower) {
            Button("Remove Follower", role: .destructive) { change(.removeFollower) }
        }
        .sheet(isPresented: $showingNote) {
            if let relationship { PrivateNoteEditor(note: relationship.note, save: change) }
        }
        .sheet(isPresented: $editing) {
            if let profile { EditProfile(model: model, profile: profile) { self.profile = $0 } }
        }
        .sheet(isPresented: $reporting) { ReportScreen(model: model, account: id, post: nil) }
    }

    private func load() async {
        error = nil
        do {
            let loaded = try await model.client.profile(own ? nil : id)
            guard !Task.isCancelled else { return }
            profile = loaded
            if !own {
                let value = try await model.client.relationship(id)
                if !Task.isCancelled { relationship = value }
            }
            let tags = try await model.client.featuredTags(id)
            if !Task.isCancelled { featuredTags = tags }
        } catch {
            if !Task.isCancelled { self.error = socialError(error) }
        }
    }

    @ViewBuilder private func controls(_ relationship: Relationship) -> some View {
        let pending = model.pending(.follow(id, enabled: true))
        let following = pending?.enabled ?? (relationship.following || relationship.requested)
        if relationship.followsYou { Text("Follows you").font(.caption).foregroundStyle(.secondary) }
        HStack {
            if !relationship.blocking {
                Button {
                    change(following ? .unfollow : .follow)
                } label: {
                    if following {
                        if relationship.requested || (pending != nil && profile?.locked == true) {
                            Text("Cancel Request")
                        } else {
                            Text("Unfollow")
                        }
                    } else {
                        Text("Follow")
                    }
                }
                .disabled(pending != nil)
            }
            Menu {
                Button("Private Note", systemImage: "note.text") { showingNote = true }
                if relationship.subscribed {
                    Button("Stop Post Notifications", systemImage: "bell.slash") { change(.unsubscribe) }
                } else if !relationship.blocking {
                    Button("Notify Me of New Posts", systemImage: "bell") { change(.subscribe) }
                }
                if relationship.followsYou {
                    Button("Remove Follower", systemImage: "person.badge.minus", role: .destructive) {
                        removingFollower = true
                    }
                }
                if relationship.muting {
                    Button("Unmute", systemImage: "speaker.wave.2") { change(.unmute) }
                } else {
                    Button("Mute", systemImage: "speaker.slash") { change(.mute) }
                }
                if relationship.blocking {
                    Button("Unblock", systemImage: "person.crop.circle.badge.checkmark") { change(.unblock) }
                } else {
                    Button("Block", systemImage: "nosign", role: .destructive) { blocking = true }
                        .disabled(pending != nil)
                }
                Button("Report", systemImage: "flag") { reporting = true }
            } label: {
                Label("More", systemImage: "ellipsis.circle")
            }
            if updating { ProgressView() }
        }
        .disabled(updating)
        if let pending { PendingActionRow(model: model, item: pending) }
    }

    private func change(_ action: RelationshipAction) {
        guard !updating else { return }
        error = nil
        updating = true
        Task {
            defer { updating = false }
            do {
                switch action {
                case .follow: try await model.follow(id, enabled: true)
                case .unfollow: try await model.follow(id, enabled: false)
                default:
                    relationship = try await model.client.changeRelationship(id, action: action)
                    await model.changed(.relationship)
                }
            } catch { self.error = socialError(error) }
        }
    }
}

private struct EditProfile: View {
    let model: SocialModel
    let saved: (AccountProfile) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var name: String
    @State private var bio: String
    @State private var locked: Bool
    @State private var updating = false
    @State private var error: String?

    init(model: SocialModel, profile: AccountProfile, saved: @escaping (AccountProfile) -> Void) {
        self.model = model
        self.saved = saved
        _name = State(initialValue: profile.sourceName)
        _bio = State(initialValue: profile.sourceBio ?? "")
        _locked = State(initialValue: profile.locked)
    }

    var body: some View {
        NavigationStack {
            Form {
                TextField("Display name", text: $name)
                TextField("Bio", text: $bio, axis: .vertical).lineLimit(3...12)
                Toggle("Approve follow requests", isOn: $locked)
                if let error { Text(verbatim: error).foregroundStyle(.red) }
            }
            .disabled(updating)
            .navigationTitle("Edit Profile")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() }.disabled(updating) }
                ToolbarItem(placement: .confirmationAction) { Button("Save", action: save).disabled(updating) }
            }
        }
        .interactiveDismissDisabled(updating)
    }

    private func save() {
        updating = true
        Task {
            defer { updating = false }
            do {
                saved(try await model.client.editProfile(name: name, bio: bio, locked: locked))
                dismiss()
                await model.changed(.profile)
            } catch { self.error = socialError(error) }
        }
    }
}

struct ReportScreen: View {
    let model: SocialModel
    let account: String
    let post: String?
    @Environment(\.dismiss) private var dismiss
    @State private var comment = ""
    @State private var submitting = false
    @State private var error: String?

    var body: some View {
        NavigationStack {
            Form {
                TextField("Describe the problem", text: $comment, axis: .vertical).lineLimit(3...12)
                if let error { Text(verbatim: error).foregroundStyle(.red) }
            }
            .disabled(submitting)
            .navigationTitle(post == nil ? LocalizedStringKey("Report Account") : "Report Post")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() }.disabled(submitting) }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Submit", action: submit)
                        .disabled(submitting || comment.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }
        }
        .interactiveDismissDisabled(submitting)
    }

    private func submit() {
        submitting = true
        Task {
            defer { submitting = false }
            do {
                try await model.client.report(account: account, post: post, comment: comment)
                dismiss()
            } catch { self.error = socialError(error) }
        }
    }
}
