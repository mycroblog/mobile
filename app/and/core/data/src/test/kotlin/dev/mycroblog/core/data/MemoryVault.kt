package dev.mycroblog.core.data

import dev.mycroblog.core.data.auth.RevocationScheduler
import dev.mycroblog.core.data.auth.TokenVault
import dev.mycroblog.core.data.auth.Tokens
import java.util.concurrent.ConcurrentHashMap

/** A vault of tokens in memory, in place of the Keystore-protected one, as a test of the data layer reads it. */
class MemoryVault : TokenVault {
    private val entries = ConcurrentHashMap<String, Tokens>()

    override suspend fun read(name: String): Tokens? = entries[name]

    override suspend fun write(name: String, tokens: Tokens) {
        entries[name] = tokens
    }

    override suspend fun delete(name: String) {
        entries.remove(name)
    }

    override suspend fun names(): Set<String> = entries.keys.toSet()

    /** Every token the vault holds, under any name. */
    fun tokens(): List<String> = entries.values.flatMap { listOf(it.accessToken, it.refreshToken) }
}

/** A scheduler of revocations that counts the times it is asked, in place of WorkManager's. */
class CountingRevocations : RevocationScheduler {
    @Volatile
    var scheduled = 0
        private set

    override fun schedule() {
        scheduled += 1
    }
}
