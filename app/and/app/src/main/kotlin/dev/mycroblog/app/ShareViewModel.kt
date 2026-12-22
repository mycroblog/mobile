package dev.mycroblog.app

import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.data.ShareRepository
import dev.mycroblog.core.data.ShareTooLarge
import dev.mycroblog.core.data.SharedContent
import dev.mycroblog.core.model.Accounts
import dev.mycroblog.core.model.SignedInAccount
import dev.mycroblog.feature.timeline.api.ComposeKey
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Select an account using the entry rules of ADR-0007 §3, independently of the account on screen. */
@HiltViewModel
class ShareViewModel @Inject constructor(private val accounts: Accounts, private val shares: ShareRepository) :
    ViewModel() {
    var shareId: String? = null
        private set
    var choices by mutableStateOf<List<SignedInAccount>>(emptyList())
        private set
    var destination by mutableStateOf<ComposeKey?>(null)
        private set
    var closed by mutableStateOf(false)
        private set

    @get:StringRes
    var error by mutableStateOf<Int?>(null)
        private set

    private var work: Job? = null

    fun start(restored: String?, owner: String?, read: () -> SharedContent) {
        if (work != null) return
        work = prepare {
            val available = accounts.accounts.first()
            if (available.none { !it.needsSignIn }) {
                error = R.string.share_sign_in
                return@prepare
            }
            shareId = restored ?: shares.receive(withContext(Dispatchers.IO) { read() })
            when {
                owner != null -> {
                    val account = available.first { it.context.key == owner && !it.needsSignIn }
                    destination = ComposeKey(account.origin, account.id, shareId = shareId)
                }

                available.size == 1 -> open(available.single())

                else -> choices = available
            }
        }
    }

    fun choose(account: SignedInAccount) {
        if (account !in choices || account.needsSignIn) return
        choices = emptyList()
        work = prepare { open(account) }
    }

    private suspend fun open(account: SignedInAccount) {
        val key = checkNotNull(shareId)
        shares.assign(key, account.context)
        destination = ComposeKey(account.origin, account.id, shareId = key)
    }

    private fun prepare(block: suspend () -> Unit) = viewModelScope.launch {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: ShareTooLarge) {
            error = R.string.share_too_large
        } catch (_: Exception) {
            error = R.string.share_invalid
        }
    }

    /** Gives the share up. With an [account] the app shows it next, to sign in to it again. */
    fun cancel(account: SignedInAccount? = null) {
        viewModelScope.launch {
            work?.cancelAndJoin()
            shareId?.let { shares.cancel(it) }
            if (account != null) accounts.show(account)
            closed = true
        }
    }
}
