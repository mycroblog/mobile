package dev.mycroblog.core.designsystem

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performFirstLinkClick
import dev.mycroblog.core.designsystem.post.ArticleBlocks
import dev.mycroblog.core.designsystem.post.PostItem
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.Article
import dev.mycroblog.core.model.BlockType
import dev.mycroblog.core.model.ContentBlock
import dev.mycroblog.core.model.LinkType
import dev.mycroblog.core.model.PostCounts
import dev.mycroblog.core.model.PostLink
import dev.mycroblog.core.model.PostRecord
import dev.mycroblog.core.model.RunLink
import dev.mycroblog.core.model.TextRun
import dev.mycroblog.core.model.TimelinePost
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Where a tap on a link in the text of a post leads. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PostLinksTest {
    @get:Rule val compose = createComposeRule()

    private val inApp = mutableListOf<PostLink>()
    private val inBrowser = mutableListOf<String>()
    private val browser = object : UriHandler {
        override fun openUri(uri: String) {
            inBrowser += uri
        }
    }

    private fun line(text: String, type: LinkType, href: String, block: BlockType = BlockType.PARAGRAPH) =
        ContentBlock(block, listOf(TextRun(text, link = RunLink(type, href))))

    private val alice = line("@alice", LinkType.MENTION, "https://my.example/@alice")
    private val stranger = line("@stranger", LinkType.MENTION, "https://far.example/@stranger")
    private val cats = line("#cats", LinkType.HASHTAG, "https://my.example/tags/cats")
    private val page = line("a page", LinkType.URL, "https://my.example/tags/cats")

    private fun show(block: ContentBlock, article: Boolean = false, signedIn: Boolean = true) {
        val post = PostRecord(
            id = "1", accountId = "2", boostId = null, createdAt = 0, url = null, contentWarning = null,
            content = if (article) emptyList() else listOf(block),
            sensitive = false, media = emptyList(), omittedMediaCount = 0, edited = false,
            counts = PostCounts(0, 0, 0), emojis = emptyList(),
            article = if (article) Article("Title", "", listOf(block)) else null,
            mentionLinks = mapOf("https://my.example/@alice" to "3"),
        )
        val author = Account("2", listOf(TextRun("Bob")), "@bob", null, emptyList(), null)
        compose.setContent {
            CompositionLocalProvider(LocalUriHandler provides browser) {
                MaterialTheme {
                    PostItem(
                        TimelinePost("1", null, author, post),
                        true,
                        {},
                        true,
                        {},
                        onOpenLink = if (signedIn) ({ inApp += it }) else null,
                        article = if (article) ({ ArticleBlocks(listOf(block), emptyList()) }) else null,
                    )
                }
            }
        }
        compose.onNode(hasText(block.plainText)).performFirstLinkClick()
        compose.waitForIdle()
    }

    private fun opened(app: List<PostLink>, web: List<String> = emptyList()) {
        assertEquals(app, inApp)
        assertEquals(web, inBrowser)
    }

    @Test
    fun aHashtagOpensItsTimeline() {
        show(cats)
        opened(listOf(PostLink.Hashtag("cats")))
    }

    @Test
    fun aMentionOpensTheProfileOfTheAccountTheServerNames() {
        show(alice)
        opened(listOf(PostLink.Profile("3")))
    }

    @Test
    fun aMentionTheServerDoesNotNameOpensInTheBrowser() {
        show(stranger)
        opened(emptyList(), listOf("https://far.example/@stranger"))
    }

    @Test
    fun anyOtherLinkOpensInTheBrowser() {
        show(page)
        opened(emptyList(), listOf("https://my.example/tags/cats"))
    }

    @Test
    fun theBodyOfAnArticleDoesTheSame() {
        show(cats, article = true)
        opened(listOf(PostLink.Hashtag("cats")))
    }

    @Test
    fun aHeadingOfAnArticleDoesTheSame() {
        show(alice.copy(type = BlockType.HEADING, level = 2), article = true)
        opened(listOf(PostLink.Profile("3")))
    }

    @Test
    fun aGuestReadsAHashtagInTheBrowser() {
        show(cats, signedIn = false)
        opened(emptyList(), listOf("https://my.example/tags/cats"))
    }
}
