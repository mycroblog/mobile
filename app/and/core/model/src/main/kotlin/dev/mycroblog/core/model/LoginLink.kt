package dev.mycroblog.core.model

/** A proposed sign-in, never a credential or OAuth callback. No DNS, decoding or network access during parsing. */
class LoginLink private constructor(val address: ServerAddress, val username: String?) {
    /** Only a current, already authenticated identity can be offered for switching. */
    fun existingAccount(accounts: List<SignedInAccount>): SignedInAccount? {
        val hint = username ?: return null
        return accounts.singleOrNull { !it.needsSignIn && it.origin == address.origin && it.username == hint }
    }

    companion object {
        private const val MAX_HOST = 253
        private const val MAX_URL = 320
        private val link =
            Regex("""mycroblog://(?:([a-zA-Z0-9_]{1,30})@)?([a-zA-Z0-9.-]+)(?::([1-9][0-9]{0,4}))?/(?:login|logion)""")
        private val label = Regex("""[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?""")

        fun parse(raw: String): LoginLink? {
            if (raw.length > MAX_URL) return null
            val (hint, host, port) = link.matchEntire(raw)?.destructured ?: return null
            if (host.length > MAX_HOST) return null
            if (!host.equals("localhost", ignoreCase = true)) {
                val labels = host.split('.')
                if (labels.size < 2 || !labels.all(label::matches) || !labels.last().first().isLetter()) return null
            }
            val authority = if (port.isEmpty()) host else "$host:$port"
            val address = ServerAddress.parse("https://$authority") ?: return null
            return LoginLink(address, hint.ifEmpty { null })
        }
    }
}
