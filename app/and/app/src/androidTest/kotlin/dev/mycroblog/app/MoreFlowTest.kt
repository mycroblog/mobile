package dev.mycroblog.app

import android.Manifest
import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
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

/** On a phone, a destination that the navigation bar has no room for opens from "More". */
@RunWith(AndroidJUnit4::class)
class MoreFlowTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private fun string(@StringRes id: Int): String = compose.activity.getString(id)

    @Test
    fun settingsOpensFromMore() {
        val more = hasText(string(R.string.destination_more))
        compose.waitUntil(15_000) { compose.onAllNodes(hasSetTextAction() or more).fetchSemanticsNodes().isNotEmpty() }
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
        compose.waitUntil(15_000) { compose.onAllNodes(more).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(more).performClick()
        compose.onNodeWithText(string(R.string.destination_settings)).performClick()

        compose.onNodeWithText(string(SettingsR.string.settings_title)).assertIsDisplayed()
        compose.onNodeWithText(string(SettingsR.string.tools_theme)).assertIsDisplayed()
    }
}
