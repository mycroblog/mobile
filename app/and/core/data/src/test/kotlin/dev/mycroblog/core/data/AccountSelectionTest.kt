package dev.mycroblog.core.data

import dev.mycroblog.core.model.Reader
import dev.mycroblog.core.model.ServerAddress
import dev.mycroblog.core.model.ShownContext
import dev.mycroblog.core.model.SignedInAccount
import org.junit.Assert.assertEquals
import org.junit.Test

class AccountSelectionTest {
    private val first = SignedInAccount("https://one.example", "1", "sam", "Sam")
    private val second = first.copy(origin = "https://two.example")
    private val reader = Reader(checkNotNull(ServerAddress.parse(first.origin)), emptyList())

    @Test
    fun guestAndSignedInContextsOnTheSameServerStayDistinct() {
        val accounts = listOf(first, second)
        assertEquals(ShownContext.Anonymous(reader), resolveSelection(accounts, reader, reader.context.key))
        assertEquals(ShownContext.SignedIn(first), resolveSelection(accounts, reader, first.context.key))
        assertEquals(ShownContext.SignedIn(second), resolveSelection(accounts, reader, second.context.key))
    }

    @Test
    fun droppingASelectionFallsBackToAnExistingAccountThenGuest() {
        assertEquals(ShownContext.SignedIn(first), resolveSelection(listOf(first), reader, second.context.key))
        assertEquals(ShownContext.SignedIn(first), resolveSelection(listOf(first), null, reader.context.key))
        assertEquals(ShownContext.Anonymous(reader), resolveSelection(emptyList(), reader, second.context.key))
        assertEquals(ShownContext.None, resolveSelection(emptyList(), null, second.context.key))
    }
}
