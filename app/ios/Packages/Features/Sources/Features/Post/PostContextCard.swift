import Domain
import SwiftUI

/// A single level of context. The card never downloads media or turns links in the excerpt into actions.
struct PostContextCard: View {
    let author: Account?
    let excerpt: String
    let mediaCount: Int
    let notice: String?

    init(item: TimelineItem) {
        author = item.author
        let post = item.post
        excerpt = post.article?.title ?? String(post.content.plainText.prefix(360))
        mediaCount = post.media.count + post.omittedMediaCount
        notice = post.displayedWarning?.spokenText ?? (post.isSensitive ? String(localized: "Sensitive content") : nil)
    }

    init(quote: PostQuote) {
        author = quote.author
        excerpt = quote.articleTitle ?? quote.content.plainText
        mediaCount = quote.mediaCount
        notice = nil
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 5) {
            if let notice {
                Label {
                    Text(verbatim: notice)
                } icon: {
                    Image(systemName: "eye.slash")
                }
            } else {
                if let author {
                    VStack(alignment: .leading, spacing: 2) {
                        RunsText(runs: author.displayName, textStyle: .subheadline).fontWeight(.semibold)
                        if let handle = author.handle { Text(verbatim: handle).foregroundStyle(.secondary) }
                    }.lineLimit(1).truncationMode(.tail)
                }
                if !excerpt.isEmpty { Text(verbatim: excerpt).lineLimit(3) }
                if mediaCount > 0 {
                    Label("\(mediaCount) attachments", systemImage: "paperclip").foregroundStyle(.secondary)
                }
            }
        }
        .font(.subheadline)
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(12)
        .background(.quaternary, in: RoundedRectangle(cornerRadius: 12))
        .accessibilityElement(children: .combine)
    }
}

struct QuotedPostCard: View {
    let quote: PostQuote
    let open: (String) -> Void
    @State private var revealed = false

    var body: some View {
        Group {
            if quote.isAvailable, let id = quote.postID {
                if quote.requiresReveal && !revealed {
                    Button {
                        revealed = true
                    } label: {
                        Label {
                            warning
                        } icon: {
                            Image(systemName: "eye.slash")
                        }
                    }
                    .buttonStyle(.borderless)
                    .accessibilityHint("Show quoted post")
                } else {
                    Button {
                        open(id)
                    } label: {
                        PostContextCard(quote: quote)
                    }
                    .buttonStyle(.plain)
                    .accessibilityHint("Open quoted post")
                    .accessibilityIdentifier("quoted-post-\(id)")
                }
            } else {
                Label(reason, systemImage: "quote.bubble").foregroundStyle(.secondary)
            }
        }
        .font(.subheadline)
        .padding(.vertical, 6)
        .onDisappear { revealed = false }
        .onChange(of: quote) { revealed = false }
    }

    private var warning: Text {
        if quote.state == "muted_account" { return Text("Show quote from a muted account") }
        if quote.state == "blocked_domain" { return Text("Show quote from a muted server") }
        if let filter = quote.filterLabel { return Text("Show filtered quote: \(filter)") }
        if let warning = quote.contentWarning { return Text("Show quote: \(warning.spokenText)") }
        return Text("Show sensitive quote")
    }

    private var reason: LocalizedStringKey {
        switch quote.state {
        case "pending": "Waiting for the quoted post"
        case "rejected": "Quote declined"
        case "revoked": "Quote approval withdrawn"
        case "deleted": "Quoted post deleted"
        default: "Quoted post unavailable"
        }
    }
}
