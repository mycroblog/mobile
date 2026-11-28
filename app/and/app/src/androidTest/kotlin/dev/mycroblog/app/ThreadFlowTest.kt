package dev.mycroblog.app

import android.Manifest
import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.swipeLeft
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.mycroblog.core.designsystem.R as DesignR
import dev.mycroblog.feature.settings.impl.R as SettingsR
import dev.mycroblog.feature.timeline.impl.R as TimelineR
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A reader who has not signed in opens a post with replies from the Local timeline of the local my (task my:up), reads
 * its thread, opens its media full screen, closes them, and goes back to the timeline.
 *
 * The local my is reached at the instrumentation argument `myUrl`, by default `http://10.0.2.2:8790`: the emulator's
 * address of the host's loopback.
 */
@RunWith(AndroidJUnit4::class)
class ThreadFlowTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val myUrl: String =
        InstrumentationRegistry.getArguments().getString("myUrl") ?: "http://10.0.2.2:8790"

    private fun string(@StringRes id: Int): String = compose.activity.getString(id)

    private fun waitFor(matcher: SemanticsMatcher, what: String, timeoutMillis: Long = 30_000) {
        try {
            compose.waitUntil(timeoutMillis) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        } catch (e: androidx.compose.ui.test.ComposeTimeoutException) {
            val screen = compose.onRoot().printToString(maxDepth = Int.MAX_VALUE)
            throw AssertionError("$what did not show in ${timeoutMillis / 1000} s at $myUrl; the screen:\n$screen", e)
        }
    }

    private fun waitForNone(matcher: SemanticsMatcher, what: String, timeoutMillis: Long = 10_000) {
        try {
            compose.waitUntil(timeoutMillis) { compose.onAllNodes(matcher).fetchSemanticsNodes().isEmpty() }
        } catch (e: androidx.compose.ui.test.ComposeTimeoutException) {
            val screen = compose.onRoot().printToString(maxDepth = Int.MAX_VALUE)
            throw AssertionError("$what still shows after ${timeoutMillis / 1000} s; the screen:\n$screen", e)
        }
    }

    /** A node whose click action is labelled [label], as a screen reader announces it. */
    private fun hasClickLabel(label: String) = SemanticsMatcher("has the click label \"$label\"") {
        it.config.getOrNull(SemanticsActions.OnClick)?.label == label
    }

    private fun read(path: String): JSONObject {
        val connection = URL("$myUrl$path").openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 15_000
        val body = try {
            connection.inputStream.bufferedReader().use { it.readText() }
        } catch (e: Exception) {
            throw AssertionError("the app's process could not read $myUrl$path", e)
        } finally {
            connection.disconnect()
        }
        return JSONObject(body)
    }

    /** The text a reader reads of [html]: no tags, no leading mentions. */
    private fun plain(html: String): String = html.replace("</p><p>", " ").replace(Regex("<[^>]+>"), "")
        .replace("&#39;", "'").replace("&quot;", "\"").replace("&amp;", "&")
        .replace(Regex("\\s+"), " ").trim().replace(Regex("^(@\\S+\\s*)+"), "")

    @Test
    fun aReaderOpensAPostItsThreadAndItsMedia() {
        // The system's dialog of the local network permission is not part of the app's flow: the reader grants it.
        if (Build.VERSION.SDK_INT >= 37) {
            InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(
                compose.activity.packageName,
                Manifest.permission.ACCESS_LOCAL_NETWORK,
            )
        }
        val items = read("/api/v1/timelines/local?limit=40").getJSONArray("items")
        val posts = (0 until items.length()).map { items.getJSONObject(it) }
        // A post with replies whose media show without a warning to open first.
        val post = posts.firstOrNull {
            it.isNull(
                "reblog",
            ) && it.getInt("replies_count") > 0 && it.getJSONArray("media_attachments").length() > 0 &&
                !it.getBoolean("sensitive") && it.getString("spoiler_text").isEmpty()
        } ?: throw AssertionError("the Local timeline of $myUrl has no post with replies and media")
        val text = plain(post.getString("content")).take(12)
        val descendants = read("/api/v1/statuses/${post.getString("id")}/context").getJSONArray("descendants")
        check(descendants.length() > 0) { "the post \"$text\" of $myUrl counts replies but has none" }
        val reply = plain(descendants.getJSONObject(0).getString("content")).take(20)
        val media = post.getJSONArray("media_attachments")
        val descriptions = (0 until media.length()).map { media.getJSONObject(it).optString("description") }

        chooseTheLocalMyAndOpenLocal()

        // The reader opens the post from the timeline.
        val inTimeline = hasText(text, substring = true) and hasClickLabel(string(DesignR.string.post_open_thread))
        // The timeline composes only the posts near its reading position: it scrolls to the post once it has posts.
        waitFor(hasClickLabel(string(DesignR.string.post_open_thread)), "the posts of the Local timeline")
        compose.onNode(hasScrollAction()).performScrollToNode(inTimeline)
        compose.onNode(inTimeline).performClick()

        // The thread shows the post and its replies.
        waitFor(hasText(string(TimelineR.string.thread_title)), "the title of the thread")
        waitFor(hasText(reply, substring = true), "the reply \"$reply\" in the thread of \"$text\"")

        // The reader opens the post's first medium full screen and reads its description.
        val tile = hasClickLabel(string(DesignR.string.post_open_media))
        waitFor(tile, "a medium of \"$text\" to view full screen")
        compose.onAllNodes(tile).onFirst().performClick()
        val close = (
            hasContentDescription(string(TimelineR.string.media_close)) or
                hasText(string(TimelineR.string.media_close))
            ) and hasClickAction()
        waitFor(close, "the way to close the media viewer")
        descriptions.first().takeIf { it.isNotEmpty() }?.let {
            waitFor(hasText(it, substring = true), "the description of the first medium")
        }

        if (media.length() > 1) {
            // The reader swipes to the next medium.
            val second = compose.activity.getString(TimelineR.string.media_position, 2, media.length())
            compose.onRoot().performTouchInput { swipeLeft() }
            waitFor(
                hasText(second, substring = true) or hasContentDescription(second, substring = true),
                "the position \"$second\" after a swipe",
            )
            descriptions[1].takeIf { it.isNotEmpty() }?.let {
                waitFor(hasText(it, substring = true), "the description of the second medium")
            }
        }

        compose.onNode(close).performClick()
        waitForNone(close, "the media viewer once closed")
        waitFor(hasText(reply, substring = true), "the thread of \"$text\" once the media viewer closed")

        // Back leaves the thread for the timeline.
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitForNone(hasText(reply, substring = true), "the thread of \"$text\" after going back")
        waitFor(hasText(text, substring = true), "the post \"$text\" in the Local timeline after going back")
    }

    /** Whether a node of [matcher] shows within [timeoutMillis]. */
    private fun shows(matcher: SemanticsMatcher, timeoutMillis: Long): Boolean = try {
        compose.waitUntil(timeoutMillis) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        true
    } catch (_: androidx.compose.ui.test.ComposeTimeoutException) {
        false
    }

    /**
     * Chooses the local my, unless an earlier test of this run chose it, and opens its Local timeline: in the
     * navigation bar or, when the bar has no room for it, in "More".
     */
    private fun chooseTheLocalMyAndOpenLocal() {
        val chooseServer = hasText(string(TimelineR.string.home_choose_server)) and hasClickAction()
        val local = hasText(string(R.string.destination_local)) and hasClickAction()
        shows(chooseServer or local, 15_000)
        if (compose.onAllNodes(chooseServer).fetchSemanticsNodes().isNotEmpty()) {
            compose.onNode(chooseServer).performClick()
            compose.onNode(hasSetTextAction()).performTextInput(myUrl)
            clickText(string(SettingsR.string.choose_server_look_up))
            waitFor(hasText(string(SettingsR.string.choose_server_read)) and hasClickAction(), "the found server")
            clickText(string(SettingsR.string.choose_server_read))
        }
        if (!shows(local, 5_000)) clickText(string(R.string.destination_more))
        waitFor(local, "the Local destination")
        clickText(string(R.string.destination_local))
    }

    private fun clickText(text: String) {
        compose.onNode(hasText(text) and hasClickAction()).performClick()
    }
}
