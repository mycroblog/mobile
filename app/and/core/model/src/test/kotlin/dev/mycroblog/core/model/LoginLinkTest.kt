package dev.mycroblog.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LoginLinkTest {
    @Test
    fun loginLinksFollowTheSharedContract() {
        val cases = Json.parseToJsonElement(Fixtures.read("login-link/cases.json")).jsonArray
        for (element in cases) {
            val case = element.jsonObject
            val url = case.getValue("url").jsonPrimitive.content
            val link = LoginLink.parse(url)
            assertEquals(url, case.getValue("origin").jsonPrimitive.contentOrNull, link?.address?.origin)
            assertEquals(url, case["username"]?.jsonPrimitive?.contentOrNull, link?.username)
        }
    }

    @Test
    fun doesNotNormalizeAmbiguousInputOrCredentials() {
        val candidates = listOf(
            "alice%40example.com", "alice:password@example.com", "@example.com", "a@@example.com",
            "example.com.", "example..com", "example.0test", "example.com:0443", "example.com:65536",
            "127.0.0.1", "0x7f000001", "[::1]", "exаmple.com", "a".repeat(64) + ".com",
            "a".repeat(31) + "@example.com", "a".repeat(63).plus(".").repeat(4) + "io",
        )
        candidates.forEach { assertNull(it, LoginLink.parse("mycroblog://$it/login")) }
        listOf("?", "#", "/extra", "\n", "?code=abc", "#@example.com").forEach {
            assertNull(LoginLink.parse("mycroblog://example.com/login$it"))
        }
    }

    @Test
    fun onlyExactLiveAccountMatchesAnExplicitHint() {
        val account = SignedInAccount("https://example.com:443", "123", "Alice", "Alice")
        val proposed = checkNotNull(LoginLink.parse("mycroblog://Alice@EXAMPLE.COM:443/logion"))
        assertEquals(account, proposed.existingAccount(listOf(account)))
        assertNull(proposed.existingAccount(listOf(account.copy(needsSignIn = true))))
        assertNull(proposed.existingAccount(listOf(account.copy(origin = "https://example.com"))))
        assertNull(proposed.existingAccount(listOf(account.copy(username = "alice"))))
        assertNull(proposed.existingAccount(listOf(account, account.copy(id = "456"))))
        assertNull(checkNotNull(LoginLink.parse("mycroblog://example.com:443/login")).existingAccount(listOf(account)))
    }
}
