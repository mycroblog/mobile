import Domain
import SwiftUI

/// The container, margins, hit targets and separator belong to the post, regardless of its feed.
struct FeedPostRow: View {
    let item: TimelineItem
    var showFollowedTags = false
    var pinned = false
    let contentOpen: Bool
    let mediaShown: Bool
    let toggleContent: () -> Void
    let toggleMedia: () -> Void
    let remember: (String) -> Void
    let open: ((String) -> Void)?
    @Environment(\.openSocial) private var openSocial
    @Environment(\.compactPosts) private var compact
    @Environment(\.socialModel) private var social
    @Environment(\.postPresenter) private var presenter

    var body: some View {
        VStack(spacing: 0) {
            VStack(alignment: .leading, spacing: 0) {
                if pinned {
                    Label("Pinned", systemImage: "pin.fill")
                        .font(.caption).foregroundStyle(.secondary).padding(.top, 10)
                }
                if showFollowedTags, item.post.filterLabel == nil, let openSocial {
                    ForEach(item.post.followedTags ?? [], id: \.self) { tag in
                        Button {
                            remember(item.id)
                            openSocial.open(.hashtag(tag))
                        } label: {
                            Label("#" + tag, systemImage: "number")
                        }.font(.subheadline)
                    }
                }
                PostView(
                    item: item, isContentOpen: contentOpen, isMediaShown: mediaShown,
                    toggleContent: toggleContent, toggleMedia: toggleMedia,
                    open: open.map { action in
                        {
                            remember(item.id)
                            action(item.post.id)
                        }
                    },
                    openRelated: { id in
                        remember(item.id)
                        open?(id)
                    },
                    rowIdentifier: "timeline-entry-\(item.id)", isCompact: compact
                )
                .equatable()
            }
            .padding(.horizontal)
            .frame(maxWidth: .infinity, alignment: .leading)
            // Where the row has no actions, nothing is behind it.
            .revealsPostActions(item.id, enabled: compact && social != nil && presenter != nil)
            Divider()
        }
    }
}

/// As for ``PostView``: its closures do the same for the same post.
extension FeedPostRow: Equatable {
    nonisolated static func == (one: Self, other: Self) -> Bool {
        one.item == other.item && one.showFollowedTags == other.showFollowedTags
            && one.pinned == other.pinned && one.contentOpen == other.contentOpen && one.mediaShown == other.mediaShown
    }
}
