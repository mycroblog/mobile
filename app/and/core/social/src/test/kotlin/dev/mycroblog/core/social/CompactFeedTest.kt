package dev.mycroblog.core.social

import android.app.Application
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Tag
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.test.core.app.ApplicationProvider
import dev.mycroblog.core.designsystem.DeviceDisplay
import dev.mycroblog.core.designsystem.LocalDeviceDisplay
import dev.mycroblog.core.designsystem.LocalReaderActions
import dev.mycroblog.core.designsystem.ReaderActions
import dev.mycroblog.core.designsystem.RowDialogHost
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.PostContentParser
import dev.mycroblog.core.model.PostCounts
import dev.mycroblog.core.model.PostRecord
import dev.mycroblog.core.model.PostState
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SignedInAccount
import dev.mycroblog.core.model.SocialActions
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.model.SocialPage
import dev.mycroblog.core.model.Socials
import dev.mycroblog.core.model.TimelineLoad
import dev.mycroblog.core.model.TimelinePost
import dev.mycroblog.core.model.TimelineStore
import java.lang.reflect.Proxy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A list of posts of the account under the choice of the compact layout (#246). Its rows offer no actions here, as
 * those of a reader who is signed out: the screen around the list gives it none.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h800dp-mdpi")
class CompactFeedTest {
    @get:Rule val compose = createComposeRule()

    private val context = ReaderContext("https://example.social", "me")
    private val display = DeviceDisplay(ApplicationProvider.getApplicationContext())
    private val opened = mutableListOf<String>()
    private val counts = hasContentDescription("5 replies, 6 boosts, 7 favourites")

    private fun post(number: Int) = TimelinePost(
        "$number",
        null,
        Account("author", emptyList(), "@author", null, emptyList(), null),
        PostRecord(
            "$number", "author", null, 0, null, null, PostContentParser.parsePlainText("post $number", emptyList()),
            false, emptyList(), 0, false, PostCounts(5, 6, 7), emptyList(),
        ),
    )

    private inline fun <reified T : Any> unused(): T = T::class.java.cast(
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
            error("${method.name} is not expected")
        },
    )!!

    private val socials = object : Socials by unused() {
        override fun observe(context: ReaderContext, feed: SocialFeed) =
            MutableStateFlow(SocialPage(loaded = true, posts = List(3) { post(it + 1) }))

        override suspend fun load(context: ReaderContext, feed: SocialFeed, older: Boolean) = TimelineLoad.Loaded
    }
    private val timelines = object : TimelineStore by unused() {
        override fun postStates(context: ReaderContext) = MutableStateFlow(emptyMap<String, PostState>())
    }
    private val actions = object : SocialActions by unused() {
        override fun pending(context: ReaderContext) = emptyFlow<Nothing>()
    }

    private val model = SocialViewModel(socials, actions, Writes(SignedIn(context)), timelines)

    /** The screen of a reader who is signed in, which lets the rows reply, quote and open a profile. */
    private val signedIn = ReaderActions(
        SignedInAccount(context.origin, "me", "me", "Me", null),
        switchAccount = {},
        compose = {},
        quote = {},
        profile = {},
        hashtag = {},
        voice = {},
        reselected = emptyFlow(),
    )

    private fun open(embedded: Boolean = false) = compose.setContent {
        MaterialTheme {
            CompositionLocalProvider(
                LocalDeviceDisplay provides display,
                LocalReaderActions provides signedIn.takeIf { embedded },
            ) {
                RowDialogHost {
                    if (embedded) {
                        SocialPost(post(2), { opened += it }, { _, _ -> }, context, actions = false, model = model)
                    } else {
                        val empty = EmptyFeed("Nothing here", Icons.Outlined.Tag)
                        FeedPane(context, SocialFeed(SocialKind.BOOKMARKS), model, empty, FeedRows({ opened += it }))
                    }
                }
            }
        }
    }

    private val compactRow = SemanticsMatcher("is a compact row") {
        it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("compact-post-") == true
    }
    private val revealed = SemanticsMatcher("is a revealed action") {
        it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("swipe-") == true
    }

    /** What a screen reader and a long press are offered anywhere in the row. */
    private val offersActions = SemanticsMatcher("offers the actions of a post") {
        it.config.contains(SemanticsActions.CustomActions) || it.config.contains(SemanticsActions.OnLongClick)
    }

    private fun assertAsBefore() {
        compose.onAllNodes(compactRow).assertCountEquals(0)
        compose.onAllNodes(counts).assertCountEquals(3)
    }

    private fun assertCompact() {
        for (id in 1..3) compose.onNodeWithTag("compact-post-$id").assertIsDisplayed()
        compose.onAllNodes(counts).assertCountEquals(0)
        for (id in 1..3) compose.onNodeWithText("post $id").assertIsDisplayed()
    }

    @Test
    fun withTheSettingOffTheRowsAreAsBefore() {
        open()
        assertAsBefore()
        compose.onNodeWithText("post 2").performTouchInput { longClick() }
        compose.onAllNodes(isPopup()).assertCountEquals(0)
        compose.onAllNodes(revealed).assertCountEquals(0)
        compose.onAllNodes(offersActions).assertCountEquals(0)
        opened.clear()
        compose.onNodeWithText("post 2").performClick()
        compose.runOnIdle { assertEquals(listOf("2"), opened) }
    }

    @Test
    fun aChangeOfTheSettingShowsInTheOpenListAtOnce() {
        open()
        assertAsBefore()
        compose.runOnIdle { display.chooseCompactPosts(true) }
        assertCompact()
        compose.runOnIdle { display.chooseCompactPosts(false) }
        assertAsBefore()
    }

    private fun assertNoSwipeAndNoMenu() {
        val row = compose.onNodeWithTag("compact-post-2")
        row.performTouchInput { swipeLeft() }
        compose.onAllNodes(revealed).assertCountEquals(0)
        row.performTouchInput { swipeRight() }
        compose.onAllNodes(revealed).assertCountEquals(0)
        compose.onNodeWithText("post 2").performTouchInput { longClick() }
        compose.onAllNodes(isPopup()).assertCountEquals(0)
        compose.onAllNodes(offersActions).assertCountEquals(0)
        opened.clear()
        compose.onNodeWithText("post 2").performClick()
        compose.runOnIdle { assertEquals(listOf("2"), opened) }
    }

    @Test
    fun aCompactRowThatOffersNoActionsHasNoSwipeAndNoMenu() {
        open()
        compose.runOnIdle { display.chooseCompactPosts(true) }
        assertCompact()
        assertNoSwipeAndNoMenu()
    }

    @Test
    fun aPostThatAnotherEntryShowsWithoutActionsHasNoSwipeAndNoMenu() {
        display.chooseCompactPosts(true)
        open(embedded = true)
        compose.onNodeWithTag("compact-post-2").assertIsDisplayed()
        compose.onAllNodes(counts).assertCountEquals(0)
        assertNoSwipeAndNoMenu()
    }
}
