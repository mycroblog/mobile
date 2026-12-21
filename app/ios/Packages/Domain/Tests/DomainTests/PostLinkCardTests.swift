import Domain
import Foundation
import Testing

struct PostLinkCardTests {
    private let destination = URL(string: "https://example.org/news")!
    private let image = URL(string: "https://example.org/cover.jpg")!

    @Test func letsTheCardWidthWrapPageMetadata() {
        let card = PostLinkCard(
            url: destination, title: "  One\n  two\tthree ", description: "\r\nFirst\u{00a0}paragraph\n  continued  ",
            site: " News\n · Author ", image: image, alt: nil)
        let large = card.preview(small: false, hideImage: false)
        #expect(large.title == "One two three")
        #expect(large.summary == "First paragraph continued")
        #expect(large.site == "News · Author")
        #expect(large.banner == image)
        #expect(large.thumbnail == nil)

        let small = card.preview(small: true, hideImage: false)
        #expect(small.title == large.title)
        #expect(small.summary == nil)
        #expect(small.thumbnail == image)
        #expect(small.banner == nil)
    }

    @Test(arguments: [true, false])
    func hiddenOrAbsentImagesLeaveTheTextItsFullWidth(small: Bool) {
        for source in [image, nil, URL(string: "file:///cover")] {
            let card = PostLinkCard(
                url: destination, title: " \n", description: "\t", site: " ", image: source, alt: nil)
            let preview = card.preview(small: small, hideImage: source == image)
            #expect(preview.banner == nil)
            #expect(preview.thumbnail == nil)
            #expect(preview.title == destination.absoluteString)
            #expect(preview.summary == nil)
            #expect(preview.site == nil)
        }
    }
}
