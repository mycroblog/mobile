package dev.mycroblog.feature.timeline.impl

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.IntSize
import dev.mycroblog.core.designsystem.languageChoices
import dev.mycroblog.core.model.ArticleDraft
import dev.mycroblog.core.model.DraftFocus
import dev.mycroblog.core.model.DraftMedia
import dev.mycroblog.core.model.EventPoll
import dev.mycroblog.core.model.PostDraft
import dev.mycroblog.core.model.PostVisibility
import dev.mycroblog.core.model.PostingDefaults
import dev.mycroblog.core.model.ServerDraft
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposerFunctionsTest {
    private val all = PostVisibility.entries

    @Test
    fun aDraftSaysTheFirstThingThatKeepsItFromBeingSent() {
        fun problem(draft: PostDraft, defaults: PostingDefaults = PostingDefaults()) = draft.problem(defaults, all, 0)
        val photo = DraftMedia("photo", "image/png")
        assertEquals(DraftProblem.EMPTY, problem(PostDraft()))
        assertNull(problem(PostDraft("Hello")))
        assertNull(problem(PostDraft(media = listOf(photo))))
        assertEquals(DraftProblem.LONG, problem(PostDraft("Hello"), PostingDefaults(maxCharacters = 4)))
        assertEquals(
            DraftProblem.DESCRIPTION,
            problem(PostDraft(media = listOf(photo)), PostingDefaults(requireDescriptions = true)),
        )
        assertEquals(DraftProblem.RECIPIENT, problem(PostDraft("Hello", visibility = PostVisibility.DIRECT)))
        assertEquals(DraftProblem.TITLE, problem(PostDraft("Body", article = ArticleDraft())))
        assertEquals(DraftProblem.SCHEDULE, problem(PostDraft("Hello", scheduledAt = 0)))
        assertEquals(DraftProblem.AUDIENCE, PostDraft("Hello").problem(PostingDefaults(), listOf(all.last()), 0))
        val edited = PostDraft("Hello", editedPostId = "post")
        assertNull(edited.problem(PostingDefaults(), listOf(all.last()), 0))
        val poll = EventPoll(listOf("A", "A"), 3600, multiple = false, hideTotals = false)
        assertEquals(DraftProblem.POLL, problem(PostDraft("Which?", poll = poll)))
        assertEquals(OptionProblem.REPEATED, poll.problem(1))
        assertNull(poll.problem(0))
    }

    @Test
    fun aLanguageIsFoundByEitherNameOrItsTag() {
        val english = Locale.ENGLISH
        assertEquals(listOf("ja", "en"), languageChoices("", listOf("ja", "en"), english).take(2))
        assertTrue("ja" in languageChoices("japan", emptyList(), english))
        assertTrue("ja" in languageChoices("日本", emptyList(), english))
        assertTrue("ja" in languageChoices("JA", emptyList(), english))
        assertTrue(languageChoices("no such language", listOf("ja"), english).isEmpty())
    }

    @Test
    fun aScheduleCountsInTheZoneOfTheAccount() {
        val tokyo = ZoneId.of("Asia/Tokyo")
        val now = Instant.parse("2026-01-01T00:00:00Z").toEpochMilli()
        val defaults = PostingDefaults(minMinutes = 5, maxDays = 30)
        val moment = defaults.scheduleMoment(LocalDate.of(2026, 1, 1), LocalTime.of(10, 0), tokyo, now)
        assertEquals(Instant.parse("2026-01-01T01:00:00Z").toEpochMilli(), moment)
        assertNull(defaults.scheduleMoment(LocalDate.of(2026, 1, 1), LocalTime.of(9, 1), tokyo, now))
        assertNull(defaults.scheduleMoment(LocalDate.of(2026, 3, 1), LocalTime.NOON, tokyo, now))
        val text = scheduleTime(checkNotNull(moment), tokyo, Locale.ENGLISH, ZoneOffset.UTC)
        assertTrue(text, text.endsWith("(Japan Time)"))
        assertTrue('(' !in scheduleTime(moment, tokyo, Locale.ENGLISH, tokyo))
    }

    @Test
    fun aTimeThatTheClockSkipsCannotBeScheduled() {
        val newYork = ZoneId.of("America/New_York")
        val now = Instant.parse("2026-03-01T00:00:00Z").toEpochMilli()
        assertNull(PostingDefaults().scheduleMoment(LocalDate.of(2026, 3, 8), LocalTime.of(2, 30), newYork, now))
    }

    @Test
    fun aTapSetsTheFocusFromTheMiddleAndUpwards() {
        val size = IntSize(200, 100)
        assertEquals(DraftFocus(0.0, 0.0), focusAt(Offset(100f, 50f), size))
        assertEquals(DraftFocus(-1.0, 1.0), focusAt(Offset(0f, 0f), size))
        assertEquals(DraftFocus(1.0, -1.0), focusAt(Offset(500f, 500f), size))
    }

    @Test
    fun attachmentsMoveAndTextWraps() {
        assertEquals(listOf("b", "a", "c"), listOf("a", "b", "c").moved(0, 1))
        fun changed(change: TextFieldState.() -> Unit) =
            TextFieldState("one two", TextRange(4, 7)).apply(change).let { it.text.toString() to it.selection }
        assertEquals("one **two**" to TextRange(6, 9), changed { wrapped("**", "**") })
        assertEquals("one !" to TextRange(5), changed { inserted("!") })
        assertEquals("hello @bob@there.example", "@bob hello @bob@there.example".withoutRecipient("@bob"))
    }

    @Test
    fun aSavedDraftKeepsWhatWasTypedMeanwhile() {
        val sent = PostDraft("One", media = listOf(DraftMedia("a", "image/png")))
        val now = sent.copy(text = "One two", media = listOf(DraftMedia("b", "image/png")) + sent.media)
        val stored = ServerDraft(
            "draft",
            PostDraft("One", serverVersion = "v2", media = listOf(DraftMedia("x", "image/png", remoteId = "remote"))),
            null,
            0,
            null,
            null,
        )
        val saved = now.savedAs(sent, stored)
        assertEquals("One two", saved.text)
        assertEquals("v2", saved.serverVersion)
        assertEquals(listOf(null, "remote"), saved.media.map { it.remoteId })
    }

    @Test
    fun aPictureGrowsUnderTheFingersAndStaysOnThePage() {
        val page = Size(100f, 200f)
        val image = Size(100f, 100f)
        val zoomed = Zoom().by(2f, Offset(100f, 100f), Offset.Zero, page, image)
        assertEquals(2f, zoomed.scale)
        assertEquals(-50f, zoomed.offset.x, 0.01f)
        val pushed = zoomed.by(1f, Offset(50f, 100f), Offset(-500f, -500f), page, image)
        assertEquals(-50f, pushed.offset.x, 0.01f)
        // Twice as large, the picture is just as high as the page.
        assertEquals(0f, pushed.offset.y, 0.01f)
        assertEquals(Zoom(), zoomed.by(0.1f, Offset(50f, 100f), Offset.Zero, page, image))
    }

    @Test
    fun aZoneThatTheDeviceDoesNotKnowIsThatOfTheDevice() {
        assertEquals(ZoneId.of("Asia/Tokyo"), PostingDefaults(zone = "Asia/Tokyo").scheduleZone)
        assertEquals(ZoneId.systemDefault(), PostingDefaults(zone = "Mars/Olympus").scheduleZone)
    }
}
