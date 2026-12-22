package dev.mycroblog.core.designsystem

import android.content.Context
import android.content.res.AssetManager
import android.graphics.Typeface
import androidx.emoji2.text.EmojiCompat
import androidx.emoji2.text.MetadataRepo
import kotlin.concurrent.thread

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

private const val NOTO = "noto-emoji/NotoColorEmoji-emojicompat.ttf"
