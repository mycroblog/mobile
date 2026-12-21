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
    @Environment(\.openAuthor) private var openAuthor

    private func related(_ id: String) {
        if let openRelated { openRelated(id) } else { openSocial?.open(.thread(id)) }
    }

    @Environment(\.openURL) private var openURL
    @Environment(\.openSocial) private var openSocial
    @Environment(\.socialModel) private var socialModel
    @Environment(\.openMedia) private var openMedia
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

    /// The avatar beside the post, or above it at the accessibility text sizes, where the text needs the width.
    private var avatarLayout: AnyLayout {
        dynamicTypeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8))
            : AnyLayout(HStackLayout(alignment: .top, spacing: 12))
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
                visiblePost
                    .accessibilityIdentifier(rowIdentifier ?? "post-\(item.id)")
                if !isContentHidden, let quote = post.quote {
                    QuotedPostCard(quote: quote, open: related)
                        .padding(.leading, dynamicTypeSize.isAccessibilitySize ? 0 : avatarSize + 12)
                }
                if let socialModel {
                    SocialPostControls(
                        model: socialModel, item: item, open: related, contentVisible: !isContentHidden,
                        focused: isFocused
                    )
                    .id(post.id)
                } else if !isContentHidden, !post.reactions.isEmpty {
                    PostReactions(post: post)
                        .padding(.leading, dynamicTypeSize.isAccessibilitySize ? 0 : avatarSize + 12)
                        .padding(.bottom, 4)
                }
            }.environment(
                \.openURL,
                OpenURLAction { url in
                    openLink(url)
                    return .handled
                }
            ).onDisappear { revealedFilter = nil }
        }
    }

    private var visiblePost: some View {
        VStack(alignment: .leading, spacing: 8) {
            if let booster = item.boostedBy {
                BoostedByLine(booster: booster)
            }
            avatarLayout {
                if let openAuthor, socialModel != nil {
                    Button {
                        openAuthor.open(item.author.id)
                    } label: {
                        Avatar(url: item.author.avatar).frame(width: avatarSize, height: avatarSize)
                    }
                    .buttonStyle(.borderless)
                    .accessibilityLabel("View Profile")
                } else {
                    Avatar(url: item.author.avatar).frame(width: avatarSize, height: avatarSize)
                }
                VStack(alignment: .leading, spacing: 6) {
                    header
                    if let warning = post.displayedWarning {
                        contentWarning(warning)
                    }
                    if !isContentHidden {
                        if let article = post.article {
                            Text(verbatim: article.title).font(.headline)
                            Text(verbatim: article.summary).foregroundStyle(.secondary)
                            if isFocused && post.isSensitive && post.media.isEmpty {
                                Button(
                                    isMediaShown ? LocalizedStringKey("Hide Article") : "Show Article",
                                    action: toggleMedia)
                            }
                        }
                        if canReadBody, !post.content.isEmpty {
                            PostContentView(blocks: post.content)
                                .font(isFocused ? .title3 : .body)
                                // All of it, whatever height a list proposes for the row.
                                .fixedSize(horizontal: false, vertical: true)
                        }
                        if let poll = post.poll { PollSummary(poll: poll) }
                        if let card = post.card {
                            PostLinkPreview(card: card, hidden: post.isSensitive && !isMediaShown)
                            if post.isSensitive && card.image != nil {
                                Button(
                                    isMediaShown ? LocalizedStringKey("Hide Preview") : "Show Preview",
                                    action: toggleMedia)
                            }
                        }
                        if !post.media.isEmpty || post.omittedMediaCount > 0 {
                            MediaGrid(
                                media: post.media,
                                omittedCount: post.omittedMediaCount,
                                isHidden: isMediaHidden,
                                canHide: item.isMediaHidden && isMediaShown,
                                toggle: toggleMedia,
                                open: openMedia.map { openMedia in { index in openMedia(item, index) } },
                                openPost: open
                            )
                        }
                        if post.hasUnshownParts, let url = post.url {
                            UnshownPartsLine(url: url)
                        }
                    }
                    if isFocused {
                        fullTime
                    }
                    if socialModel == nil {
                        PostCountsView(counts: post.counts)
                    }
                }
            }
        }
        .padding(.top, 12)
        .padding(.bottom, !isContentHidden && (socialModel != nil || !post.reactions.isEmpty) ? 2 : 12)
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
            if !isContentHidden, !isMediaHidden, openMedia != nil {
                ForEach(post.media.indices, id: \.self) { index in
                    Button {
                        openMedia?(item, index)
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
            if !isContentHidden, post.hasUnshownParts, let url = post.url {
                Button("Open on the Web") { openURL(url) }
            }
            ForEach(Array(links.enumerated()), id: \.offset) { _, link in
                Button {
                    openLink(link.url)
                } label: {
                    Text(verbatim: link.title)
                }
            }
        }
    }

    @ViewBuilder private var header: some View {
        if dynamicTypeSize.isAccessibilitySize {
            // One to a line, so that nothing wraps into its neighbour.
            VStack(alignment: .leading, spacing: 2) {
                authorName
                handle
                time
            }
        } else {
            compactHeader
        }
    }

    private var compactHeader: some View {
        ViewThatFits(in: .horizontal) {
            HStack(alignment: .firstTextBaseline, spacing: 6) {
                authorName
                handle
                Spacer(minLength: 0)
                time
            }
            VStack(alignment: .leading, spacing: 2) {
                authorName
                HStack(alignment: .firstTextBaseline, spacing: 6) {
                    handle
                    time
                }
            }
            VStack(alignment: .leading, spacing: 2) {
                authorName
                handle
                time
            }
        }
    }

    private var authorName: some View {
        RunsText(runs: item.author.displayName, textStyle: .headline)
            .font(.headline)
            .lineLimit(dynamicTypeSize.isAccessibilitySize ? 3 : 1)
    }

    @ViewBuilder private var handle: some View {
        if let handle = item.author.handle {
            Text(verbatim: handle)
                .font(.subheadline)
                .foregroundStyle(.secondary)
                .lineLimit(1)
                .truncationMode(.middle)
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
        // At the accessibility sizes "Edited" goes under the time, so that neither wraps beside the other.
        let layout =
            dynamicTypeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 2)) : AnyLayout(HStackLayout(spacing: 4))
        return layout {
            Text(post.createdAt, format: .relative(presentation: .numeric, unitsStyle: .abbreviated))
            if post.isEdited {
                Text("Edited")
            }
        }
        .font(.subheadline)
        .foregroundStyle(.secondary)
        .lineLimit(dynamicTypeSize.isAccessibilitySize ? 2 : 1)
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
            openMedia(item, index)
        } else if socialModel != nil, let openSocial, !isContentHidden,
            let link = post.content.flatMap(\.runs).compactMap(\.link).first(where: { $0.url == url }),
            let route = link.route(mentions: post.actions?.mentionLinks)
        {
            openSocial.open(route)
        } else {
            openURL(url)
        }
    }

    /// The links of the content the reader can reach, in order, with what they read as.
    private var links: [(title: String, url: URL)] {
        guard !isContentHidden, canReadBody else { return [] }
        var links: [(title: String, url: URL)] = []
        for block in post.content {
            var current: (title: String, link: ContentLink)?
            for run in block.runs {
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
                AsyncImage(url: url) { phase in
                    if let image = phase.image {
                        image.resizable().scaledToFill()
                    } else {
                        placeholder
                    }
                }
            } else {
                placeholder
            }
        }
        .clipShape(RoundedRectangle(cornerRadius: 8))
        .accessibilityHidden(true)
    }

    private var placeholder: some View {
        Image(systemName: "person.crop.square.fill")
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

    var body: some View {
        Link(destination: card.url) {
            VStack(alignment: .leading, spacing: 4) {
                if !hidden, let image = card.image, ["https", "http"].contains(image.scheme?.lowercased() ?? "") {
                    AsyncImage(url: image) { photo in
                        photo.resizable().scaledToFit().frame(maxHeight: options.smallCards ? 72 : 260)
                            .accessibilityLabel(Text(verbatim: card.alt ?? ""))
                    } placeholder: {
                        EmptyView()
                    }
                }
                Text(verbatim: card.title.isEmpty ? card.url.absoluteString : card.title).font(.headline)
                if !options.smallCards && !card.description.isEmpty {
                    Text(verbatim: card.description).lineLimit(4)
                }
                Text(verbatim: card.site).font(.caption).foregroundStyle(.secondary)
            }
            .padding(8)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(.quaternary, in: RoundedRectangle(cornerRadius: 10))
        }
    }
}
