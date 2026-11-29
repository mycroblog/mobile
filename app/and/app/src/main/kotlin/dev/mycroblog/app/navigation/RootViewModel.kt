package dev.mycroblog.app.navigation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.data.AccountRepository
import dev.mycroblog.core.data.ReaderRepository
import dev.mycroblog.core.data.SignInRepository
import dev.mycroblog.core.data.SignInStatus
import dev.mycroblog.core.data.TimelineSync
import dev.mycroblog.core.model.PublicTimeline
import dev.mycroblog.core.model.ServerAddress
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The state of the root: which server-provided timelines the shown context offers (ADR-0002 §6), when the shown
 * context changes, and how the last sign-in ended. At launch it prunes the store (ADR-0008 §3), reads the instances
 * of the reader's and the accounts' servers again, and sends the revocations still to be sent (ADR-0007 §6).
 */
@HiltViewModel
class RootViewModel @Inject constructor(
    private val readers: ReaderRepository,
    private val accounts: AccountRepository,
    private val signIn: SignInRepository,
    sync: TimelineSync,
) : ViewModel() {
    /**
     * The timelines offered, none before a server is chosen; null until the remembered reader and accounts are read,
     * so that a destination restored after the process ended is not left for being unknown yet.
     */
    val offered: StateFlow<Set<PublicTimeline>?> = accounts.shown
        .map { it.timelines.toSet() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Each later change of the shown context: another account, a signed-out one, or another server read. */
    val shownChanges: Flow<Unit> = accounts.shown
        .map { it.context?.key }
        .distinctUntilChanged()
        .drop(1)
        .map { }

    /** Where signing in is. */
    val signInStatus: StateFlow<SignInStatus> = signIn.status

    init {
        viewModelScope.launch {
            sync.prune()
            readers.refreshInstance()
            accounts.refreshInstances()
            accounts.sendPendingRevocations()
        }
    }

    /** Makes [address] the server the reader reads, which switches every timeline to it. */
    fun readServer(address: ServerAddress) {
        viewModelScope.launch { readers.choose(address) }
    }

    /** The root showed how the last sign-in ended. */
    fun acknowledgeSignIn() {
        signIn.acknowledge()
    }
}
