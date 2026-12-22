package dev.mycroblog.core.social

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.mycroblog.core.designsystem.awaitEmojiFont
import dev.mycroblog.core.model.ComposerSource
import dev.mycroblog.core.model.CustomEmoji
import dev.mycroblog.core.model.EmojiCategory
import dev.mycroblog.core.model.EmojiChoice
import dev.mycroblog.core.model.EmojiData
import dev.mycroblog.core.model.EmojiHabits
import dev.mycroblog.core.model.EmojiIndex
import dev.mycroblog.core.model.EmojiSection
import dev.mycroblog.core.model.PickerEmoji
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.serverSections
import java.io.InputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream

/** The emoji of Unicode in one language, ready to be shown and searched. */
internal class UnicodeEmoji(data: EmojiData, val language: String) {
    private val entries = data.groups.flatMap { it.emoji }
    private val choices = entries.map { EmojiChoice(it.text, (if (japanese) it.ja else it.en).first(), it.tones) }
    val byCode = choices.associateBy { it.code }
    val sections = data.groups.mapNotNull { group ->
        val category = EmojiCategory.entries.find { it.group == group.id } ?: return@mapNotNull null
        EmojiSection(category, null, group.emoji.map { byCode.getValue(it.text) })
    }
    val index = EmojiIndex(choices) { i ->
        val entry = entries[i]
        val languages = if (japanese) listOf(entry.ja, entry.en) else listOf(entry.en)
        EmojiIndex.Words(
            languages.map { it.first() } + entry.text + entry.tones,
            languages.flatMap { it.getOrNull(1).orEmpty().split('|') },
        )
    }
    private val japanese get() = language == JAPANESE
}

/** The own emoji of the server of [reader], ready to be shown and searched. */
internal class ServerEmoji(val reader: ReaderContext, val items: List<PickerEmoji>) {
    private val offered = items.distinctBy { it.code }
    private val choices = offered.map { EmojiChoice(it.code, it.code, image = it.staticImage) }
    val byCode = choices.associateBy { it.code }
    val sources = offered.associateBy { it.code }
    val custom: Map<String, CustomEmoji> =
        offered.mapNotNull { item -> item.custom()?.let { item.code to it } }.toMap()
    val sections = serverSections(choices) { offered[it].category }
    val index = EmojiIndex(choices) { i ->
        EmojiIndex.Words(listOf(offered[i].code.trim(':')), offered[i].aliases + listOfNotNull(offered[i].category))
    }
}

/**
 * The emoji of all pickers. Those of Unicode are read once, and those of the server shown last are kept, so that a
 * picker opens with both.
 */
@Singleton
class EmojiLibrary internal constructor(
    private val source: ComposerSource,
    private val habits: EmojiHabits,
    internal val pictures: EmojiPictures,
    private val open: () -> InputStream,
) {
    @Inject
    constructor(@ApplicationContext context: Context, source: ComposerSource, habits: EmojiHabits) :
        this(source, habits, EmojiPictures(context), { context.assets.open("emoji/emoji.json") })

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val reading = Mutex()

    @Volatile private var unicode: UnicodeEmoji? = null

    @Volatile private var server: ServerEmoji? = null

    internal val tone: StateFlow<Int> = habits.tone.catch { emit(0) }.stateIn(scope, SharingStarted.Eagerly, 0)

    /** Reads the font and the emoji of Unicode before a picker asks for them. */
    suspend fun prepare(language: String) {
        awaitEmojiFont()
        unicode(language)
    }

    internal fun ready(language: String) = unicode?.takeIf { it.language == language }

    @OptIn(ExperimentalSerializationApi::class)
    internal suspend fun unicode(language: String): UnicodeEmoji = withContext(Dispatchers.Default) {
        reading.withLock {
            ready(language) ?: UnicodeEmoji(open().use { DATA.decodeFromStream(it) }, language).also { unicode = it }
        }
    }

    internal fun held(reader: ReaderContext) = server?.takeIf { it.reader == reader }

    internal suspend fun server(reader: ReaderContext): ServerEmoji = withContext(Dispatchers.Default) {
        val items = source.emoji(reader)
        held(reader)?.takeIf { it.items == items } ?: ServerEmoji(reader, items).also { server = it }
    }

    internal suspend fun frequent(reader: ReaderContext): List<String> =
        withContext(Dispatchers.Default) { runCatching { habits.frequent(reader) }.getOrDefault(emptyList()) }

    /** Counts a choice after the picker has closed. */
    internal fun used(reader: ReaderContext, code: String) {
        scope.launch { runCatching { habits.used(reader, code) } }
    }

    internal fun chooseTone(tone: Int) {
        scope.launch { runCatching { habits.chooseTone(tone) } }
    }
}

internal const val JAPANESE = "ja"
private val DATA = Json { ignoreUnknownKeys = true }
