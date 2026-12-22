import Domain
import SwiftUI

struct PostReactions: View {
    let post: Post
    var send: ((PostAction) -> Void)?
    @ScaledMetric private var tapSize: CGFloat = 44

    var body: some View {
        ReactionLayout {
            ForEach(post.reactions) { reaction in
                chip(reaction)
            }
        }
        .buttonStyle(.borderless)
    }

    @ViewBuilder private func chip(_ reaction: PostReaction) -> some View {
        let label = HStack(spacing: 5) {
            ReactionGlyph(reaction: reaction)
            Text(reaction.count, format: .number).font(.subheadline.weight(.medium)).monospacedDigit()
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 5)
        .background(reaction.me ? Color.accentColor.opacity(0.15) : Color.secondary.opacity(0.1), in: Capsule())
        .overlay { if reaction.me { Capsule().strokeBorder(Color.accentColor, lineWidth: 1) } }
        .frame(minWidth: max(44, tapSize), minHeight: max(44, tapSize))
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
        .accessibilityLabel(Text(verbatim: reaction.name))
        .accessibilityValue(Text(reaction.count, format: .number))

        if let send, let action = reaction.tapAction {
            Button {
                send(action)
            } label: {
                label
            }
            .foregroundStyle(reaction.me ? Color.accentColor : Color.primary)
            .accessibilityIdentifier("reaction-\(post.id)-\(reaction.name)")
            .accessibilityHint(reaction.me ? Text("Remove Reaction") : Text("React"))
            .accessibilityAddTraits(reaction.me ? .isSelected : [])

        } else {
            label
        }
    }

}

struct ReactionGlyph: View {
    let reaction: PostReaction

    var body: some View {
        if let emoji = reaction.emoji {
            WidthLimit(70) {
                RunsText(runs: [ContentRun(content: .emoji(emoji))], textStyle: .title3).lineLimit(1)
            }
        } else if let shortcode = reaction.shortcode {
            WidthLimit(112) {
                Text(verbatim: ":\(shortcode):").font(.footnote).lineLimit(1)
            }
        } else {
            Text(verbatim: reaction.name).font(.title3)
        }
    }
}

/// Its content at the content's own width, up to a limit. `frame(maxWidth:)` takes the whole limit wherever there is room,
/// and centers the content in it.
struct WidthLimit: Layout {
    let limit: CGFloat

    init(_ limit: CGFloat) {
        self.limit = limit
    }

    func limited(_ proposal: ProposedViewSize) -> ProposedViewSize {
        ProposedViewSize(width: min(proposal.width ?? limit, limit), height: proposal.height)
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        subviews.first?.sizeThatFits(limited(proposal)) ?? .zero
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        subviews.first?.place(at: bounds.origin, anchor: .topLeading, proposal: limited(proposal))
    }
}

/// Keep each action and its count together when the row wraps.
struct ReactionLayout: Layout {
    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        arrange(subviews, width: proposal.width ?? .infinity, origin: nil)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        _ = arrange(subviews, width: bounds.width, origin: bounds.origin)
    }

    private func arrange(_ subviews: Subviews, width: CGFloat, origin: CGPoint?) -> CGSize {
        var x: CGFloat = 0
        var y: CGFloat = 0
        var height: CGFloat = 0
        var used: CGFloat = 0
        for view in subviews {
            let size = view.sizeThatFits(.unspecified)
            if x > 0, x + size.width > width {
                y += height
                x = 0
                height = 0
            }
            if let origin {
                view.place(at: CGPoint(x: origin.x + x, y: origin.y + y), anchor: .topLeading, proposal: .unspecified)
            }
            height = max(height, size.height)
            used = max(used, x + size.width)
            x += size.width + 6
        }
        return CGSize(width: used, height: y + height)
    }
}
