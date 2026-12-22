package dev.mycroblog.core.social

import android.content.Context
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import coil3.BitmapImage
import coil3.SingletonImageLoader
import coil3.decode.BitmapFactoryDecoder
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import dev.mycroblog.core.designsystem.awaitEmojiFont
import dev.mycroblog.core.designsystem.emojiPicture
import dev.mycroblog.core.model.EmojiChoice
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * The pictures of the cells at their size, made off the main thread. A grid draws a bitmap for each cell: shaping the
 * emoji as text, and decoding its glyph while drawing, would cost every frame of a scroll.
 *
 * What a cell asks for ends with the cell. The images of the server wait until the grid is calm and their cell has
 * stayed in view, so that a fling asks for none that it passes, and a few are read at a time.
 */
internal class EmojiPictures(
    private val fetched: (url: String, size: Int) -> ImageBitmap?,
    private val fetch: suspend (url: String, size: Int) -> ImageBitmap?,
    private val drawing: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(DRAWN_AT_ONCE),
    private val draw: (emoji: String, size: Int) -> ImageBitmap,
) {
    constructor(context: Context) : this(
        fetched = { url, size ->
            val held = SingletonImageLoader.get(context).memoryCache?.get(MemoryCache.Key(pictureKey(url, size)))
            (held?.image as? BitmapImage)?.bitmap?.asImageBitmap()
        },
        fetch = { url, size ->
            // One still picture, never larger than the cell shows it.
            val request = ImageRequest.Builder(context).data(url).size(size)
                .decoderFactory(BitmapFactoryDecoder.Factory()).memoryCacheKey(pictureKey(url, size)).build()
            val result = SingletonImageLoader.get(context).execute(request)
            ((result as? SuccessResult)?.image as? BitmapImage)?.bitmap?.asImageBitmap()
        },
        draw = { emoji, size -> emojiPicture(emoji, size).asImageBitmap() },
    )

    private val glyphs = object : LruCache<String, ImageBitmap>(GLYPH_BYTES) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * BYTES_PER_PIXEL
    }
    private val fetching = Semaphore(FETCHED_AT_ONCE)

    /** The picture when it is at hand, for the first frame of a cell. */
    fun ready(choice: EmojiChoice, shown: String, size: Int): ImageBitmap? = when (val url = choice.image) {
        null -> glyphs[pictureKey(shown, size)]
        "" -> null
        else -> fetched(url, size)
    }

    suspend fun load(choice: EmojiChoice, shown: String, size: Int, calm: StateFlow<Boolean>): ImageBitmap? =
        when (val url = choice.image) {
            null -> {
                awaitEmojiFont()
                withContext(drawing) { draw(shown, size).also { glyphs.put(pictureKey(shown, size), it) } }
            }

            "" -> null

            else -> {
                delay(SETTLED)
                calm.first { it }
                fetching.withPermit { fetch(url, size) }
            }
        }
}

/** What does not scroll. */
internal val CALM: StateFlow<Boolean> = MutableStateFlow(true)

private fun pictureKey(what: String, size: Int) = "emoji:$size:$what"

private const val DRAWN_AT_ONCE = 2
private const val FETCHED_AT_ONCE = 6
private const val BYTES_PER_PIXEL = 4

/** About 450 glyphs of a dense screen, several screens of the grid. */
private const val GLYPH_BYTES = 16 * 1024 * 1024
private val SETTLED = 80.milliseconds
