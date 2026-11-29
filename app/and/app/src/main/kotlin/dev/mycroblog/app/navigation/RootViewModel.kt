package dev.mycroblog.app.navigation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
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
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The state of the root: the shown context and the contexts that exist, the ViewModels of each context's screens
 * (ADR-0007 §3), which server-provided timelines the shown context offers (ADR-0002 §6), and how the last sign-in
 * ended. At launch it prunes the store (ADR-0008 §3), reads the instances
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

    /** The key of the shown context, whose back stacks the root shows; null until it is read. */
    val shownKey: StateFlow<String?> = accounts.shown
        .map { it.context?.key ?: NO_CONTEXT }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /**
     * The keys of the contexts that exist: the accounts', the reader's server's, and the one of no context. The back
     * stacks of any other, as of an account that signed out, are dropped. Null until they are read.
     */
    val liveKeys: StateFlow<Set<String>?> = combine(accounts.accounts, readers.reader) { list, reader ->
        list.mapTo(mutableSetOf(NO_CONTEXT)) { it.context.key }.apply { reader?.let { add(it.context.key) } }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** The ViewModels of each context's screens, apart from every other context's, across configuration changes. */
    private val stores = mutableMapOf<String, ViewModelStore>()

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

    /** The store of the ViewModels of the screens of the context [key]. */
    fun viewModelStore(key: String): ViewModelStore = stores.getOrPut(key) { ViewModelStore() }

    /** Clears the ViewModels of the context [key], which no longer exists. */
    fun dropViewModels(key: String) {
        stores.remove(key)?.clear()
    }

    override fun onCleared() {
        stores.values.forEach { it.clear() }
        stores.clear()
    }

    /** The root showed how the last sign-in ended. */
    fun acknowledgeSignIn() {
        signIn.acknowledge()
    }

    private companion object {
        /** The key of the context before any server is chosen or signed in to. */
        const val NO_CONTEXT = ""
    }
}
