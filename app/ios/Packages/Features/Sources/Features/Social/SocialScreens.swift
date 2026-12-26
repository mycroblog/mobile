import Domain
import SwiftUI

/// Opens a screen of the account. A view gives the same object each time it is made, so that the rows that read it from
/// the environment stay as they are, and the object does what that view does now.
final class OpenSocial {
    fileprivate var action: (SocialRoute) -> Void = { _ in }

    func open(_ route: SocialRoute) { action(route) }
}

extension EnvironmentValues {
    @Entry var socialModel: SocialModel?
    /// Opens a person, a post, an event, a voice room or any other screen; nil without an account.
    @Entry var openSocial: OpenSocial?
    /// Opens the lists of requests and notices from the notifications.
    @Entry var openNotificationRequests: OpenSocial?
}

extension View {
    func opensScreens(
        as key: WritableKeyPath<EnvironmentValues, OpenSocial?> = \.openSocial,
        _ open: ((SocialRoute) -> Void)?
    ) -> some View {
        modifier(OpensScreens(key: key, open: open))
    }
}

private struct OpensScreens: ViewModifier {
    let key: WritableKeyPath<EnvironmentValues, OpenSocial?>
    let open: ((SocialRoute) -> Void)?
    @State private var opener = OpenSocial()

    func body(content: Content) -> some View {
        opener.action = open ?? { _ in }
        return content.environment(key, open == nil ? nil : opener)
    }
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

    var body: some View { content.keepsScreen(route, in: model.account.context) }

    @ViewBuilder private var content: some View {
        switch route {
        case .accountSettings:
            if let tools = (session.accountManager as? any AccountToolAccess)?.tools(for: model.account) {
                AccountSettingsScreen(account: model.account, tools: tools, model: model, session: session)
                    .id(model.account.context)
            } else {
                ContentUnavailableView("Account Settings Unavailable", systemImage: "person.crop.circle")
            }
        case .profile(let id):
            ProfileScreen(model: model, id: id)
        case .following(let id):
            SocialList(model: model, feed: .following(id)) { EmptyView() }.navigationTitle("profile.following")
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
        case .eventPart(let id, let part):
            EventPartScreen(session: session, account: model.account, id: id, part: part)
        case .thread(let id):
            SocialThread(session: session, model: model, id: id)
        case .conversation(let id):
            MessageThread(session: session, model: model, id: id)
        case .tab, .notification:
            // The root shows them, with what it knows of the destination.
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
    @Environment(\.keptScreen) private var kept

    var body: some View {
        if let thread = session.threadModel(of: id, in: model.account.context) {
            ThreadScreen(
                model: thread, open: { openSocial?.open(.thread($0)) }, back: { dismiss() },
                savedPosition: { position ?? kept.place(in: id)?.position },
                savePosition: {
                    position = $0
                    kept.keep($0, in: id)
                })
        } else {
            ContentUnavailableView("Post Unavailable", systemImage: "eye.slash")
        }
    }
}

private struct MessageThread: View {
    let session: ReaderSession
    let model: SocialModel
    let id: String
    @State private var conversation: ConversationModel
    @Environment(\.scenePhase) private var scenePhase

    init(session: ReaderSession, model: SocialModel, id: String) {
        self.session = session
        self.model = model
        self.id = id
        _conversation = State(
            initialValue: ConversationModel(id: id, social: model) { postID, message in
                session.threadModel(of: postID, in: model.account.context)?.takes(message) ?? false
            })
    }

    var body: some View {
        Group {
            if let postID = conversation.postID {
                SocialThread(session: session, model: model, id: postID).id(postID)
            } else if let error = conversation.error {
                FailureView(message: error, retry: conversation.retry)
            } else {
                ProgressView("Opening Conversation…")
            }
        }
        .task(id: scenePhase.isOnScreen) {
            if scenePhase.isOnScreen { await conversation.follow() }
        }
    }
}

private struct SearchScreen: View {
    let model: SocialModel
    private typealias Scope = SearchInput.Scope
    @State private var input: SearchInput?
    @Environment(\.keptScreen) private var kept
    @State private var searchablePosts = false
    @State private var error: String?

    private var search: SearchInput {
        get { input ?? kept?.state.search ?? SearchInput() }
        nonmutating set {
            input = newValue
            kept?.state.search = newValue == SearchInput() ? nil : newValue
        }
    }
    private var text: String { search.text }
    private var query: String { search.query }
    private var scope: Scope { search.scope }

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
        Group {
            if let feed {
                SocialList(model: model, feed: feed) { EmptyView() }.id(feed)
            } else if scope == .accounts && text.isEmpty && model.account.postingDefaults?.singleUser != true {
                AccountSuggestions(model: model)
            } else {
                ContentUnavailableView {
                    Label("Enter a Search", systemImage: "magnifyingglass")
                } description: {
                    if searchablePosts {
                        Text("Search accounts, hashtags and posts.")
                    } else {
                        Text("Search accounts and hashtags.")
                    }
                }
            }
        }
        .safeAreaInset(edge: .top, spacing: 0) {
            if let error {
                RetryBar(message: error) { await checkAvailability() }
            }
        }
        .toolbar {
            NavigationLink(value: SocialRoute.community(.tags)) {
                Label("Followed Hashtags", systemImage: "number")
            }
        }
        .searchable(text: Binding(get: { text }, set: { if $0 != text { search.text = $0 } }))
        .searchScopes(
            Binding(get: { scope }, set: { search.scope = $0 }), activation: .onSearchPresentation
        ) {
            Text("Accounts").tag(Scope.accounts)
            Text("Hashtags").tag(Scope.tags)
            if searchablePosts { Text("Posts").tag(Scope.posts) }
        }
        .onSubmit(of: .search) {
            if text.hasPrefix("#") { search.scope = .tags }
            if text.hasPrefix("@") { search.scope = .accounts }
            search.query = text
        }
        .onChange(of: text) { _, value in if value.isEmpty { search.query = "" } }
        .task(id: text) {
            let input = text.trimmingCharacters(in: .whitespacesAndNewlines)
            let name = input.hasPrefix("@") ? String(input.dropFirst()) : input
            guard !name.isEmpty else { return }
            // A remote resolution can reach another server. Wait for an explicit submission.
            if name.contains("@") || name.contains("://") {
                if query != text { search.query = "" }
                return
            }
            do { try await Task.sleep(for: .milliseconds(320)) } catch { return }
            if input.hasPrefix("#") { search.scope = .tags }
            if input.hasPrefix("@") { search.scope = .accounts }
            if query != text { search.query = text }
        }
        .task { await checkAvailability() }
    }

    private func checkAvailability() async {
        error = nil
        do {
            searchablePosts = try await model.client.canSearchPosts()
            if !searchablePosts && scope == .posts { search.scope = .accounts }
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
                        context: model.account.context, outbox: posting.outbox, messagesOnly: true
                    ) {
                        model.touch(.conversations)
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
    @State private var hiding: Conversation?
    @State private var localPlace: ListPlace?
    @Environment(\.keptScreen) private var kept

    /// The name of the list among those the screen can show.
    private var name: String { String(describing: feed) }
    private var place: ListPlace? { kept.place(in: name) ?? localPlace.flatMap { $0.list == name ? $0 : nil } }

    private func keep(_ position: ReadingPosition?) {
        let pages = max(results.pages, place?.pages ?? 1)
        localPlace = position.map { ListPlace(list: name, position: $0, pages: pages) }
        kept.keep(position, in: name, pages: pages)
    }

    private struct Source: Hashable {
        let feed: SocialFeed
        let version: Int
    }

    /// Only search results offer Follow in the row.
    private var followable: [String] {
        guard case .accounts = feed else { return [] }
        return results.entries.map(\.id)
    }

    var body: some View {
        Group {
            if feed.displaysPosts {
                posts
            } else {
                AlignedList {
                    header()
                    ForEach(results.entries) { entry in row(entry).keepsRow(entry.id) }
                    footer
                }
                .listStyle(.plain)
                .scrollOnTabReselection(to: results.entries.first?.id)
                .keepsPlace(in: name, rows: results.entries.map(\.id), loaded: results.pages > 0, pages: results.pages)
            }
        }
        .presentsPosts(as: model)
        .loadsRelationships(of: followable, in: model)
        .task(id: Source(feed: feed, version: model.version(of: feed))) {
            await results.follow(feed, using: model, restoring: place)
        }
        .task(id: feed) {
            // The stream brings single entries. What it missed while it was away comes with a new page.
            guard case .list = feed, let feeds = model.feeds else { return }
            for await _ in await feeds.refreshes(for: .reconnect) {
                await results.load(feed, using: model)
            }
        }
        .refreshable { await results.load(feed, using: model) }
        .alert(
            "Hide this conversation?", isPresented: Binding(get: { hiding != nil }, set: { if !$0 { hiding = nil } }),
            presenting: hiding
        ) { conversation in
            Button("Hide", role: .destructive) { change { try await model.hide(conversation.id) } }
            Button("Cancel", role: .cancel) {}
        } message: { _ in
            Text("It comes back when a new message arrives.")
        }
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
        PostList(ids: results.entries.map(\.id), saved: { place?.position }, save: keep) {
            geometry, remember in
            if Header.self != EmptyView.self {
                VStack(alignment: .leading, spacing: 12) {
                    header()
                }
                .padding(.horizontal)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.vertical, 12)
                Divider()
            }
            ForEach(results.entries) { entry in
                if case .post(let item) = entry {
                    SocialPost(
                        model: model, item: item, pinned: results.pinnedIDs.contains(item.id), remember: remember
                    )
                    .measuredPost(item.id, in: geometry)
                }
            }
            footer.frame(maxWidth: .infinity).padding(.horizontal)
        }
        .navigationBarTitleDisplayMode(.inline)
    }

    /// A page the server filtered to nothing is not the end: the next one follows while the list is empty.
    @ViewBuilder private var footer: some View {
        if let error = results.error, results.entries.isEmpty, results.cursor == nil {
            FailureView(message: error) { await results.load(feed, using: model) }.listState(statePlace)
        } else if results.entries.isEmpty, results.pages == 0, results.error == nil {
            ProgressView().listState(statePlace)
        } else if results.error != nil || results.cursor != nil {
            OlderPages(
                hasOlder: results.cursor != nil, loading: results.loading,
                failure: results.error, page: results.cursor
            ) {
                await results.load(feed, using: model, more: results.error == nil || results.retryMore)
            }
        } else if results.entries.isEmpty {
            EmptyList(title: emptyMessage, symbol: emptySymbol, place: statePlace)
        }
    }

    private var statePlace: ListStatePlace { Header.self == EmptyView.self ? .whole : .inline }

    private var emptyMessage: LocalizedStringKey {
        switch feed {
        case .bookmarks: "No Bookmarks Yet"
        case .favourites: "No Favourites Yet"
        case .conversations: "No Messages Yet"
        case .accountPosts, .hashtag, .list: "No Posts to Show"
        case .eventBoard: "No Board Posts Yet"
        case .followers, .following, .members: "No Accounts to Show"
        case .blocks: "No Blocked Accounts"
        case .mutes: "No Muted Accounts"
        case .followRequests: "No Follow Requests"
        case .accounts, .followedAccounts, .posts, .tags: "No Results"
        }
    }

    private var emptySymbol: String {
        switch feed {
        case .bookmarks: "bookmark"
        case .favourites: "star"
        case .conversations: "envelope"
        case .accountPosts, .hashtag, .list, .eventBoard: "text.bubble"
        case .followers, .following, .members: "person.2"
        case .blocks: "nosign"
        case .mutes: "speaker.slash"
        case .followRequests: "person.badge.plus"
        case .accounts, .followedAccounts, .posts, .tags: "magnifyingglass"
        }
    }

    @ViewBuilder private func row(_ entry: SocialEntry) -> some View {
        switch entry {
        case .account(let account):
            SocialAccountRow(model: model, feed: feed, account: account, mute: results.mutes[account.id])
        case .tag(let name, let count):
            NavigationLink(value: SocialRoute.hashtag(name)) {
                VStack(alignment: .leading) {
                    EmojiText("#" + name).font(.headline)
                    Text("\(count) posts").font(.subheadline).foregroundStyle(.secondary)
                }
            }
            .menuRowSeparator()
        case .post(let item):
            SocialPost(model: model, item: item, pinned: results.pinnedIDs.contains(item.id), remember: { _ in })
        case .conversation(let conversation):
            NavigationLink(value: SocialRoute.conversation(conversation.id)) {
                ConversationSummary(conversation: conversation, reader: model.account.accountID).equatable()
            }
            .swipeActions(allowsFullSwipe: false) {
                Button("Hide", systemImage: "eye.slash") { hiding = conversation }.tint(.red)
                if conversation.unread {
                    Button("Mark Read", systemImage: "envelope.open") {
                        change { _ = try await model.markRead(conversation.id) }
                    }
                }
            }
            .menuRowSeparator()
            .disabled(updating)
        }
    }

    private func change(_ operation: @escaping () async throws -> Void) {
        guard !updating else { return }
        updating = true
        Task {
            defer { updating = false }
            do { try await operation() } catch { failure = socialError(error) }
        }
    }
}

/// One line over or under a list whose rows stay usable.
struct RetryBar: View {
    let message: String
    let retry: () async -> Void

    var body: some View {
        HStack {
            Text(verbatim: message).font(.footnote).foregroundStyle(.secondary)
            Spacer()
            Button("Try Again") { Task { await retry() } }.buttonStyle(.bordered)
        }
        .padding(.horizontal)
        .padding(.vertical, 8)
        .background(.bar)
    }
}

extension View {
    /// Reads the relationships with the accounts of a list, a page at a time, for the Follow buttons in its rows.
    func loadsRelationships(of ids: [String], in model: SocialModel?) -> some View {
        modifier(RelationshipLoading(model: model, ids: ids))
    }
}

private struct RelationshipLoading: ViewModifier {
    let model: SocialModel?
    let ids: [String]
    @State private var known = Set<String>()
    @State private var failure: String?

    func body(content: Content) -> some View {
        content
            .task(id: ids) { await load() }
            .safeAreaInset(edge: .bottom, spacing: 0) {
                if let failure { RetryBar(message: failure, retry: load) }
            }
    }

    private func load() async {
        let new = ids.filter { !known.contains($0) }
        guard !new.isEmpty, let model else { return }
        do {
            try await model.loadRelationships(new)
            known.formUnion(new)
            failure = nil
        } catch {
            if !Task.isCancelled { failure = socialError(error) }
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
    let model: SocialModel
    let item: TimelineItem
    let pinned: Bool
    let remember: (String) -> Void
    @Environment(\.openSocial) private var openSocial

    var body: some View {
        FeedPostRow(
            item: item, pinned: pinned, contentOpen: model.openedContentWarnings.contains(item.post.id),
            mediaShown: model.shownMedia.contains(item.post.id),
            toggleContent: { model.toggleContentWarning(of: item.post.id) },
            toggleMedia: { model.toggleMedia(of: item.post.id) },
            remember: remember, open: { openSocial?.open(.thread($0)) }
        )
        .equatable()
    }
}

extension ConversationSummary: Equatable {
    nonisolated static func == (one: Self, other: Self) -> Bool {
        one.conversation == other.conversation && one.reader == other.reader
    }
}

struct ConversationSummary: View {
    let conversation: Conversation
    let reader: String
    @ScaledMetric(relativeTo: .body) private var avatarSize: CGFloat = 44
    @ScaledMetric(relativeTo: .body) private var dotSize: CGFloat = 10

    private var people: [Account] {
        conversation.accounts.isEmpty ? [conversation.latest.author] : conversation.accounts
    }

    private var names: [ContentRun] {
        Array(people.map(\.displayName).joined(separator: [ContentRun(content: .text(", "))]))
    }

    var body: some View {
        HStack(alignment: .top, spacing: 8) {
            Circle()
                .fill(conversation.unread ? Color.accentColor : Color.clear)
                .frame(width: dotSize, height: dotSize)
                .frame(height: avatarSize)
                .accessibilityHidden(true)
            avatars
            VStack(alignment: .leading, spacing: 2) {
                HStack(alignment: .firstTextBaseline) {
                    RunsText(runs: names, textStyle: .headline).lineLimit(1)
                    Spacer(minLength: 8)
                    Text(
                        conversation.latest.post.createdAt,
                        format: .relative(presentation: .numeric, unitsStyle: .abbreviated)
                    )
                    .font(.caption).foregroundStyle(.secondary).fixedSize()
                }
                preview.foregroundStyle(conversation.unread ? .primary : .secondary)
            }
        }
        .accessibilityElement(children: .combine)
        .accessibilityValue(conversation.unread ? Text("Unread") : Text(verbatim: ""))
    }

    private var preview: some View {
        let post = conversation.latest.post
        let text = post.displayedWarning?.plainText ?? post.content.plainText
        return Group {
            if text.isEmpty {
                Text("Attachment")
            } else if conversation.latest.author.id == reader {
                EmojiText(text) { Text("You: \($0)") }
            } else {
                EmojiText(text)
            }
        }
        .font(.subheadline)
        .lineLimit(2)
    }

    /// A group shows its first two people, overlapping in the space of one.
    @ViewBuilder private var avatars: some View {
        if people.count > 1 {
            ZStack {
                Avatar(url: people[0].avatar)
                    .frame(width: avatarSize * 0.7, height: avatarSize * 0.7)
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                Avatar(url: people[1].avatar)
                    .frame(width: avatarSize * 0.7, height: avatarSize * 0.7)
                    .background(.background, in: Circle())
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomTrailing)
            }
            .frame(width: avatarSize, height: avatarSize)
        } else {
            Avatar(url: people[0].avatar).frame(width: avatarSize, height: avatarSize)
        }
    }
}
