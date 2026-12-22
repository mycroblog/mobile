package dev.mycroblog.feature.profile.impl

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import dev.mycroblog.core.designsystem.RowDialogHost
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.Accounts
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SignedInAccount
import dev.mycroblog.core.model.SocialActions
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.model.SocialPage
import dev.mycroblog.core.model.SocialProfile
import dev.mycroblog.core.model.Socials
import dev.mycroblog.core.model.TextRun
import dev.mycroblog.core.model.TimelineLoad
import dev.mycroblog.core.model.TimelineStore
import dev.mycroblog.core.social.SocialViewModel
import dev.mycroblog.core.social.Writes
import java.lang.reflect.Proxy
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ProfileScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private inline fun <reified T : Any> unused(): T = T::class.java.cast(
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
            error("${method.name} is not expected")
        },
    )!!

    private val person = MutableStateFlow(SocialPage())
    private val posts = MutableStateFlow(SocialPage())
    private val socials = object : Socials by unused() {
        override fun observe(context: ReaderContext, feed: SocialFeed) =
            if (feed.kind == SocialKind.ACCOUNT) person else posts

        // The server never tells who the person is.
        override suspend fun load(context: ReaderContext, feed: SocialFeed, older: Boolean): TimelineLoad {
            if (feed.kind == SocialKind.ACCOUNT) awaitCancellation()
            posts.value = SocialPage(loaded = true)
            return TimelineLoad.Loaded
        }
    }

    @Test
    fun thePostsAndWhatIsKnownOfThePersonDoNotWaitForTheirProfile() {
        val writes = Writes(
            object : Accounts by unused() {
                override val accounts = flowOf(emptyList<SignedInAccount>())
            },
        )
        val model = SocialViewModel(socials, unused<SocialActions>(), writes, unused<TimelineStore>())
        val reader = ReaderContext("https://example.social", "me")
        compose.setContent {
            MaterialTheme { RowDialogHost { ProfileScreen(reader, "author", null, model, null) {} } }
        }
        compose.onNodeWithText("Posts").assertIsDisplayed()
        compose.onNodeWithText("No posts yet").assertExists()
        val author = Account("author", listOf(TextRun("An author")), "@author", null, emptyList(), null)
        person.value = SocialPage(profile = SocialProfile(author, emptyList(), null, null, null, "An author", null))
        compose.onNodeWithText("An author").assertIsDisplayed()
        compose.onAllNodesWithText("@author").onFirst().assertIsDisplayed()
    }
}
