import Domain
import SwiftUI

/// Visible row frames are transient. Only an ID and its distance from the viewport travel across layouts.
final class PostListGeometry {
    var frames: [String: CGRect] = [:]
    var inset: CGFloat = 0
    var offset: CGFloat = 0
    var height: CGFloat = .infinity
    var interacting = false

    func position(at id: String) -> ReadingPosition? {
        guard let frame = frames[id], frame.maxY > inset, frame.minY < inset + height else { return nil }
        return ReadingPosition(anchorID: id, offset: inset - frame.minY)
    }

    var top: ReadingPosition? {
        let first = frames.filter { $0.value.maxY > inset }.min { $0.value.minY < $1.value.minY }
        return first.flatMap { position(at: $0.key) }
    }

    /// A row can be shorter after reflow. Keep part of it visible even if the old offset no longer fits.
    func correction(for saved: ReadingPosition) -> CGFloat? {
        guard let frame = frames[saved.anchorID], frame.height > 0, height > 0 else { return nil }
        let margin = min(44, min(frame.height, height))
        let distance = min(max(saved.offset, margin - height), frame.height - margin)
        return frame.minY - inset + distance
    }
}

extension View {
    func measuredPost(_ id: String, in geometry: PostListGeometry) -> some View {
        self.id(id)
            .onGeometryChange(for: CGRect.self) {
                $0.frame(in: .scrollView)
            } action: { frame in
                geometry.frames[id] = frame
            }
            .onDisappear { geometry.frames[id] = nil }
    }
}

/// A timeline and a thread restore the same way. Only the reader's gestures and opening a post save a
/// position. A system layout or a programmatic scroll must never replace the saved place.
struct PostList<Rows: View>: View {
    let ids: [String]
    let saved: ReadingPosition?
    var focus: String?
    var jump = 0
    let save: (ReadingPosition?) -> Void
    @ViewBuilder let rows: (PostListGeometry, @escaping (String) -> Void) -> Rows

    @State private var geometry = PostListGeometry()
    @State private var position = ScrollPosition(idType: String.self)
    @State private var visibleHeight: CGFloat = .infinity
    @State private var restoration: Task<Void, Never>?

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 0) {
                rows(geometry, remember)
            }
            .scrollTargetLayout()
        }
        .scrollPosition($position, anchor: .top)
        .environment(\.visibleHeight, visibleHeight)
        .onGeometryChange(for: CGFloat.self) {
            $0.safeAreaInsets.top
        } action: { top in
            geometry.inset = top
        }
        .onScrollGeometryChange(for: Viewport.self) { scroll in
            Viewport(
                size: scroll.containerSize, inset: scroll.contentInsets.top,
                bottom: scroll.contentInsets.bottom, offset: scroll.contentOffset.y + scroll.contentInsets.top)
        } action: { old, new in
            let height = new.size.height - new.inset - new.bottom
            guard height > 0, new.size.width > 0 else { return }
            geometry.height = height
            geometry.inset = new.inset
            geometry.offset = new.offset
            if visibleHeight != height { visibleHeight = height }
            if old.size != new.size || old.inset != new.inset { restore() }
        }
        .onScrollPhaseChange { _, phase in
            if phase == .tracking || phase == .interacting {
                restoration?.cancel()
                geometry.interacting = true
            } else if phase == .idle, geometry.interacting {
                geometry.interacting = false
                guard let top = geometry.top else { return }
                save(focus == nil && top.anchorID == ids.first && top.offset <= 0.5 ? nil : top)
            }
        }
        .onAppear { restore() }
        .onChange(of: jump) {
            restoration?.cancel()
            position.scrollTo(edge: .top)
        }
        .onDisappear {
            restoration?.cancel()
            geometry.interacting = false
        }
        .onChange(of: ids) { old, new in
            let target = saved?.anchorID ?? focus
            if old.first != new.first || target.map({ !old.contains($0) && new.contains($0) }) == true {
                restore()
            }
        }
    }

    private func remember(_ id: String) {
        restoration?.cancel()
        geometry.interacting = false
        if let place = geometry.position(at: id) { save(place) }
    }

    private func restore() {
        guard !geometry.interacting else { return }
        restoration?.cancel()
        let target: ReadingPosition
        if let saved, ids.contains(saved.anchorID) {
            target = saved
        } else if let focus, ids.contains(focus) {
            target = ReadingPosition(anchorID: focus)
        } else {
            return
        }
        // Lazy stacks estimate off-screen heights. Locate the ID first, then correct only from that
        // row's measured frame. The next gesture, resize or disappearance cancels this work.
        restoration = Task {
            await Task.yield()
            guard !Task.isCancelled else { return }
            position.scrollTo(id: target.anchorID, anchor: .top)
            for _ in 0..<4 {
                do { try await Task.sleep(for: .milliseconds(100)) } catch { return }
                guard let delta = geometry.correction(for: target) else { continue }
                guard abs(delta) >= 1 else { return }
                position.scrollTo(y: max(0, geometry.offset + delta))
            }
        }
    }
}

private struct Viewport: Equatable {
    let size: CGSize
    let inset: CGFloat
    let bottom: CGFloat
    let offset: CGFloat
}
