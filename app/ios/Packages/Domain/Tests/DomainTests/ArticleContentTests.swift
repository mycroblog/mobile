import Domain
import Testing

struct ArticleContentTests {
    private let body = PostContentParser.blocks(
        html: "<h2>Tea</h2><p><img src=\"https://my.example/a.webp\" alt=\"cup\" width=\"4\" height=\"2\"></p>"
            + "<table><tr><th>a</th><th>b</th></tr><tr><td>1</td><td>2</td></tr></table>", emojis: [])

    @Test func theImagesOfTheTextFollowTheMediaInTheViewer() throws {
        var post = Post(id: "p", accountID: "a", createdAt: .now, content: body)
        post.media = [MediaAttachment(id: "cover", kind: .image, description: nil, preview: nil, blurhash: nil)]
        #expect(post.viewerMedia.map(\.id) == ["cover", "https://my.example/a.webp"])
        let image = try #require(post.viewerMedia.last)
        #expect(image.description == "cup")
        #expect(image.aspectRatio == 2)
    }

    @Test func aBlockReadsAsText() {
        #expect(body.map(\.plainText) == ["Tea", "cup", "a · b\n1 · 2"])
    }
}
