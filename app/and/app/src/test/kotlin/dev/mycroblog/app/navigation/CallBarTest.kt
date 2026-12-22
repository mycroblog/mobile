package dev.mycroblog.app.navigation

import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.feature.timeline.api.HomeTimelineKey
import dev.mycroblog.feature.timeline.api.MediaViewerKey
import dev.mycroblog.feature.voice.api.VoiceEditorKey
import dev.mycroblog.feature.voice.api.VoiceKey
import dev.mycroblog.feature.voice.api.VoiceRoomKey
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallBarTest {
    private val caller = ReaderContext("https://example.social", "hana")
    private val other = ReaderContext("https://example.social", "ren")

    @Test
    fun theBarShowsOnEveryScreenButTheRoomOfTheCall() {
        for (key in listOf(HomeTimelineKey, VoiceKey, VoiceRoomKey("another"), VoiceEditorKey("room"))) {
            assertTrue(showsCallBar(caller, "room", caller, key))
        }
        assertFalse(showsCallBar(caller, "room", caller, VoiceRoomKey("room")))
    }

    @Test
    fun theSameRoomSeenByAnotherAccountIsNotTheCall() {
        assertTrue(showsCallBar(caller, "room", other, VoiceRoomKey("room")))
        assertTrue(showsCallBar(caller, "room", null, HomeTimelineKey))
    }

    @Test
    fun theMediaViewerKeepsTheWholeWindowAndNoCallHasNoBar() {
        assertFalse(showsCallBar(caller, "room", caller, MediaViewerKey(caller, "post", 0)))
        assertFalse(showsCallBar(null, null, caller, HomeTimelineKey))
    }
}
