package dev.mycroblog.core.data

import dev.mycroblog.core.api.ApiJson
import dev.mycroblog.core.api.models.ModerationActionPage
import dev.mycroblog.core.api.models.OwnHookAppeal
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModerationTest {
    private fun fixture(name: String) =
        File(System.getProperty("mycroblog.fixtures"), "moderation/$name.json").readText()

    @Test
    fun historyIncludesTheReasonAndChecksTheDeadline() {
        val action = ApiJson.decodeFromString<ModerationActionPage>(fixture("actions")).items.single().decision()
        assertEquals("Community rules\nCheck the community rules", action.reason)
        assertTrue(action.canAppeal(action.issued))
        assertFalse(action.canAppeal(checkNotNull(action.deadline)))
        assertFalse(action.copy(appealable = false).canAppeal(action.issued))
    }

    @Test
    fun decidedRefusalsIncludeTheResultAndTime() {
        val result = ApiJson.decodeFromString<OwnHookAppeal>(fixture("appeal")).result()
        assertEquals("overturned", result.state)
        assertNotNull(result.decided)
    }
}
