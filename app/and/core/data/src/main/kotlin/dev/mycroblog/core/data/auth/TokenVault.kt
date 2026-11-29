package dev.mycroblog.core.data.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * Where the secrets of the accounts are kept (ADR-0007 §4), by a name: the tokens of each account, and those whose
 * revocation is still to be sent (ADR-0007 §6). Nothing here leaves the device.
 */
interface TokenVault {
    /** The tokens kept as [name], or null when there are none or they can no longer be read. */
    suspend fun read(name: String): Tokens?

    /** Keeps [tokens] as [name], in place of what was kept as it. */
    suspend fun write(name: String, tokens: Tokens)

    /** Forgets what is kept as [name]. */
    suspend fun delete(name: String)

    /** The names kept. */
    suspend fun names(): Set<String>
}

/**
 * The vault of the app: each name's tokens as a file of the no-backup directory, which neither a cloud backup nor a
 * device transfer carries, encrypted with AES-GCM under one key of the Android Keystore that never leaves it. A file
 * that cannot be decrypted, as when the key is gone, reads as no tokens: the account signs in again.
 */
class KeystoreTokenVault(context: Context) : TokenVault {
    private val directory = File(context.noBackupFilesDir, DIRECTORY)
    private val lock = Mutex()

    override suspend fun read(name: String): Tokens? = io {
        val file = AtomicFile(fileOf(name))
        val bytes = try {
            file.readFully()
        } catch (_: IOException) {
            return@io null
        }
        try {
            if (bytes.size <= IV_BYTES) return@io null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, bytes, 0, IV_BYTES))
            val plain = cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES)
            VaultJson.decodeFromString(Tokens.serializer(), plain.toString(Charsets.UTF_8))
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    override suspend fun write(name: String, tokens: Tokens) = io {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val sealed = cipher.iv + cipher.doFinal(VaultJson.encodeToString(Tokens.serializer(), tokens).toByteArray())
        directory.mkdirs()
        val file = AtomicFile(fileOf(name))
        val out = file.startWrite()
        try {
            out.write(sealed)
            file.finishWrite(out)
        } catch (e: IOException) {
            file.failWrite(out)
            throw e
        }
    }

    override suspend fun delete(name: String) = io { AtomicFile(fileOf(name)).delete() }

    override suspend fun names(): Set<String> = io {
        directory.listFiles().orEmpty()
            .filter { it.name.endsWith(SUFFIX) }
            .mapNotNull { decodeName(it.name.removeSuffix(SUFFIX)) }
            .toSet()
    }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { lock.withLock { block() } }

    private fun fileOf(name: String) = File(directory, encodeName(name) + SUFFIX)

    /** The key, made the first time it is needed. */
    private fun key(): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(KEY_BITS)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val DIRECTORY = "tokens"
        const val SUFFIX = ".bin"
        const val KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "tokens"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val KEY_BITS = 256
        const val TAG_BITS = 128
        const val IV_BYTES = 12
        val VaultJson = Json { ignoreUnknownKeys = true }

        /** A name as a file name: its UTF-8 bytes in hex, so that any name is one. */
        fun encodeName(name: String) = name.toByteArray().joinToString("") { "%02x".format(it) }

        fun decodeName(hex: String): String? = runCatching {
            hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray().toString(Charsets.UTF_8)
        }.getOrNull()
    }
}
