import Domain
import SwiftUI

struct ProfileScreen: View {
    let model: SocialModel
    let id: String
    @State private var profile: AccountProfile?
    @State private var editing = false
    @State private var choosingMute = false
    @State private var mutedHost: String?
    @State private var reporting = false
    @State private var blocking = false
    @State private var removingFollower = false
    @State private var unfollowing = false
    @State private var lists = false
    @State private var showingNote = false
    @State private var scope = ProfileScope.posts
    @State private var events = [EventInfo]()
    @State private var featuredTags: [ProfileTag] = []
    @State private var updating = false
    @State private var error: String?

    @ScaledMetric(relativeTo: .body) private var linkTarget: CGFloat = 44

    private var own: Bool { id == model.account.accountID }
    private var relationship: Relationship? { model.relationships[id] }
    private var title: String {
        if own { return model.account.address }
        return profile?.account.handle ?? profile?.account.displayName.plainText ?? ""
    }

    var body: some View {
        SocialList(model: model, feed: .accountPosts(id, scope)) {
            if let profile {
                VStack(alignment: .leading, spacing: 12) {
                    if let header = profile.details.header {
                        Color.clear.aspectRatio(3, contentMode: .fit)
                            .overlay {
                                MotionImage(url: header, pixels: 1200) {
                                    Color.secondary.opacity(0.1)
                                }
                            }
                            .clipped()
                            .accessibilityHidden(true)
                    }
                    AccountLabel(account: profile.account)
                    if profile.account.remoteProfile {
                        Text("This server may have only some of this account’s posts.").font(.caption)
                        if let url = profile.account.url { Link("View Original Profile", destination: url) }
                    }
                    metadata(profile)
                    if own {
                        Button("Edit Profile") { editing = true }.disabled(profile.editor == nil)
                    } else if let relationship {
                        controls(relationship)
                    }
                }
                .buttonStyle(.bordered)
                connections(profile)
                if let moved = profile.details.moved {
                    NavigationLink(value: SocialRoute.profile(moved.id)) {
                        VStack(alignment: .leading) {
                            Text("Moved to")
                            AccountLabel(account: moved)
                        }
                    }
                }
                if let room = profile.details.room {
                    NavigationLink(value: SocialRoute.voice(room.id)) {
                        let role = room.role == "host" ? String(localized: "Host") : String(localized: "Speaker")
                        Label("Live · \(role) · \(room.name) (\(room.participants))", systemImage: "waveform")
                    }
                }
                if !events.isEmpty {
                    Text("Upcoming events").font(.headline)
                    ForEach(events) { event in
                        NavigationLink(value: SocialRoute.event(event.id)) {
                            VStack(alignment: .leading) {
                                Text(verbatim: event.settings.title)
                                EventDates(dates: event.dates, zone: event.settings.zone, state: event.state)
                            }
                        }
                    }
                }
                if !featuredTags.isEmpty {
                    DisclosureGroup("Featured Hashtags") {
                        ForEach(featuredTags) { tag in
                            Button {
                                scope = .tagged(tag.name)
                            } label: {
                                VStack(alignment: .leading) {
                                    Text("#\(tag.name) · \(tag.count) posts")
                                    if let last = tag.lastUsed {
                                        Text("Last used \(last, format: .dateTime.year().month().day())").font(.caption)
                                    }
                                }
                            }
                            NavigationLink("All posts tagged #\(tag.name)", value: SocialRoute.hashtag(tag.name))
                        }
                    }
                }
            } else if error == nil {
                ProgressView()
            }
            if let error {
                SocialFailure(message: error) { Task { await load() } }
            }
            if own {
                ForEach(model.pending.filter(\.failed)) { item in
                    PendingActionRow(model: model, item: item)
                }
            }
            scopes
        }
        .navigationTitle(Text(verbatim: title))
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItemGroup(placement: .topBarTrailing) {
                if own {
                    NavigationLink(value: SocialRoute.accountSettings) {
                        Label("Account Settings", systemImage: "gearshape")
                    }
                }
                if let url = profile?.account.url { ShareLink(item: url) }
            }
        }
        .task(id: id) {
            async let stored: Void = observe()
            await load()
            await stored
        }
        .onChange(of: model.pending(.follow(id, enabled: true))?.id) { _, waiting in
            // The counts and what the profile shows depend on the follow the server just accepted.
            if waiting == nil { Task { await load() } }
        }
        .sheet(isPresented: $choosingMute) {
            AccountMuteSheet(handle: title, apply: change)
        }
        .modifier(MuteServerConfirmation(model: model, host: $mutedHost))
        .confirmationDialog("Block this account?", isPresented: $blocking) {
            Button("Block", role: .destructive) { change(.block) }
        }
        .confirmationDialog("Remove this follower?", isPresented: $removingFollower) {
            Button("Remove Follower", role: .destructive) { change(.removeFollower) }
        }
        .confirmationDialog("Unfollow this account?", isPresented: $unfollowing) {
            Button("Unfollow", role: .destructive) { change(.unfollow) }
        }
        .sheet(isPresented: $lists) { NavigationStack { ProfileMemberships(model: model, id: id) } }
        .sheet(isPresented: $showingNote) {
            if let relationship {
                PrivateNoteEditor(note: relationship.note) { try await model.change($0, of: id) }
            }
        }
        .sheet(isPresented: $editing) {
            if let profile, let editor = profile.editor {
                EditProfile(model: model, profile: profile, original: editor) { edited in
                    self.profile = edited
                    Task { await keep(edited) }
                }
            }
        }
        .sheet(isPresented: $reporting) {
            if let profile { ReportScreen(model: model, target: .person(profile.account)) }
        }
    }

    /// Scrolls sideways when the segments are wider than the screen.
    private var scopes: some View {
        ScrollView(.horizontal) {
            Picker("Show", selection: $scope) {
                Text("Posts").tag(ProfileScope.posts)
                Text("Replies").tag(ProfileScope.replies)
                Text("Media").tag(ProfileScope.media)
                Text("Links").tag(ProfileScope.links)
                Text("Articles").tag(ProfileScope.articles)
                if case .tagged(let name) = scope { Text(verbatim: "#" + name).tag(scope) }
            }
            .pickerStyle(.segmented)
            .fixedSize()
        }
        .scrollIndicators(.hidden)
        .scrollBounceBehavior(.basedOnSize, axes: .horizontal)
    }

    private func connections(_ profile: AccountProfile) -> some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 16) { connectionLinks(profile) }.fixedSize(horizontal: true, vertical: false)
            VStack(alignment: .leading, spacing: 0) { connectionLinks(profile) }
        }
        .font(.subheadline)
    }

    @ViewBuilder private func connectionLinks(_ profile: AccountProfile) -> some View {
        NavigationLink(value: SocialRoute.followers(id)) {
            HStack(spacing: 4) {
                if let count = profile.followers { Text(count, format: .number).bold() }
                Text("Followers")
            }.frame(minHeight: 44)
        }
        NavigationLink(value: SocialRoute.following(id)) {
            HStack(spacing: 4) {
                if let count = profile.following { Text(count, format: .number).bold() }
                Text("Following")
            }.frame(minHeight: 44)
        }
        if own {
            NavigationLink(value: SocialRoute.community(.tags)) {
                Label("Followed Hashtags", systemImage: "number")
                    .labelStyle(.iconOnly).frame(minWidth: linkTarget, minHeight: linkTarget)
            }
        }
    }

    /// The stored profile shows at once. Its editable source comes only from the server.
    private func observe() async {
        guard let feeds = model.feeds else { return }
        do {
            for try await records in feeds.records(.profile, id: id, as: AccountProfile.self) {
                guard !Task.isCancelled else { return }
                if var stored = records.first?.value {
                    stored.editor = profile?.editor
                    profile = stored
                }
            }
        } catch {}
    }

    private func keep(_ profile: AccountProfile) async {
        try? await model.feeds?.save([SocialRecord(id: id, value: profile)], as: .profile, replacing: false)
    }

    /// Reads the parts side by side. The events and the hashtags are optional and stay as they were when they fail.
    private func load() async {
        error = nil
        let client = model.client
        let id = id
        async let known: Void = loadRelationship()
        async let upcoming = try? client.organizedEvents(id)
        async let tags = try? client.featuredTags(id)
        do {
            let loaded = try await client.profile(own ? nil : id)
            if !Task.isCancelled {
                profile = loaded
                await keep(loaded)
            }
        } catch {
            if !Task.isCancelled { self.error = socialError(error) }
        }
        await known
        let (newEvents, newTags) = await (upcoming, tags)
        guard !Task.isCancelled else { return }
        if let details = profile?.details, details.unavailable || details.moved != nil {
            events = []
        } else if let newEvents {
            events = newEvents
        }
        if let newTags { featuredTags = newTags }
    }

    private func loadRelationship() async {
        guard !own else { return }
        do { try await model.loadRelationships([id]) } catch {
            if !Task.isCancelled { self.error = socialError(error) }
        }
    }

    @ViewBuilder private func metadata(_ profile: AccountProfile) -> some View {
        let details = profile.details
        if details.unavailable { Text("Account unavailable") }
        if profile.locked { Label("Locked", systemImage: "lock") }
        if details.bot { Label("Automated account", systemImage: "gearshape") }
        if !details.badges.isEmpty {
            Text(verbatim: details.badges.joined(separator: " · ")).font(.subheadline.bold())
        }
        if let joined = details.joined {
            Text("Joined \(joined, format: .dateTime.year().month().day())").font(.subheadline)
        }
        if let posts = details.posts, let requests = details.requests {
            Text("\(posts) posts · \(requests) follow requests").font(.subheadline)
        }
        if !profile.bio.isEmpty { PostContentView(blocks: profile.bio) }
        ForEach(details.fields.indices, id: \.self) { index in
            VStack(alignment: .leading) {
                Text(verbatim: details.fields[index].name).font(.subheadline.bold())
                PostContentView(blocks: details.fields[index].value)
            }
        }
    }

    @ViewBuilder private func controls(_ relationship: Relationship) -> some View {
        let pending = model.pending(.follow(id, enabled: true))
        let following = pending?.enabled ?? (relationship.following || relationship.requested)
        let restricted = profile?.account.remoteProfile == true && model.account.remoteFollowing == false
        if restricted && !following { Text("This server does not allow following remote accounts.").font(.caption) }
        if relationship.followsYou { Text("Follows you").font(.caption).foregroundStyle(.secondary) }
        if relationship.requested { Text("Follow request pending").font(.caption) }
        HStack {
            if (following || !restricted) && !relationship.blocking && profile?.details.unavailable == false
                && profile?.details.moved == nil
            {
                Button {
                    if relationship.following { unfollowing = true } else { change(following ? .unfollow : .follow) }
                } label: {
                    if following {
                        if relationship.requested || (pending != nil && profile?.locked == true) {
                            Text("Cancel Request")
                        } else {
                            Text("Unfollow")
                        }
                    } else if profile?.locked == true {
                        Text("Request to Follow")
                    } else if relationship.followsYou {
                        Text("Follow Back")
                    } else {
                        Text("Follow")
                    }
                }
                .disabled(pending != nil)
            }
            Menu {
                Button("Private Note", systemImage: "note.text") { showingNote = true }
                if relationship.following {
                    Button("Manage Lists", systemImage: "list.bullet") { lists = true }.disabled(pending != nil)
                    Button {
                        updating = true
                        Task {
                            defer { updating = false }
                            do {
                                try await model.showBoosts(!relationship.showBoosts, by: id)
                            } catch { self.error = socialError(error) }
                        }
                    } label: {
                        if relationship.showBoosts { Text("Hide Boosts") } else { Text("Show Boosts") }
                    }.disabled(pending != nil)
                }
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
                    Button("Mute", systemImage: "speaker.slash") { choosingMute = true }
                }
                if let profile {
                    MuteServerButton(model: model, account: profile.account, host: $mutedHost)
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
                default: try await model.change(action, of: id)
                }
            } catch { self.error = socialError(error) }
        }
    }
}
