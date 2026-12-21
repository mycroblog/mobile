package dev.mycroblog.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PostLinkCardTest {
    private val destination = "https://example.org/news"
    private val image = "https://example.org/cover.jpg"

    @Test
    fun letsTheCardWidthWrapPageMetadata() {
        val card = PostLinkCard(
            destination,
            "  One\n  two\tthree ",
            "\r\nFirst\u00a0paragraph\n  continued  ",
            " News\n · Author ",
            image,
            null,
        )
        val large = card.preview(small = false, hideImage = false)
        assertEquals("One two three", large.title)
        assertEquals("First paragraph continued", large.summary)
        assertEquals("News · Author", large.site)
        assertEquals(image, large.banner)
        assertNull(large.thumbnail)

        val small = card.preview(small = true, hideImage = false)
        assertEquals(large.title, small.title)
        assertNull(small.summary)
        assertEquals(image, small.thumbnail)
        assertNull(small.banner)
    }

    @Test
    fun hiddenOrAbsentImagesLeaveTheTextItsFullWidth() {
        for (small in listOf(true, false)) {
            for (source in listOf(image, null, "file:///cover")) {
                val card = PostLinkCard(destination, " \n", "\t", " ", source, null)
                val preview = card.preview(small, hideImage = source == image)
                assertNull(preview.banner)
                assertNull(preview.thumbnail)
                assertEquals(destination, preview.title)
                assertNull(preview.summary)
                assertNull(preview.site)
            }
        }
    }
}
