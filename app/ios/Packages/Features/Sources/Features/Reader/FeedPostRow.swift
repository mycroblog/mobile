import Domain
import SwiftUI

/// The container, margins, hit targets and separator belong to the post, regardless of its feed.
struct FeedPostRow: View {
    let item: TimelineItem
    var selected = false
    var showFollowedTags = false
    var pinned = false
    let contentOpen: Bool
    let mediaShown: Bool
    let toggleContent: () -> Void
    let toggleMedia: () -> Void
    let remember: (String) -> Void
    let open: ((String) -> Void)?
    @Environment(\.openSocial) private var openSocial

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
                    rowIdentifier: "timeline-entry-\(item.id)"
                )
                .equatable()
                .accessibilityAddTraits(selected ? .isSelected : [])
            }
            .modifier(FeedWidth())
            .background(selected ? AnyShapeStyle(.tint.opacity(0.18)) : AnyShapeStyle(.clear))
            Divider()
        }
    }
}

/// As for ``PostView``: its closures do the same for the same post.
extension FeedPostRow: Equatable {
    nonisolated static func == (one: Self, other: Self) -> Bool {
        one.item == other.item && one.selected == other.selected && one.showFollowedTags == other.showFollowedTags
            && one.pinned == other.pinned && one.contentOpen == other.contentOpen && one.mediaShown == other.mediaShown
    }
}

struct FeedWidth: ViewModifier {
    @ScaledMetric(relativeTo: .body) private var readableWidth: CGFloat = 640

    func body(content: Content) -> some View {
        content
            .padding(.horizontal)
            .frame(maxWidth: readableWidth, alignment: .leading)
            .frame(maxWidth: .infinity)
    }
}
