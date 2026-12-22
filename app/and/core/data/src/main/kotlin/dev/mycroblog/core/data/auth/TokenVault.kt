package dev.mycroblog.core.data.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * Where the secrets of the accounts are kept (ADR-0007 §4), by a name: the tokens of each account, and those whose
 * revocation is still to be sent (ADR-0007 §6). Nothing here leaves the device.
 */
interface TokenVault {
    /** The tokens kept as [name], or null when there are none or they can no longer be read. */
    suspend fun read(name: String): Tokens?

    /** Keeps [tokens] as [name], in place of what was kept as it. Throws an [IOException] when it cannot. */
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
    private val files = KeystoreFiles(context, "tokens", Tokens.serializer())
    override suspend fun read(name: String) = files.read(name)
    override suspend fun write(name: String, tokens: Tokens) = files.write(name, tokens)
    override suspend fun delete(name: String) = files.delete(name)
    override suspend fun names() = files.names()
}

/** Each collection has its own Keystore key and no-backup directory. */
internal class KeystoreFiles<T>(context: Context, private val alias: String, private val serializer: KSerializer<T>) {
    private val directory = File(context.noBackupFilesDir, alias)
    private val lock = Mutex()

    /** The Keystore can refuse for a moment, so a value that does not decrypt is read once more. */
    suspend fun read(name: String): T? = io { readOnce(name) ?: readOnce(name) }

    private fun readOnce(name: String): T? {
        val file = AtomicFile(fileOf(name))
        val bytes = try {
            file.readFully()
        } catch (_: IOException) {
            return null
        }
        return try {
            if (bytes.size <= IV_BYTES) return null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, bytes, 0, IV_BYTES))
            val plain = cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES)
            VaultJson.decodeFromString(serializer, plain.toString(Charsets.UTF_8))
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: ProviderException) {
            null
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    suspend fun write(name: String, value: T) = io {
        val sealed = try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key())
            cipher.iv + cipher.doFinal(VaultJson.encodeToString(serializer, value).toByteArray())
        } catch (e: GeneralSecurityException) {
            throw IOException("The Keystore refused", e)
        } catch (e: ProviderException) {
            throw IOException("The Keystore refused", e)
        }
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

    suspend fun delete(name: String) = io { AtomicFile(fileOf(name)).delete() }

    suspend fun names(): Set<String> = io {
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
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(KEY_BITS)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val SUFFIX = ".bin"
        const val KEYSTORE = "AndroidKeyStore"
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
