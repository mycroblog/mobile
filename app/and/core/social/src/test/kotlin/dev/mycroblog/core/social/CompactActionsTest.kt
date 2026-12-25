package dev.mycroblog.core.social

import android.app.Application
import android.content.Intent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performCustomAccessibilityActionWithLabel
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.test.core.app.ApplicationProvider
import dev.mycroblog.core.designsystem.MenuAction
import dev.mycroblog.core.designsystem.OverflowMenu
import dev.mycroblog.core.designsystem.R as DesignR
import dev.mycroblog.core.designsystem.ReadingList
import dev.mycroblog.core.designsystem.RowDialog
import dev.mycroblog.core.designsystem.RowDialogHost
import dev.mycroblog.core.designsystem.post.PostItem
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.ActionKind
import dev.mycroblog.core.model.PendingAction
import dev.mycroblog.core.model.PostContentParser
import dev.mycroblog.core.model.PostCounts
import dev.mycroblog.core.model.PostReaction
import dev.mycroblog.core.model.PostRecord
import dev.mycroblog.core.model.PostVisibility
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialAction
import dev.mycroblog.core.model.SocialActions
import dev.mycroblog.core.model.Socials
import dev.mycroblog.core.model.TimelineLoad
import dev.mycroblog.core.model.TimelinePost
import dev.mycroblog.core.model.TimelineStore
import java.lang.reflect.Proxy
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * What the actions that a swipe reveals on a compact row do, beside the row of actions and its menu of the present
 * layout: each list draws the row "present" in the one and the row "compact" in the other (#246).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h800dp-mdpi")
class CompactActionsTest {
    @get:Rule val compose = createComposeRule()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val context = ReaderContext("https://example.social", "me")
    private val author = Account("author", emptyList(), "@author", null, emptyList(), null)
    private val thumb = "\uD83D\uDC4D"

    private val reply = app.getString(R.string.inline_reply)
    private val react = app.getString(R.string.inline_react)
    private val quote = app.getString(R.string.inline_quote)
    private val share = app.getString(R.string.social_share)
    private val more = app.getString(DesignR.string.menu_more)
    private val boost = listOf(R.string.inline_boost, R.string.inline_unboost).map(app::getString)
    private val favourite = listOf(R.string.inline_favourite, R.string.inline_unfavourite).map(app::getString)
    private val bookmark = listOf(R.string.inline_bookmark, R.string.inline_unbookmark).map(app::getString)
    private val keys = listOf("reply", "boost", "favourite", "react", "quote", "bookmark", "share", "more")
    private val labels = keys.zip(
        listOf(listOf(reply), boost, favourite, listOf(react), listOf(quote), bookmark, listOf(share), listOf(more)),
    ).toMap()

    /** What the rows did: what they asked of their screen, what they sent, and what they opened. */
    private val done = mutableListOf<String>()
    private var entries by mutableStateOf(emptyList<TimelinePost>())
    private val queue = MutableStateFlow(emptyList<PendingAction>())

    /** The items of the menu of the row of actions, and those of the link of its post as an opened post has them. */
    private var items = emptyList<MenuAction>()
    private var link = emptyList<MenuAction>()

    private inline fun <reified T : Any> unused(): T = T::class.java.cast(
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
            error("${method.name} is not expected")
        },
    )!!

    /** The app sends a favourite later and shows it meanwhile; the answer to any other action is in the store. */
    private val actions = object : SocialActions by unused() {
        override fun pending(context: ReaderContext) = queue
        override suspend fun act(context: ReaderContext, action: SocialAction): TimelineLoad {
            done += listOf(action.kind.name, action.id, action.text).filter { it.isNotEmpty() }.joinToString(" ")
            when (action.kind) {
                ActionKind.FAVOURITE, ActionKind.UNFAVOURITE ->
                    queue.value += PendingAction("queued ${queue.value.size}", action, false)

                else -> entries = entries.map {
                    if (it.post.id == action.id) it.copy(post = it.post.answered(action)) else it
                }
            }
            return TimelineLoad.Loaded
        }
    }
    private val model = SocialViewModel(unused<Socials>(), actions, Writes(SignedIn(context)), unused<TimelineStore>())

    private fun PostRecord.answered(action: SocialAction) = when (action.kind) {
        ActionKind.BOOST -> copy(boosted = true)
        ActionKind.UNBOOST -> copy(boosted = false)
        ActionKind.BOOKMARK -> copy(bookmarked = true)
        ActionKind.UNBOOKMARK -> copy(bookmarked = false)
        ActionKind.REACT -> reactedWith(action.text)
        ActionKind.UNREACT -> copy(reaction = null, reactions = reactions.map { it.copy(me = false) })
        else -> this
    }

    /** As the store keeps the reaction of the reader: on the post, and on the reaction among the others. */
    private fun PostRecord.reactedWith(name: String) = copy(
        reaction = name,
        reactions = reactions.map { if (it.name == name) it.copy(count = it.count + 1, me = true) else it },
    )

    private fun record(id: String) = PostRecord(
        id, "author", null, 0, "https://example.social/@author/$id", null,
        PostContentParser.parsePlainText("post $id", emptyList()), false, emptyList(), 0, false,
        PostCounts(5, 6, 7), emptyList(),
        visibility = PostVisibility.PUBLIC, allowsQuote = true, reactions = listOf(PostReaction(thumb, 3)),
    )

    /** The same post once for each layout, as [change] makes it. */
    private fun show(change: PostRecord.() -> PostRecord = { this }) {
        entries = listOf("present", "compact").map { TimelinePost(it, null, author, record(it).change()) }
        compose.setContent { Rows() }
    }

    @Composable
    private fun Rows() = MaterialTheme {
        RowDialogHost {
            RowDialog(ReactionPicker) { about, close ->
                LaunchedEffect(about) {
                    done += "pick for ${about.post}, chosen ${about.chosen}"
                    close()
                }
            }
            link = linkActions(entries.firstOrNull { it.id == "present" }?.post?.url)
            ReadingList(Modifier.fillMaxSize()) {
                items(entries, key = { it.id }) { item ->
                    val post = item.post
                    val compact = item.id != "present"
                    val onQuote = { done += "quote ${post.id}" }
                    val onReply = { done += "reply ${post.id}" }
                    PostItem(
                        item,
                        true,
                        {},
                        true,
                        {},
                        onOpen = { done += "open ${post.id}" },
                        inlineActions = {
                            if (compact) {
                                Actions(context, post, model, onQuote, onReply, compact = true)
                            } else {
                                Actions(context, post, model, onQuote, onReply, menu = {
                                    items = it
                                    OverflowMenu(it)
                                })
                            }
                        },
                        compact = compact,
                        swipe = if (compact) postSwipe(context, post, onQuote, onReply, model) else null,
                    )
                }
            }
        }
    }

    private fun row(id: String = "compact") = compose.onNodeWithTag("compact-post-$id")
    private fun revealed(key: String, id: String = "compact") = compose.onNodeWithTag("swipe-$key-$id")
    private fun header(id: String = "compact") =
        compose.onNode(hasText("@author") and hasAnyAncestor(hasTestTag("compact-post-$id")))

    private fun reveal(key: String, id: String = "compact"): SemanticsNodeInteraction {
        row(id).performTouchInput { if (keys.indexOf(key) < 4) swipeLeft() else swipeRight() }
        return revealed(key, id)
    }

    /** A button of the row of actions, whose description goes on with its count. */
    private fun button(labels: List<String>) = compose.onNode(
        SemanticsMatcher("is the button ${labels.joinToString(" or ")}") { node ->
            val said = node.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()
            labels.any { said == it || said?.startsWith("$it,") == true }
        },
    )

    /** The items of the open menu, from the top. */
    private fun menu(): List<String> = compose.onAllNodes(hasAnyAncestor(isPopup()))
        .fetchSemanticsNodes()
        .sortedBy { it.boundsInRoot.top }
        .flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }

    /** The favourites that waited are sent, and the store holds them. */
    private fun send() = compose.runOnIdle {
        val sent = queue.value.map { it.action }
        queue.value = emptyList()
        entries = entries.map { entry ->
            val last = sent.lastOrNull { it.id == entry.post.id } ?: return@map entry
            entry.copy(post = entry.post.copy(favourited = last.kind == ActionKind.FAVOURITE))
        }
    }

    /** What [key] does in the row of actions and its menu. */
    private fun present(key: String) {
        fun choose(item: MenuAction?) = compose.runOnIdle { item?.takeIf { it.enabled }?.onClick?.invoke() }
        when (key) {
            "reply", "boost", "favourite" -> button(labels.getValue(key)).performTouchInput { click() }
            "react" -> compose.onNodeWithTag("react-present").performTouchInput { click() }
            "share" -> choose(link.firstOrNull { it.label == share })
            "more" -> compose.runOnIdle { done += "menu ${items.map { it.label }}" }
            else -> choose(items.firstOrNull { it.label in labels.getValue(key) })
        }
    }

    /** What [key] does once a swipe revealed it. */
    private fun swiped(key: String) {
        reveal(key).performTouchInput { click() }
        if (key == "more") done += "menu ${menu()}"
    }

    /** What the action [key] does for a screen reader. */
    private fun spoken(key: String) {
        val offered = header().fetchSemanticsNode().config[SemanticsActions.CustomActions].map { it.label }
        header().performCustomAccessibilityActionWithLabel(offered.single { it in labels.getValue(key) })
        if (key == "more") done += "menu ${menu()}"
    }

    /**
     * What each of the eight does by [act], as the row says it with the names of the posts left out. The favourite
     * comes last: the row offers no reaction while one is on its way.
     */
    private fun each(id: String, act: (String) -> Unit): Map<String, List<String>> =
        (keys - "favourite" - "more" + "favourite" + "more").associateWith { key ->
            compose.waitForIdle()
            done.clear()
            act(key)
            compose.waitForIdle()
            generateSequence { shadowOf(app).nextStartedActivity }.forEach { started ->
                val sent = started.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) ?: started
                done += "${sent.action} ${sent.type} ${sent.getStringExtra(Intent.EXTRA_TEXT)}"
            }
            done.map { it.replace(id, "#") }
        }

    private fun assertSame(expected: Map<String, List<String>>, swipe: (String) -> Unit = ::swiped) {
        assertEquals(keys.toSet(), expected.keys)
        val inTheRow = each("present", ::present)
        assertEquals(expected, inTheRow)
        assertEquals(inTheRow, each("compact", swipe))
    }

    private val sharing = "${Intent.ACTION_SEND} text/plain https://example.social/@author/#"

    @Test
    fun eachRevealedActionDoesWhatItsButtonOrItsItemOfTheMenuDoes() {
        show()
        assertSame(
            mapOf(
                "reply" to listOf("reply #"),
                "boost" to listOf("BOOST #"),
                "favourite" to listOf("FAVOURITE #"),
                "react" to listOf("pick for #, chosen null"),
                "quote" to listOf("quote #"),
                "bookmark" to listOf("BOOKMARK #"),
                "share" to listOf(sharing),
                "more" to listOf("menu [$quote, ${bookmark[1]}]"),
            ),
        )
    }

    @Test
    fun eachRevealedActionTakesBackWhatTheReaderDidAsItsButtonDoes() {
        show { copy(boosted = true, favourited = true, bookmarked = true).reactedWith(thumb) }
        assertSame(
            mapOf(
                "reply" to listOf("reply #"),
                "boost" to listOf("UNBOOST #"),
                "favourite" to listOf("UNFAVOURITE #"),
                "react" to listOf("pick for #, chosen $thumb"),
                "quote" to listOf("quote #"),
                "bookmark" to listOf("UNBOOKMARK #"),
                "share" to listOf(sharing),
                "more" to listOf("menu [$quote, ${bookmark[0]}]"),
            ),
        )
    }

    @Test
    fun aScreenReaderPerformsEachOfTheEightWithoutASwipe() {
        show()
        val offered = header().fetchSemanticsNode().config[SemanticsActions.CustomActions].map { it.label }
        assertEquals(listOf(reply, boost[0], favourite[0], react, quote, bookmark[0], share, more), offered)
        assertSame(
            mapOf(
                "reply" to listOf("reply #"),
                "boost" to listOf("BOOST #"),
                "favourite" to listOf("FAVOURITE #"),
                "react" to listOf("pick for #, chosen null"),
                "quote" to listOf("quote #"),
                "bookmark" to listOf("BOOKMARK #"),
                "share" to listOf(sharing),
                "more" to listOf("menu [$quote, ${bookmark[1]}]"),
            ),
            ::spoken,
        )
        compose.onAllNodes(hasTestTag("swipe-more-compact")).assertCountEquals(0)
    }

    @Test
    fun whatThePostDoesNotAllowKeepsItsPlaceDimmedAsInTheRowOfActions() {
        // A post for the followers of another, without a page of its own: no reply, no boost, no quote, no link.
        show { copy(allowsReply = false, visibility = PostVisibility.PRIVATE, allowsQuote = false, url = null) }
        button(listOf(reply)).assertIsNotEnabled()
        button(boost).assertIsNotEnabled()
        button(favourite).assertIsEnabled()
        compose.onNodeWithTag("react-present").assertIsEnabled()

        reveal("reply").assertIsNotEnabled()
        revealed("boost").assertIsNotEnabled()
        revealed("favourite").assertIsEnabled()
        revealed("react").assertIsEnabled()
        reveal("quote").assertIsNotEnabled()
        revealed("share").assertIsNotEnabled()
        revealed("bookmark").assertIsEnabled()
        revealed("more").assertIsEnabled()
        row().performTouchInput { click(centerRight) }

        val offered = header().fetchSemanticsNode().config[SemanticsActions.CustomActions].map { it.label }
        assertEquals(listOf(favourite[0], react, bookmark[0], more), offered)
        assertSame(
            mapOf(
                "reply" to emptyList(),
                "boost" to emptyList(),
                "favourite" to listOf("FAVOURITE #"),
                "react" to listOf("pick for #, chosen null"),
                "quote" to emptyList(),
                "bookmark" to listOf("BOOKMARK #"),
                "share" to emptyList(),
                "more" to listOf("menu [${bookmark[1]}]"),
            ),
        )
    }

    @Test
    fun aLongPressOpensTheMenuThatMoreOpens() {
        show()
        val inTheRow = compose.runOnIdle { items.map { it.label } }
        assertEquals(listOf(quote, bookmark[0]), inTheRow)
        reveal("more").performClick()
        assertEquals(inTheRow, menu())
        compose.onNodeWithText(quote).performClick()
        compose.onAllNodes(isPopup()).assertCountEquals(0)

        compose.onNodeWithText("post compact").performTouchInput { longClick() }
        assertEquals(inTheRow, menu())
        compose.onNodeWithText(bookmark[0]).performClick()
        compose.onAllNodes(isPopup()).assertCountEquals(0)
        header().performTouchInput { longClick() }
        assertEquals(listOf(quote, bookmark[1]), menu())
        compose.runOnIdle { assertEquals(listOf("quote compact", "BOOKMARK compact"), done) }
    }

    @Test
    fun theMarksAndTheRevealedActionsFollowWhatTheReaderDoesAtOnce() {
        show()
        fun marks() = listOf("boosted", "favourited", "bookmarked", "reacted").filter {
            val mark = compose.onAllNodes(hasTestTag("mark-$it-compact"), useUnmergedTree = true)
            mark.fetchSemanticsNodes().isNotEmpty()
        }
        fun taken(key: String) = reveal(key).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Selected) == true
        assertEquals(emptyList<String>(), marks())

        compose.onNodeWithTag("reaction-compact-$thumb").performClick()
        assertEquals(listOf("reacted"), marks())
        reveal("boost").performClick()
        assertEquals(listOf("boosted", "reacted"), marks())
        reveal("bookmark").performClick()
        assertEquals(listOf("boosted", "bookmarked", "reacted"), marks())
        reveal("favourite").performClick()
        // The favourite is still on its way.
        assertEquals(listOf("boosted", "favourited", "bookmarked", "reacted"), marks())
        assertEquals(listOf("boost", "favourite", "react", "bookmark"), keys.filter(::taken))
        compose.runOnIdle {
            assertEquals(listOf("REACT compact $thumb", "BOOST compact", "BOOKMARK compact", "FAVOURITE compact"), done)
        }
        send()
        assertEquals(listOf("boosted", "favourited", "bookmarked", "reacted"), marks())

        reveal("boost").performClick()
        assertEquals(listOf("favourited", "bookmarked", "reacted"), marks())
        compose.onNodeWithTag("reaction-compact-$thumb").performClick()
        assertEquals(listOf("favourited", "bookmarked"), marks())
        reveal("bookmark").performClick()
        assertEquals(listOf("favourited"), marks())
        reveal("favourite").performClick()
        assertEquals(emptyList<String>(), marks())
        assertEquals(emptyList<String>(), keys.filter(::taken))
    }

    @Test
    fun aCompactRowKeepsTheReactionsOfTheRowOfActionsAndLeavesOutItsButtonsAndCounts() {
        show()
        button(listOf(reply)).assertIsDisplayed()
        compose.onNodeWithContentDescription("5 replies", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("6 boosts", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("7 favourites", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("react-present").assertIsDisplayed()
        compose.onNodeWithContentDescription(more).assertIsDisplayed()
        compose.onNodeWithTag("reaction-present-$thumb").assertIsDisplayed().assertIsEnabled()

        val inTheRow = hasAnyAncestor(hasTestTag("compact-post-compact"))
        for (label in listOf(reply, more, "replies", "boosts", "favourites") + boost + favourite) {
            compose.onAllNodes(inTheRow and hasContentDescription(label, substring = true)).assertCountEquals(0)
            compose.onAllNodes(inTheRow and hasText(label, substring = true)).assertCountEquals(0)
        }
        compose.onNodeWithTag("react-compact").assertDoesNotExist()
        compose.onNodeWithTag("reaction-compact-$thumb").assertIsDisplayed().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(listOf("REACT compact $thumb"), done) }
    }

    @Test
    fun theRowOfABoostIsNamedByItsEntryAndActsOnThePost() {
        entries = listOf(TimelinePost("the boost", author, author, record("boosted post")))
        compose.setContent { Rows() }
        row("the boost").performTouchInput { swipeLeft() }
        revealed("favourite", "the boost").performClick()
        compose.onNodeWithTag("mark-favourited-the boost", useUnmergedTree = true).assertExists()
        compose.runOnIdle { assertEquals(listOf("FAVOURITE boosted post"), done) }
        assertTrue(compose.onAllNodes(hasTestTag("compact-post-boosted post")).fetchSemanticsNodes().isEmpty())
    }
}
