import Domain
import SwiftUI

struct OpenAuthor {
    let open: (String) -> Void
}

struct OpenSocial {
    let open: (SocialRoute) -> Void
}

extension EnvironmentValues {
    @Entry var socialModel: SocialModel?
    @Entry var openAuthor: OpenAuthor?
    @Entry var openSocial: OpenSocial?
}

struct SocialHome: View {
    let destination: TopLevelDestination
    let model: SocialModel

    @ViewBuilder var body: some View {
        switch destination {
        case .search:
            SearchScreen(model: model).navigationTitle(destination.title)
        case .profile:
            ProfileScreen(model: model, id: model.account.accountID)
        case .directMessages:
            MessagesScreen(model: model).navigationTitle(destination.title)
        case .bookmarks:
            SocialList(model: model, feed: .bookmarks) { EmptyView() }.navigationTitle(destination.title)
        case .favourites:
            SocialList(model: model, feed: .favourites) { EmptyView() }.navigationTitle(destination.title)
        case .lists:
            CommunityScreen(model: model, page: .lists).navigationTitle(destination.title)
        case .announcements:
            CommunityScreen(model: model, page: .announcements).navigationTitle(destination.title)
        default:
            EmptyView()
        }
    }
}

struct SocialDetail: View {
    let route: SocialRoute
    let model: SocialModel
    let session: ReaderSession

    var body: some View {
        switch route {
        case .accountSettings:
            if let tools = (session.accountManager as? any AccountToolAccess)?.tools(for: model.account) {
                AccountSettingsScreen(account: model.account, tools: tools, model: model)
                    .id(model.account.context)
            } else {
                ContentUnavailableView("Account Settings Unavailable", systemImage: "person.crop.circle")
            }
        case .profile(let id):
            ProfileScreen(model: model, id: id)
        case .following(let id):
            SocialList(model: model, feed: .following(id)) { EmptyView() }.navigationTitle("Following")
        case .followers(let id):
            SocialList(model: model, feed: .followers(id)) { EmptyView() }.navigationTitle("Followers")
        case .hashtag(let name):
            SocialList(model: model, feed: .hashtag(name)) { FollowTagButton(model: model, name: name) }
                .navigationTitle("#" + name)
        case .community(let page):
            CommunityScreen(model: model, page: page)
        case .voice(let id):
            VoiceRoomScreen(session: session, account: model.account, id: id)
        case .event(let id):
            EventDetailScreen(session: session, account: model.account, id: id)
        case .thread(let id):
            SocialThread(session: session, model: model, id: id)
        case .conversation(let id):
            MessageThread(session: session, model: model, id: id)
        case .tab:
            EmptyView()
        }
    }
}

private struct SocialThread: View {
    let session: ReaderSession
    let model: SocialModel
    let id: String
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openSocial) private var openSocial
    @State private var position: ReadingPosition?

    var body: some View {
        if let thread = session.threadModel(of: id, in: model.account.context) {
            ThreadScreen(
                model: thread, open: { openSocial?.open(.thread($0)) }, back: { dismiss() },
                savedPosition: position, savePosition: { position = $0 })
        } else {
            ContentUnavailableView("Post Unavailable", systemImage: "eye.slash")
        }
    }
}

private struct MessageThread: View {
    let session: ReaderSession
    let model: SocialModel
    let id: String
    @State private var postID: String?
    @State private var error: String?

    var body: some View {
        Group {
            if let postID {
                SocialThread(session: session, model: model, id: postID)
            } else if let error {
                SocialFailure(message: error) { Task { await load() } }
            } else {
                ProgressView("Opening Conversation…")
            }
        }
        .task { if postID == nil { await load() } }
    }

    private func load() async {
        error = nil
        do {
            let conversation = try await model.markRead(id)
            postID = conversation.latest.post.id
            model.reload()
        } catch {
            if !Task.isCancelled { self.error = socialError(error) }
        }
    }
}

private struct SearchScreen: View {
    let model: SocialModel
    private enum Scope: Hashable { case accounts, tags, posts }
    @State private var text = ""
    @State private var query = ""
    @State private var scope = Scope.accounts
    @State private var searchablePosts = false
    @State private var error: String?

    private var feed: SocialFeed? {
        let value = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !value.isEmpty else { return nil }
        switch scope {
        case .accounts:
            let name = value.hasPrefix("@") ? String(value.dropFirst()) : value
            return name.isEmpty ? nil : .accounts(name)
        case .tags:
            let tag = value.hasPrefix("#") ? String(value.dropFirst()) : value
            return tag.isEmpty ? nil : .tags(tag)
        case .posts:
            return searchablePosts ? .posts(value) : nil
        }
    }

    var body: some View {
        VStack(spacing: 0) {
            Picker("Search In", selection: $scope) {
                Text("Accounts").tag(Scope.accounts)
                Text("Hashtags").tag(Scope.tags)
                if searchablePosts { Text("Posts").tag(Scope.posts) }
            }
            .pickerStyle(.segmented)
            .padding()
            if let error {
                SocialFailure(message: error) { Task { await checkAvailability() } }
            }
            if let feed {
                SocialList(model: model, feed: feed) { EmptyView() }.id(feed)
            } else if scope == .accounts && text.isEmpty && model.account.postingDefaults?.singleUser != true {
                AccountSuggestions(model: model)
            } else {
                ContentUnavailableView("Enter a Search", systemImage: "magnifyingglass")
            }
        }
        .toolbar {
            NavigationLink(value: SocialRoute.community(.tags)) {
                Label("Followed Hashtags", systemImage: "number")
            }
        }
        .searchable(text: $text)
        .onSubmit(of: .search) {
            if text.hasPrefix("#") { scope = .tags }
            if text.hasPrefix("@") { scope = .accounts }
            query = text
        }
        .onChange(of: text) { _, value in if value.isEmpty { query = "" } }
        .task(id: text) {
            let input = text.trimmingCharacters(in: .whitespacesAndNewlines)
            let name = input.hasPrefix("@") ? String(input.dropFirst()) : input
            guard !name.isEmpty else { return }
            // A remote resolution can reach another server. Wait for an explicit submission.
            if name.contains("@") || name.contains("://") {
                if query != text { query = "" }
                return
            }
            do { try await Task.sleep(for: .milliseconds(320)) } catch { return }
            if input.hasPrefix("#") { scope = .tags }
            if input.hasPrefix("@") { scope = .accounts }
            query = text
        }
        .task { await checkAvailability() }
    }

    private func checkAvailability() async {
        error = nil
        do {
            searchablePosts = try await model.client.canSearchPosts()
            if !searchablePosts && scope == .posts { scope = .accounts }
        } catch {
            if !Task.isCancelled { self.error = String(localized: "Could not check post search availability.") }
        }
    }
}

private struct MessagesScreen: View {
    let model: SocialModel
    @Environment(\.posting) private var posting

    var body: some View {
        SocialList(model: model, feed: .conversations) { EmptyView() }
            .toolbar {
                if let posting {
                    Button("New Message", systemImage: "square.and.pencil") { posting.open(nil, true) }
                }
            }
            .safeAreaInset(edge: .top, spacing: 0) {
                if let posting {
                    OutboxRows(
                        context: model.account.context, threadID: nil, outbox: posting.outbox, messagesOnly: true
                    ) {
                        model.reload()
                    }
                }
            }
    }
}

/// The same page loader powers feeds, account lists, search results and message summaries.
struct SocialList<Header: View>: View {
    let model: SocialModel
    let feed: SocialFeed
    @ViewBuilder let header: () -> Header
    @State private var results = SocialResults()
    @State private var failure: String?
    @State private var updating = false
    @State private var savedPosition: ReadingPosition?

    var body: some View {
        Group {
            if feed.displaysPosts {
                posts
            } else {
                List {
                    header()
                    ForEach(results.entries) { entry in row(entry) }
                    footer
                }
                .listStyle(.plain)
                .scrollOnTabReselection(to: results.entries.first?.id)
            }
        }
        .task(id: model.revision) { await results.follow(feed, using: model, restoring: savedPosition) }
        .task(id: feed) {
            guard case .list = feed, let feeds = model.feeds else { return }
            for await _ in await feeds.refreshes(for: .reconnect) {
                await results.load(feed, using: model)
            }
        }
        .refreshable { await results.load(feed, using: model) }
        .alert(
            "Could Not Update Conversation",
            isPresented: Binding(get: { failure != nil }, set: { if !$0 { failure = nil } })
        ) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(verbatim: failure ?? "")
        }
    }

    private var posts: some View {
        PostList(ids: results.entries.map(\.id), saved: savedPosition, save: { savedPosition = $0 }) {
            geometry, remember in
            if Header.self != EmptyView.self {
                VStack(alignment: .leading, spacing: 12) {
                    header()
                }
                .modifier(FeedWidth())
                .padding(.vertical, 12)
                Divider()
            }
            ForEach(results.entries) { entry in
                if case .post(let item) = entry {
                    SocialPost(item: item, pinned: results.pinnedIDs.contains(item.id), remember: remember)
                        .measuredPost(item.id, in: geometry)
                }
            }
            footer.frame(maxWidth: .infinity).padding()
        }
        .navigationBarTitleDisplayMode(.inline)
    }

    @ViewBuilder private var footer: some View {
        if let error = results.error {
            SocialFailure(message: error) {
                Task { await results.load(feed, using: model, more: results.retryMore) }
            }
        } else if results.loading {
            ProgressView().frame(maxWidth: .infinity)
        } else if results.cursor != nil {
            Button("Load More") { Task { await results.load(feed, using: model, more: true) } }
        } else if results.entries.isEmpty {
            Text(emptyMessage).foregroundStyle(.secondary)
        }
    }

    private var emptyMessage: LocalizedStringKey {
        switch feed {
        case .bookmarks: "No bookmarks yet."
        case .favourites: "No favourites yet."
        case .conversations: "No messages yet."
        case .accountPosts, .hashtag: "No posts to show."
        case .followers, .following: "No accounts to show."
        default: "No results."
        }
    }

    @ViewBuilder private func row(_ entry: SocialEntry) -> some View {
        switch entry {
        case .account(let account):
            VStack(alignment: .leading) {
                SocialAccountRow(model: model, feed: feed, account: account)
                if let mute = results.mutes[account.id] {
                    if mute.hideNotifications { Label("Notifications silenced", systemImage: "bell.slash") }
                    if let end = mute.expiresAt { LabeledContent("Until") { Text(end, format: .dateTime) } }
                }
            }
        case .tag(let name, let count):
            NavigationLink(value: SocialRoute.hashtag(name)) {
                VStack(alignment: .leading) {
                    Text(verbatim: "#" + name).font(.headline)
                    Text("\(count) posts").font(.subheadline).foregroundStyle(.secondary)
                }
            }
        case .post(let item):
            SocialPost(item: item, pinned: results.pinnedIDs.contains(item.id), remember: { _ in })
        case .conversation(let conversation):
            NavigationLink(value: SocialRoute.conversation(conversation.id)) {
                ConversationSummary(conversation: conversation)
            }
            .swipeActions {
                Button("Hide", systemImage: "eye.slash", role: .destructive) { change(conversation, hide: true) }
                if conversation.unread {
                    Button("Mark Read", systemImage: "envelope.open") { change(conversation, hide: false) }
                }
            }
            .disabled(updating)
        }
    }

    private func change(_ conversation: Conversation, hide: Bool) {
        guard !updating else { return }
        updating = true
        Task {
            defer { updating = false }
            do {
                if hide {
                    try await model.hide(conversation.id)
                    results.remove(conversation.id)
                } else {
                    _ = try await model.markRead(conversation.id)
                }
                model.reload()
            } catch { failure = socialError(error) }
        }
    }
}

struct SocialFailure: View {
    let message: String
    let retry: () -> Void

    var body: some View {
        VStack(alignment: .leading) {
            Text(verbatim: message).foregroundStyle(.secondary)
            Button("Try Again", action: retry).buttonStyle(.bordered)
        }
        .padding(.vertical)
    }
}

struct AccountLabel: View {
    let account: Account
    @ScaledMetric(relativeTo: .body) private var size: CGFloat = 44

    var body: some View {
        HStack {
            Avatar(url: account.avatar).frame(width: size, height: size)
            VStack(alignment: .leading, spacing: 4) {
                RunsText(runs: account.displayName, textStyle: .headline)
                if let handle = account.handle {
                    HandleText(address: handle).foregroundStyle(.secondary)
                }
            }
        }
    }
}

private struct SocialPost: View {
    let item: TimelineItem
    let pinned: Bool
    let remember: (String) -> Void
    @State private var contentOpen = false
    @State private var mediaShown = false
    @Environment(\.openSocial) private var openSocial

    var body: some View {
        FeedPostRow(
            item: item, pinned: pinned, contentOpen: contentOpen, mediaShown: mediaShown,
            toggleContent: { contentOpen.toggle() }, toggleMedia: { mediaShown.toggle() },
            remember: remember, open: { openSocial?.open(.thread($0)) }
        )
    }
}

private struct ConversationSummary: View {
    let conversation: Conversation

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            if conversation.unread { Label("Unread", systemImage: "circle.fill").font(.caption).foregroundStyle(.tint) }
            ForEach(conversation.accounts) { account in
                RunsText(runs: account.displayName, textStyle: .headline)
            }
            if conversation.accounts.isEmpty {
                RunsText(runs: conversation.latest.author.displayName, textStyle: .headline)
            }
            if let warning = conversation.latest.post.displayedWarning {
                RunsText(runs: warning, textStyle: .subheadline)
            } else {
                PostContentView(blocks: conversation.latest.post.content).lineLimit(2)
            }
            Text(conversation.latest.post.createdAt, style: .relative).font(.caption).foregroundStyle(.secondary)
        }
    }
}
