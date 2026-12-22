package dev.mycroblog.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class ArticleTest {
    private val body = PostContentParser.parseHtml(
        "<h2>Tea</h2><p><img src=\"https://my.example/a.webp\" alt=\"cup\" width=\"4\" height=\"2\"></p>" +
            "<table><tr><th>a</th><th>b</th></tr><tr><td>1</td><td>2</td></tr></table>",
        emptyList(),
    )

    @Test
    fun theImagesOfTheBodyAreMediaOfTheViewer() {
        val image = Article("Title", "Summary", body).images.single()
        assertEquals("https://my.example/a.webp", image.url)
        assertEquals("cup", image.description)
        assertEquals(2f, image.aspectRatio)
    }

    @Test
    fun aBlockReadsAsText() {
        assertEquals(listOf("Tea", "cup", "a · b\n1 · 2"), body.map { it.plainText })
    }
}
