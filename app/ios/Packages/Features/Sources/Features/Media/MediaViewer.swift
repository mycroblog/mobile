import AVFoundation
import AVKit
import Combine
import Domain
import SwiftUI
import UIKit

/// The media of a post that the media viewer shows, and the one it shows first.
struct MediaViewerRequest: Identifiable, Hashable {
    /// The ID of the post whose media these are.
    let postID: String
    let media: [MediaAttachment]
    /// The medium shown.
    var index: Int
    /// Where the previews of the media are, by their index: the viewer grows out of the one tapped.
    let previews: Namespace.ID

    var id: String { postID }

    /// The request of the media of `item` at `index`.
    init(item: TimelineItem, index: Int, previews: Namespace.ID) {
        self.previews = previews
        postID = item.id
        media = item.post.viewerMedia
        self.index = min(max(0, index), max(0, media.count - 1))
    }
}

/// Opens the media viewer of a window at a medium of a post. It stays the same object, whatever it shows.
@Observable final class OpenMediaAction {
    var request: MediaViewerRequest?

    func callAsFunction(_ item: TimelineItem, _ index: Int, from previews: Namespace.ID) {
        request = MediaViewerRequest(item: item, index: index, previews: previews)
    }
}

extension EnvironmentValues {
    /// Opens the media viewer, or nil where there is none.
    @Entry var openMedia: OpenMediaAction?
}

/// The media of a post full screen (#43), one at a time, swiped between: an image zooms with a pinch or a double tap
/// and pans; a video and an audio file play with the system's controls; a gifv loops muted, and waits for a tap when
/// the system reduces motion. The description reads at the bottom. It closes with its close button and with a swipe
/// down.
struct MediaViewer: View {
    let media: [MediaAttachment]
    @Binding var index: Int
    let calls: VoiceCalls
    let close: () -> Void

    /// Whether a tap on an image hid the close button and the description.
    @State private var isChromeHidden = false
    /// How far a swipe down moved the medium.
    @State private var dragOffset: CGFloat = 0
    /// The medium the pager shows, which follows `index` once the pager's pages exist.
    @State private var page = 0
    /// Whether the pager shows the medium asked for.
    @State private var isReady = false
    /// The images that loaded, by their place: their scroll views take the swipes.
    @State private var loadedImages: Set<Int> = []

    var body: some View {
        TabView(selection: $page) {
            ForEach(media.indices, id: \.self) { position in
                MediaPage(
                    attachment: media[position],
                    isCurrent: position == page,
                    close: close,
                    imageLoaded: { loadedImages.insert(position) },
                    toggleChrome: { withAnimation(.easeInOut(duration: 0.2)) { isChromeHidden.toggle() } }
                )
                .tag(position)
            }
        }
        .opacity(isReady ? 1 : 0)
        // What the preview grows into until the pager has its pages.
        .overlay {
            if !isReady, media.indices.contains(index) { MediaPlaceholder(attachment: media[index]).ignoresSafeArea() }
        }
        .tabViewStyle(.page(indexDisplayMode: media.count > 1 ? .always : .never))
        .indexViewStyle(.page(backgroundDisplayMode: .always))
        .offset(y: dragOffset)
        .background(Color.black.opacity(1 - min(0.6, abs(dragOffset) / 600)).ignoresSafeArea())
        .ignoresSafeArea(.container, edges: .horizontal)
        // An image's own scroll view takes the swipe, so that it pans while zoomed.
        .simultaneousGesture(swipeDown, including: isShowingImage ? .subviews : .all)
        .overlay(alignment: .topLeading) {
            if !isChromeHidden {
                Button(action: close) {
                    Label("Close", systemImage: "xmark")
                        .labelStyle(.iconOnly)
                        .font(.body.weight(.semibold))
                }
                .buttonStyle(.bordered)
                .buttonBorderShape(.circle)
                .controlSize(.large)
                .tint(.white)
                .padding()
                .transition(.opacity)
            }
        }
        .overlay(alignment: .topTrailing) {
            if !isChromeHidden, media.indices.contains(page), media[page].url != nil {
                MediaExportButtons(attachment: media[page])
                    .id(media[page].id)
                    .padding()
                    .transition(.opacity)
            }
        }
        .overlay(alignment: .bottom) {
            if !isChromeHidden, media.indices.contains(page), let description = media[page].description {
                DescriptionView(text: description)
                    .padding(.bottom, media.count > 1 ? 36 : 0)
                    .transition(.opacity)
            }
        }
        .statusBarHidden(isChromeHidden)
        .environment(\.colorScheme, .dark)
        .accessibilityAction(.escape, close)
        .task {
            // A pager shows its first page when its selection is set before its pages exist: set it once they do.
            try? await Task.sleep(for: .milliseconds(50))
            var transaction = Transaction()
            transaction.disablesAnimations = true
            withTransaction(transaction) { page = index }
            isReady = true
            updateAudioSession()
        }
        .onChange(of: page) {
            guard isReady else { return }
            index = page
            updateAudioSession()
        }
        .onChange(of: calls.current == nil) {
            if calls.current == nil { updateAudioSession() }
        }
        .onDisappear { if calls.current == nil { Self.setAudioCategory(.ambient) } }
    }

    private var isShowingImage: Bool {
        media.indices.contains(page) && media[page].kind == .image && loadedImages.contains(page)
    }

    /// A swipe down, or up, that closes the viewer when it goes far or fast enough. An image handles its own, since it
    /// pans when zoomed.
    private var swipeDown: some Gesture {
        DragGesture(minimumDistance: 24)
            .onChanged { drag in
                guard !isShowingImage, abs(drag.translation.height) > abs(drag.translation.width)
                else { return }
                dragOffset = drag.translation.height
            }
            .onEnded { drag in
                guard dragOffset != 0 else { return }
                if abs(dragOffset) > 120 || abs(drag.predictedEndTranslation.height) > 400 {
                    close()
                } else {
                    withAnimation(.spring(duration: 0.3)) { dragOffset = 0 }
                }
            }
    }

    /// Plays sound even when the Ring/Silent switch is set to silent while a video or an audio file is shown; a gifv
    /// and an image leave the other apps' audio alone.
    private func updateAudioSession() {
        guard calls.current == nil else { return }
        guard media.indices.contains(page) else { return }
        switch media[page].kind {
        case .video, .audio: Self.setAudioCategory(.playback)
        case .image, .gifv, .unknown: Self.setAudioCategory(.ambient)
        }
    }

    private static func setAudioCategory(_ category: AVAudioSession.Category) {
        let session = AVAudioSession.sharedInstance()
        guard session.category != category else { return }
        try? session.setCategory(category, mode: category == .playback ? .moviePlayback : .default)
    }
}

/// The description of a medium, over the bottom of the viewer, scrolled when it is long.
private struct DescriptionView: View {
    let text: String

    var body: some View {
        ScrollView {
            Text(verbatim: text)
                .font(.body)
                .foregroundStyle(.primary)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding()
                .textSelection(.enabled)
        }
        .scrollBounceBehavior(.basedOnSize)
        .frame(maxHeight: 180)
        .fixedSize(horizontal: false, vertical: true)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 16))
        .padding(.horizontal)
        .padding(.bottom, 8)
    }
}

/// One medium of the viewer.
private struct MediaPage: View {
    let attachment: MediaAttachment
    let isCurrent: Bool
    let close: () -> Void
    let imageLoaded: () -> Void
    let toggleChrome: () -> Void

    var body: some View {
        Group {
            switch attachment.kind {
            case .image:
                ImagePage(
                    attachment: attachment, isCurrent: isCurrent, close: close, loaded: imageLoaded,
                    toggleChrome: toggleChrome)
            case .video, .audio:
                if let url = attachment.url {
                    PlayerPage(attachment: attachment, url: url, isCurrent: isCurrent)
                } else {
                    UnavailablePage(attachment: attachment)
                }
            case .gifv:
                if let url = attachment.url {
                    LoopPage(attachment: attachment, url: url, isCurrent: isCurrent).motionRegion()
                } else {
                    UnavailablePage(attachment: attachment)
                }
            case .unknown:
                UnavailablePage(attachment: attachment)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}

/// An image, loaded at its full size, that zooms and pans; its preview shows while it loads.
private struct ImagePage: View {
    let attachment: MediaAttachment
    let isCurrent: Bool
    let close: () -> Void
    let loaded: () -> Void
    let toggleChrome: () -> Void

    @State private var frames: ImageFrames?
    @State private var didFail = false
    @State private var attempt = 0

    var body: some View {
        ZStack {
            if let frames {
                FrameClock(animated: frames.animated && isCurrent) { time in
                    ZoomableImage(
                        image: frames.frame(time), label: attachment.description, close: close,
                        toggleChrome: toggleChrome)
                }
                .motionRegion()
            } else {
                MediaPlaceholder(attachment: attachment)
                if didFail {
                    MediaFailure(message: "Could Not Load the Image") { attempt += 1 }
                } else {
                    ProgressView()
                        .controlSize(.large)
                }
            }
        }
        .ignoresSafeArea()
        .task(id: attempt) {
            guard frames == nil else { return }
            didFail = false
            guard let url = attachment.url ?? attachment.preview else {
                didFail = true
                return
            }
            let answer = await ImageFrameCache.shared.load(url, pixels: 0)
            guard !Task.isCancelled else { return }
            frames = answer
            didFail = answer == nil
            if answer != nil { loaded() }
        }
    }
}

/// Says that a medium did not load, with a way to try it again.
private struct MediaFailure: View {
    let message: LocalizedStringKey
    let retry: () -> Void

    var body: some View {
        VStack(spacing: 12) {
            Label(message, systemImage: "exclamationmark.triangle")
            Button("Try Again", action: retry).buttonStyle(.borderedProminent)
        }
        .padding()
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 20))
    }
}

/// The preview of a medium, or its blurhash, fitted to the page.
private struct MediaPlaceholder: View {
    let attachment: MediaAttachment

    var body: some View {
        Color.clear
            .aspectRatio(attachment.aspectRatio.map { CGFloat($0) } ?? 1, contentMode: .fit)
            .overlay {
                if let blurhash = attachment.blurhash { BlurhashImage(hash: blurhash) }
            }
            .overlay {
                if let preview = attachment.preview {
                    AsyncImage(url: preview) { phase in
                        if let image = phase.image { image.resizable().scaledToFit() }
                    }
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .accessibilityHidden(true)
    }
}

/// A video or an audio file with the system's player and its controls. It pauses when the reader swipes away.
private struct PlayerPage: View {
    let attachment: MediaAttachment
    let url: URL
    let isCurrent: Bool

    @State private var player: AVPlayer?
    @State private var didFail = false
    @State private var attempt = 0

    var body: some View {
        ZStack {
            VideoPlayer(player: player) {
                if attachment.kind == .audio {
                    AudioArtwork(attachment: attachment)
                        .allowsHitTesting(false)
                }
            }
            .accessibilityLabel(attachment.kind == .audio ? Text("Audio") : Text("Video"))
            if didFail {
                MediaFailure(
                    message: attachment.kind == .audio ? "Could Not Play the Audio" : "Could Not Play the Video"
                ) {
                    player = nil
                    didFail = false
                    attempt += 1
                }
            }
        }
        .task(id: attempt) {
            let current = player ?? AVPlayer(url: url)
            player = current
            guard let item = current.currentItem else { return }
            for await status in item.publisher(for: \.status).values where status == .failed { didFail = true }
        }
        .onChange(of: isCurrent) { _, isCurrent in
            if !isCurrent { player?.pause() }
        }
        .onDisappear { player?.pause() }
    }
}

/// What an audio file shows while it plays: its preview, or a symbol.
private struct AudioArtwork: View {
    let attachment: MediaAttachment

    var body: some View {
        ZStack {
            if attachment.preview != nil {
                MediaPlaceholder(attachment: attachment)
            } else {
                Image(systemName: "waveform")
                    .font(.system(size: 64))
                    .foregroundStyle(.secondary)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .accessibilityHidden(true)
    }
}

/// A muted loop. Reduced motion limits playback to the current touch.
private struct LoopPage: View {
    let attachment: MediaAttachment
    let url: URL
    let isCurrent: Bool

    @Environment(\.accessibilityReduceMotion) private var systemReduced
    @Environment(\.reduceAppMotion) private var appReduced
    private var reduceMotion: Bool { systemReduced || appReduced }
    @Environment(\.holdingImageRegion) private var held
    @State private var loop: Loop?
    /// What the reader chose with the button, or nil until they used it.
    @State private var isPlayingByChoice: Bool?
    @ScaledMetric(relativeTo: .body) private var buttonSize: CGFloat = 44
    @State private var didFail = false
    @State private var attempt = 0

    private var isPlaying: Bool { isCurrent && (reduceMotion ? held : (isPlayingByChoice ?? true)) }

    var body: some View {
        ZStack(alignment: .bottomTrailing) {
            if didFail {
                MediaPlaceholder(attachment: attachment)
                    .overlay {
                        MediaFailure(message: "Could Not Play the Animation") {
                            loop = nil
                            didFail = false
                            attempt += 1
                        }
                    }
            } else if let loop {
                LoopingPlayerView(player: loop.player)
                    .accessibilityElement()
                    .accessibilityLabel(Text("Animation"))
                    .accessibilityAddTraits(.isImage)
            } else {
                MediaPlaceholder(attachment: attachment)
            }
            if !reduceMotion, !didFail {
                Button {
                    isPlayingByChoice = !isPlaying
                } label: {
                    Label(
                        isPlaying ? "Pause Animation" : "Play Animation",
                        systemImage: isPlaying ? "pause.fill" : "play.fill"
                    )
                    .labelStyle(.iconOnly)
                    .frame(minWidth: buttonSize, minHeight: buttonSize)
                }
                .buttonStyle(.bordered)
                .buttonBorderShape(.circle)
                .tint(.white)
                .padding()
                .padding(.bottom, 48)
            }
        }
        .task(id: attempt) {
            let current = loop ?? Loop(url: url)
            loop = current
            update()
            for await status in current.looper.publisher(for: \.status).values where status == .failed {
                didFail = true
            }
        }
        .onChange(of: isPlaying) { update() }
        .onDisappear { loop?.player.pause() }
    }

    private func update() {
        guard let loop else { return }
        if isPlaying { loop.player.play() } else { loop.player.pause() }
    }

    /// A muted player that loops one item; the looper is kept for as long as the player plays.
    final class Loop {
        let player: AVQueuePlayer
        let looper: AVPlayerLooper

        init(url: URL) {
            let item = AVPlayerItem(url: url)
            player = AVQueuePlayer()
            player.isMuted = true
            player.preventsDisplaySleepDuringVideoPlayback = false
            looper = AVPlayerLooper(player: player, templateItem: item)
        }
    }
}

/// A player's video in a layer, without controls.
private struct LoopingPlayerView: UIViewRepresentable {
    let player: AVPlayer

    func makeUIView(context: Context) -> PlayerLayerView {
        let view = PlayerLayerView()
        view.playerLayer.player = player
        view.playerLayer.videoGravity = .resizeAspect
        return view
    }

    func updateUIView(_ view: PlayerLayerView, context: Context) {
        if view.playerLayer.player !== player { view.playerLayer.player = player }
    }

    final class PlayerLayerView: UIView {
        override static var layerClass: AnyClass { AVPlayerLayer.self }
        var playerLayer: AVPlayerLayer { layer as! AVPlayerLayer }
    }
}

/// A medium the viewer cannot show: its preview, and its file to open in the browser when there is one.
private struct UnavailablePage: View {
    let attachment: MediaAttachment

    @Environment(\.openURL) private var openURL

    var body: some View {
        VStack(spacing: 16) {
            Image(systemName: "doc")
                .font(.system(size: 56))
                .foregroundStyle(.secondary)
                .accessibilityHidden(true)
            Text("This attachment cannot be shown in the app.")
                .multilineTextAlignment(.center)
            if let url = attachment.url {
                Button("Open in Browser") { openURL(url) }
                    .buttonStyle(.bordered)
            }
        }
        .padding()
    }
}
