package dev.mycroblog.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class PostLinkTest {
    private val post = PostRecord(
        id = "1", accountId = "2", boostId = null, createdAt = 0, url = null, contentWarning = null,
        content = emptyList(), sensitive = false, media = emptyList(), omittedMediaCount = 0, edited = false,
        counts = PostCounts(0, 0, 0), emojis = emptyList(),
    )

    private fun hashtag(href: String) = (post.inApp(RunLink(LinkType.HASHTAG, href)) as PostLink.Hashtag?)?.name

    @Test
    fun theNameOfAHashtagIsTheLastPartOfItsAddress() {
        assertEquals("cats", hashtag("https://my.example/tags/cats"))
        assertEquals("cats", hashtag("https://my.example/tags/cats/?page=2#top"))
        assertEquals("猫", hashtag("https://my.example/tags/%E7%8C%AB"))
        assertEquals("猫", hashtag("https://my.example/tags/猫"))
    }

    @Test
    fun anAddressWithoutANameIsNoHashtag() {
        listOf(
            "https://my.example",
            "https://my.example/",
            "https://my.example/tags/%2E%2E",
            "https://my.example/a%2Fb",
            "not a url",
        )
            .forEach { assertEquals(it, null, hashtag(it)) }
    }
}
