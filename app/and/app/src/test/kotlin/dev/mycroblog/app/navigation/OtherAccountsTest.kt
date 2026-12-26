package dev.mycroblog.app.navigation

import dev.mycroblog.core.model.SignedInAccount
import org.junit.Assert.assertEquals
import org.junit.Test

class OtherAccountsTest {
    private fun account(id: String) = SignedInAccount("https://example.social", id, id, id, null)

    @Test
    fun onlyTheSignedInAccountsThatAreNotShownCount() {
        val (one, two) = listOf(account("one"), account("two"))
        val accounts = listOf(one, two, account("expired").copy(needsSignIn = true))
        assertEquals(listOf(two.context), accounts.besides(one.context))
        assertEquals(listOf(one.context, two.context), accounts.besides(null))
    }
}
