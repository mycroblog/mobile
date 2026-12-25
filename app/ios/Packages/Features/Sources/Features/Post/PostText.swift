import Domain
import SwiftUI

/// Runs of a post's text as one Text: styles and links as attributes, custom emoji as images at the text's size.
/// A link opens through the `openURL` of the environment.
struct RunsText: View {
    let runs: [ContentRun]
    var textStyle: Font.TextStyle = .body

    @Environment(\.displayScale) private var displayScale
    @State private var pictures: [URL: ImageFrames] = [:]
    @ScaledMetric private var emojiSize: CGFloat

    init(runs: [ContentRun], textStyle: Font.TextStyle = .body) {
        self.runs = runs
        self.textStyle = textStyle
        _emojiSize = ScaledMetric(wrappedValue: Self.emojiPointSize(for: textStyle), relativeTo: textStyle)
    }

    var body: some View {
        if runs.contains(where: { !EmojiRuns.ranges(in: $0.text ?? "").isEmpty }) {
            WithEmojiFont { drawn(emojiFont: $0) }
        } else {
            drawn(emojiFont: nil)
        }
    }

    /// - Parameter emojiFont: The font of the emoji of Unicode, or nil when the runs have none.
    @ViewBuilder private func drawn(emojiFont: Font?) -> some View {
        let emojis = runs.compactMap(\.emoji)
        if emojis.isEmpty {
            Self.text(of: runs, emojiFont: emojiFont) { _ in Text(verbatim: "") }
        } else {
            FrameClock(animated: pictures.values.contains(where: \.animated)) { time in
                rendered(at: time, emojiFont: emojiFont)
            }
            .motionRegion()
            .task(id: emojis) {
                let pixels = max(1, Int((emojiSize * displayScale).rounded(.up)))
                let urls = Set(emojis.map(\.url))
                pictures = pictures.filter { urls.contains($0.key) }
                for emoji in emojis where pictures[emoji.url] == nil {
                    var frames = await ImageFrameCache.shared.load(emoji.url, pixels: pixels)
                    if frames == nil && emoji.url != emoji.staticURL {
                        frames = await ImageFrameCache.shared.load(emoji.staticURL, pixels: pixels)
                    }
                    guard !Task.isCancelled else { return }
                    pictures[emoji.url] = frames
                }
            }
        }
    }

    @ViewBuilder private func rendered(at time: TimeInterval, emojiFont: Font?) -> some View {
        let text = Self.text(of: runs, emojiFont: emojiFont) { emojiText($0, time: time) }
        // VoiceOver skips the label of an image inside Text; with emoji, the text reads as its plain form, each emoji
        // as its shortcode.
        // A label would also hide the text's links from it, so a text with links keeps them instead.
        if runs.contains(where: { $0.emoji != nil }), !runs.contains(where: { $0.link != nil }) {
            text.accessibilityLabel(Text(verbatim: runs.spokenText))
        } else {
            text
        }
    }

    /// The size of an emoji at the default Dynamic Type size: about the line height of the style.
    private static func emojiPointSize(for style: Font.TextStyle) -> CGFloat {
        switch style {
        case .largeTitle: 36
        case .title: 30
        case .title2: 24
        case .title3: 22
        case .headline, .body: 20
        case .callout: 19
        case .subheadline: 18
        case .footnote: 16
        case .caption, .caption2: 14
        @unknown default: 20
        }
    }

    private func emojiText(_ emoji: CustomEmoji, time: TimeInterval) -> Text {
        let label = Text(verbatim: ":\(emoji.shortcode):")
        guard let image = pictures[emoji.url]?.frame(time),
            let cgImage = image.cgImage
        else { return label }
        // Drawn at the emoji's size whatever the size of its file: an image smaller than asked for is scaled up.
        let pixels = CGFloat(Swift.max(cgImage.width, cgImage.height))
        let drawn = Image(cgImage, scale: Swift.max(pixels / emojiSize, 0.01), label: Text(verbatim: emoji.shortcode))
        // An emoji sits on the baseline like a capital letter; lower it by about the descent.
        return Text("\(drawn)").baselineOffset(-emojiSize * 0.2)
    }

    /// The text of `runs`, drawing each emoji with `emoji`.
    static func text(of runs: [ContentRun], emojiFont: Font? = nil, emoji: (CustomEmoji) -> Text) -> Text {
        var pieces: [Text] = []
        var pending = AttributedString()
        var previousLink: ContentLink?
        for run in runs {
            switch run.content {
            case .text(let text):
                // A hashtag or a mention may be several runs, such as its sign and its name: join them too.
                if let link = run.link, link == previousLink, link.isName {
                    pending += AttributedString("\u{2060}")
                }
                pending += attributed(text, run: run, emojiFont: emojiFont)
                previousLink = run.link
            case .emoji(let custom):
                previousLink = nil
                if !pending.characters.isEmpty {
                    pieces.append(Text(pending))
                    pending = AttributedString()
                }
                pieces.append(emoji(custom))
            }
        }
        if !pending.characters.isEmpty || pieces.isEmpty { pieces.append(Text(pending)) }
        // In pairs, so that hundreds of emoji nest a few levels deep and not hundreds.
        while pieces.count > 1 {
            pieces = stride(from: 0, to: pieces.count, by: 2).map { index in
                index + 1 < pieces.count ? Text("\(pieces[index])\(pieces[index + 1])") : pieces[index]
            }
        }
        return pieces[0]
    }

    private static func attributed(_ text: String, run: ContentRun, emojiFont: Font?) -> AttributedString {
        // Word joiners between the characters of a hashtag or a mention keep it on one line, which a line may
        // otherwise break inside, as between CJK characters or after its sign.
        let text = run.link?.isName == true ? text.map(String.init).joined(separator: "\u{2060}") : text
        var string = AttributedString(text)
        if let emojiFont { string.draw(emojiIn: emojiFont) }
        var intent: InlinePresentationIntent = []
        for style in run.styles {
            switch style {
            case .strong: intent.insert(.stronglyEmphasized)
            case .emphasis: intent.insert(.emphasized)
            case .strikethrough: intent.insert(.strikethrough)
            case .code: intent.insert(.code)
            case .underline: string.swiftUI.underlineStyle = Text.LineStyle.single
            }
        }
        if !intent.isEmpty { string.inlinePresentationIntent = intent }
        if let url = run.link?.url { string.link = url }
        return string
    }
}

/// The blocks of a post's content.
struct PostContentView: View {
    let blocks: [ContentBlock]
    /// Opens an image of the text, or nil where there is no viewer.
    var openImage: ((ContentImage) -> Void)?

    @ScaledMetric(relativeTo: .body) private var quoteBarWidth: CGFloat = 3
    @ScaledMetric(relativeTo: .body) private var codePadding: CGFloat = 8

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            ForEach(Array(blocks.enumerated()), id: \.offset) { _, block in
                blockView(block)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    // Each block runs in the direction of its own text, such as right to left for Arabic.
                    .environment(\.layoutDirection, block.allRuns.isRightToLeft ? .rightToLeft : .leftToRight)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    @ViewBuilder private func blockView(_ block: ContentBlock) -> some View {
        switch block.kind {
        case .paragraph:
            RunsText(runs: block.runs)
        case .quote:
            HStack(alignment: .top, spacing: 8) {
                RoundedRectangle(cornerRadius: quoteBarWidth / 2)
                    .fill(.tertiary)
                    .frame(width: quoteBarWidth)
                    .accessibilityHidden(true)
                RunsText(runs: block.runs)
                    .foregroundStyle(.secondary)
            }
            .fixedSize(horizontal: false, vertical: true)
        case .code:
            RunsText(runs: block.runs)
                .font(.body.monospaced())
                .padding(codePadding)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(.fill.tertiary, in: RoundedRectangle(cornerRadius: 6))
        case .listItem:
            HStack(alignment: .firstTextBaseline, spacing: 6) {
                Text(verbatim: "•")
                    .accessibilityHidden(true)
                RunsText(runs: block.runs)
            }
        case .heading:
            heading(block)
        case .image:
            if let image = block.image { ContentImageView(image: image, open: openImage) }
        case .table:
            ContentTable(rows: block.rows ?? [])
        }
    }

    /// The title of an article is above all of these.
    @ViewBuilder private func heading(_ block: ContentBlock) -> some View {
        let text = RunsText(runs: block.runs).accessibilityAddTraits(.isHeader)
        switch block.level ?? 2 {
        case 1, 2: text.font(.title2.bold()).padding(.top, 8).accessibilityHeading(.h2)
        case 3: text.font(.title3.bold()).padding(.top, 4).accessibilityHeading(.h3)
        case 4: text.fontWeight(.semibold).accessibilityHeading(.h4)
        case 5: text.fontWeight(.semibold).accessibilityHeading(.h5)
        default: text.fontWeight(.semibold).accessibilityHeading(.h6)
        }
    }
}

/// An image of a text, as wide as the text.
private struct ContentImageView: View {
    let image: ContentImage
    let open: ((ContentImage) -> Void)?

    var body: some View {
        if let open {
            Button {
                open(image)
            } label: {
                picture
            }
            .buttonStyle(.plain)
        } else {
            picture
        }
    }

    private var picture: some View {
        MotionImage(url: image.url, pixels: 1600, mode: .fit) {
            // Its place is kept before it loads, so that the text under it stays where it is read.
            Rectangle().fill(.fill.secondary)
                .aspectRatio(image.aspectRatio.map { CGFloat($0) } ?? 16.0 / 9.0, contentMode: .fit)
        }
        .clipShape(RoundedRectangle(cornerRadius: 8))
        .contentShape(Rectangle())
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(image.description.map { Text("\(Text("Image")): \($0)") } ?? Text("Image"))
        .accessibilityAddTraits(.isImage)
    }
}

/// A table whose columns share the width, and which scrolls sideways when they would be too narrow to read.
private struct ContentTable: View {
    let rows: [[ContentCell]]

    @State private var width: CGFloat = 0
    @ScaledMetric(relativeTo: .body) private var minimumColumn: CGFloat = 120

    var body: some View {
        let columns = max(1, rows.map(\.count).max() ?? 1)
        let column = max(minimumColumn, width / CGFloat(columns))
        ScrollView(.horizontal) {
            VStack(alignment: .leading, spacing: 0) {
                ForEach(rows.indices, id: \.self) { row in
                    HStack(alignment: .top, spacing: 0) {
                        ForEach(rows[row].indices, id: \.self) { index in
                            RunsText(runs: rows[row][index].runs)
                                .fontWeight(rows[row][index].isHeader ? .semibold : nil)
                                .fixedSize(horizontal: false, vertical: true)
                                .padding(.vertical, 8)
                                .padding(.trailing, 12)
                                .frame(width: column, alignment: .leading)
                        }
                    }
                    Divider().frame(width: column * CGFloat(columns))
                }
            }
        }
        .scrollBounceBehavior(.basedOnSize, axes: .horizontal)
        .scrollsSidewaysInPost()
        .font(.body)
        .onGeometryChange(for: CGFloat.self) { proxy in
            proxy.size.width
        } action: { newWidth in
            width = newWidth
        }
    }
}

extension Array where Element == ContentRun {
    /// What VoiceOver reads of the runs: their text, and each custom emoji as its shortcode without the colons.
    var spokenText: String {
        map { run in
            switch run.content {
            case .text(let text): text
            case .emoji(let emoji): emoji.shortcode
            }
        }.joined()
    }
}

extension Array where Element == ContentRun {
    /// Whether the first letter of the runs' text is of a script written right to left, such as Arabic or Hebrew.
    var isRightToLeft: Bool {
        for run in self {
            guard case .text(let text) = run.content else { continue }
            for scalar in text.unicodeScalars where scalar.properties.isAlphabetic {
                switch scalar.value {
                case 0x0590...0x08FF, 0xFB1D...0xFDFF, 0xFE70...0xFEFF, 0x10800...0x10FFF, 0x1E800...0x1EFFF:
                    return true
                default:
                    return false
                }
            }
        }
        return false
    }
}

extension ContentLink {
    /// Whether the link is a name that reads as one word: a hashtag or a mention.
    fileprivate var isName: Bool { kind == .hashtag || kind == .mention }
}
