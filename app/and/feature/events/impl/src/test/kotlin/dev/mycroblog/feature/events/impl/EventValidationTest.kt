package dev.mycroblog.feature.events.impl

import dev.mycroblog.core.model.EventDate
import dev.mycroblog.core.model.EventPlaces
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EventValidationTest {
    private val tokyo = ZoneId.of("Asia/Tokyo")

    @Test
    fun linksInADescriptionAreOnlySafeOnes() {
        val text = "Visit https://example.org/entry. Skip file:///tmp/x and https://trusted.org@other.org"
        assertEquals(listOf(6 to "https://example.org/entry"), eventLinks(text).toList())
    }

    @Test
    fun theZoneOfAnEventIsNamedOnlyWhereItsClocksDiffer() {
        val event = EventDate(0, 1000)
        val own = event.label("Asia/Tokyo", tokyo, Locale.ENGLISH)
        assertEquals(1, own.lines().size)
        assertFalse("Asia" in own)
        assertEquals(own, event.label("Asia/Seoul", tokyo, Locale.ENGLISH))
        assertEquals(own, event.label("not a zone", tokyo, Locale.ENGLISH))
        val lines = event.label("Europe/Paris", tokyo, Locale.ENGLISH).lines()
        assertEquals(own, lines.first())
        assertTrue(lines.last().endsWith(zoneName(ZoneId.of("Europe/Paris"), Locale.ENGLISH)))
    }

    @Test
    fun zonesAreFoundByPlaceNameAndId() {
        val all = zoneChoices("", listOf("Asia/Tokyo", "Asia/Tokyo"), Locale.ENGLISH).map { it.first }
        assertEquals("Asia/Tokyo", all.first())
        assertEquals(all.distinct(), all)
        assertTrue("UTC" in all)
        for (query in listOf("new york", "America/New", "Eastern")) {
            assertTrue(query, zoneChoices(query, emptyList(), Locale.ENGLISH).any { it.first == "America/New_York" })
        }
        assertTrue(zoneChoices("no such place", listOf("Asia/Tokyo"), Locale.ENGLISH).isEmpty())
    }

    @Test
    fun aReminderOffersThePresetsThatNoOtherOneHas() {
        assertEquals(listOf(5, 15, 30, 60, 180, 1440, 10080), reminderChoices(emptyList(), null))
        assertEquals(listOf(5, 15, 30, 60, 180, 10080), reminderChoices(listOf(60, 1440), 60))
        assertEquals(listOf(5, 15, 30, 45, 60, 180, 10080), reminderChoices(listOf(45, 1440), 45))
    }

    @Test
    fun datesRejectWhatTheServerRefuses() {
        val week = 7 * DAY
        assertTrue(EventDate(1, 1 + week).valid(0))
        assertFalse(EventDate(0, week).valid(0))
        assertFalse(EventDate(2, 1).valid(0))
        assertFalse(EventDate(1, 2 + week).valid(0))
    }

    @Test
    fun aPlaceSaysWhichFieldIsMissingOrUnsafe() {
        assertTrue(EventPlaces().valid())
        assertTrue(EventPlaces(linkName = "Venue", link = "https://example.org").valid())
        assertEquals(setOf(PlaceProblem.ADDRESS), EventPlaces(venue = "Venue").errors())
        assertEquals(setOf(PlaceProblem.VENUE), EventPlaces(address = "Street").errors())
        assertEquals(setOf(PlaceProblem.LINK_NAME), EventPlaces(link = "https://example.org").errors())
        assertEquals(setOf(PlaceProblem.LINK), EventPlaces(linkName = "Venue", link = "intent://example.org").errors())
        assertEquals(
            setOf(PlaceProblem.MAP),
            EventPlaces(venue = "Venue", address = "Street", map = "geo:0,0").errors(),
        )
    }
}
