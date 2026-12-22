package dev.mycroblog.app

import org.junit.Assert.assertEquals
import org.junit.Test

class EntryTest {
    @Test
    fun aSharedLinkKeepsTheTitleOfItsPage() {
        val link = "https://example.org/a"
        assertEquals("A page\n$link", withTitle(" A page ", link))
        assertEquals(link, withTitle(null, link))
        assertEquals(link, withTitle(link, link))
        assertEquals("Read $link", withTitle("A page", "Read $link"))
    }

    @Test
    fun aKindOfNotificationHasItsChannelAndAnUnknownOneTheCommonOne() {
        assertEquals(PushChannel.MENTIONS, PushChannel.of("mention"))
        assertEquals(PushChannel.REACTIONS, PushChannel.of("favourite"))
        assertEquals(PushChannel.FOLLOWS, PushChannel.of("follow_request"))
        assertEquals(PushChannel.EVENTS, PushChannel.of("event_reminder"))
        assertEquals(PushChannel.VOICE, PushChannel.of("voice_room_invited"))
        assertEquals(PushChannel.OTHER, PushChannel.of("announcement"))
        assertEquals(PushChannel.OTHER, PushChannel.of(null))
    }
}
