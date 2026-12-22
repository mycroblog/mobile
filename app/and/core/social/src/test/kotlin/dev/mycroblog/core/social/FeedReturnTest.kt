package dev.mycroblog.core.social

import android.app.Application
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Tag
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import dev.mycroblog.core.model.OpenLists
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialActions
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.model.SocialPage
import dev.mycroblog.core.model.SocialTag
import dev.mycroblog.core.model.Socials
import dev.mycroblog.core.model.TimelineLoad
import dev.mycroblog.core.model.TimelineStore
import java.lang.reflect.Proxy
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Where a feed of the account stands when its reader comes back to it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class FeedReturnTest {
    @get:Rule
    val compose = createComposeRule()

    private val context = ReaderContext("https://example.social", "me")
    private val stored = MutableSharedFlow<SocialPage>(replay = 1)
    private val lists = OpenLists()
    private var shown by mutableStateOf(true)

    private inline fun <reified T : Any> unused(): T = T::class.java.cast(
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
            error("${method.name} is not expected")
        },
    )!!

    private val socials = object : Socials by unused() {
        override fun observe(context: ReaderContext, feed: SocialFeed) = stored
        override suspend fun load(context: ReaderContext, feed: SocialFeed, older: Boolean) = TimelineLoad.Loaded
    }

    @Before
    fun open() {
        // The entry of the back stack keeps the model while another screen covers it.
        val model =
            SocialViewModel(socials, unused<SocialActions>(), Writes(SignedIn(context)), unused<TimelineStore>(), lists)
        val empty = EmptyFeed("Nothing here", Icons.Outlined.Tag)
        compose.setContent {
            MaterialTheme {
                val entries = rememberSaveableStateHolder()
                if (shown) {
                    entries.SaveableStateProvider("tags") {
                        FeedPane(context, SocialFeed(SocialKind.FOLLOWED_TAGS), model, empty, FeedRows())
                    }
                }
            }
        }
    }

    @Test
    fun theListStaysWhereItWasLeft() {
        stored.tryEmit(SocialPage(loaded = true, tags = List(100) { SocialTag("tag$it", 0) }))
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(60)
        compose.onNodeWithText("#tag60").assertIsDisplayed()
        shown = false
        compose.waitForIdle()
        // The store does not cut the part that is covered.
        val place = lists.places(context.key, SocialFeed(SocialKind.FOLLOWED_TAGS).key).single()
        assertTrue("tag60" in place && "tag0" !in place)
        shown = true
        compose.onNodeWithText("#tag60").assertIsDisplayed()
    }

    @Test
    fun aListThatWasNotReadYetDoesNotSayThatItIsEmpty() {
        compose.onNodeWithText("Nothing here").assertDoesNotExist()
        stored.tryEmit(SocialPage(loaded = true))
        compose.onNodeWithText("Nothing here").assertIsDisplayed()
    }
}
