package dev.mycroblog.feature.timeline.impl

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.navigation3.runtime.NavKey
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.internal.GeneratedComponent
import dagger.hilt.internal.GeneratedComponentManager
import dev.mycroblog.core.designsystem.DeviceDisplay
import dev.mycroblog.core.designsystem.LocalDeviceDisplay
import dev.mycroblog.core.designsystem.LocalReaderActions
import dev.mycroblog.core.designsystem.ReaderActions
import dev.mycroblog.core.designsystem.RowDialogHost
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.Accounts
import dev.mycroblog.core.model.Article
import dev.mycroblog.core.model.PendingAction
import dev.mycroblog.core.model.PostContentParser
import dev.mycroblog.core.model.PostCounts
import dev.mycroblog.core.model.PostRecord
import dev.mycroblog.core.model.PostVisibility
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ShownContext
import dev.mycroblog.core.model.SignedInAccount
import dev.mycroblog.core.model.SocialAction
import dev.mycroblog.core.model.SocialActions
import dev.mycroblog.core.model.Socials
import dev.mycroblog.core.model.TimelineLoad
import dev.mycroblog.core.model.TimelinePost
import dev.mycroblog.core.model.TimelineStore
import dev.mycroblog.core.social.FeedPost
import dev.mycroblog.core.social.SocialViewModel
import dev.mycroblog.core.social.Writes
import dev.mycroblog.feature.profile.api.AccountProfileKey
import dev.mycroblog.feature.timeline.api.ComposeKey
import java.lang.reflect.Proxy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The menu of a post in a list, in both layouts, offers and does what that of the opened post does (#247). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h1600dp-mdpi")
class PostMenusTest {
    @get:Rule val compose = createEmptyComposeRule()

    /** An activity of an app whose Hilt makes no model, so that the rows find the one of the [owner]. */
    class Screen :
        ComponentActivity(),
        GeneratedComponentManager<Any> {
        override fun generatedComponent(): Any = Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(
                GeneratedComponent::class.java,
                Class.forName("dagger.hilt.android.internal.lifecycle.HiltViewModelFactory\$ActivityCreatorEntryPoint"),
            ),
        ) { _, method, _ -> if (method.name == "getViewModelKeys") emptyMap<Class<*>, Boolean>() else null }
    }

    private val screen = Robolectric.buildActivity(Screen::class.java)

    @After fun close() = screen.close()

    private val context = ReaderContext("https://example.social", "me")
    private val account = SignedInAccount(context.origin, "me", "me", "Me", null)
    private val display = DeviceDisplay(ApplicationProvider.getApplicationContext())
    private val opened = mutableListOf<NavKey>()
    private val sent = mutableListOf<String>()
    private var shown by mutableStateOf<TimelinePost?>(null)

    private inline fun <reified T : Any> unused(): T = T::class.java.cast(
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
            error("${method.name} is not expected")
        },
    )!!

    private val accounts = object : Accounts {
        override val accounts = flowOf(listOf(account))
        override val shown = emptyFlow<ShownContext>()
        override suspend fun show(account: SignedInAccount) = Unit
        override suspend fun showGuest(context: ReaderContext) = Unit
        override suspend fun signOut(account: SignedInAccount) = Unit
    }
    private val actions = object : SocialActions by unused() {
        override fun pending(context: ReaderContext) = MutableStateFlow(emptyList<PendingAction>())
        override suspend fun act(context: ReaderContext, action: SocialAction): TimelineLoad {
            sent += "${action.kind} ${action.id}"
            return TimelineLoad.Loaded
        }
    }

    /** The screen's model, made before the rows ask Hilt for it. */
    private val owner = object : ViewModelStoreOwner {
        override val viewModelStore = ViewModelStore()
    }

    private fun post(author: String, change: PostRecord.() -> PostRecord = { this }) = TimelinePost(
        "post",
        null,
        Account(author, emptyList(), "@$author@other.example", null, emptyList(), null),
        PostRecord(
            "post", author, null, 0, "https://example.social/@$author/post", null,
            PostContentParser.parsePlainText("the text", emptyList()), false, emptyList(), 0, false,
            PostCounts(0, 0, 0), emptyList(), visibility = PostVisibility.PUBLIC, allowsQuote = true,
        ).change(),
    )

    private fun show(post: TimelinePost, compact: Boolean = false) {
        shown = post
        display.chooseCompactPosts(compact)
        val model = SocialViewModel(unused<Socials>(), actions, Writes(accounts), unused<TimelineStore>())
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = model as T
        }
        ViewModelProvider(owner.viewModelStore, factory)[SocialViewModel::class.java]
        val reader = ReaderActions(account, {}, {}, {}, {}, {}, {}, emptyFlow())
        screen.setup().get().setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalViewModelStoreOwner provides owner,
                    LocalDeviceDisplay provides display,
                    LocalReaderActions provides reader,
                ) {
                    RowDialogHost {
                        PostMenus({ opened += it }) {
                            shown?.let { FeedPost(it, context, false, {}, false, {}, {}, { _, _ -> }) }
                        }
                    }
                }
            }
        }
    }

    private fun open() = compose.onNodeWithContentDescription("More options").performClick()

    private fun items(): List<String> = compose.onAllNodes(hasAnyAncestor(isPopup())).fetchSemanticsNodes()
        .sortedBy { it.boundsInRoot.top }
        .flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }

    private val others = listOf(
        "Quote", "Bookmark", "Open profile", "Share", "Copy link", "Open original page", "Translate", "Reactions",
        "Mute thread", "Mute author", "Mute server", "Block author", "Report post",
    )

    @Test
    fun aPostOfAnotherAccountOffersEverythingInAList() {
        show(post("author"))
        open()
        assertEquals(others, items())
        compose.onNodeWithText("Open profile").performClick()
        compose.runOnIdle { assertEquals(listOf<NavKey>(AccountProfileKey("author")), opened) }
        open()
        compose.onNodeWithText("Mute thread").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("MUTE_THREAD post"), sent) }
    }

    @Test
    fun aLongPressOnACompactRowOffersTheSame() {
        show(post("author"), compact = true)
        compose.onNodeWithText("the text").performTouchInput { longClick() }
        assertEquals(others, items())
    }

    @Test
    fun theReadersOwnPostIsEditedAndDeletedFromTheList() {
        show(post("me") { copy(edited = true, reaction = "\uD83D\uDC4D") })
        open()
        assertEquals(
            listOf(
                "Quote", "Bookmark", "Open profile", "Share", "Copy link", "Open original page", "Translate",
                "Edit history", "Reactions", "Remove your reaction \uD83D\uDC4D", "Quotes", "Edit post",
                "Pin to profile", "Mute thread", "Delete and redraft", "Delete post",
            ),
            items(),
        )
        compose.onNodeWithText("Edit post").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(listOf<NavKey>(ComposeKey(context.origin, "me", editPostId = "post")), opened)
        }
        open()
        compose.onNodeWithText("Delete post").performScrollTo().performClick()
        // The question stays, and is about the same post, when the row leaves the list.
        shown = null
        compose.onNodeWithText("Permanently delete this post?").assertIsDisplayed()
        compose.onNodeWithText("Delete post").performClick()
        compose.runOnIdle { assertEquals(listOf("DELETE post"), sent) }
        compose.onAllNodes(isPopup()).assertCountEquals(0)
    }

    @Test
    fun theReadersOwnPostOfAnEventAndArticleAreRedraftedUnlessPartOfThemIsUnknown() {
        show(post("me") { copy(eventId = "event") })
        open()
        compose.onNodeWithText("Delete and redraft").assertExists()
        shown = post("me") { copy(article = Article("Title", "")) }
        compose.onNodeWithText("Delete and redraft").assertExists()
        shown = post("me") { copy(omittedMediaCount = 1) }
        compose.onNodeWithText("Delete and redraft").assertDoesNotExist()
    }
}
