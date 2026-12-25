package dev.mycroblog.core.designsystem

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performCustomAccessibilityActionWithLabel
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import dev.mycroblog.core.designsystem.post.PostItem
import dev.mycroblog.core.designsystem.post.PostMark
import dev.mycroblog.core.designsystem.post.PostSwipe
import dev.mycroblog.core.designsystem.post.RowAction
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.Media
import dev.mycroblog.core.model.MediaType
import dev.mycroblog.core.model.PollChoice
import dev.mycroblog.core.model.PostContentParser
import dev.mycroblog.core.model.PostCounts
import dev.mycroblog.core.model.PostLinkCard
import dev.mycroblog.core.model.PostPoll
import dev.mycroblog.core.model.PostQuote
import dev.mycroblog.core.model.PostRecord
import dev.mycroblog.core.model.PostVoiceRoom
import dev.mycroblog.core.model.TextRun
import dev.mycroblog.core.model.TimelinePost
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What a compact row of a post shows, what a swipe on it reveals, and what closes it again (#246). */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h800dp-mdpi")
class CompactPostRowTest {
    @get:Rule val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val more = context.getString(R.string.menu_more)
    private val trailing = listOf("reply", "boost", "favourite", "react")
    private val leading = listOf("quote", "bookmark", "share")

    /** What the rows did, as `<what> <post>`. */
    private val done = mutableListOf<String>()
    private val list = LazyListState()
    private var ids by mutableStateOf(listOf("1", "2"))
    private var compact by mutableStateOf(true)
    private var actions by mutableStateOf(true)
    private var contentOpen by mutableStateOf(true)
    private var counts by mutableStateOf(false)
    private var direction by mutableStateOf(LayoutDirection.Ltr)
    private var marks by mutableStateOf(emptyList<PostMark>())
    private var taken by mutableStateOf(emptySet<String>())
    private var refused by mutableStateOf(emptySet<String>())
    private var menu by mutableStateOf(true)
    private var rich by mutableStateOf(false)

    private val bob = Account("2", listOf(TextRun("Bob")), "@bob", null, emptyList(), null)

    private val choices = listOf(PollChoice("Tea", 1, false), PollChoice("Coffee", 2, false))
    private val poll = PostPoll("poll", multiple = false, expired = false, voted = false, options = choices, votes = 3)

    private fun label(key: String) = key.replaceFirstChar(Char::uppercase)

    private fun post(id: String, warning: String?) = TimelinePost(
        id,
        null,
        bob,
        PostRecord(
            id = id, accountId = "2", boostId = null, createdAt = 0, url = null,
            contentWarning = warning?.let { listOf(TextRun(it)) },
            content = PostContentParser.parsePlainText("post $id", emptyList()),
            sensitive = false,
            media = if (rich) listOf(Media(MediaType.IMAGE, "A cat on a chair", null, null)) else emptyList(),
            omittedMediaCount = 0, edited = false, counts = PostCounts(5, 6, 7), emojis = emptyList(),
            voiceRoom = PostVoiceRoom("room", "Tea room", 2, true).takeIf { rich },
            poll = poll.takeIf { rich },
            card = PostLinkCard("https://site.example/page", "A page", "What it is about", "site.example", null, null)
                .takeIf { rich },
            quote = PostQuote("accepted", "quoted", bob, "the quoted words").takeIf { rich },
        ),
    )

    private fun swipe(id: String): PostSwipe {
        fun action(key: String) =
            RowAction(key, label(key), Icons.Outlined.StarBorder, key in taken, key !in refused) { done += "$key $id" }
        val entries = listOf(listOf(MenuAction("Mute") { done += "mute $id" }), listOf(MenuAction("Report") {}))
        return PostSwipe(trailing.map(::action), leading.map(::action), if (menu) entries else emptyList(), marks)
    }

    @Composable
    private fun Rows(warning: String? = null) = MaterialTheme {
        CompositionLocalProvider(
            LocalLayoutDirection provides direction,
            LocalTimeZone provides TimeZone.getTimeZone("UTC"),
        ) {
            ReadingList(Modifier.fillMaxSize().testTag("list"), list) {
                items(ids, key = { it }) { id ->
                    PostItem(
                        post(id, warning),
                        contentOpen,
                        {},
                        true,
                        {},
                        onOpen = { done += "open $id" },
                        // A row whose reader is signed out has no actions, and shows its counts instead.
                        inlineActions = if (counts) null else ({}),
                        compact = compact,
                        swipe = if (actions) swipe(id) else null,
                    )
                }
            }
        }
    }

    private fun show(warning: String? = null) = compose.setContent { Rows(warning) }

    private fun row(id: String) = compose.onNodeWithTag("compact-post-$id")
    private fun button(key: String, id: String = "1") = compose.onNodeWithTag("swipe-$key-$id")
    private fun header(id: String) = compose.onNode(hasText("@bob") and hasAnyAncestor(hasTestTag("compact-post-$id")))
    private fun content(id: String) = compose.onNodeWithText("post $id")

    private val revealed = SemanticsMatcher("is a revealed action") {
        it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("swipe-") == true
    }

    /** The keys of the revealed actions, from the left to the right. */
    private fun strip(): List<String> = compose.onAllNodes(revealed).fetchSemanticsNodes()
        .sortedBy { it.boundsInRoot.left }
        .map { it.config[SemanticsProperties.TestTag].removePrefix("swipe-").substringBeforeLast('-') }

    private fun assertClosed() = compose.onAllNodes(revealed).assertCountEquals(0)

    private fun SemanticsNodeInteraction.offered(): List<String> =
        fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty().map { it.label }

    private fun SemanticsNodeInteraction.longPressLabel(): String? =
        fetchSemanticsNode().config.getOrNull(SemanticsActions.OnLongClick)?.label

    /** A tap on what stays in sight of the content of a row that is revealed on either side. */
    private fun tapContent(id: String, trailingSide: Boolean) = row(id).performTouchInput {
        click(Offset(if (trailingSide) 40.dp.toPx() else width - 40.dp.toPx(), centerY))
    }

    @Test
    fun aRowOfThePresentLayoutIsNotCompactAndHasNoSwipe() {
        compact = false
        show()
        row("1").assertDoesNotExist()
        content("1").performTouchInput { swipeLeft() }
        assertClosed()
        content("1").performTouchInput { swipeRight() }
        assertClosed()
        assertEquals(emptyList<String>(), content("1").offered())
        assertNull(content("1").longPressLabel())
        // A drag that no one takes ends as a tap, as it did.
        compose.runOnIdle { assertEquals(listOf("open 1", "open 1"), done) }
    }

    @Test
    fun aCompactRowLeavesOutTheCounts() {
        compact = false
        counts = true
        show()
        val line = hasContentDescription("5 replies, 6 boosts, 7 favourites")
        compose.onAllNodes(line).assertCountEquals(2)
        compact = true
        compose.onAllNodes(line).assertCountEquals(0)
        row("1").assertIsDisplayed()
        content("1").assertIsDisplayed()
    }

    @Test
    fun aCompactRowLeavesOutNothingElseOfThePost() {
        compact = false
        counts = true
        rich = true
        ids = listOf("1")
        show("Spoilers")
        fun said(): List<String> = compose.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes().flatMap {
            fun all(node: SemanticsNode): List<String> =
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                    node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
                    node.children.flatMap(::all)
            all(it)
        }
        val present = said()
        compact = true
        val inCompact = said()
        // The counts, as they are said and as they are written.
        assertEquals(listOf("5 replies, 6 boosts, 7 favourites", "5", "6", "7"), present - inCompact.toSet())
        assertEquals(emptyList<String>(), inCompact - present.toSet())
        // The content warning, the text, the media, the poll, the card, the quoted post and the voice room.
        val kept = listOf("Spoilers", "post 1", "A cat on a chair", "Tea", "Coffee", "A page", "the quoted words") +
            "Tea room"
        assertEquals(emptyList<String>(), kept.filter { part -> inCompact.none { part in it } })
    }

    @Test
    fun aSwipeToTheLeftRevealsTheTrailingActionsAndPerformsNone() {
        show()
        assertClosed()
        row("1").performTouchInput { swipeLeft() }
        assertEquals(trailing, strip())
        for (key in trailing) button(key).assertContentDescriptionEquals(label(key))
        val edge = row("1").fetchSemanticsNode().boundsInRoot.right
        assertEquals(edge, button("react").fetchSemanticsNode().boundsInRoot.right, 0.5f)
        content("1").assertIsDisplayed()
        compose.runOnIdle { assertEquals(emptyList<String>(), done) }
    }

    @Test
    fun aSwipeToTheRightRevealsTheLeadingActionsAndMoreAndPerformsNone() {
        show()
        row("1").performTouchInput { swipeRight() }
        assertEquals(leading + "more", strip())
        for (key in leading) button(key).assertContentDescriptionEquals(label(key))
        button("more").assertContentDescriptionEquals(more)
        val edge = row("1").fetchSemanticsNode().boundsInRoot.left
        assertEquals(edge, button("quote").fetchSemanticsNode().boundsInRoot.left, 0.5f)
        content("1").assertIsDisplayed()
        compose.runOnIdle { assertEquals(emptyList<String>(), done) }
    }

    @Test
    fun theSidesAreMirroredWhereTheTextRunsFromTheRight() {
        direction = LayoutDirection.Rtl
        show()
        row("1").performTouchInput { swipeRight() }
        assertEquals(trailing.reversed(), strip())
        tapContent("1", trailingSide = false)
        assertClosed()
        row("1").performTouchInput { swipeLeft() }
        assertEquals((leading + "more").reversed(), strip())
        compose.runOnIdle { assertEquals(emptyList<String>(), done) }
    }

    @Test
    fun aLongSwipeGoesOverToTheOtherSideAndPerformsNothing() {
        show()
        row("1").performTouchInput { swipeLeft() }
        row("1").performTouchInput { swipeRight() }
        assertEquals(leading + "more", strip())
        row("1").performTouchInput { swipeLeft() }
        assertEquals(trailing, strip())
        compose.runOnIdle { assertEquals(emptyList<String>(), done) }
    }

    @Test
    fun aTapOnARevealedActionPerformsItAndClosesTheRow() {
        show()
        for (key in trailing) {
            row("1").performTouchInput { swipeLeft() }
            button(key).performClick()
            assertClosed()
        }
        for (key in leading) {
            row("1").performTouchInput { swipeRight() }
            button(key).performClick()
            assertClosed()
        }
        compose.runOnIdle { assertEquals((trailing + leading).map { "$it 1" }, done) }
    }

    @Test
    fun anActionThatThePostDoesNotAllowKeepsItsPlaceAndDoesNothing() {
        refused = setOf("reply", "quote")
        show()
        row("1").performTouchInput { swipeLeft() }
        assertEquals(trailing, strip())
        button("reply").assertIsNotEnabled().performTouchInput { click() }
        compose.runOnIdle { assertEquals(emptyList<String>(), done) }
        row("1").performTouchInput { swipeRight() }
        assertEquals(leading + "more", strip())
        button("quote").assertIsNotEnabled().performTouchInput { click() }
        compose.runOnIdle { assertEquals(emptyList<String>(), done) }
    }

    @Test
    fun aRevealedActionShowsWhatTheReaderDid() {
        show()
        row("1").performTouchInput { swipeLeft() }
        fun selected(key: String) =
            button(key).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Selected) == true
        assertEquals(emptyList<String>(), trailing.filter(::selected))
        taken = setOf("boost", "bookmark")
        button("boost").assertIsSelected()
        assertEquals(listOf("boost"), trailing.filter(::selected))
        row("1").performTouchInput { swipeRight() }
        assertEquals(listOf("bookmark"), (leading + "more").filter(::selected))
    }

    @Test
    fun moreOpensTheMenuOfTheRow() {
        show()
        row("1").performTouchInput { swipeRight() }
        button("more").performClick()
        compose.onNodeWithText("Report").assertIsDisplayed()
        compose.onNodeWithText("Mute").assertIsDisplayed().performClick()
        compose.onNodeWithText("Mute").assertDoesNotExist()
        assertClosed()
        compose.runOnIdle { assertEquals(listOf("mute 1"), done) }
    }

    @Test
    fun aLongPressOpensTheSameMenuAndNotThePost() {
        show()
        content("2").performTouchInput { longClick() }
        compose.onNodeWithText("Report").assertIsDisplayed()
        compose.onNodeWithText("Mute").assertIsDisplayed().performClick()
        header("1").performTouchInput { longClick() }
        compose.onNodeWithText("Mute").assertIsDisplayed().performClick()
        assertClosed()
        compose.runOnIdle { assertEquals(listOf("mute 2", "mute 1"), done) }
    }

    @Test
    fun aTapOnTheRevealedRowClosesItAndDoesNotOpenThePost() {
        show()
        row("1").performTouchInput { swipeLeft() }
        tapContent("1", trailingSide = true)
        assertClosed()
        row("1").performTouchInput { swipeRight() }
        tapContent("1", trailingSide = false)
        assertClosed()
        compose.runOnIdle { assertEquals(emptyList<String>(), done) }
        content("1").performClick()
        compose.runOnIdle { assertEquals(listOf("open 1"), done) }
    }

    @Test
    fun aTapOnAnotherRowClosesTheRevealedOneAndDoesNotOpenItsPost() {
        show()
        row("1").performTouchInput { swipeLeft() }
        content("2").performClick()
        assertClosed()
        compose.runOnIdle { assertEquals(emptyList<String>(), done) }
        content("2").performClick()
        compose.runOnIdle { assertEquals(listOf("open 2"), done) }
    }

    @Test
    fun aTapOnTheRoomUnderTheRowsClosesTheRevealedOne() {
        show()
        row("1").performTouchInput { swipeLeft() }
        compose.onNodeWithTag("list").performTouchInput { click(Offset(centerX, height - 20.dp.toPx())) }
        assertClosed()
        compose.runOnIdle { assertEquals(emptyList<String>(), done) }
    }

    @Test
    fun revealingAnotherRowClosesTheFirst() {
        show()
        row("1").performTouchInput { swipeLeft() }
        row("2").performTouchInput { swipeRight() }
        compose.onAllNodes(revealed and hasAnyAncestor(hasTestTag("compact-post-1"))).assertCountEquals(0)
        button("more", "2").assertIsDisplayed()
        row("1").performTouchInput { swipeRight() }
        compose.onAllNodes(revealed and hasAnyAncestor(hasTestTag("compact-post-2"))).assertCountEquals(0)
        button("more", "1").assertIsDisplayed()
        compose.runOnIdle { assertEquals(emptyList<String>(), done) }
    }

    @Test
    fun aVerticalDragThatStartsOnARowScrollsTheListAndRevealsNothing() {
        ids = List(40) { "${it + 1}" }
        show()
        row("3").performTouchInput { swipeUp() }
        compose.runOnIdle { assertTrue(list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 0) }
        assertClosed()
        compose.runOnIdle { assertEquals(emptyList<String>(), done) }
    }

    @Test
    fun aVerticalDragOnTheRevealedRowScrollsTheListAndClosesIt() {
        ids = List(40) { "${it + 1}" }
        show()
        row("3").performTouchInput { swipeLeft() }
        row("3").performTouchInput { swipeUp(startY = bottom - 1f, endY = top - 200.dp.toPx()) }
        compose.runOnIdle { assertTrue(list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 0) }
        assertClosed()
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun aScrollOfTheListClosesTheRevealedRow() {
        ids = List(40) { "${it + 1}" }
        show()
        row("1").performTouchInput { swipeLeft() }
        assertEquals(trailing, strip())
        // The room beside the reading column scrolls the list, and no row is touched.
        compose.onNodeWithTag("list").performTouchInput {
            down(Offset(40f, 600f))
            repeat(5) { moveBy(Offset(0f, -20f)) }
            up()
        }
        compose.runOnIdle { assertTrue(list.firstVisibleItemScrollOffset > 0) }
        assertClosed()
    }

    @Test
    fun theMarksOfWhatTheReaderDidStandBesideTheTimeAndFollowIt() {
        show()
        fun mark(name: String) = compose.onNodeWithTag("mark-$name-1", useUnmergedTree = true)
        val names = mapOf(
            PostMark.BOOSTED to "boosted",
            PostMark.FAVOURITED to "favourited",
            PostMark.BOOKMARKED to "bookmarked",
            PostMark.REACTED to "reacted",
        )
        val words = mapOf(
            "boosted" to R.string.post_mark_boosted,
            "favourited" to R.string.post_mark_favourited,
            "bookmarked" to R.string.post_mark_bookmarked,
            "reacted" to R.string.post_mark_reacted,
        )
        assertEquals(PostMark.entries.toSet(), names.keys)
        for (name in names.values) mark(name).assertDoesNotExist()

        val some = listOf(PostMark.BOOSTED, PostMark.REACTED)
        for (shown in listOf(listOf(PostMark.FAVOURITED), PostMark.entries, some)) {
            marks = shown
            val time = compose.onNode(
                hasText("1970", substring = true) and hasAnyAncestor(hasTestTag("compact-post-1")),
                useUnmergedTree = true,
            ).fetchSemanticsNode().boundsInRoot
            var end = 0f
            for ((kind, name) in names) {
                if (kind !in shown) {
                    mark(name).assertDoesNotExist()
                    continue
                }
                mark(name).assertContentDescriptionEquals(context.getString(words.getValue(name)))
                val at = mark(name).fetchSemanticsNode().boundsInRoot
                assertTrue("$name stands after the mark before it", at.left >= end)
                assertTrue("$name stands before the time", at.right <= time.left)
                assertTrue("$name stands on the line of the time", at.top >= time.top && at.bottom <= time.bottom)
                end = at.right
            }
        }
        // The header says them to a screen reader with the author and the time.
        val said = header("1").fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)
        assertEquals(listOf(R.string.post_mark_boosted, R.string.post_mark_reacted).map(context::getString), said)
    }

    @Test
    fun aRowOfThePresentLayoutShowsNoMarks() {
        compact = false
        marks = PostMark.entries
        show()
        val mark = SemanticsMatcher("is a mark") {
            it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("mark-") == true
        }
        compose.onAllNodes(mark, useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun aScreenReaderIsOfferedEveryActionOnTheHeaderAndOnTheContent() {
        show()
        val labels = (trailing + leading).map(::label) + more
        assertEquals(labels, header("1").offered())
        assertEquals(labels, content("1").offered())
        assertEquals(more, header("1").longPressLabel())
        assertEquals(more, content("1").longPressLabel())

        refused = setOf("boost", "share")
        assertEquals(labels - setOf("Boost", "Share"), header("1").offered())
        assertEquals(labels - setOf("Boost", "Share"), content("1").offered())
    }

    @Test
    fun aScreenReaderPerformsEveryActionWithoutASwipe() {
        show()
        for (key in trailing) header("1").performCustomAccessibilityActionWithLabel(label(key))
        for (key in leading) content("2").performCustomAccessibilityActionWithLabel(label(key))
        assertClosed()
        compose.runOnIdle { assertEquals(trailing.map { "$it 1" } + leading.map { "$it 2" }, done) }

        content("1").performCustomAccessibilityActionWithLabel(more)
        compose.onNodeWithText("Mute").assertIsDisplayed().performClick()
        header("2").performSemanticsAction(SemanticsActions.OnLongClick)
        compose.onNodeWithText("Mute").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf("mute 1", "mute 2"), done.takeLast(2)) }
    }

    @Test
    fun aRowWithoutAMenuOffersNoLongPress() {
        menu = false
        show()
        assertNull(header("1").longPressLabel())
        assertNull(content("1").longPressLabel())
        content("1").performTouchInput { longClick() }
        compose.onNodeWithText("Mute").assertDoesNotExist()
    }

    @Test
    fun aRowWithoutActionsHasNoSwipeAndNoMenu() {
        actions = false
        show()
        row("1").assertIsDisplayed()
        row("1").performTouchInput { swipeLeft() }
        assertClosed()
        row("1").performTouchInput { swipeRight() }
        assertClosed()
        content("1").performTouchInput { longClick() }
        compose.onNodeWithText("Mute").assertDoesNotExist()
        for (node in listOf(header("1"), content("1"))) {
            assertEquals(emptyList<String>(), node.offered())
            assertNull(node.longPressLabel())
        }
        compose.runOnIdle { assertFalse(done.any { !it.startsWith("open") }) }
        done.clear()
        content("1").performClick()
        compose.runOnIdle { assertEquals(listOf("open 1"), done) }
    }

    @Test
    fun aRowBehindAClosedContentWarningHasNoSwipeAndNoMenuUntilItIsOpened() {
        contentOpen = false
        show("Spoilers")
        content("1").assertDoesNotExist()
        row("1").assertIsDisplayed()
        row("1").performTouchInput { swipeLeft() }
        assertClosed()
        row("1").performTouchInput { swipeRight() }
        assertClosed()
        assertEquals(emptyList<String>(), header("1").offered())
        assertNull(header("1").longPressLabel())
        header("1").performTouchInput { longClick() }
        compose.onNodeWithText("Mute").assertDoesNotExist()

        contentOpen = true
        content("1").assertIsDisplayed()
        row("1").performTouchInput { swipeLeft() }
        assertEquals(trailing, strip())
        assertEquals(more, header("1").longPressLabel())
    }
}
