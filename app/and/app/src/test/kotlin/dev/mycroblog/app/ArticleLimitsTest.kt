package dev.mycroblog.app

import android.app.Application
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import dev.mycroblog.core.designsystem.post.ArticleBlocks
import dev.mycroblog.core.model.PostContentParser
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What an author, or another server, may write without a limit. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "xxhdpi")
class ArticleLimitsTest {
    @get:Rule
    val compose = createComposeRule()

    private fun shows(html: String) {
        compose.setContent {
            MaterialTheme {
                LazyColumn {
                    item { ArticleBlocks(PostContentParser.parseHtml("<p>before</p>$html", emptyList()), emptyList()) }
                }
            }
        }
        compose.onNodeWithText("before").assertIsDisplayed()
    }

    @Test
    fun anImageFarTallerThanWide() = shows("""<img src="https://my.example/a.webp" width="1" height="99999">""")

    @Test
    fun anImageFarWiderThanTall() = shows("""<img src="https://my.example/a.webp" width="99999" height="1">""")

    @Test
    fun aTableOfAThousandColumns() = shows("<table><tr>${"<td>x</td>".repeat(1000)}</tr></table>")
}
