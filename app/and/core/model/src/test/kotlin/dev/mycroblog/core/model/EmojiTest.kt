package dev.mycroblog.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EmojiTest {
    private fun index(vararg entries: Triple<String, List<String>, List<String>>) =
        EmojiIndex(entries.map { EmojiChoice(it.first, it.second.first()) }) {
            EmojiIndex.Words(entries[it].second, entries[it].third)
        }

    private val server = index(
        Triple(":party_cat:", listOf("party_cat"), listOf("Celebrate")),
        Triple(":heart_eyes_cat:", listOf("heart_eyes_cat"), emptyList()),
    )
    private val unicode = index(
        Triple("🎉", listOf("party popper", "クラッカー", "🎉"), listOf("celebration", "party", "お祝い")),
        Triple("🥳", listOf("partying face", "パーティー", "🥳"), listOf("celebration", "horn")),
        Triple("❤️", listOf("red heart", "赤いハート", "❤️"), listOf("love")),
        Triple("🐈", listOf("cat", "ネコ", "🐈"), listOf("pet")),
        Triple("👋", listOf("waving hand", "バイバイ", "👋", "👋🏽"), listOf("wave")),
    )

    private fun find(query: String) = searchEmoji(listOf(server, unicode), query)?.map { it.code }

    @Test
    fun `an exact name comes first, then beginnings of names and keywords, then the rest`() {
        assertEquals(listOf("🐈", ":party_cat:", ":heart_eyes_cat:"), find("cat"))
        assertEquals(listOf(":party_cat:", "🎉", "🥳"), find("party"))
        assertEquals(listOf(":party_cat:", "🎉", "🥳"), find("celebr"))
        assertEquals(listOf(":heart_eyes_cat:", "❤️"), find("heart"))
    }

    @Test
    fun `width, case, kind of kana and colons make no difference`() {
        listOf("ﾊﾞｲﾊﾞｲ", "ばいばい", "バイバイ").forEach { assertEquals(it, listOf("👋"), find(it)) }
        assertEquals(listOf("🐈"), find("ねこ"))
        assertEquals(listOf(":party_cat:"), find(" :ＰＡＲＴＹ_cat: "))
    }

    @Test
    fun `the emoji itself is found, in a tone and without its style too`() {
        assertEquals(listOf("👋"), find("👋🏽"))
        assertEquals(listOf("❤️"), find("❤"))
    }

    @Test
    fun `nothing asked is no search, and nothing found is an empty one`() {
        assertNull(find(" : "))
        assertEquals(emptyList<String>(), find("zebra"))
    }

    @Test
    fun `newer choices count more`() {
        val day = 86_400_000L
        val old = (1..3).fold(emptyList<EmojiUse>()) { uses, _ -> uses.used("👍", 0) }
        assertEquals(listOf("👍", "🎉"), old.used("🎉", day).mostUsed(day))
        assertEquals(listOf("🎉", "👍"), old.used("🎉", 60 * day).mostUsed(60 * day))
    }

    @Test
    fun `at most 32 are frequent, and the latest is never the one forgotten`() {
        val uses = (1..300).fold(emptyList<EmojiUse>()) { uses, i -> uses.used(":e$i:", 0).used(":e$i:", 0) }
        assertEquals(32, uses.mostUsed(0).size)
        assertEquals(100, uses.size)
        assertEquals(1, uses.used("🎉", 0).count { it.code == "🎉" })
    }

    @Test
    fun `an emoji without tones keeps its form`() {
        val hand = EmojiChoice("✋", "raised hand", listOf("✋🏻", "✋🏼", "✋🏽", "✋🏾", "✋🏿"))
        assertEquals(listOf("✋", "✋🏻", "✋🏿"), listOf(0, 1, 5).map(hand::toned))
        assertEquals("🐈", EmojiChoice("🐈", "cat").toned(3))
    }

    private fun section(category: EmojiCategory, count: Int, title: String? = null, failed: Boolean = false) =
        EmojiSection(category, title, List(count) { EmojiChoice("$category$title$it", "") }, failed)

    @Test
    fun `a place belongs to the last heading before it`() {
        val shelf = EmojiShelf(
            listOf(
                section(EmojiCategory.FREQUENT, 8),
                section(EmojiCategory.SERVER, 0, failed = true),
                section(EmojiCategory.SMILEYS, 3),
            ),
        )
        assertEquals(listOf(0, 9, 11), EmojiCategory.entries.take(3).map(shelf::start))
        assertEquals(
            listOf(0, 0, 1, 1, 2, 2).map { EmojiCategory.entries[it] },
            listOf(0, 8, 9, 10, 11, 14).map { shelf.sectionAt(it)?.category },
        )
    }

    @Test
    fun `a place stays with its emoji when the ones of the server come in above`() {
        val before = EmojiShelf(listOf(section(EmojiCategory.FREQUENT, 8), section(EmojiCategory.SMILEYS, 30)))
        val after = EmojiShelf(
            listOf(
                section(EmojiCategory.FREQUENT, 8),
                section(EmojiCategory.SERVER, 2000),
                section(EmojiCategory.SMILEYS, 30),
            ),
        )
        assertEquals(20 + 2001, after.follow(before, 20))
        assertEquals(3, after.follow(before, 3))
    }

    @Test
    fun `the emoji without a category lead those of the server`() {
        val emoji = List(4) { EmojiChoice(":$it:", "$it") }
        val sections = serverSections(emoji) { listOf("cats", null, "blobs", " ")[it] }
        assertEquals(listOf(null, "blobs", "cats"), sections.map { it.title })
        assertEquals(listOf(":1:", ":3:"), sections.first().choices.map { it.code })
    }
}
