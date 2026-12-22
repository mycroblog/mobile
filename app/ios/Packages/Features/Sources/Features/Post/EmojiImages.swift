import Foundation
import ImageIO
import SwiftUI
import UIKit

extension EnvironmentValues {
    @Entry var holdingImageRegion = false
    @Entry var hasMotionRegion = false
}

private struct MotionRegion: ViewModifier {
    @Environment(\.accessibilityReduceMotion) private var system
    @Environment(\.reduceAppMotion) private var reduce
    @Environment(\.hasMotionRegion) private var parent
    @State private var held = false

    func body(content: Content) -> some View {
        if (system || reduce) && !parent {
            content
                .environment(\.hasMotionRegion, true)
                .environment(\.holdingImageRegion, held)
                .gesture(HoldGesture(held: $held))
        } else {
            content
        }
    }
}

/// A finger that rests on a view. It is recognized beside every other gesture, so that it takes nothing from the scroll
/// view, the taps and the buttons, which a LongPressGesture that lasts as long as the finger is not known to do.
private struct HoldGesture: UIGestureRecognizerRepresentable {
    @Binding var held: Bool

    final class Coordinator: NSObject, UIGestureRecognizerDelegate {
        var start = CGPoint.zero

        func gestureRecognizer(
            _ gestureRecognizer: UIGestureRecognizer,
            shouldRecognizeSimultaneouslyWith otherGestureRecognizer: UIGestureRecognizer
        ) -> Bool { true }
    }

    func makeCoordinator(converter: CoordinateSpaceConverter) -> Coordinator { Coordinator() }

    func makeUIGestureRecognizer(context: Context) -> UILongPressGestureRecognizer {
        let recognizer = UILongPressGestureRecognizer()
        // A finger that starts to scroll moves sooner.
        recognizer.minimumPressDuration = 0.2
        recognizer.cancelsTouchesInView = false
        recognizer.delaysTouchesEnded = false
        recognizer.delegate = context.coordinator
        return recognizer
    }

    func handleUIGestureRecognizerAction(_ recognizer: UILongPressGestureRecognizer, context: Context) {
        let place = recognizer.location(in: nil)
        switch recognizer.state {
        case .began:
            context.coordinator.start = place
            held = true
        case .changed:
            let start = context.coordinator.start
            if hypot(place.x - start.x, place.y - start.y) > 10 { held = false }
        default:
            held = false
        }
    }
}

extension View {
    func motionRegion() -> some View { modifier(MotionRegion()) }
}

/// Only visible, multi-frame images need a clock. A post supplies the press to its descendants.
struct FrameClock<Content: View>: View {
    let animated: Bool
    @ViewBuilder let content: (TimeInterval) -> Content
    @Environment(\.accessibilityReduceMotion) private var system
    @Environment(\.reduceAppMotion) private var reduce
    @Environment(\.holdingImageRegion) private var held
    @Environment(\.scenePhase) private var phase

    var body: some View {
        if animated {
            let playing = phase == .active && ImagePlayback.plays(systemReduced: system, appReduced: reduce, held: held)
            TimelineView(.animation(minimumInterval: 1.0 / 30, paused: !playing)) { tick in
                content(playing ? tick.date.timeIntervalSinceReferenceDate : 0)
            }
        } else {
            content(0)
        }
    }
}

nonisolated final class ImageFrames: Sendable {
    let images: [UIImage]
    let playback: ImagePlayback
    let cost: Int
    var animated: Bool { images.count > 1 }
    func frame(_ time: TimeInterval) -> UIImage { images[playback.index(at: time)] }

    private init(_ images: [UIImage], _ delays: [TimeInterval], _ cost: Int) {
        self.images = images
        self.playback = ImagePlayback(delays: delays)
        self.cost = cost
    }

    @concurrent static func decode(_ data: Data, pixels: Int) async -> ImageFrames? {
        guard let source = CGImageSourceCreateWithData(data as CFData, nil) else { return nil }
        let count = CGImageSourceGetCount(source)
        guard count > 0 else { return nil }
        if count == 1, pixels == 0, let image = UIImage(data: data) {
            return ImageFrames([image], [1], data.count)
        }
        // Sample long animations across their full duration and bound the decoded pixel budget.
        let step = max(1, (count + 119) / 120)
        let samples = (count + step - 1) / step
        let limit = pixels == 0 ? 2048 : pixels
        let budget = limit <= 180 ? 4_000_000 : 24_000_000
        let size = min(limit, Int(sqrt(Double(budget / samples / 4))))
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: size,
            kCGImageSourceShouldCacheImmediately: true,
        ]
        var images: [UIImage] = []
        var delays: [TimeInterval] = []
        var cost = 0
        for index in stride(from: 0, to: count, by: step) {
            guard !Task.isCancelled,
                let image = CGImageSourceCreateThumbnailAtIndex(source, index, options as CFDictionary)
            else { return nil }
            images.append(UIImage(cgImage: image))
            cost += image.bytesPerRow * image.height
            let meta = CGImageSourceCopyPropertiesAtIndex(source, index, nil) as? [CFString: Any]
            let info = (meta?[kCGImagePropertyGIFDictionary] ?? meta?[kCGImagePropertyWebPDictionary]) as? [String: Any]
            let delay = (info?["UnclampedDelayTime"] ?? info?["DelayTime"]) as? Double ?? 0.1
            delays.append((delay < 0.02 ? 0.1 : delay) * Double(min(step, count - index)))
        }
        return ImageFrames(images, delays, cost)
    }
}

final class ImageFrameCache {
    static let shared = ImageFrameCache()
    private let cache = NSCache<NSString, ImageFrames>()
    private var loading: [String: Task<ImageFrames?, Never>] = [:]

    private init() { cache.totalCostLimit = 48 * 1024 * 1024 }

    func load(_ url: URL, pixels: Int) async -> ImageFrames? {
        let key = "\(pixels):\(url.absoluteString)"
        if let frames = cache.object(forKey: key as NSString) { return frames }
        if let task = loading[key] { return await task.value }
        let task = Task<ImageFrames?, Never> {
            guard let (data, _) = try? await URLSession.shared.data(from: url) else { return nil }
            return await ImageFrames.decode(data, pixels: pixels)
        }
        loading[key] = task
        defer { loading[key] = nil }
        guard let result = await task.value else { return nil }
        cache.setObject(result, forKey: key as NSString, cost: result.cost)
        return result
    }
}

struct MotionImage<Placeholder: View>: View {
    let url: URL?
    var data: Data? = nil
    var pixels: Int = 180
    var mode: ContentMode = .fill
    @ViewBuilder let placeholder: () -> Placeholder
    @State private var frames: ImageFrames?
    private struct Source: Equatable {
        let url: URL?
        let data: Data?
    }

    var body: some View {
        Group {
            if let frames {
                FrameClock(animated: frames.animated) { time in
                    Image(uiImage: frames.frame(time)).resizable().aspectRatio(contentMode: mode)
                }
                .motionRegion()
            } else {
                placeholder()
            }
        }
        .task(id: Source(url: url, data: data)) {
            frames = nil
            let loaded: ImageFrames?
            if let data {
                loaded = data.isEmpty ? nil : await ImageFrames.decode(data, pixels: pixels)
            } else if let url {
                loaded = await ImageFrameCache.shared.load(url, pixels: pixels)
            } else {
                loaded = nil
            }
            if !Task.isCancelled { frames = loaded }
        }
    }
}
