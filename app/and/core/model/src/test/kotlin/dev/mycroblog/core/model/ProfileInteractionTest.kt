package dev.mycroblog.core.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileInteractionTest {
    @Test
    fun onlyTheHeldPostPlaysWhenEitherPreferenceReducesMotion() {
        assertTrue(shouldPlayImages(false, false, false))
        for ((system, app) in listOf(true to false, false to true, true to true)) {
            assertFalse(shouldPlayImages(system, app, false))
            assertTrue(shouldPlayImages(system, app, true))
            assertFalse(shouldPlayImages(system, app, false))
        }
    }

    @Test
    fun profileImagePreservesGifAndRecognizesConvertedJpeg() {
        assertEquals("image/gif", "GIF87a".encodeToByteArray().profileMimeType())
        assertEquals("image/gif", "GIF89a...".encodeToByteArray().profileMimeType())
        assertEquals("image/jpeg", byteArrayOf(-1, -40, -1).profileMimeType())
    }

    @Test
    fun queuedMuteKeepsDurationAndNotificationChoice() {
        val action = SocialAction(ActionKind.MUTE, "user", muteSeconds = 86400, hideNotifications = false)
        assertEquals(action, Json.decodeFromString<SocialAction>(Json.encodeToString(action)))
        val legacy = Json.decodeFromString<SocialAction>("""{"kind":"MUTE","id":"user"}""")
        assertEquals(0, legacy.muteSeconds)
        assertTrue(legacy.hideNotifications)
    }
}
