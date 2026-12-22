package dev.mycroblog.core.social

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Tag
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import dev.mycroblog.core.designsystem.RowDialogHost
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.ActionKind
import dev.mycroblog.core.model.PendingAction
import dev.mycroblog.core.model.PostContentParser
import dev.mycroblog.core.model.PostCounts
import dev.mycroblog.core.model.PostRecord
import dev.mycroblog.core.model.PostState
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialAction
import dev.mycroblog.core.model.SocialActions
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.model.SocialPage
import dev.mycroblog.core.model.Socials
import dev.mycroblog.core.model.TimelineLoad
import dev.mycroblog.core.model.TimelinePost
import dev.mycroblog.core.model.TimelineStore
import java.lang.reflect.Proxy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What a change of one post draws again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class FeedDrawingTest {
    @get:Rule(order = 0)
    val drawn = Drawn()

    @get:Rule(order = 1)
    val compose = createComposeRule()

    private val context = ReaderContext("https://example.social", "me")

    /** The same as before in new objects, as the store tells it. */
    private fun post(number: Int, text: String = "post $number") = TimelinePost(
        "$number",
        null,
        Account("author", emptyList(), "@author", null, emptyList(), null),
        PostRecord(
            "$number", "author", null, 0, null, null, PostContentParser.parsePlainText(text, emptyList()), false,
            emptyList(), 0, false, PostCounts(0, 0, 0), emptyList(),
        ),
    )

    private fun page(changed: String = "post 2") =
        SocialPage(loaded = true, posts = listOf(post(1), post(2, changed), post(3)))

    private val stored = MutableStateFlow(page())
    private val opened = MutableStateFlow(emptyMap<String, PostState>())
    private val queue = MutableStateFlow(emptyList<PendingAction>())
    private val answer = CompletableDeferred<TimelineLoad>()

    private inline fun <reified T : Any> unused(): T = T::class.java.cast(
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
            error("${method.name} is not expected")
        },
    )!!

    private val socials = object : Socials by unused() {
        override fun observe(context: ReaderContext, feed: SocialFeed) = stored
        override suspend fun load(context: ReaderContext, feed: SocialFeed, older: Boolean) = TimelineLoad.Loaded
    }
    private val timelines = object : TimelineStore by unused() {
        override fun postStates(context: ReaderContext) = opened
    }
    private val actions = object : SocialActions by unused() {
        override fun pending(context: ReaderContext) = queue
        override suspend fun act(context: ReaderContext, action: SocialAction) = answer.await()
    }
    private val model = SocialViewModel(socials, actions, Writes(SignedIn(context)), timelines)

    /** How often [name] runs because of [change]. */
    private fun runs(name: String, change: () -> Unit): Int {
        compose.waitForIdle()
        drawn.reset()
        change()
        compose.waitForIdle()
        return drawn.count(name)
    }

    @Test
    fun onlyTheRowOfTheChangedPostIsDrawnAgain() {
        val empty = EmptyFeed("Nothing here", Icons.Outlined.Tag)
        compose.setContent {
            MaterialTheme {
                FeedPane(context, SocialFeed(SocialKind.BOOKMARKS), model, empty, FeedRows())
            }
        }
        assertEquals(3, drawn.count("FeedPost"))
        assertEquals(1, runs("FeedPost") { stored.value = page("another text") })
        compose.onNodeWithText("another text").assertExists()
        assertEquals(1, runs("FeedPost") { opened.value = mapOf("3" to PostState(contentOpen = true)) })
        assertEquals(1, runs("SocialPost") { opened.value = emptyMap() })
    }

    @Test
    fun onlyTheActionsOfThePostThatIsActedOnAreDrawnAgain() {
        compose.setContent {
            MaterialTheme {
                RowDialogHost {
                    Column { for (post in page().posts) Actions(context, post.post, model) }
                }
            }
        }
        assertEquals(3, drawn.count("Actions"))
        val favourite = PendingAction("queued", SocialAction(ActionKind.FAVOURITE, "2"), false)
        assertEquals(1, runs("Actions") { queue.value = listOf(favourite) })
        assertEquals(1, runs("Actions") { model.act(context, SocialAction(ActionKind.BOOST, "1")) })
        assertEquals(1, runs("Actions") { answer.complete(TimelineLoad.Loaded) })
    }
}
