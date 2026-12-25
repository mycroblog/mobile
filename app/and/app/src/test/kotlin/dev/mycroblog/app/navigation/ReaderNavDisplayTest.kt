package dev.mycroblog.app.navigation

import android.app.Application
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberDecoratedNavEntries
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import dev.mycroblog.core.designsystem.LocalReduceMotion
import dev.mycroblog.core.designsystem.ReadingList
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ReaderNavDisplayTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun theScreenStaysAsItIsWhenMotionIsReducedAndAllowedAgain() {
        var reduced by mutableStateOf(false)
        var opened = 0
        compose.setContent {
            val entries = rememberDecoratedNavEntries(
                backStack = listOf("list", "settings"),
                entryDecorators = listOf(rememberSaveableStateHolderNavEntryDecorator()),
                entryProvider = { key ->
                    NavEntry(key) {
                        val visit = rememberSaveable { ++opened }
                        Text("$key $visit")
                    }
                },
            )
            CompositionLocalProvider(LocalReduceMotion provides reduced) {
                ReaderNavDisplay(entries, switched = { false }, onBack = {})
            }
        }
        compose.onNodeWithText("settings 1").assertExists()
        for (value in listOf(true, false)) {
            compose.runOnIdle { reduced = value }
            compose.onNodeWithText("settings 1").assertExists()
        }
    }

    @Test
    fun anOpenScreenFollowsWhatTheRootHandsItAndKeepsItsState() {
        var offer by mutableStateOf<String?>("offer")
        var opened = 0
        compose.setContent {
            val provider = entryProvider<String> { listEntry(offer) { ++opened } }
            val entries = rememberDecoratedNavEntries(
                backStack = listOf("list"),
                entryDecorators = listOf(rememberSaveableStateHolderNavEntryDecorator()),
                entryProvider = rememberCurrentEntries(provider),
            )
            ReaderNavDisplay(entries, switched = { false }, onBack = {})
        }
        compose.onNodeWithText("offer").assertExists()
        compose.runOnIdle { offer = null }
        compose.onNodeWithText("offer").assertDoesNotExist()
        compose.onNodeWithText("visit 1").assertExists()
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp")
    fun aWideWindowShowsAThreadOverItsListAndBackReturnsToThePlaceInIt() {
        val stack = mutableStateListOf("list")
        lateinit var rows: LazyListState
        compose.setContent {
            val entries = rememberDecoratedNavEntries(
                backStack = stack,
                entryDecorators = listOf(rememberSaveableStateHolderNavEntryDecorator()),
                entryProvider = { key ->
                    NavEntry(key) {
                        if (key == "list") {
                            rows = rememberLazyListState()
                            ReadingList(state = rows) { items(100) { Text("row $it", Modifier.height(100.dp)) } }
                        } else {
                            Text(key)
                        }
                    }
                },
            )
            CompositionLocalProvider(LocalReduceMotion provides true) {
                ReaderNavDisplay(entries, switched = { false }, onBack = { stack.removeAt(stack.lastIndex) })
            }
        }
        compose.runOnIdle { rows.requestScrollToItem(40, 7) }
        compose.onNodeWithText("row 40").assertIsDisplayed()
        compose.runOnIdle { stack.add("thread") }
        compose.onNodeWithText("thread").assertIsDisplayed()
        compose.onNodeWithText("row 40").assertDoesNotExist()
        compose.runOnIdle { stack.removeAt(stack.lastIndex) }
        compose.onNodeWithText("row 40").assertIsDisplayed()
        compose.runOnIdle { assertEquals(40 to 7, rows.firstVisibleItemIndex to rows.firstVisibleItemScrollOffset) }
    }

    /** As the features do: outside the root, where a value is the one of the call. */
    private fun EntryProviderScope<String>.listEntry(offer: String?, open: () -> Int) {
        entry("list") {
            val visit = rememberSaveable { open() }
            Text("visit $visit")
            if (offer != null) Text(offer)
        }
    }
}
