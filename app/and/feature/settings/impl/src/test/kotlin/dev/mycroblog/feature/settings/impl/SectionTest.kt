package dev.mycroblog.feature.settings.impl

import dev.mycroblog.core.model.AccountToolFailure
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.ToolPage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What becomes of a change of the settings, and of the list it is made in, when the server answers or refuses. */
@OptIn(ExperimentalCoroutinesApi::class)
class SectionTest {
    private val refusal = TimelineFailure.Problem("That is not a time zone.")

    private fun TestScope.settings(read: suspend () -> Map<String, Boolean> = { mapOf("a" to false, "b" to false) }) =
        Section(this, read = read).also {
            it.start()
            runCurrent()
        }

    @Test
    fun aSwitchShowsItsNewValueAtOnceAndGoesBackWhenTheServerRefuses() = runTest {
        val section = settings()
        val answer = CompletableDeferred<Unit>()
        section.change("a", { it + ("a" to true) }) {
            answer.await()
            throw AccountToolFailure(refusal, 422)
        }
        assertEquals(true, section.uiState.value.value?.get("a"))
        assertTrue(section.uiState.value.sending("a"))
        assertFalse(section.uiState.value.sending("b"))

        answer.complete(Unit)
        runCurrent()

        val state = section.uiState.value
        assertEquals(false, state.value?.get("a"))
        assertEquals(refusal, state.rejected)
        assertFalse(state.unavailable)
        section.acknowledge()
        assertNull(section.uiState.value.rejected)
    }

    @Test
    fun aRefusedFormKeepsTheReasonAndCanBeSentAgain() = runTest {
        val section = settings()
        section.submit("zone") { throw AccountToolFailure(refusal, 422) }
        runCurrent()
        assertEquals(Save.Failed(refusal), section.uiState.value.saves["zone"])
        assertNull(section.uiState.value.rejected)

        section.submit("zone") { { it + ("zone" to true) } }
        runCurrent()
        assertEquals(Save.Done, section.uiState.value.saves["zone"])
        section.settle("zone")
        assertTrue(section.uiState.value.saves.isEmpty())
        assertEquals(true, section.uiState.value.value?.get("zone"))
    }

    @Test
    fun changesAreSentInOrderAndEachStartsFromTheLastAnswer() = runTest {
        val section = Section(this) { listOf("one") }
        section.start()
        runCurrent()
        val first = CompletableDeferred<Unit>()
        val sent = mutableListOf<List<String>>()
        suspend fun add(tag: String, before: List<String>): (List<String>) -> List<String> {
            sent += before + tag
            return { _ -> before + tag }
        }
        section.change("two", { it + "two" }) {
            first.await()
            add("two", it)
        }
        section.change("three", { it + "three" }) { add("three", it) }
        runCurrent()
        assertEquals(listOf("one", "two", "three"), section.uiState.value.value)
        assertTrue(sent.isEmpty())

        first.complete(Unit)
        runCurrent()

        assertEquals(listOf(listOf("one", "two"), listOf("one", "two", "three")), sent)
        assertEquals(sent.last(), section.uiState.value.value)
    }

    @Test
    fun aFailedLoadCanBeRepeatedAndAFailedRefreshKeepsWhatWasShown() = runTest {
        var failure: AccountToolFailure? = AccountToolFailure(TimelineFailure.NoAnswer)
        val section = settings { failure?.let { throw it } ?: mapOf("a" to true) }
        assertNull(section.uiState.value.value)
        assertEquals(TimelineFailure.NoAnswer, section.uiState.value.failure)

        failure = null
        section.refresh()
        runCurrent()
        assertEquals(mapOf("a" to true), section.uiState.value.value)
        assertNull(section.uiState.value.failure)

        failure = AccountToolFailure(TimelineFailure.NoAnswer)
        section.refresh()
        runCurrent()
        assertEquals(mapOf("a" to true), section.uiState.value.value)
        assertEquals(TimelineFailure.NoAnswer, section.uiState.value.failure)
    }

    @Test
    fun removingAnEntryKeepsThePagesThatWereLoaded() = runTest {
        val pages = mapOf(
            null to ToolPage(listOf(1, 2), "two"),
            "two" to ToolPage(listOf(2, 3), "three"),
        )
        val key = { it: Int -> it }
        val section = Section<ToolPage<Int>>(
            this,
            next = { it.next },
            older = { cursor ->
                val older = pages[cursor] ?: throw AccountToolFailure(TimelineFailure.NoAnswer)
                val add = { page: ToolPage<Int> -> page.with(older, key) }
                add
            },
        ) { pages.getValue(null) }
        section.start()
        runCurrent()
        section.loadOlder()
        runCurrent()
        assertEquals(listOf(1, 2, 3), section.uiState.value.value?.items)

        section.change(1) { { it.without(1, key) } }
        section.loadOlder()
        runCurrent()

        val state = section.uiState.value
        assertEquals(listOf(2, 3), state.value?.items)
        assertEquals(TimelineFailure.NoAnswer, state.olderFailure)
        assertTrue(section.hasOlder)
        assertFalse(state.loadingOlder)
    }
}
