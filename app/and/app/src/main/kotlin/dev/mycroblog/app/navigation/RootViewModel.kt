package dev.mycroblog.app.navigation

import androidx.compose.runtime.mutableStateMapOf
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.app.PendingPush
import dev.mycroblog.app.PushTap
import dev.mycroblog.core.data.AccountRepository
import dev.mycroblog.core.data.NotificationRepository
import dev.mycroblog.core.data.PostRepository
import dev.mycroblog.core.data.ReaderRepository
import dev.mycroblog.core.data.ShareRepository
import dev.mycroblog.core.data.SignInRepository
import dev.mycroblog.core.data.TimelineSync
import dev.mycroblog.core.model.LoginLink
import dev.mycroblog.core.model.NavigationOrder
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ServerAddress
import dev.mycroblog.core.model.ShownContext
import dev.mycroblog.core.model.SignInStatus
import dev.mycroblog.core.model.SignedInAccount
import dev.mycroblog.feature.voice.impl.ActiveVoice
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The state of the root: the shown context and the contexts that exist, the ViewModels of each context's screens
 * (ADR-0007 §3), which server-provided timelines the shown context offers (ADR-0002 §6), and how the last sign-in
 * ended. At launch it prunes the store (ADR-0008 §3), reads the instances
 * of the reader's and the accounts' servers again, and sends the revocations still to be sent (ADR-0007 §6),
 * and deletes the shares that were left.
 */
@HiltViewModel
class RootViewModel @Inject constructor(
    private val readers: ReaderRepository,
    private val accounts: AccountRepository,
    private val signIn: SignInRepository,
    sync: TimelineSync,
    outbox: PostRepository,
    shares: ShareRepository,
    private val pending: PendingPush,
    val voice: ActiveVoice,
    private val notifications: NotificationRepository,
    private val tools: dev.mycroblog.core.model.AccountTools,
    private val saved: SavedStateHandle,
) : ViewModel() {
    /** A validated request is only a prompt. Restoring the activity must not open the browser. */
    val pendingLogin = saved.getStateFlow<String?>(LOGIN, null)

    fun reviewLogin(raw: String) {
        saved[LOGIN] = raw.takeIf { LoginLink.parse(it) != null }
    }

    fun dismissLogin() {
        saved[LOGIN] = null
    }

    /** Reflect fast drag steps immediately while DataStore serializes writes in order. */
    suspend fun displayOptions(context: ReaderContext?): dev.mycroblog.core.model.DisplayOptions? {
        if (context?.accountId == null) return null
        return try {
            tools.page(context, dev.mycroblog.core.model.AccountSection.PUBLISHING).options
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (_: Exception) {
            null
        }
    }

    class NavigationEdit(val order: NavigationOrder?, val failed: Boolean = false)

    private val edits = mutableStateMapOf<String, NavigationEdit>()

    fun editing(context: ReaderContext?) = context?.let { edits[it.key] }

    fun saveNavigation(context: ReaderContext, order: NavigationOrder?) {
        val edit = NavigationEdit(order)
        edits[context.key] = edit
        viewModelScope.launch {
            try {
                accounts.saveNavigation(context, order)
                if (edits[context.key] === edit) edits.remove(context.key)
            } catch (_: IOException) {
                if (edits[context.key] === edit) edits[context.key] = NavigationEdit(order, failed = true)
            }
        }
    }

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

    /** The shown context, which the destinations that need an account follow; null until it is read. */
    val shown: StateFlow<ShownContext?> = accounts.shown
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /**
     * The keys of the contexts whose server screen a finished sign-in closes: the one each was started from, which
     * may no longer be shown. Saved across process death, as is the context the sign-in under way started from.
     */
    val closingServerChoice: StateFlow<Set<String>> = saved.getStateFlow(CLOSING, arrayListOf<String>())
        .map { it.toSet() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    /** The keys of the contexts that a finished sign-in shows at the first destination: the accounts signed in to. */
    val showingHome: StateFlow<Set<String>> = saved.getStateFlow(HOME, arrayListOf<String>())
        .map { it.toSet() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    val pushTap: StateFlow<PushTap?> = pending.tap

    init {
        viewModelScope.launch {
            val restored = saved.get<List<String>>(PUSH)
            if (restored != null && pending.tap.value == null) {
                val shown = accounts.shown.first() as? ShownContext.SignedIn
                val account = shown?.account?.takeUnless { it.needsSignIn }
                if (account != null && account.context.key == restored.firstOrNull()) {
                    pending.tap.compareAndSet(null, PushTap(account.context, restored.getOrNull(1)))
                }
            }
            pushTap.collect { tap ->
                saved[PUSH] = tap?.let { arrayListOf(it.context.key).apply { it.notificationId?.let(::add) } }
            }
        }
        viewModelScope.launch { outbox.resume() }
        viewModelScope.launch { shares.sweep() }
        viewModelScope.launch {
            sync.prune()
            readers.refreshInstance()
            accounts.refreshInstances()
            accounts.sendPendingRevocations()
        }
    }

    /** Makes [address] the server the reader reads, which switches every timeline to it. */
    fun readServer(address: ServerAddress) {
        viewModelScope.launch {
            readers.choose(address)
            accounts.showGuest(ReaderContext(address.origin))
        }
    }

    /** Shows the call, with the account that is in it. */
    fun returnToCall() {
        val call = voice.current ?: return
        viewModelScope.launch {
            val account = accounts.accounts.first().find { it.context == call.context } ?: return@launch
            accounts.show(account)
            if (voice.current === call) voice.show()
        }
    }

    suspend fun resolve(tap: PushTap) = tap.notificationId?.let { notifications.resolve(tap.context, it) }

    fun handled(tap: PushTap) {
        pending.tap.compareAndSet(tap, null)
    }

    /** The store of the ViewModels of the screens of the context [key]. */
    fun viewModelStore(key: String): ViewModelStore = stores.getOrPut(key) { ViewModelStore() }

    /** Clears the ViewModels of the context [key], which no longer exists. */
    fun dropViewModels(key: String) {
        stores.remove(key)?.clear()
        edits.remove(key)
    }

    override fun onCleared() {
        stores.values.forEach { it.clear() }
        stores.clear()
    }

    /** A sign-in starts from the screens of the context [key]. */
    fun signInStarted(key: String) {
        saved[STARTED] = key
    }

    /**
     * The sign-in to [account] finished: the context it started from closes its server screen, and the account's
     * opens its first destination.
     */
    fun signedIn(account: SignedInAccount) {
        saved.get<String>(STARTED)?.let { saved[CLOSING] = ArrayList(keys(CLOSING) + it) }
        saved[STARTED] = null
        saved[HOME] = ArrayList(keys(HOME) + account.context.key)
    }

    /** The context [key] closed its server screen after a sign-in. */
    fun closedServerChoice(key: String) {
        saved[CLOSING] = ArrayList(keys(CLOSING) - key)
    }

    /** The context [key] opened its first destination after a sign-in to its account. */
    fun showedHome(key: String) {
        saved[HOME] = ArrayList(keys(HOME) - key)
    }

    private fun keys(name: String): Set<String> = saved.get<List<String>>(name).orEmpty().toSet()

    /** The root showed how the last sign-in ended. */
    fun acknowledgeSignIn() {
        signIn.acknowledge()
    }

    private companion object {
        /** The key of the context before any server is chosen or signed in to. */
        const val NO_CONTEXT = ""
        const val LOGIN = "loginPrompt"
        const val PUSH = "pendingNotification"
        const val STARTED = "signInStartedFrom"
        const val CLOSING = "closingServerChoice"
        const val HOME = "showingHome"
    }
}
