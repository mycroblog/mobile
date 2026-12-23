package dev.mycroblog.app

import android.Manifest
import android.app.Instrumentation
import android.app.LocaleManager
import android.os.Bundle
import android.os.LocaleList
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import dev.mycroblog.app.debug.DebugSignIn
import dev.mycroblog.core.designsystem.R as DesignR
import dev.mycroblog.core.model.SignInResult
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The scenes of the store screenshots, each from a launch of its own, for tools/shots, which starts a my with their
 * content, signs in to it, and gives here what the scenes show (the argument `shots`). Any other run skips them.
 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 37)
class ScreenshotTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val arguments: Bundle = InstrumentationRegistry.getArguments()
    private val context = instrumentation.targetContext
    private lateinit var scenario: ActivityScenario<MainActivity>

    private fun string(@StringRes id: Int): String {
        lateinit var text: String
        scenario.onActivity { text = it.getString(id) }
        return text
    }

    private fun shows(matcher: SemanticsMatcher, timeoutMillis: Long): Boolean = try {
        compose.waitUntil(timeoutMillis) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        true
    } catch (_: ComposeTimeoutException) {
        false
    }

    private fun waitFor(matcher: SemanticsMatcher) =
        assertTrue("did not show: ${matcher.description}", shows(matcher, 45_000))

    private fun click(matcher: SemanticsMatcher) {
        waitFor(matcher)
        compose.onAllNodes(matcher).onFirst().performClick()
    }

    private fun showing(text: String) = hasText(text, substring = true)

    /** Opens a destination in the navigation bar or rail or, when it has no room for it, in More. */
    private fun open(@StringRes label: Int) {
        val destination = hasText(string(label)) and hasClickAction()
        if (!shows(destination, 10_000)) click(hasText(string(R.string.destination_more)) and hasClickAction())
        click(destination)
    }

    /** Opens the post from Home, by the label of its click: a post may also show its pictures and its poll to click. */
    private fun openPost(text: String) {
        val label = string(DesignR.string.post_open_thread)
        val post = showing(text) and SemanticsMatcher("opens a thread") {
            it.config.getOrNull(SemanticsActions.OnClick)?.label == label
        }
        compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(post)
        click(post)
    }

    /**
     * Waits for a part of an opened screen. On a small screen it may be below the edge, where a lazy list has not made it
     * yet: then the screen moves up by small steps until it shows, so that what is above it stays in the picture.
     */
    private fun scrollUntilShown(matcher: SemanticsMatcher) {
        fun displayed() = compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() &&
            runCatching { compose.onAllNodes(matcher).onFirst().assertIsDisplayed() }.isSuccess
        if (shows(matcher, 10_000) && displayed()) return
        repeat(10) {
            val lists = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollBy))
            if (lists.fetchSemanticsNodes().isNotEmpty()) {
                val step = compose.onAllNodes(isRoot()).onFirst().fetchSemanticsNode().size.height * 0.12f
                lists.onFirst().performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, step) }
            }
            if (shows(matcher, 2_000) && displayed()) return
        }
        waitFor(matcher)
    }

    @Test
    fun scenes() {
        assumeTrue("Only tools/shots takes the screenshots", arguments.containsKey("shots"))
        val shots = JSONObject(String(java.util.Base64.getUrlDecoder().decode(arguments.getString("shots"))))
        val folder = shots.getString("folder")
        instrumentation.uiAutomation.grantRuntimePermission(
            context.packageName,
            Manifest.permission.ACCESS_LOCAL_NETWORK,
        )
        context.getSystemService(LocaleManager::class.java).applicationLocales =
            LocaleList.forLanguageTags(shots.getString("language"))
        val signedIn = runBlocking {
            DebugSignIn.signIn(
                context,
                shots.getString("origin"),
                shots.getString("access"),
                shots.getString("refresh"),
            )
        }
        assertTrue("the sign-in answered $signedIn", signedIn is SignInResult.SignedIn)

        // A scene that fails leaves the others to be taken, and a picture of what showed instead.
        val failures = mutableListOf<String>()
        val wanted = shots.getJSONArray("scenes").let { names -> List(names.length(), names::getString) }
        fun scene(name: String, show: () -> Unit) {
            if (name !in wanted) return
            val began = SystemClock.elapsedRealtime()
            scenario = ActivityScenario.launch(MainActivity::class.java)
            try {
                show()
                val settled = settle()
                shell("screencap -p $folder/$name.png")
                val seconds = (SystemClock.elapsedRealtime() - began) / 1_000
                say("shot $name $seconds s" + if (settled) "" else " unsettled")
            } catch (e: AssertionError) {
                shell("screencap -p $folder/failed-$name.png")
                failures += "$name: ${e.message}"
            } finally {
                scenario.close()
            }
        }
        scene("home") {
            open(R.string.destination_home)
            waitFor(showing(shots.getString("newest")))
        }
        scene("thread") {
            open(R.string.destination_home)
            waitFor(showing(shots.getString("newest")))
            openPost(shots.getString("post"))
            scrollUntilShown(showing(shots.getString("reply")))
        }
        scene("voice") {
            open(R.string.destination_voice)
            click(showing(shots.getString("room")) and hasClickAction())
            waitFor(showing(shots.getString("listener")))
        }
        scene("event") {
            open(R.string.destination_events)
            click(showing(shots.getString("event")) and hasClickAction())
            scrollUntilShown(showing(shots.getString("eventText")))
        }
        scene("notifications") {
            open(R.string.destination_notifications)
            waitFor(showing(shots.getString("mention")))
        }
        scene("profile") {
            open(R.string.destination_profile)
            waitFor(showing(shots.getString("note")))
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    /** Waits until two pictures a second apart are the same: the pictures of the posts have loaded, and nothing moves. */
    private fun settle(): Boolean {
        compose.waitForIdle()
        var last = instrumentation.uiAutomation.takeScreenshot()
        repeat(15) {
            Thread.sleep(1_000)
            val next = instrumentation.uiAutomation.takeScreenshot()
            if (next.sameAs(last)) return true
            last = next
        }
        return false
    }

    /** Says a line that `am instrument` prints, for the driver. */
    private fun say(line: String) = instrumentation.sendStatus(
        0,
        Bundle().apply { putString(Instrumentation.REPORT_KEY_STREAMRESULT, "\n$line\n") },
    )

    /** Runs a command as the shell, which may write where the driver reads, and waits for its end. */
    private fun shell(command: String) {
        val output = instrumentation.uiAutomation.executeShellCommand(command)
        ParcelFileDescriptor.AutoCloseInputStream(output).use { it.readBytes() }
    }
}
