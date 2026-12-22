package dev.mycroblog.core.social

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.PostCounts
import dev.mycroblog.core.model.PostRecord
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialActions
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialMessage
import dev.mycroblog.core.model.SocialPage
import dev.mycroblog.core.model.Socials
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.TimelineLoad
import dev.mycroblog.core.model.TimelinePost
import dev.mycroblog.core.model.TimelineStore
import java.lang.reflect.Proxy
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A message that arrives while its conversation is on the screen is read. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class OpenConversationTest {
    @get:Rule
    val compose = createComposeRule()

    private val context = ReaderContext("https://example.social", "me")
    private val stored = MutableStateFlow(SocialPage())
    private val owner = object : LifecycleOwner {
        override val lifecycle = LifecycleRegistry(this)
    }
    private var posts by mutableStateOf(setOf("1"))
    private var answer: TimelineLoad = TimelineLoad.Loaded
    private val read = mutableListOf<String>()

    private inline fun <reified T : Any> unused(): T = T::class.java.cast(
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
            error("${method.name} is not expected")
        },
    )!!

    private val socials = object : Socials by unused() {
        override fun observe(context: ReaderContext, feed: SocialFeed) = stored
        override suspend fun conversation(context: ReaderContext, id: String, hide: Boolean): TimelineLoad {
            read += id
            if (answer == TimelineLoad.Loaded) {
                stored.value = SocialPage(
                    messages = stored.value.messages.map { if (it.id == id) it.copy(unread = false) else it },
                )
            }
            return answer
        }
    }

    private fun message(conversation: String, post: String): SocialMessage {
        val author = Account("other", emptyList(), "@other", null, emptyList(), null)
        val record = PostRecord(
            post, "other", null, 0, null, null, emptyList(), false, emptyList(), 0, false, PostCounts(0, 0, 0),
            emptyList(),
        )
        return SocialMessage(conversation, listOf(author), TimelinePost(post, null, author, record), true)
    }

    private fun receive(vararg messages: SocialMessage) {
        stored.value = SocialPage(messages = messages.toList())
        compose.waitForIdle()
    }

    private fun enter(state: Lifecycle.State) = compose.runOnUiThread { owner.lifecycle.currentState = state }

    @Before
    fun open() {
        enter(Lifecycle.State.RESUMED)
        val model =
            SocialViewModel(socials, unused<SocialActions>(), Writes(SignedIn(context)), unused<TimelineStore>())
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                OpenConversation(context, posts, model)
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun aMessageThatArrivesInTheOpenConversationIsRead() {
        receive(message("a", "2"), message("b", "9"))
        assertEquals(emptyList<String>(), read)
        // It joins the thread after the list of conversations.
        posts = setOf("1", "2")
        compose.waitForIdle()
        assertEquals(listOf("a"), read)
        posts = setOf("1", "2", "3")
        receive(message("a", "3"), message("b", "9"))
        assertEquals(listOf("a", "a"), read)
    }

    @Test
    fun aMessageIsNotReadBeforeTheReaderLooksAtIt() {
        enter(Lifecycle.State.STARTED)
        receive(message("a", "1"))
        assertEquals(emptyList<String>(), read)
        enter(Lifecycle.State.RESUMED)
        compose.waitForIdle()
        assertEquals(listOf("a"), read)
    }

    @Test
    fun aRequestThatFailedIsMadeAgainOnReturn() {
        answer = TimelineLoad.Failed(TimelineFailure.NoAnswer)
        receive(message("a", "1"))
        assertEquals(listOf("a"), read)
        enter(Lifecycle.State.STARTED)
        answer = TimelineLoad.Loaded
        enter(Lifecycle.State.RESUMED)
        compose.waitForIdle()
        assertEquals(listOf("a", "a"), read)
        assertEquals(false, stored.value.messages.single().unread)
    }
}
