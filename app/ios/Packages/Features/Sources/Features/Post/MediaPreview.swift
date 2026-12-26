import Domain
import SwiftUI
import UIKit

/// The media of a post as previews in a grid, behind their blurhash while they are hidden, and the number of media
/// the server left out. Video and gifv show their preview image only: nothing plays in a list. A tap on a shown
/// medium opens the media viewer at it (#43).
struct MediaGrid: View {
    let media: [MediaAttachment]
    let omittedCount: Int
    let isHidden: Bool
    /// Whether the media were hidden and the reader showed them, so that they can be hidden again.
    let canHide: Bool
    let toggle: () -> Void
    /// Opens the media viewer at the medium of the index, or nil when there is no viewer.
    var open: ((Int) -> Void)?
    /// Where the viewer finds the previews, by the index of their medium.
    let previews: Namespace.ID
    /// Opens the post's thread, which a tap on hidden media does as a tap on the post does; nil when the post is the
    /// one open. The media stay hidden there until the reader shows them.
    var openPost: (() -> Void)?

    /// The height of what the reader sees of the list, which no medium is taller than.
    @Environment(\.visibleHeight) private var visibleHeight
    @Environment(\.pictureSize) private var pictureSize
    @ScaledMetric(relativeTo: .body) private var minimumHitTarget: CGFloat = 44
    /// The width of the grid, which sets the height of its tiles.
    @State private var gridWidth: CGFloat = 0

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            if tiled.isEmpty {
                ZStack(alignment: .topLeading) {
                    grid
                    if isHidden {
                        Button(action: toggle) {
                            Label("Show Media", systemImage: "eye")
                                .padding(.horizontal, 12)
                                .padding(.vertical, 8)
                        }
                        .buttonStyle(.bordered)
                        .background(.regularMaterial, in: Capsule())
                        // The post has Show Media as an action of its own.
                        .accessibilityHidden(true)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                    } else if canHide {
                        Button(action: toggle) {
                            Label("Hide Media", systemImage: "eye.slash")
                                .labelStyle(.iconOnly)
                                .padding(8)
                                .background(.regularMaterial, in: Circle())
                                .frame(minWidth: minimumHitTarget, minHeight: minimumHitTarget)
                                .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .foregroundStyle(.primary)
                        .padding(2)
                        .accessibilityHidden(true)
                    }
                }
            } else {
                tiles
                if !rest.isEmpty { grid }
                // Over a tile, a button would take its place. Below them it stays where it is as it is tapped.
                if isHidden || canHide {
                    Button(action: toggle) {
                        Label(isHidden ? "Show Media" : "Hide Media", systemImage: isHidden ? "eye" : "eye.slash")
                            .font(.footnote)
                            .frame(minHeight: minimumHitTarget)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.borderless)
                    // The post has both as actions of its own.
                    .accessibilityHidden(true)
                }
            }
            if omittedCount > 0 {
                Text("\(omittedCount) more attachments not shown")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
            }
        }
    }

    /// The media as wide as the post: one alone, or two to a row.
    private var grid: some View {
        VStack(alignment: .leading, spacing: 4) {
            ForEach(rows.indices, id: \.self) { row in
                HStack(spacing: 4) {
                    ForEach(rows[row]) { attachment in
                        // The size follows the width and the medium's shape, never the text size.
                        if rest.count == 1 {
                            Color.clear
                                .aspectRatio(aspectRatio(of: attachment), contentMode: .fit)
                                .overlay { tile(attachment) }
                                .clipShape(RoundedRectangle(cornerRadius: 8))
                                .matchedTransitionSource(id: media.firstIndex(of: attachment) ?? 0, in: previews)
                                .frame(maxWidth: .infinity, maxHeight: maxTileHeight, alignment: .leading)
                        } else {
                            // Several are squares two to a row; a medium alone on the last row spans it.
                            Color.clear
                                .frame(
                                    maxWidth: rows[row].count == 1 ? tileSide * 2 + 4 : tileSide,
                                    minHeight: tileSide, maxHeight: tileSide
                                )
                                .overlay { tile(attachment) }
                                .clipShape(RoundedRectangle(cornerRadius: 8))
                                .matchedTransitionSource(
                                    id: media.firstIndex(of: attachment) ?? 0, in: previews)
                        }
                    }
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .onGeometryChange(for: CGFloat.self) { proxy in
            proxy.size.width
        } action: { width in
            gridWidth = width
        }
    }

    /// The small tiles, 4:3 and four to a row. A row with fewer keeps the size of its tiles and starts with the text.
    private var tiles: some View {
        VStack(spacing: 4) {
            ForEach(Array(stride(from: 0, to: tiled.count, by: Self.across)), id: \.self) { start in
                HStack(spacing: 4) {
                    ForEach(start..<start + Self.across, id: \.self) { place in
                        let shape = Color.clear.aspectRatio(4 / 3, contentMode: .fit)
                        if place < tiled.count {
                            shape
                                .overlay { tile(tiled[place], pixels: 400) }
                                .clipShape(RoundedRectangle(cornerRadius: 6))
                                .matchedTransitionSource(id: media.firstIndex(of: tiled[place]) ?? 0, in: previews)
                        } else {
                            shape
                        }
                    }
                }
            }
        }
    }

    private static let across = 4

    /// What is drawn as small tiles: the pictures, where the reader chose them small. Sounds and files never are.
    var tiled: [MediaAttachment] { pictureSize == .small ? media.filter(\.isPicture) : [] }

    /// What is drawn as wide as the post.
    var rest: [MediaAttachment] { pictureSize == .small ? media.filter { !$0.isPicture } : media }

    @ViewBuilder private func tile(_ attachment: MediaAttachment, pixels: CGFloat = 1000) -> some View {
        if !isHidden, let open, let index = media.firstIndex(of: attachment) {
            Button {
                open(index)
            } label: {
                MediaTile(attachment: attachment, isHidden: false, pixels: pixels)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .contentShape(Rectangle())
            .clipped()
        } else if isHidden, let openPost {
            MediaTile(attachment: attachment, isHidden: true, pixels: pixels)
                .onTapGesture(perform: openPost)
        } else {
            MediaTile(attachment: attachment, isHidden: isHidden, pixels: pixels)
        }
    }

    /// The side of a square tile of several: as wide as its column, no taller than the cap.
    private var tileSide: CGFloat {
        let column = max(0, (gridWidth - 4) / 2)
        // The visible height caps it, but never below half the column, which would crop each medium to a strip.
        return min(column, max(maxTileHeight, column / 2))
    }

    /// The tallest a tile may be: most of the visible height for one medium, half of it for a row of two.
    private var maxTileHeight: CGFloat {
        guard visibleHeight.isFinite, visibleHeight > 0 else { return .infinity }
        return rest.count == 1 ? visibleHeight * 0.8 : visibleHeight * 0.45
    }

    /// One medium alone keeps its shape, between a tall 3:4 and a wide 2:1; several are square tiles.
    private func aspectRatio(of attachment: MediaAttachment) -> CGFloat {
        guard rest.count == 1 else { return 1 }
        return CGFloat(min(2, max(0.75, attachment.aspectRatio ?? 16.0 / 9.0)))
    }

    /// The media of the grid two to a row.
    private var rows: [[MediaAttachment]] {
        stride(from: 0, to: rest.count, by: 2).map { Array(rest[$0..<min($0 + 2, rest.count)]) }
    }
}

/// One preview: the image, its blurhash while it loads or while it is hidden, and a badge for its kind.
private struct MediaTile: View {
    let attachment: MediaAttachment
    let isHidden: Bool
    let pixels: CGFloat

    var body: some View {
        // The tile takes the size it is given; the image fills it in an overlay, so its own size never widens the tile.
        Color.clear
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .overlay { placeholder }
            .overlay {
                if !isHidden, let preview = attachment.preview {
                    MotionImage(url: preview, pixels: pixels) { Color.clear }
                        .frame(minWidth: 0, maxWidth: .infinity, minHeight: 0, maxHeight: .infinity)
                }
            }
            .overlay {
                if !isHidden, let badge {
                    Image(systemName: badge)
                        .font(.title2)
                        .foregroundStyle(.white)
                        .shadow(radius: 2)
                        .accessibilityHidden(true)
                }
            }
            .clipped()
            .contentShape(Rectangle())
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(accessibilityLabel)
            .accessibilityAddTraits(.isImage)
    }

    @ViewBuilder private var placeholder: some View {
        if let blurhash = attachment.blurhash {
            BlurhashImage(hash: blurhash)
        } else {
            Rectangle().fill(.fill.secondary)
        }
    }

    private var badge: String? {
        switch attachment.kind {
        case .image: nil
        case .gifv: "play.square"
        case .video: "play.circle.fill"
        case .audio: "waveform"
        case .unknown: "doc"
        }
    }

    private var accessibilityLabel: Text {
        let kind: Text =
            switch attachment.kind {
            case .image: Text("Image")
            case .gifv: Text("Animation")
            case .video: Text("Video")
            case .audio: Text("Audio")
            case .unknown: Text("Attachment")
            }
        if isHidden { return Text("\(kind), hidden") }
        guard let description = attachment.description else { return kind }
        return Text("\(kind): \(description)")
    }
}

/// A blurhash, decoded off the main thread at a small size and stretched over its container.
struct BlurhashImage: View {
    let hash: String

    @State private var image: UIImage?

    var body: some View {
        ZStack {
            if let image {
                Image(uiImage: image).resizable()
            } else {
                Rectangle().fill(.fill.secondary)
            }
        }
        .task(id: hash) { image = await Self.decode(hash) }
        .accessibilityHidden(true)
    }

    @concurrent nonisolated private static func decode(_ hash: String) async -> UIImage? {
        let width = 32
        let height = 32
        guard let pixels = Blurhash.decode(hash, width: width, height: height),
            let provider = CGDataProvider(data: Data(pixels) as CFData),
            let cgImage = CGImage(
                width: width,
                height: height,
                bitsPerComponent: 8,
                bitsPerPixel: 32,
                bytesPerRow: width * 4,
                space: CGColorSpaceCreateDeviceRGB(),
                bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.noneSkipLast.rawValue),
                provider: provider,
                decode: nil,
                shouldInterpolate: true,
                intent: .defaultIntent
            )
        else { return nil }
        return UIImage(cgImage: cgImage)
    }
}

extension EnvironmentValues {
    /// The height of what the reader sees of a list of posts, or infinity when it is not known.
    @Entry var visibleHeight: CGFloat = .infinity

    @Entry var pictureSize = PictureSize.large
}

extension MediaAttachment {
    fileprivate var isPicture: Bool {
        switch kind {
        case .image, .gifv, .video: true
        case .audio, .unknown: false
        }
    }
}
