package dev.mycroblog.app.store

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.printToString
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dev.mycroblog.app.MainActivity
import dev.mycroblog.app.debug.DebugSignIn
import dev.mycroblog.app.navigation.MycroblogRoot
import dev.mycroblog.app.navigation.RootNavigationState
import dev.mycroblog.app.navigation.TopLevelDestination
import dev.mycroblog.core.designsystem.MycroblogTheme
import dev.mycroblog.core.designsystem.awaitEmojiFont
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SignInResult
import dev.mycroblog.feature.events.api.EventKey
import dev.mycroblog.feature.profile.impl.R as ProfileR
import dev.mycroblog.feature.timeline.api.ThreadKey
import java.io.File
import java.util.TimeZone
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.showSystemBars

/**
 * Opens each scene of the store screenshots in the real app, over the answers of shared/fixtures/store, and draws it.
 * With the environment variable SHOTS (a folder), it draws every device and language into it (tools/shots), or only
 * SHOTS_DEVICE and SHOTS_LANGUAGE; otherwise it only proves that each scene still opens, in one language of a phone and
 * of a tablet.
 *
 * Android 13 computes the colours of Material You from the palette. Later versions read them from resources that a
 * device overlays and the JVM does not.
 */
@HiltAndroidTest
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], application = StoreTestApplication_Application::class)
class StoreScenesTest(private val device: String, private val language: String, private val scene: String) {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    private val content = Json.parseToJsonElement(
        File(System.getProperty("mycroblog.content"), "$language.json").readText(),
    ).jsonObject
    private val zone = TimeZone.getDefault()

    @Before
    fun startAsOnTheDevice() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        RuntimeEnvironment.setQualifiers("${LANGUAGES.getValue(language)}-${DEVICES.getValue(device)}")
        showSystemBars()
        RecordedMy.play(language)
        hilt.inject()
    }

    @OptIn(DelicateCoilApi::class)
    @After
    fun forget() {
        SingletonImageLoader.reset()
        Art.forget()
        TimeZone.setDefault(zone)
    }

    private fun said(name: String) =
        content.getValue(name).jsonPrimitive.content.substringBefore('\n').substringBefore('#').trim()

    private fun open(state: RootNavigationState, me: ReaderContext) = when (scene) {
        "home" -> state.select(TopLevelDestination.HOME)

        "thread" -> state.openDetail(ThreadKey(me, RecordedMy.id("thread")))

        "voice" -> state.showVoice(RecordedMy.id("room"))

        "event" -> {
            state.select(TopLevelDestination.EVENTS)
            state.openDetail(EventKey(RecordedMy.id("event")))
        }

        "notifications" -> state.select(TopLevelDestination.NOTIFICATIONS)

        "profile" -> state.select(TopLevelDestination.PROFILE)

        else -> error("no scene $scene")
    }

    /** What is on the picture once the scene has loaded. */
    private val shows: String = when (scene) {
        "home" -> said("sea")
        "thread" -> said("stars")
        "voice" -> content.getValue("names").jsonObject.getValue("noah").jsonPrimitive.content
        "event" -> said("eventText")
        "notifications" -> said("mention").removePrefix("@mika").trim()
        "profile" -> said("note")
        else -> error("no scene $scene")
    }

    /** The files of art/ that are on the picture on every device. */
    private val pictures = when (scene) {
        "home" -> listOf("mika", "sora", "sea")
        "thread" -> listOf("leo", "stars")
        "voice" -> listOf("tea", "hana", "leo", "noah")
        "event" -> emptyList()
        "notifications" -> listOf("mika", "hana", "noah", "sora", "yay")
        else -> listOf("mika", "header")
    }

    private fun shown(matcher: SemanticsMatcher) =
        compose.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /** Waits until all that the scene asks for is on the screen: no request, picture or progress for [QUIET]. */
    private fun awaitLoaded() {
        var asked = RecordedMy.asked
        var since = System.nanoTime()
        compose.waitUntil("the scene has loaded", 10_000) {
            val loading = !RecordedMy.idle || !Art.loading.idle || asked != RecordedMy.asked ||
                shown(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate))
            if (loading) {
                asked = RecordedMy.asked
                since = System.nanoTime()
            }
            System.nanoTime() - since > QUIET.inWholeNanoseconds
        }
        compose.waitForIdle()
    }

    @Test
    fun opens() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val signedIn = runBlocking { DebugSignIn.signIn(app, RecordedMy.ORIGIN, "access", "refresh") }
        val me = (signedIn as SignInResult.SignedIn).account.context
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                // Android veils the bar of the three buttons, and not that of the gestures.
                activity.window.isNavigationBarContrastEnforced = false
                activity.setContent {
                    MycroblogTheme { MycroblogRoot(requestPush = null, onSignIn = {}, start = { open(it, me) }) }
                }
            }
            val picture: Bitmap
            try {
                compose.waitUntil("$scene shows \"$shows\"", 10_000) { shown(hasText(shows, substring = true)) }
                compose.waitUntil("the number of notifications is read", 10_000) {
                    RecordedMy.answered(RecordedMy.MARKER)
                }
                if (scene == "profile") {
                    compose.waitUntil("the posts of the profile are shown", 10_000) {
                        shown(hasText(said("cake"), substring = true))
                    }
                    // The number of posts and what the editor starts from come with one answer.
                    val edit = hasText(app.getString(ProfileR.string.profile_edit)) and isEnabled()
                    compose.waitUntil("the profile can be edited", 10_000) {
                        compose.onAllNodes(edit).fetchSemanticsNodes().isNotEmpty()
                    }
                }
                compose.waitUntil("$pictures are read", 10_000) { Art.hasRead(pictures) }
                runBlocking { withTimeout(10_000) { awaitEmojiFont() } }
                awaitLoaded()
                picture = compose.onAllNodes(isRoot()).onFirst().captureToImage().asAndroidBitmap()
            } catch (late: ComposeTimeoutException) {
                throw AssertionError(
                    "${late.message}\n${compose.onAllNodes(isRoot()).printToString(Int.MAX_VALUE)}",
                    late,
                )
            } finally {
                assertEquals(
                    "record these answers with tools/shots/record.mjs",
                    emptyList<String>(),
                    RecordedMy.missing.toList(),
                )
            }
            val out = System.getenv("SHOTS") ?: return
            File(out).mkdirs()
            File(out, "$device-$language-$scene.png").outputStream().use {
                picture.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        }
    }

    companion object {
        /** The app takes less than this from an answer to the next request, or to showing it. */
        private val QUIET = 500.milliseconds

        /** The sizes of tools/shots/scenes.mjs. */
        private val DEVICES = mapOf(
            "phone" to "420dpi-1080x1920",
            "tablet-7" to "320dpi-1200x1920",
            "tablet-10" to "320dpi-1600x2560",
        )
        private val LANGUAGES = mapOf(
            "en" to "en-rUS",
            "ja" to "ja-rJP",
            "de" to "de-rDE",
            "es" to "es-rES",
            "fr" to "fr-rFR",
            "pt-BR" to "pt-rBR",
            "zh-Hans" to "b+zh+Hans+CN",
            "zh-Hant" to "b+zh+Hant+TW",
        )
        private val SCENES = listOf("home", "thread", "voice", "event", "notifications", "profile")

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1} {2}")
        fun scenes(): List<Array<String>> {
            val sets = if (System.getenv("SHOTS") != null) {
                val device = System.getenv("SHOTS_DEVICE")
                val language = System.getenv("SHOTS_LANGUAGE")
                DEVICES.keys.filter { it == (device ?: it) }
                    .flatMap { on -> LANGUAGES.keys.filter { it == (language ?: it) }.map { on to it } }
            } else {
                listOf("phone" to "ja", "tablet-10" to "en")
            }
            return sets.flatMap { (device, language) -> SCENES.map { arrayOf(device, language, it) } }
        }
    }
}
