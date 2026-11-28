import SwiftUI
import UIKit

/// An image fitted to its page that zooms with a pinch or a double tap and pans while zoomed, in a UIScrollView: SwiftUI
/// has no zoomable scroll view. Unzoomed, a swipe down or up closes the viewer, and a single tap shows or hides its
/// controls.
struct ZoomableImage: UIViewRepresentable {
    let image: UIImage
    /// The description, which VoiceOver reads as the image's label.
    let label: String?
    let close: () -> Void
    let toggleChrome: () -> Void

    func makeCoordinator() -> Coordinator {
        Coordinator()
    }

    func makeUIView(context: Context) -> ImageScrollView {
        let view = ImageScrollView(image: image)
        view.delegate = context.coordinator
        let doubleTap = UITapGestureRecognizer(target: context.coordinator, action: #selector(Coordinator.doubleTap))
        doubleTap.numberOfTapsRequired = 2
        view.addGestureRecognizer(doubleTap)
        let singleTap = UITapGestureRecognizer(target: context.coordinator, action: #selector(Coordinator.singleTap))
        singleTap.require(toFail: doubleTap)
        view.addGestureRecognizer(singleTap)
        update(view, context: context)
        return view
    }

    func updateUIView(_ view: ImageScrollView, context: Context) {
        if view.imageView.image !== image {
            view.imageView.image = image
            view.setNeedsLayout()
        }
        update(view, context: context)
    }

    private func update(_ view: ImageScrollView, context: Context) {
        context.coordinator.close = close
        context.coordinator.toggleChrome = toggleChrome
        view.imageView.accessibilityLabel = label ?? String(localized: "Image")
    }

    final class Coordinator: NSObject, UIScrollViewDelegate {
        var close: () -> Void = {}
        var toggleChrome: () -> Void = {}

        func viewForZooming(in scrollView: UIScrollView) -> UIView? {
            (scrollView as? ImageScrollView)?.imageView
        }

        func scrollViewDidZoom(_ scrollView: UIScrollView) {
            (scrollView as? ImageScrollView)?.centerImage()
        }

        func scrollViewDidEndZooming(_ scrollView: UIScrollView, with view: UIView?, atScale scale: CGFloat) {
            (scrollView as? ImageScrollView)?.centerImage()
        }

        func scrollViewWillEndDragging(
            _ scrollView: UIScrollView,
            withVelocity velocity: CGPoint,
            targetContentOffset: UnsafeMutablePointer<CGPoint>
        ) {
            guard scrollView.zoomScale <= scrollView.minimumZoomScale + 0.01 else { return }
            // How far the finger moved the image, down or up, whatever the bounce made of it.
            let pulled = scrollView.panGestureRecognizer.translation(in: scrollView.superview).y
            if abs(pulled) > 100 || abs(velocity.y) > 1.8 {
                close()
            }
        }

        @objc func singleTap() {
            toggleChrome()
        }

        @objc func doubleTap(_ recognizer: UITapGestureRecognizer) {
            guard let view = recognizer.view as? ImageScrollView else { return }
            if view.zoomScale > view.minimumZoomScale + 0.01 {
                view.setZoomScale(view.minimumZoomScale, animated: true)
            } else {
                let point = recognizer.location(in: view.imageView)
                let scale = min(view.maximumZoomScale, 2.5)
                let size = CGSize(width: view.bounds.width / scale, height: view.bounds.height / scale)
                view.zoom(
                    to: CGRect(
                        x: point.x - size.width / 2, y: point.y - size.height / 2, width: size.width,
                        height: size.height),
                    animated: true)
            }
        }
    }

    /// A scroll view that fits its image to its bounds at the smallest zoom and keeps it centered.
    final class ImageScrollView: UIScrollView {
        let imageView: UIImageView
        private var fittedBounds: CGSize = .zero

        init(image: UIImage) {
            imageView = UIImageView(image: image)
            super.init(frame: .zero)
            imageView.contentMode = .scaleAspectFit
            imageView.isAccessibilityElement = true
            imageView.accessibilityTraits = .image
            addSubview(imageView)
            minimumZoomScale = 1
            maximumZoomScale = 5
            showsVerticalScrollIndicator = false
            showsHorizontalScrollIndicator = false
            contentInsetAdjustmentBehavior = .never
            decelerationRate = .fast
            // Unzoomed, the image follows a vertical pull, which closes the viewer; sideways goes to the next medium.
            alwaysBounceVertical = true
            backgroundColor = .clear
        }

        @available(*, unavailable)
        required init?(coder: NSCoder) {
            fatalError("init(coder:) is not supported")
        }

        override func layoutSubviews() {
            super.layoutSubviews()
            guard bounds.size != fittedBounds, bounds.width > 0, bounds.height > 0 else { return }
            fittedBounds = bounds.size
            zoomScale = minimumZoomScale
            let imageSize = imageView.image?.size ?? bounds.size
            let fit = min(bounds.width / max(imageSize.width, 1), bounds.height / max(imageSize.height, 1))
            let size = CGSize(width: imageSize.width * fit, height: imageSize.height * fit)
            imageView.frame = CGRect(origin: .zero, size: size)
            contentSize = size
            centerImage()
            contentOffset = CGPoint(x: -contentInset.left, y: -contentInset.top)
        }

        /// Centers the image while it is smaller than the bounds.
        func centerImage() {
            let horizontal = max(0, (bounds.width - contentSize.width) / 2)
            let vertical = max(0, (bounds.height - contentSize.height) / 2)
            contentInset = UIEdgeInsets(top: vertical, left: horizontal, bottom: vertical, right: horizontal)
        }
    }
}
