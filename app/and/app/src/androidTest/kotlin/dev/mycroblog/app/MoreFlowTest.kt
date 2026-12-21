package dev.mycroblog.app

import android.Manifest
import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.mycroblog.feature.settings.impl.R as SettingsR
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MoreFlowTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private fun string(@StringRes id: Int): String = compose.activity.getString(id)

    @Test
    fun settingsOpensInsideAccountSwitcher() {
        val switcher = hasTestTag("switch-account")
        val settings = hasTestTag("app-settings")
        compose.waitUntil(15_000) {
            compose.onAllNodes(hasSetTextAction() or switcher).fetchSemanticsNodes().isNotEmpty()
        }
        if (compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty()) {
            if (Build.VERSION.SDK_INT >= 37) {
                InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(
                    compose.activity.packageName,
                    Manifest.permission.ACCESS_LOCAL_NETWORK,
                )
            }
            val server = InstrumentationRegistry.getArguments().getString("myUrl") ?: "http://10.0.2.2:8790"
            compose.onNode(hasSetTextAction()).performTextReplacement(server)
            compose.onNodeWithText(string(SettingsR.string.choose_server_look_up)).performClick()
            val guest = hasText(string(SettingsR.string.choose_server_read))
            compose.waitUntil(30_000) { compose.onAllNodes(guest).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(guest).performClick()
        }
        compose.waitUntil(15_000) { compose.onAllNodes(switcher).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(settings).assertDoesNotExist()
        compose.onNode(switcher).performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(settings).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(settings).performClick()
        compose.waitUntil(15_000) {
            compose.onAllNodes(settings).fetchSemanticsNodes().isEmpty() &&
                compose.onAllNodes(hasText(string(SettingsR.string.tools_theme))).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(string(SettingsR.string.settings_title)).assertIsDisplayed()
        compose.onNodeWithText(string(SettingsR.string.tools_theme)).assertIsDisplayed()
    }
}
