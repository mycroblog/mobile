package dev.mycroblog.core.designsystem

import android.content.Context
import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Spanned
import androidx.core.graphics.createBitmap
import androidx.emoji2.text.EmojiCompat
import androidx.emoji2.text.EmojiSpan
import androidx.emoji2.text.MetadataRepo
import kotlin.concurrent.thread
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Draws every Unicode emoji of the app, text fields included, in the Noto Color Emoji of its assets. Text that is laid
 * out before the font is read is laid out again.
 *
 * Only the emoji that the maker of a device reserves for the system (`EmojiConsistency`, none in Android itself) stay
 * with the font of the system.
 */
fun drawEmojiInNoto(context: Context) {
    EmojiCompat.init(
        NotoConfig(context.assets)
            .setReplaceAll(true)
            // From Android 15 on EmojiCompat leaves all emoji to the system without this.
            .setUseAfterUpdatableSystemFonts(true),
    )
}

private class NotoConfig(assets: AssetManager) :
    EmojiCompat.Config(
        { callback ->
            thread(name = "noto-emoji") {
                try {
                    val font = Typeface.createFromAsset(assets, NOTO)
                    callback.onLoaded(assets.open(NOTO).use { MetadataRepo.create(font, it) })
                } catch (e: Exception) {
                    // The emoji stay those of the system.
                    callback.onFailed(e)
                }
            }
        },
    )

/** Waits until the font is read. Without one, emoji are drawn in the font of the system. */
suspend fun awaitEmojiFont() {
    if (!EmojiCompat.isConfigured()) return
    suspendCancellableCoroutine { wait ->
        val read = object : EmojiCompat.InitCallback() {
            override fun onInitialized() = wait.resume(Unit)
            override fun onFailed(throwable: Throwable?) = wait.resume(Unit)
        }
        wait.invokeOnCancellation { EmojiCompat.get().unregisterInitCallback(read) }
        EmojiCompat.get().registerInitCallback(Runnable::run, read)
    }
}

/** One [emoji] in the font of the app as a picture of [size] pixels, which can be drawn on any thread. */
fun emojiPicture(emoji: String, size: Int): Bitmap {
    val ready = EmojiCompat.isConfigured() && EmojiCompat.get().loadState == EmojiCompat.LOAD_STATE_SUCCEEDED
    val text = if (ready) EmojiCompat.get().process(emoji) as? Spanned else null
    val glyph = text?.getSpans(0, text.length, EmojiSpan::class.java)?.singleOrNull()?.typefaceRasterizer
    val picture = createBitmap(size, size)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    paint.textSize = size / EM_WIDTH
    glyph?.let { paint.typeface = it.typeface }
    val baseline = (size - paint.ascent() - paint.descent()) / 2
    if (glyph != null) {
        glyph.draw(Canvas(picture), 0f, baseline, paint)
    } else {
        Canvas(picture).drawText(emoji, (size - paint.measureText(emoji)) / 2, baseline, paint)
    }
    picture.prepareToDraw()
    return picture
}

/** How wide a glyph of the font is in its size of text. */
private const val EM_WIDTH = 1.245f
private const val NOTO = "noto-emoji/NotoColorEmoji-emojicompat.ttf"
