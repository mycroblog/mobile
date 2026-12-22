package dev.mycroblog.feature.settings.impl

import dev.mycroblog.core.model.Audience
import dev.mycroblog.core.model.AudienceRule
import dev.mycroblog.core.model.NoticeKind
import dev.mycroblog.core.model.Price
import dev.mycroblog.core.model.SignedInAccount
import java.time.Instant
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountSettingsTest {
    @Test
    fun accountToolsNeverChooseAnotherAccountOnExpiryOrGuestSwitch() {
        val a = SignedInAccount("https://a.example", "1", "sam", "Sam")
        val b = a.copy(origin = "https://b.example")
        val ui = SettingsUiState(listOf(a, b), b.context.key)
        assertEquals(b, ui.selected)
        assertNull(ui.copy(shownKey = null).selected)
        assertNull(ui.copy(accounts = listOf(a, b.copy(needsSignIn = true))).selected)
        assertNull(ui.copy(accounts = listOf(a)).selected)
    }

    @Test
    fun onlyAWiderAudienceCanAskForApproval() {
        val rule = AudienceRule(Audience.MENTIONED, Audience.FOLLOWERS)
        assertEquals(listOf(Audience.FOLLOWERS, Audience.EVERYONE), rule.askable)
        assertEquals(AudienceRule(Audience.NOBODY, Audience.FOLLOWERS), rule.letting(Audience.NOBODY))
        assertEquals(AudienceRule(Audience.FOLLOWERS, null), rule.letting(Audience.FOLLOWERS))
        assertTrue(AudienceRule(Audience.EVERYONE).askable.isEmpty())
    }

    @Test
    fun noticesForStaffAreApartFromThoseOfTheReader() {
        val (staff, own) = NoticeKind.entries.partition { it.name.startsWith("ADMIN_") }
        assertTrue(staff.all { it.group == NoticeGroup.STAFF })
        assertFalse(own.any { it.group == NoticeGroup.STAFF })
    }

    @Test
    fun aPriceIsWrittenAsItsCurrencyIs() {
        assertEquals("¥500", formatPrice(Price("500", "JPY"), Locale.US))
        assertEquals("$4.50", formatPrice(Price("4.5", "USD"), Locale.US))
        assertEquals("$0.125", formatPrice(Price("0.125", "USD"), Locale.US))
        assertEquals("5 coins", formatPrice(Price("5", "coins"), Locale.US))
    }

    @Test
    fun aTimeZoneIsFoundByItsCityInTheReadersLanguageAndByItsOwnName() {
        val names = ZoneNames(Locale.JAPANESE) { if (it == "Asia/Tokyo") "東京" else null }
        assertEquals("東京", names.name("Asia/Tokyo"))
        assertEquals("New York", names.name("America/New_York"))
        assertEquals(listOf("Asia/Tokyo"), zoneChoices("東京", emptyList(), names))
        assertEquals(listOf("Asia/Tokyo"), zoneChoices("asia/tokyo", emptyList(), names))
        assertEquals(listOf("America/New_York"), zoneChoices("new york", emptyList(), names))
        assertEquals("Europe/Paris", zoneChoices("", listOf("Europe/Paris"), names).first())
        assertTrue(zoneChoices("no such city", listOf("Europe/Paris"), names).isEmpty())
        val now = Instant.parse("2026-01-01T00:00:00Z")
        assertEquals("GMT+09:00", zoneOffset("Asia/Tokyo", now))
        assertEquals("GMT", zoneOffset("UTC", now))
    }

    @Test
    fun aliasesAreReadHoweverTheyAreParted() {
        assertEquals(listOf("cat", "neko", "kitty"), aliasesOf(" cat, :neko:、kitty cat "))
        assertTrue(aliasesOf(" ").isEmpty())
    }
}
