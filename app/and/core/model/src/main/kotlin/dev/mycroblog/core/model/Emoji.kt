package dev.mycroblog.core.model

import java.text.Normalizer
import java.util.Locale
import kotlin.math.pow
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** The emoji of `shared/emoji/emoji.json`. */
@Serializable
data class EmojiData(val groups: List<Group>) {
    @Serializable
    data class Group(val id: String, val emoji: List<Entry>)

    /** An emoji with its five [tones] from light to dark, and its name and keywords in English and Japanese. */
    @Serializable
    data class Entry(
        @SerialName("e") val text: String,
        @SerialName("t") val tones: List<String> = emptyList(),
        val en: List<String>,
        val ja: List<String>,
    )
}

/** The groups of a picker, in their order. */
enum class EmojiCategory(val group: String? = null) {
    FREQUENT,
    SERVER,
    SMILEYS("smileys-emotion"),
    PEOPLE("people-body"),
    NATURE("animals-nature"),
    FOOD("food-drink"),
    TRAVEL("travel-places"),
    ACTIVITIES("activities"),
    OBJECTS("objects"),
    SYMBOLS("symbols"),
    FLAGS("flags"),
}

/** One emoji of a picker: of Unicode with its [tones], or one of the server as `:shortcode:` with its [image]. */
data class EmojiChoice(
    val code: String,
    val name: String,
    val tones: List<String> = emptyList(),
    val image: String? = null,
) {
    /** The emoji in a tone: 0 for none, 1 to 5 from light to dark. */
    fun toned(tone: Int): String = tones.getOrNull(tone - 1) ?: code
}

/** The emoji under one heading of a picker, which is the name of the [category] when it has no [title]. */
class EmojiSection(
    val category: EmojiCategory,
    val title: String?,
    val choices: List<EmojiChoice>,
    val failed: Boolean = false,
) {
    val id: String = if (title == null) category.name else "${category.name}/$title"

    /** The rows and cells of a grid: the heading, the line of a failure and the emoji. */
    val size: Int = 1 + (if (failed) 1 else 0) + choices.size
}

/** The sections of a picker as the places of one grid, found without going over the emoji. */
class EmojiShelf(val sections: List<EmojiSection>) {
    private val starts = IntArray(sections.size).also { starts ->
        var next = 0
        sections.forEachIndexed { i, section ->
            starts[i] = next
            next += section.size
        }
    }
    val categories: List<EmojiCategory> = sections.map { it.category }.distinct()

    fun sectionAt(place: Int): EmojiSection? {
        val found = starts.binarySearch(place)
        return sections.getOrNull(if (found >= 0) found else -found - 2)
    }

    fun start(category: EmojiCategory): Int = sections.indexOfFirst { it.category == category }.let {
        if (it < 0) 0 else starts[it]
    }

    /** Where the entry at [place] of [before] is here, or the nearest one of its section. */
    fun follow(before: EmojiShelf, place: Int): Int {
        val section = before.sectionAt(place) ?: return place
        val now = sections.indexOfFirst { it.id == section.id }
        if (now < 0) return place.coerceAtMost((starts.lastOrNull() ?: 0))
        val inside = place - before.starts[before.sections.indexOf(section)]
        return starts[now] + inside.coerceAtMost(sections[now].size - 1)
    }
}

/** The own emoji of a server under their headings: those without a category first. */
fun serverSections(emoji: List<EmojiChoice>, category: (Int) -> String?): List<EmojiSection> =
    emoji.indices.groupBy { category(it)?.trim().orEmpty() }.toSortedMap().map { (title, places) ->
        EmojiSection(EmojiCategory.SERVER, title.ifEmpty { null }, places.map { emoji[it] })
    }

/** The same text for what a reader types and what it is to find: without width, case, kind of kana and style. */
fun foldEmojiText(text: String): String {
    val folded = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
    return buildString(folded.length) {
        folded.forEach {
            when (it) {
                in KATAKANA -> append(it - KANA_DISTANCE)
                EMOJI_STYLE, NAME, WORD -> Unit
                else -> append(it)
            }
        }
    }
}

/** What finds the emoji of a list, folded once. */
class EmojiIndex(private val choices: List<EmojiChoice>, words: (Int) -> Words) {
    class Words(val names: List<String>, val keywords: List<String>)

    private val entries = Array(choices.size) { i ->
        val found = words(i)
        buildString {
            found.names.forEach { append(NAME).append(foldEmojiText(it)).append(NAME) }
            found.keywords.forEach { append(WORD).append(foldEmojiText(it)) }
        }
    }

    internal fun collect(term: String, ranks: List<MutableList<EmojiChoice>>, goOn: () -> Unit) {
        val exact = "$NAME$term$NAME"
        val name = "$NAME$term"
        val word = "$WORD$term"
        entries.forEachIndexed { i, entry ->
            if (i % STRIDE == 0) goOn()
            if (term !in entry) return@forEachIndexed
            val rank = when {
                exact in entry -> 0
                name in entry -> 1
                word in entry -> 2
                else -> 3
            }
            ranks[rank] += choices[i]
        }
    }
}

/**
 * The emoji that [query] finds in [indexes], or null when it asks for none: an exact name, the beginning of a name, the
 * beginning of a keyword, then what contains it, each in the order of the indexes. [goOn] throws to end a search.
 */
fun searchEmoji(indexes: List<EmojiIndex>, query: String, goOn: () -> Unit = {}): List<EmojiChoice>? {
    val term = foldEmojiText(query).trim { it == ':' || it.isWhitespace() }
    if (term.isEmpty()) return null
    val ranks = List(4) { mutableListOf<EmojiChoice>() }
    indexes.forEach { it.collect(term, ranks, goOn) }
    return ranks.flatten()
}

/** How much one emoji was chosen: each choice counts 1 when it is made and half of that [HALF_LIFE] later. */
@Serializable
data class EmojiUse(val code: String, val score: Double, val at: Long) {
    fun score(now: Long): Double = score * 0.5.pow((now - at).coerceAtLeast(0) / HALF_LIFE)
}

/** Counts a choice of [code] at [now], and forgets the least used ones. */
fun List<EmojiUse>.used(code: String, now: Long): List<EmojiUse> {
    val before = find { it.code == code }?.score(now) ?: 0.0
    // The one just chosen stays, however little it counts yet.
    return listOf(EmojiUse(code, before + 1, now)) + filterNot { it.code == code }.byScore(now).take(KEPT_USES - 1)
}

fun List<EmojiUse>.mostUsed(now: Long): List<String> = byScore(now).take(FREQUENT).map { it.code }

private fun List<EmojiUse>.byScore(now: Long) = sortedByDescending { it.score(now) }

/** What the reader chose in the pickers of this device. */
interface EmojiHabits {
    /** The tone of all emoji, 0 for none, 1 to 5 from light to dark. */
    val tone: Flow<Int>
    suspend fun chooseTone(tone: Int)

    /** The codes chosen most by this account, without their tone. */
    suspend fun frequent(reader: ReaderContext): List<String>
    suspend fun used(reader: ReaderContext, code: String)
}

private val KATAKANA = '\u30A1'..'\u30F6'
private const val KANA_DISTANCE = 0x60
private const val EMOJI_STYLE = '\uFE0F'
private const val NAME = '\u0001'
private const val WORD = '\u0002'
private const val STRIDE = 256
private const val HALF_LIFE = 14 * 86_400_000.0
private const val FREQUENT = 32
private const val KEPT_USES = 100
