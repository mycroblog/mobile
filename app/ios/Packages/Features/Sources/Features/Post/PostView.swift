import Domain
import SwiftUI

/// A post as every list of posts shows it (#41): who boosted it, the author, the time, the content warning, the
/// content and media. VoiceOver reads the body together and presents the quote and actions separately.
///
/// A tap on the post, not on a link or a button of it, opens it with `open` (#43); a tap on a medium opens the media
/// viewer. The post opened in its thread is emphasized and shows its full time.
struct PostView: View {
    let item: TimelineItem
    /// Whether the reader opened the content warning.
    let isContentOpen: Bool
    /// Whether the reader showed the hidden media.
    let isMediaShown: Bool
    let toggleContent: () -> Void
    /// Shows the hidden media, or hides them again.
    let toggleMedia: () -> Void
    /// Opens the post's thread, or nil when the post is the one open.
    var open: (() -> Void)?
    /// Whether the post is the one opened in its thread.
    var isFocused = false
    var openRelated: ((String) -> Void)?
    var rowIdentifier: String?
    /// What of the post this row shows: a long article is many rows.
    var part: PostPart = .whole
    /// Whether the row leaves out its row of actions and the counts (#246). The row around it keeps the actions
    /// behind its edges, and the post says beside its time what the reader did.
    var isCompact = false

    private func related(_ id: String) {
        if let openRelated { openRelated(id) } else { openSocial?.open(.thread(id)) }
    }

    @Environment(\.openURL) private var openURL
    @Environment(\.openSocial) private var openSocial
    @Environment(\.socialModel) private var socialModel
    @Environment(\.postPresenter) private var postPresenter
    @Environment(\.openMedia) private var openMedia
    @Environment(\.posting) private var posting
    @Environment(\.postRowHost) private var rowHost
    @Namespace private var previews
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @ScaledMetric(relativeTo: .body) private var avatarSize: CGFloat = 44

    private var post: Post { item.post }
    // A stored CW choice must never unmask a keyword filter. Thread actions share the focus row's
    // local reveal state; all other rows own that choice for their lifetime on screen.
    @State private var revealedFilter: String?
    private var expanded: Bool {
        guard let label = post.filterLabel, !isFocused else { return isContentOpen }
        return label == revealedFilter
    }

    private func toggleVisibleContent() {
        if let label = post.filterLabel, !isFocused {
            revealedFilter = expanded ? nil : label
        } else {
            toggleContent()
        }
    }

    private var isContentHidden: Bool { item.isContentHidden && !expanded }
    private var isMediaHidden: Bool { item.isMediaHidden && !isMediaShown }

    private var canReadBody: Bool { post.article == nil || (isFocused && (!post.isSensitive || isMediaShown)) }

    /// The actions of a compact post, which a signed-in reader reaches behind the edges of its row, with a long press
    /// and with VoiceOver.
    private var commands: PostCommands? {
        guard isCompact, part == .whole, let socialModel, let postPresenter else { return nil }
        return PostCommands(
            model: socialModel, presenter: postPresenter, item: item, open: related,
            contentVisible: !isContentHidden, posting: posting, openSocial: openSocial,
            openURL: OpenURLAction { url in
                openLink(url)
                return .handled
            })
    }

    /// The avatar beside the author, or above at the accessibility text sizes, where the names need the width.
    private var avatarLayout: AnyLayout {
        dynamicTypeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8))
            : AnyLayout(HStackLayout(alignment: .center, spacing: 12))
    }

    var body: some View {
        if !expanded, let label = post.filterLabel {
            // Construct no post subtree while folded, including the merged VoiceOver actions.
            VStack(alignment: .leading, spacing: 8) {
                Text("Matches filter: \(label)")
                Button("Show Content", action: toggleVisibleContent).buttonStyle(.bordered)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.vertical, 12)
        } else {
            VStack(alignment: .leading, spacing: 0) {
                switch part {
                case .whole, .opening: visiblePost.accessibilityIdentifier(rowIdentifier ?? "post-\(item.id)")
                case .block(let index): articleBlock(index)
                case .closing:
                    VStack(alignment: .leading, spacing: 8) { closing }
                        .padding(.top, 4)
                        .padding(.bottom, 8)
                }
                if part.isLast, !isContentHidden, let quote = post.quote {
                    QuotedPostCard(quote: quote, open: related)
                }
                if !part.isLast {
                    EmptyView()
                } else if let socialModel, let postPresenter {
                    SocialPostControls(
                        model: socialModel, presenter: postPresenter, item: item, open: related,
                        contentVisible: !isContentHidden, showsActions: !isCompact
                    )
                    .id("controls-\(post.id)")
                } else if !isContentHidden, !post.reactions.isEmpty {
                    PostReactions(post: post)
                        .padding(.bottom, 4)
                }
            }.environment(
                \.openURL,
                OpenURLAction { url in
                    openLink(url)
                    return .handled
                }
            )
            .contentShape(Rectangle())
            .motionRegion()
            .preference(key: PostCommandsKey.self, value: commands)
            .onDisappear { revealedFilter = nil }
        }
    }

    private var visiblePost: some View {
        VStack(alignment: .leading, spacing: 8) {
            if let booster = item.boostedBy {
                BoostedByLine(booster: booster)
            }
            avatarLayout {
                if let openSocial, socialModel != nil {
                    Button {
                        openSocial.open(.profile(item.author.id))
                    } label: {
                        Avatar(url: item.author.avatar).frame(width: avatarSize, height: avatarSize)
                    }
                    .buttonStyle(.borderless)
                    .accessibilityLabel("View Profile")
                } else {
                    Avatar(url: item.author.avatar).frame(width: avatarSize, height: avatarSize)
                }
                header
            }
            if let warning = post.displayedWarning {
                contentWarning(warning)
            }
            if !isContentHidden {
                if let article = post.article {
                    EmojiText(article.title).font(isFocused ? .title.bold() : .headline)
                    EmojiText(article.summary).foregroundStyle(.secondary)
                    if isFocused && post.isSensitive && post.media.isEmpty {
                        Button(isMediaShown ? LocalizedStringKey("Hide Article") : "Show Article", action: toggleMedia)
                    }
                }
                // The media of an article are its cover.
                if post.article != nil { media }
                if part == .whole, canReadBody, !post.content.isEmpty {
                    PostContentView(blocks: post.content)
                        .font(isFocused ? .title3 : .body)
                        // All of it, whatever height a list proposes for the row.
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            if part == .whole { closing }
        }
        .padding(.top, 12)
        .padding(.bottom, part == .opening || hasActionsBelow || commands != nil ? 4 : 12)
        .contentShape(Rectangle())
        .onTapGesture { open?() }
        .accessibilityElement(children: .combine)
        // A post is one element whatever it holds: not a button, not an image, not plain text. Its buttons are its
        // actions.
        .accessibilityRemoveTraits([.isButton, .isImage, .isStaticText, .isLink])
        .accessibilityAction {
            open?()
        }
        .accessibilityHint(open == nil ? Text(verbatim: "") : Text("Opens the post and its replies."))
        .accessibilityActions {
            if let commands {
                ForEach(commands.trailingActions + commands.leadingActions) { action in
                    if action.available {
                        Button {
                            perform(action.kind, with: commands)
                        } label: {
                            Text(verbatim: action.title)
                        }
                    }
                }
            }
            if !isContentHidden, !isMediaHidden, openMedia != nil {
                ForEach(post.media.indices, id: \.self) { index in
                    Button {
                        openMedia?(item, index, from: previews)
                    } label: {
                        Text(post.media.count == 1 ? "Open Media" : "Open Media \(index + 1)")
                    }
                }
            }
            if post.displayedWarning != nil {
                Button(expanded ? LocalizedStringKey("Hide Content") : "Show Content", action: toggleVisibleContent)
            }
            if !isContentHidden, item.isMediaHidden, !post.media.isEmpty {
                Button(isMediaHidden ? LocalizedStringKey("Show Media") : "Hide Media", action: toggleMedia)
            }
            if !isContentHidden, post.article != nil, post.media.isEmpty, isFocused, post.isSensitive {
                Button(isMediaShown ? LocalizedStringKey("Hide Article") : "Show Article", action: toggleMedia)
            }
            if part == .whole, !isContentHidden, post.hasUnshownParts, let url = post.url {
                Button("Open on the Web") { openURL(url) }
            }
            ForEach(Array(links.enumerated()), id: \.offset) { _, link in
                Button {
                    openLink(link.url)
                } label: {
                    EmojiText(link.title)
                }
            }
        }
    }

    private var hasActionsBelow: Bool { !isContentHidden && (socialModel != nil || !post.reactions.isEmpty) }

    /// Does an action of a compact post for VoiceOver, which reaches none of them with a swipe. The row around the
    /// post has the place that the share sheet and the menu come out of.
    private func perform(_ kind: PostSwipeAction.Kind, with commands: PostCommands) {
        switch kind {
        case .share: if let link = commands.shareLink { rowHost?.menu.share(link) }
        case .more: rowHost?.menu.open()
        default: commands.perform(kind)
        }
    }

    /// The place in the media viewer of an image of the text.
    private func viewerIndex(of image: ContentImage) -> Int {
        post.viewerMedia.lastIndex { $0.id == image.url.absoluteString } ?? 0
    }

    /// One block of the body of an opened article, in a row of its own.
    private func articleBlock(_ index: Int) -> some View {
        let block = post.content.indices.contains(index) ? post.content[index] : nil
        return PostContentView(
            blocks: block.map { [$0] } ?? [],
            openImage: openMedia.map { openMedia in
                { image in openMedia(item, viewerIndex(of: image), from: previews) }
            }
        )
        .font(.title3)
        .fixedSize(horizontal: false, vertical: true)
        .matchedTransitionSource(id: block?.image.map(viewerIndex) ?? -1, in: previews)
        .padding(.vertical, 4)
    }

    /// What follows the text of the post.
    @ViewBuilder private var closing: some View {
        if !isContentHidden {
            // Below, the actions of a signed-in reader take the votes of an open poll.
            if let poll = post.poll, socialModel == nil || !poll.isOpen() { PollView(poll: poll) }
            if let card = post.card {
                PostLinkPreview(card: card, hidden: post.isSensitive && !isMediaShown)
                if post.isSensitive && card.image != nil {
                    Button(isMediaShown ? LocalizedStringKey("Hide Preview") : "Show Preview", action: toggleMedia)
                }
            }
            if post.article == nil { media }
            if post.hasUnshownParts, let url = post.url {
                UnshownPartsLine(url: url)
            }
        }
        if isFocused {
            fullTime
        }
        if socialModel == nil, !isCompact {
            PostCountsView(counts: post.counts)
        }
    }

    @ViewBuilder private var media: some View {
        if !post.media.isEmpty || post.omittedMediaCount > 0 {
            MediaGrid(
                media: post.media,
                omittedCount: post.omittedMediaCount,
                isHidden: isMediaHidden,
                canHide: item.isMediaHidden && isMediaShown,
                toggle: toggleMedia,
                open: openMedia.map { openMedia in { index in openMedia(item, index, from: previews) } },
                previews: previews,
                openPost: open
            )
        }
    }

    private var header: some View {
        HStack(alignment: .top, spacing: 8) {
            VStack(alignment: .leading, spacing: 2) {
                authorName
                handle
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            time.layoutPriority(1)
        }
    }

    private var authorName: some View {
        RunsText(runs: item.author.displayName, textStyle: .headline)
            .font(.headline)
            .lineLimit(1)
            .truncationMode(.tail)
    }

    @ViewBuilder private var handle: some View {
        if let handle = item.author.handle {
            Text(verbatim: handle)
                .font(.subheadline)
                .foregroundStyle(.secondary)
                .lineLimit(1)
                .truncationMode(.tail)
        }
    }

    /// The date and time of the post, and of its last edit, in full: the opened post shows them under its content.
    private var fullTime: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(post.createdAt, format: .dateTime.year().month(.wide).day().hour().minute())
            if let editedAt = post.editedAt {
                Text("Edited \(Text(editedAt, format: .dateTime.year().month(.wide).day().hour().minute()))")
            }
        }
        .font(.subheadline)
        .foregroundStyle(.secondary)
        .padding(.top, 2)
    }

    private var time: some View {
        VStack(alignment: .trailing, spacing: 2) {
            HStack(spacing: 4) {
                if let marks = commands?.marks, !marks.isEmpty { PostMarks(marks: marks) }
                PostAge(date: post.createdAt)
            }
            if post.isEdited { Text("Edited") }
        }
        .font(.subheadline)
        .foregroundStyle(.secondary)
        .lineLimit(1)
    }

    private func contentWarning(_ warning: [ContentRun]) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Label {
                RunsText(runs: warning)
                    .fontWeight(.semibold)
                    .fixedSize(horizontal: false, vertical: true)
            } icon: {
                Image(systemName: "exclamationmark.triangle")
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(Text("Content warning: \(warning.spokenText)"))
            Button(expanded ? LocalizedStringKey("Hide Content") : "Show Content", action: toggleVisibleContent)
                .buttonStyle(.bordered)
                .controlSize(.small)
                .accessibilityHidden(true)
        }
    }

    private func openLink(_ url: URL) {
        if !isContentHidden, !isMediaHidden, let openMedia,
            let index = post.media.firstIndex(where: { $0.url == url })
        {
            openMedia(item, index, from: previews)
        } else if socialModel != nil, let openSocial, !isContentHidden,
            let link = post.content.flatMap(\.allRuns).compactMap(\.link).first(where: { $0.url == url }),
            let route = link.route(mentions: post.actions?.mentionLinks)
        {
            openSocial.open(route)
        } else {
            openURL(url)
        }
    }

    /// The links of the content the reader can reach, in order, with what they read as.
    private var links: [(title: String, url: URL)] {
        guard part == .whole, !isContentHidden, canReadBody else { return [] }
        var links: [(title: String, url: URL)] = []
        for block in post.content {
            var current: (title: String, link: ContentLink)?
            for run in block.allRuns {
                if let link = run.link, link == current?.link {
                    current?.title += run.plainText
                    continue
                }
                if let finished = current, let url = finished.link.url { links.append((finished.title, url)) }
                current = run.link.map { (run.plainText, $0) }
            }
            if let finished = current, let url = finished.link.url { links.append((finished.title, url)) }
        }
        return links
    }
}

/// How long ago a post was written, which moves on while the post stays on screen.
struct PostAge: View {
    let date: Date

    var body: some View {
        TimelineView(.everyMinute) { _ in
            if Date.now.timeIntervalSince(date) < 60 {
                Text("Now")
            } else {
                Text(date, format: .relative(presentation: .numeric, unitsStyle: .abbreviated))
            }
        }
    }
}

/// What the reader did with a compact post, which shows no row of actions to say it.
private struct PostMarks: View {
    let marks: [PostMark]

    var body: some View {
        HStack(spacing: 4) {
            ForEach(marks, id: \.self) { mark in
                Image(systemName: mark.symbol).accessibilityLabel(Text(mark.title))
            }
        }
        .font(.caption)
        .foregroundStyle(Color.accentColor)
    }
}

/// "Boosted by" and who boosted the post, above it.
private struct BoostedByLine: View {
    let booster: Account

    var body: some View {
        Label {
            HStack(spacing: 4) {
                Text("Boosted by")
                RunsText(runs: booster.displayName, textStyle: .subheadline)
            }
            .lineLimit(1)
        } icon: {
            Image(systemName: "arrow.2.squarepath")
                .accessibilityHidden(true)
        }
        .font(.subheadline)
        .foregroundStyle(.secondary)
    }
}

/// The avatar of an account, or a symbol when it has none or while it loads.
struct Avatar: View {
    let url: URL?

    var body: some View {
        Group {
            if let url {
                MotionImage(url: url) { placeholder }
            } else {
                placeholder
            }
        }
        .clipShape(Circle())
        .accessibilityHidden(true)
    }

    private var placeholder: some View {
        Image(systemName: "person.crop.circle.fill")
            .resizable()
            .foregroundStyle(.tertiary)
    }
}

/// The counts of replies, boosts and favourites, which a reader who has not signed in can only read. VoiceOver reads
/// each count with its name.
private struct PostCountsView: View {
    let counts: PostCounts

    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        // At the accessibility text sizes the counts go one to a line, so that no number is cut off.
        let layout =
            dynamicTypeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4)) : AnyLayout(HStackLayout(spacing: 20))
        layout {
            count(counts.replies, systemImage: "arrowshape.turn.up.left")
            count(counts.boosts, systemImage: "arrow.2.squarepath")
            count(counts.favourites, systemImage: "star")
        }
        .font(.footnote)
        .foregroundStyle(.secondary)
        .padding(.top, 2)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(spokenCounts)
    }

    /// The three counts with their names, zeros included, such as "0 replies, 1 boost, 1 favourite".
    private var spokenCounts: Text {
        let replies = Text("^[\(counts.replies) reply](inflect: true)")
        let boosts = Text("^[\(counts.boosts) boost](inflect: true)")
        let favourites = Text("^[\(counts.favourites) favourite](inflect: true)")
        return Text("\(replies), \(boosts), \(favourites)")
    }

    private func count(_ value: Int, systemImage: String) -> some View {
        Label {
            Text(value, format: .number)
        } icon: {
            Image(systemName: systemImage)
        }
        .labelStyle(.titleAndIcon)
        .fixedSize()
    }
}

/// A line that says the post has parts this app does not show yet, and opens the post on the web in the in-app
/// browser.
private struct UnshownPartsLine: View {
    let url: URL

    @Environment(\.openURL) private var openURL

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Label {
                Text("This post has content the app cannot show yet.")
                    .fixedSize(horizontal: false, vertical: true)
            } icon: {
                Image(systemName: "info.circle")
            }
            .font(.subheadline)
            .foregroundStyle(.secondary)
            Button("Open on the Web") { openURL(url) }
                .font(.subheadline)
                // Only the button opens the web, not the whole row of a list.
                .buttonStyle(.borderless)
                .accessibilityHidden(true)
        }
    }
}

private struct PostLinkPreview: View {
    let card: PostLinkCard
    let hidden: Bool
    @Environment(\.displayOptions) private var options
    @ScaledMetric private var thumbnailSize: CGFloat = 72

    var body: some View {
        let preview = card.preview(small: options.smallCards, hideImage: hidden)
        Link(destination: card.url) {
            VStack(alignment: .leading, spacing: 8) {
                if let image = preview.banner {
                    MotionImage(url: image, pixels: 800, mode: .fit) { Color.clear.frame(height: 1) }
                        .frame(maxWidth: .infinity, maxHeight: 260)
                        .accessibilityLabel(Text(verbatim: card.alt ?? ""))
                }
                HStack(alignment: .top, spacing: 10) {
                    if let image = preview.thumbnail {
                        MotionImage(url: image, pixels: 216) { Color.clear }
                            .frame(width: thumbnailSize, height: thumbnailSize)
                            .clipShape(RoundedRectangle(cornerRadius: 6))
                            .accessibilityLabel(Text(verbatim: card.alt ?? ""))
                    }
                    VStack(alignment: .leading, spacing: 4) {
                        EmojiText(preview.title).font(.headline).lineLimit(2)
                        if let summary = preview.summary {
                            EmojiText(summary).font(.subheadline).lineLimit(4)
                        }
                        if let site = preview.site {
                            EmojiText(site).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                        }
                    }
                    .multilineTextAlignment(.leading)
                    .truncationMode(.tail)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .fixedSize(horizontal: false, vertical: true)
                }
            }
            .padding(10)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(.quaternary, in: RoundedRectangle(cornerRadius: 10))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
}

/// The closures of a row do the same for the same post each time a list makes it, so what it shows says whether it
/// changed. A list made again, as by a new number on a tab, leaves its rows as they are.
extension PostView: Equatable {
    nonisolated static func == (one: Self, other: Self) -> Bool {
        one.item == other.item && one.isContentOpen == other.isContentOpen && one.isMediaShown == other.isMediaShown
            && one.isFocused == other.isFocused && one.rowIdentifier == other.rowIdentifier && one.part == other.part
            && one.isCompact == other.isCompact
    }
}
