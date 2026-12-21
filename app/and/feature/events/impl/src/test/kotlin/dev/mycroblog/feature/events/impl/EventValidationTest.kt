package dev.mycroblog.feature.events.impl

import dev.mycroblog.core.model.EventDate
import dev.mycroblog.core.model.EventPlaces
import dev.mycroblog.core.model.EventPoll
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EventValidationTest {
    @Test
    fun linksAndEventZone() {
        val text = "Visit https://example.org/entry. Skip file:///tmp/x and https://trusted.org@other.org"
        assertEquals(listOf(6 to "https://example.org/entry"), eventLinks(text).toList())
        val event = EventDate(0, 1000)
        val zone = java.time.ZoneId.of("Asia/Tokyo")
        assertEquals(2, event.label("Europe/Paris", zone).lines().size)
        assertTrue(event.label("Europe/Paris", zone).startsWith(event.label("Asia/Tokyo", zone)))
        assertTrue(event.label("Europe/Paris", zone).endsWith("Europe/Paris"))
    }

    @Test
    fun remindersAreDistinctAndBoundedWithAnExplicitOffSwitch() {
        assertEquals(listOf(5, 60, 10080), parseMinutes("5, 60, 10080"))
        assertEquals(emptyList<Int>(), parseMinutes(""))
        listOf("4", "10081", "6,6", "8,9,10,11", "no", "5,").forEach { assertNull(parseMinutes(it)) }
    }

    @Test
    fun datesAndVenuesRejectInvalidOrUnsafeValues() {
        val week = 7 * 86400000L
        assertTrue(EventDate(1, 1 + week).valid(0))
        assertFalse(EventDate(0, week).valid(0))
        assertFalse(EventDate(2, 1).valid(0))
        assertFalse(EventDate(1, 2 + week).valid(0))
        assertTrue(EventPlaces(linkName = "Venue", link = "https://example.org").valid())
        assertFalse(EventPlaces(venue = "Venue").valid())
        assertFalse(EventPlaces(linkName = "Venue", link = "intent://example.org").valid())
    }

    @Test
    fun boardPollRequiresUniqueNonemptyChoicesAndValidDuration() {
        val poll = EventPoll(listOf("A", "B"), 300, false, false)
        assertTrue(poll.valid())
        assertFalse(poll.copy(options = listOf("A", "A ")).valid())
        assertFalse(poll.copy(options = listOf("A", "")).valid())
        assertFalse(poll.copy(seconds = 299).valid())
    }
}
