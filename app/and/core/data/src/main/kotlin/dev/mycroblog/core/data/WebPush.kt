package dev.mycroblog.core.data

import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Store in the account's vault. Only the uncompressed public point and auth secret go to its server. */
@Serializable
class WebPushKeys(val publicKey: ByteArray, val privateKey: ByteArray, val authSecret: ByteArray)

/** The relay registration selects the account. The web client's path is never a destination. */
@Serializable
data class WebPushPayload(
    @SerialName("notification_id") val notificationId: String,
    val title: String,
    val type: String? = null,
    val lang: String? = null,
    /** How many notifications are unread now, this one included. An older server does not say. */
    @SerialName("unread_count") val unread: Int? = null,
)

/** What was read on another device: everything up to [lastReadId], and [ids]. */
@Serializable
data class ReadElsewhere(
    private val type: String,
    @SerialName("last_read_id") private val lastReadId: String? = null,
    private val ids: List<String> = emptyList(),
    /** How many are left unread. */
    @SerialName("unread_count") val unread: Int? = null,
) {
    init {
        require(type == "notifications_read")
    }

    /** The IDs are UUIDs of version 7, whose text is in the order of their time. */
    fun covers(id: String): Boolean {
        val one = id.lowercase()
        return (lastReadId != null && one <= lastReadId.lowercase()) || ids.any { it.equals(one, ignoreCase = true) }
    }
}

object WebPush {
    private val json = Json { ignoreUnknownKeys = true }

    fun generate(): WebPushKeys {
        val pair = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()
        val point = (pair.public as ECPublicKey).w
        val publicKey = byteArrayOf(4) + coordinate(point.affineX) + coordinate(point.affineY)
        return WebPushKeys(publicKey, pair.private.encoded, ByteArray(16).also(SecureRandom()::nextBytes))
    }

    fun decode(plaintext: ByteArray): WebPushPayload =
        json.decodeFromString<WebPushPayload>(plaintext.decodeToString(throwOnInvalidSequence = true)).also {
            require(it.notificationId.isNotBlank() && it.title.isNotBlank())
        }

    fun decodeRead(plaintext: ByteArray): ReadElsewhere =
        json.decodeFromString<ReadElsewhere>(plaintext.decodeToString(throwOnInvalidSequence = true))

    /** One authenticated record per delivery, RFC 8291 §§3–4 and draft-ietf-webpush-encryption-04 §§3–4. */
    fun decrypt(
        keys: WebPushKeys,
        body: String,
        encoding: String,
        encryption: String? = null,
        cryptoKey: String? = null,
    ): ByteArray {
        val bytes = Base64.getUrlDecoder().decode(body)
        val modern = encoding.equals("aes128gcm", ignoreCase = true)
        val sender: ByteArray
        val salt: ByteArray
        val record: ByteArray
        require(keys.authSecret.size == 16 && keys.publicKey.size == 65 && keys.publicKey[0] == 4.toByte())
        if (modern) {
            require(bytes.size >= 86 + 17)
            val buffer = ByteBuffer.wrap(bytes)
            salt = ByteArray(16).also { buffer.get(it) }
            val size = buffer.int.toLong() and 0xffff_ffffL
            require(buffer.get().toInt() == 65)
            sender = ByteArray(65).also { buffer.get(it) }
            require(size > buffer.remaining())
            record = ByteArray(buffer.remaining()).also { buffer.get(it) }
        } else {
            require(encoding.equals("aesgcm", ignoreCase = true) && bytes.size >= 18)
            salt = parameter(encryption, "salt")
            sender = parameter(cryptoKey, "dh")
            record = bytes
        }
        require(salt.size == 16 && sender.size == 65 && sender[0] == 4.toByte())
        val factory = KeyFactory.getInstance("EC")
        val secretKey = factory.generatePrivate(PKCS8EncodedKeySpec(keys.privateKey))
        val params = (secretKey as ECPrivateKey).params
        val point = ECPoint(BigInteger(1, sender.copyOfRange(1, 33)), BigInteger(1, sender.copyOfRange(33, 65)))
        val peer = factory.generatePublic(ECPublicKeySpec(point, params))
        val shared = KeyAgreement.getInstance("ECDH").apply {
            init(secretKey)
            doPhase(peer, true)
        }.generateSecret()

        val info = if (modern) {
            "WebPush: info\u0000".encodeToByteArray() + keys.publicKey + sender
        } else {
            "Content-Encoding: auth\u0000".encodeToByteArray()
        }
        val context = if (modern) {
            byteArrayOf()
        } else {
            "P-256\u0000".encodeToByteArray() + byteArrayOf(0, 65) + keys.publicKey + byteArrayOf(0, 65) + sender
        }
        // Both protocols specify a single SHA-256 block for each expansion (RFC 8291 §3.4).
        val ikm = hmac(hmac(keys.authSecret, shared), info + 1.toByte())
        val prk = hmac(salt, ikm)
        fun derive(label: String) = hmac(
            prk,
            "Content-Encoding: $label\u0000".encodeToByteArray() + context + 1.toByte(),
        )
        val key = derive(encoding.lowercase())
        val nonce = derive("nonce")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, 0, 16, "AES"), GCMParameterSpec(128, nonce, 0, 12))
        val plaintext = cipher.doFinal(record)
        if (modern) {
            val end = plaintext.indexOfLast { it.toInt() != 0 }
            require(end >= 0 && plaintext[end].toInt() == 2)
            return plaintext.copyOf(end)
        }
        val start = 2 + (ByteBuffer.wrap(plaintext).short.toInt() and 0xffff)
        require(start <= plaintext.size && (2 until start).all { plaintext[it].toInt() == 0 })
        return plaintext.copyOfRange(start, plaintext.size)
    }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, "HmacSHA256"))
        doFinal(data)
    }

    private fun coordinate(value: BigInteger): ByteArray {
        val bytes = value.toByteArray()
        return (ByteArray(32) + bytes).copyOfRange(bytes.size, bytes.size + 32)
    }

    private fun parameter(header: String?, name: String): ByteArray {
        val part = requireNotNull(header).split(',', ';').single {
            it.substringBefore('=').trim().equals(name, ignoreCase = true)
        }
        return Base64.getUrlDecoder().decode(part.substringAfter('=').trim().removeSurrounding("\""))
    }
}
