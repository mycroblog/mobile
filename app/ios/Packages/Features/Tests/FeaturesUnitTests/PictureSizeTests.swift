import Domain
import SwiftUI
import Testing
import UIKit

@testable import Features

/// The size of the pictures of a post is a choice of the device (#262): without it they are drawn as before.
@MainActor
struct PictureSizeTests {
    private struct Post: View {
        let kinds: [MediaKind]
        var hidden = false
        @Namespace private var previews

        var body: some View {
            MediaGrid(
                media: kinds.enumerated().map {
                    MediaAttachment(
                        id: "\($0.offset)", kind: $0.element, description: nil, preview: nil, blurhash: nil)
                },
                omittedCount: 0, isHidden: hidden, canHide: false, toggle: {}, open: { _ in }, previews: previews)
        }
    }

    /// How high the media are in a post 400 points wide.
    private func height(_ kinds: [MediaKind], _ size: PictureSize?, hidden: Bool = false) -> CGFloat {
        let post = Post(kinds: kinds, hidden: hidden)
        let view = size.map { AnyView(post.environment(\.pictureSize, $0)) } ?? AnyView(post)
        return UIHostingController(rootView: view)
            .sizeThatFits(in: CGSize(width: 400, height: CGFloat.greatestFiniteMagnitude)).height
    }

    /// A quarter of the width less the three gaps between four, and 4:3.
    private let tile: CGFloat = (400 - 12) / 4 * 3 / 4

    @Test func theChoiceIsKeptForTheDeviceUnderOneName() {
        #expect(PictureSize.key == "display.pictureSize")
        #expect(PictureSize(rawValue: "small") == .small && PictureSize(rawValue: "large") == .large)
    }

    @Test func withoutAChoiceAPictureIsAsWideAsThePost() {
        #expect(EnvironmentValues().pictureSize == .large)
        #expect(abs(height([.image], nil) - 225) < 1)
        #expect(height([.image], .large) == height([.image], nil))
    }

    @Test(arguments: 1...4) func smallPicturesStandInOneRowOfEqualTiles(count: Int) {
        let kinds = Array([MediaKind.image, .video, .gifv, .image].prefix(count))
        #expect(abs(height(kinds, .small) - tile) < 1)
    }

    @Test func soundsAndFilesAreNeverSmall() {
        #expect(height([.audio], .small) == height([.audio], .large))
        #expect(abs(height([.image, .audio], .small) - (tile + 6 + 225)) < 1)
    }

    @Test func theButtonThatShowsHiddenPicturesStandsBelowTheTiles() {
        #expect(height([.image], .small, hidden: true) >= tile + 6 + 44)
    }
}
