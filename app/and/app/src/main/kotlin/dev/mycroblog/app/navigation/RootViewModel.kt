package dev.mycroblog.app.navigation

import android.os.SystemClock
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
import dev.mycroblog.core.data.TermsRepository
import dev.mycroblog.core.data.TimelineSync
import dev.mycroblog.core.model.DisplayOptions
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The state of the root: the shown context and the contexts that exist, the ViewModels of each context's screens
 * (ADR-0007 §3), which server-provided timelines the shown context offers (ADR-0002 §6), and how the last sign-in
 * ended. At launch it sends the revocations still to be sent (ADR-0007 §6) and
 * deletes the shares that were left, and each time the app comes to the front it reads the servers and the accounts
 * again.
 */
@HiltViewModel
class RootViewModel @Inject constructor(
    private val readers: ReaderRepository,
    private val accounts: AccountRepository,
    private val signIn: SignInRepository,
    private val terms: TermsRepository,
    private val sync: TimelineSync,
    outbox: PostRepository,
    shares: ShareRepository,
    private val pending: PendingPush,
    val voice: ActiveVoice,
    private val notifications: NotificationRepository,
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

    /** The origin of the server whose sign-in waits until the reader agrees to the terms, across process death. */
    val askingTerms = saved.getStateFlow<String?>(TERMS, null)

    /** Does [signIn], which signs in to [address], when the reader agreed to the terms on this device; else asks. */
    fun askTerms(address: ServerAddress, signIn: () -> Unit) {
        viewModelScope.launch { if (terms.agreed()) signIn() else saved[TERMS] = address.origin }
    }

    fun agreeToTerms(signIn: () -> Unit) {
        saved[TERMS] = null
        viewModelScope.launch {
            ignoringStorage { terms.agree() }
            signIn()
        }
    }

    fun declineTerms() {
        saved[TERMS] = null
    }

    /** Reflect fast drag steps immediately while DataStore serializes writes in order. */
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

    /** How the reader of each context chose to show posts, as last read; null until the stored choices are. */
    val displays: StateFlow<Map<String, DisplayOptions>?> = accounts.displays
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** An account that must sign in again and whose reader was not told yet: the shown one first. */
    val expired: StateFlow<SignedInAccount?> = combine(accounts.accounts, accounts.shown) { list, shown ->
        val untold = list.filter { it.needsSignIn && !it.signInAsked }
        untold.firstOrNull { it.context == shown.context } ?: untold.firstOrNull()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** The reader answered that [account] must sign in again. */
    fun signInAsked(account: SignedInAccount) {
        viewModelScope.launch { ignoringStorage { accounts.signInAsked(account.context) } }
    }

    private var refreshing: Job? = null
    private var refreshAfter = 0L

    /** Reads the servers and the accounts again when the app comes to the front, but not at every glance. */
    fun refresh() {
        if (refreshing?.isActive == true || SystemClock.elapsedRealtime() < refreshAfter) return
        refreshing = viewModelScope.launch {
            launch { ignoringStorage { readers.refreshInstance() } }
            val wait = if (accounts.refresh()) REFRESH_MILLIS else RETRY_MILLIS
            refreshAfter = SystemClock.elapsedRealtime() + wait
        }
    }

    /**
     * The keys of the contexts whose server screen a finished sign-in closes: the one each was started from, which
     * may no longer be shown. Saved across process death, as is the context the sign-in under way started from.
     */
    val closingServerChoice: StateFlow<Set<String>> = saved.getStateFlow(CLOSING, arrayListOf<String>())
        .map { it.toSet() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    private var launched = false

    /** Whether the app starts, asked once: this lives through a change of configuration, and not through the process. */
    fun launching(): Boolean = !launched.also { launched = true }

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
            accounts.sendPendingRevocations()
            signIn.restore()
        }
    }

    /** Whether an account that is not shown has unread notifications. */
    val unreadElsewhere: StateFlow<Boolean> = combine(others(), notifications.unread()) { others, unread ->
        others.any { unread.getOrDefault(it.key, 0) > 0 }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** Counts the unread notifications of the accounts that are not shown, which have no stream. */
    suspend fun countUnread() = others().collectLatest { others ->
        coroutineScope { others.forEach { launch { notifications.refreshUnread(it) } } }
    }

    private fun others() = combine(accounts.accounts, accounts.shown) { list, shown ->
        list.besides(shown.context)
    }.distinctUntilChanged()

    /** Cuts the store when the app comes to the front, and while it stays there. */
    suspend fun keepPruned() = sync.keepPruned()

    /** Makes [address] the server the reader reads, which switches every timeline to it. */
    fun readServer(address: ServerAddress) {
        viewModelScope.launch {
            ignoringStorage {
                readers.choose(address)
                accounts.showGuest(ReaderContext(address.origin))
            }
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

    /** The root showed how the last sign-in ended, [shown]. */
    fun acknowledgeSignIn(shown: SignInStatus.Finished) {
        signIn.acknowledge(shown)
    }

    fun retryAccount() = signIn.retryAccount()

    fun abandonAccount() = signIn.abandonAccount()

    /** Does [work] whose loss only repeats it later, when the device's storage refuses. */
    private suspend fun ignoringStorage(work: suspend () -> Unit) {
        try {
            work()
        } catch (_: IOException) {
            // The next start or refresh does it again.
        }
    }

    private companion object {
        /** The key of the context before any server is chosen or signed in to. */
        const val NO_CONTEXT = ""

        /** How long what the app shows of a server and an account stays as read. */
        const val REFRESH_MILLIS = 300_000L

        /** The same when something did not answer. */
        const val RETRY_MILLIS = 30_000L
        const val LOGIN = "loginPrompt"
        const val TERMS = "termsAskedFor"
        const val PUSH = "pendingNotification"
        const val STARTED = "signInStartedFrom"
        const val CLOSING = "closingServerChoice"
        const val HOME = "showingHome"
    }
}

/** The contexts of the accounts that have a count of their own to show while [shown] is on the screen. */
internal fun List<SignedInAccount>.besides(shown: ReaderContext?): List<ReaderContext> =
    filter { !it.needsSignIn && it.context != shown }.map { it.context }
