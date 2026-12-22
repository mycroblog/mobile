package dev.mycroblog.core.social

import androidx.compose.ui.graphics.ImageBitmap
import dev.mycroblog.core.model.ComposerSource
import dev.mycroblog.core.model.EmojiHabits
import dev.mycroblog.core.model.PickerEmoji
import dev.mycroblog.core.model.PostDraft
import dev.mycroblog.core.model.PostingDefaults
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.TimelinePost
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.robolectric.RuntimeEnvironment

internal val PICKER_READER = ReaderContext("https://my.example", "1")

/** The own emoji of a server with [count] of them in ten categories. */
internal fun ownEmoji(count: Int) = List(count) {
    PickerEmoji(":own_$it:", "https://my.example/$it.gif", "Set ${it % 10}", listOf("alias$it"), "still:$it")
}

internal class PickerSource(var emoji: suspend () -> List<PickerEmoji>) : ComposerSource {
    override suspend fun emoji(reader: ReaderContext) = emoji()
    override suspend fun cached(reader: ReaderContext) = PostingDefaults()
    override suspend fun defaults(reader: ReaderContext) = PostingDefaults()
    override suspend fun target(reader: ReaderContext, id: String?, uri: String?): TimelinePost? = null
    override suspend fun redraft(reader: ReaderContext, id: String): Pair<String?, PostDraft> = error("unused")
}

internal class PickerHabits(private val frequent: List<String> = emptyList()) : EmojiHabits {
    override val tone = MutableStateFlow(0)
    val used = CompletableDeferred<String>()

    override suspend fun chooseTone(tone: Int) {
        this.tone.value = tone
    }
    override suspend fun frequent(reader: ReaderContext) = frequent
    override suspend fun used(reader: ReaderContext, code: String) {
        used.complete(code)
    }
}

/** Counts the pictures that the cells ask for. */
internal class CountedPictures {
    val fetched = AtomicInteger()
    val drawn = AtomicInteger()
    val pictures = EmojiPictures(
        fetched = { _, _ -> null },
        fetch = { _, size ->
            fetched.incrementAndGet()
            ImageBitmap(size, size)
        },
    ) { _, size ->
        drawn.incrementAndGet()
        ImageBitmap(size, size)
    }
}

internal fun library(
    source: ComposerSource,
    habits: EmojiHabits,
    pictures: EmojiPictures = CountedPictures().pictures,
) = EmojiLibrary(source, habits, pictures) {
    RuntimeEnvironment.getApplication().assets.open("emoji/emoji.json")
}
