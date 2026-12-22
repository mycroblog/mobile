package dev.mycroblog.core.social

import dev.mycroblog.core.model.Accounts
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ShownContext
import dev.mycroblog.core.model.SignedInAccount
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow

/** The one account of [context], until a test signs it out. */
internal class SignedIn(context: ReaderContext) : Accounts {
    override val accounts =
        MutableStateFlow(listOf(SignedInAccount(context.origin, checkNotNull(context.accountId), "me", "Me", null)))
    override val shown = emptyFlow<ShownContext>()
    override suspend fun show(account: SignedInAccount) = Unit
    override suspend fun showGuest(context: ReaderContext) = Unit
    override suspend fun signOut(account: SignedInAccount) = Unit
}
