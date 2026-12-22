package dev.mycroblog.core.designsystem

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.text.Spanned
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.emoji2.text.EmojiCompat
import androidx.emoji2.text.EmojiSpan
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** On Android 15, where EmojiCompat does nothing unless it is asked to. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class NotoEmojiTest {
    @get:Rule
    val compose = createComposeRule()

    @Before
    fun load() {
        drawEmojiInNoto(RuntimeEnvironment.getApplication())
        val loaded = CountDownLatch(1)
        EmojiCompat.get().registerInitCallback(
            { it.run() },
            object : EmojiCompat.InitCallback() {
                override fun onInitialized() = loaded.countDown()
            },
        )
        assertTrue(loaded.await(30, TimeUnit.SECONDS))
    }

    private fun spans(text: CharSequence): List<Pair<Int, Int>> {
        val drawn = EmojiCompat.get().process(text) as? Spanned ?: return emptyList()
        return drawn.getSpans(0, drawn.length, EmojiSpan::class.java)
            .map { drawn.getSpanStart(it) to drawn.getSpanEnd(it) }.sortedBy { it.first }
    }

    @Test
    fun `every emoji and tone of the picker is one glyph of the font`() {
        val data = Json.parseToJsonElement(File(System.getProperty("mycroblog.emoji"), "emoji.json").readText())
        val all = data.jsonObject.getValue("groups").jsonArray.flatMap { it.jsonObject.getValue("emoji").jsonArray }
            .map { it.jsonObject }.flatMap { listOf(it.getValue("e")) + it["t"]?.jsonArray.orEmpty() }
            .map { it.jsonPrimitive.content }
        assertTrue(all.size > 3_500)
        assertEquals(emptyList<String>(), all.filter { spans(it) != listOf(0 to it.length) })
    }

    @Test
    fun `the font draws a glyph in color`() {
        val drawn = EmojiCompat.get().process("🔥") as Spanned
        val span = drawn.getSpans(0, drawn.length, EmojiSpan::class.java).single()
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 48f }
        span.typefaceRasterizer.draw(Canvas(bitmap), 0f, 48f, paint)
        val pixels = IntArray(64 * 64).also { bitmap.getPixels(it, 0, 64, 0, 0, 64, 64) }
        assertTrue(pixels.count { it ushr 24 > 200 && (it shr 16 and 0xFF) - (it and 0xFF) > 60 } > 100)
    }

    @Test
    fun `numbers and signs of the text stay text`() {
        assertEquals(emptyList<Pair<Int, Int>>(), spans("#1 2* © 3"))
    }

    @Test
    fun `a text and a field are laid out with the font`() {
        compose.setContent {
            Column {
                Text(DANCER, Modifier.testTag("text"))
                BasicTextField(DANCER, {}, Modifier.testTag("field"))
            }
        }
        listOf("text", "field").forEach { tag ->
            val results = mutableListOf<TextLayoutResult>()
            compose.onNodeWithTag(tag).fetchSemanticsNode().config
                .getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
            val text = results.single().multiParagraph
            assertEquals(1f, text.getBoundingBox(1).width / text.getLineHeight(0), 0.3f)
        }
    }
}

/** A sequence of Unicode 17, which the font of Android 15 draws as a person and shoes. */
private const val DANCER = "a🧑‍🩰b"
