package dev.mycroblog.core.data

import java.io.File
import java.util.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class WebPushTest {
    @Serializable
    private class Message(
        val body: String,
        val encoding: String,
        val encryption: String? = null,
        val cryptoKey: String? = null,
    )

    @Serializable
    private class Fixture(
        val p256dh: String,
        val privateKeyPKCS8: String,
        val auth: String,
        val plaintext: String,
        val messages: List<Message>,
    )

    private val json = Json { ignoreUnknownKeys = true }
    private val data = json.decodeFromString<Fixture>(
        File(System.getProperty("mycroblog.fixtures"), "web-push/cases.json").readText(),
    )
    private val decoder = Base64.getUrlDecoder()
    private val keys = WebPushKeys(
        decoder.decode(data.p256dh),
        decoder.decode(data.privateKeyPKCS8),
        decoder.decode(data.auth),
    )

    @Test
    fun eachSubscriptionHasFreshKeys() {
        val first = WebPush.generate()
        val second = WebPush.generate()
        val restored = json.decodeFromString<WebPushKeys>(json.encodeToString(first))
        assertArrayEquals(first.publicKey, restored.publicKey)
        assertArrayEquals(first.privateKey, restored.privateKey)
        assertArrayEquals(first.authSecret, restored.authSecret)
        assertEquals(65, first.publicKey.size)
        assertEquals(4, first.publicKey.first().toInt())
        assertEquals(16, first.authSecret.size)
        assertFalse(first.publicKey.contentEquals(second.publicKey))
        assertFalse(first.authSecret.contentEquals(second.authSecret))
    }

    @Test
    fun bothEncodingsDeliverTheAuthenticatedNotification() {
        assertEquals(setOf("aes128gcm", "aesgcm"), data.messages.map { it.encoding }.toSet())
        for (message in data.messages) {
            val bytes = WebPush.decrypt(keys, message.body, message.encoding, message.encryption, message.cryptoKey)
            assertArrayEquals(data.plaintext.encodeToByteArray(), bytes)
            val payload = WebPush.decode(bytes)
            assertEquals("notif-47", payload.notificationId)
            assertEquals("Aki mentioned you 🌱", payload.title)
        }
    }

    @Test
    fun damagedOrUnrecognizedRecordsNeverDeliverText() {
        for (message in data.messages) {
            val bytes = decoder.decode(message.body)
            bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
            val damaged = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
            for (body in listOf(damaged, "AQ")) {
                assertThrows(Exception::class.java) {
                    WebPush.decrypt(keys, body, message.encoding, message.encryption, message.cryptoKey)
                }
            }
            val other = WebPush.generate()
            assertThrows(Exception::class.java) {
                WebPush.decrypt(other, message.body, message.encoding, message.encryption, message.cryptoKey)
            }
            assertThrows(Exception::class.java) { WebPush.decrypt(keys, message.body, "unknown") }
        }
    }
}
