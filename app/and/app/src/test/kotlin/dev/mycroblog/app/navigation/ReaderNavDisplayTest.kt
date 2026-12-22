package dev.mycroblog.app.navigation

import android.app.Application
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.rememberDecoratedNavEntries
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import dev.mycroblog.core.designsystem.LocalReduceMotion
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
}
