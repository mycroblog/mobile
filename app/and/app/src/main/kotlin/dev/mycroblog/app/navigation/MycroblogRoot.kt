package dev.mycroblog.app.navigation

import android.Manifest.permission.RECORD_AUDIO
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRailDefaults
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.lifecycle.withResumed
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberDecoratedNavEntries
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.window.core.layout.WindowSizeClass
import dev.mycroblog.app.R
import dev.mycroblog.core.designsystem.AccountAccess
import dev.mycroblog.core.designsystem.LocalInCall
import dev.mycroblog.core.designsystem.LocalReaderActions
import dev.mycroblog.core.designsystem.R as DesignR
import dev.mycroblog.core.designsystem.ReaderActions
import dev.mycroblog.core.designsystem.RowDialogHost
import dev.mycroblog.core.designsystem.UnreadBadge
import dev.mycroblog.core.model.LoginLink
import dev.mycroblog.core.model.ServerAddress
import dev.mycroblog.core.model.ShownContext
import dev.mycroblog.core.model.SignInFailure
import dev.mycroblog.core.model.SignInResult
import dev.mycroblog.core.model.SignInStatus
import dev.mycroblog.core.model.navigation
import dev.mycroblog.core.social.SocialDialogs
import dev.mycroblog.core.social.WriteFailures
import dev.mycroblog.feature.bookmarks.impl.bookmarksEntries
import dev.mycroblog.feature.events.impl.eventsEntries
import dev.mycroblog.feature.messages.impl.MessagesViewModel
import dev.mycroblog.feature.messages.impl.messagesEntries
import dev.mycroblog.feature.notifications.impl.NotificationsViewModel
import dev.mycroblog.feature.notifications.impl.notificationsEntries
import dev.mycroblog.feature.notifications.impl.open
import dev.mycroblog.feature.profile.api.AccountProfileKey
import dev.mycroblog.feature.profile.impl.profileEntries
import dev.mycroblog.feature.search.api.HashtagKey
import dev.mycroblog.feature.search.impl.searchEntries
import dev.mycroblog.feature.settings.api.AppSettingsShortcutKey
import dev.mycroblog.feature.settings.api.ChooseServerKey
import dev.mycroblog.feature.settings.impl.ChooseServerRoute
import dev.mycroblog.feature.settings.impl.LoginConfirmation
import dev.mycroblog.feature.settings.impl.SupportersScreen
import dev.mycroblog.feature.settings.impl.TermsDialog
import dev.mycroblog.feature.settings.impl.settingsEntries
import dev.mycroblog.feature.timeline.api.ComposeKey
import dev.mycroblog.feature.timeline.api.MediaViewerKey
import dev.mycroblog.feature.timeline.impl.PostMenus
import dev.mycroblog.feature.timeline.impl.timelineEntries
import dev.mycroblog.feature.voice.api.VoiceRoomKey
import dev.mycroblog.feature.voice.impl.VoiceCallBar
import dev.mycroblog.feature.voice.impl.voiceEntries
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * The root of the app: the shown context's navigation ([ContextRoot]). Each context (an account, or a server read
 * without one) keeps its own back stacks and their ViewModels (ADR-0007 §3): showing another account shows its
 * stacks as they were, and the stacks of an account that signed out, or of a context that no longer exists after the
 * process ended, are dropped.
 *
 * [start] opens a screen once the navigation of the server is known.
 */
@Composable
fun MycroblogRoot(
    requestPush: (() -> Unit)?,
    onSignIn: (ServerAddress) -> Unit,
    viewModel: RootViewModel = hiltViewModel(),
    start: (RootNavigationState) -> Unit = {},
) {
    val current by viewModel.shown.collectAsStateWithLifecycle()
    val displays by viewModel.displays.collectAsStateWithLifecycle()
    val liveKeys by viewModel.liveKeys.collectAsStateWithLifecycle()
    val holder = rememberSaveableStateHolder()
    // The contexts whose state the holder has: those composed, kept across process death to drop the gone ones.
    var composed by rememberSaveable { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(liveKeys, composed) {
        val live = liveKeys ?: return@LaunchedEffect
        val gone = composed.filterNot { it in live }
        if (gone.isEmpty()) return@LaunchedEffect
        gone.forEach { key ->
            holder.removeState(key)
            viewModel.dropViewModels(key)
            viewModel.closedServerChoice(key)
            viewModel.showedHome(key)
        }
        composed = composed - gone.toSet()
    }
    LifecycleStartEffect(viewModel) {
        viewModel.refresh()
        onStopOrDispose {}
    }
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(viewModel, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            launch { viewModel.countUnread() }
            viewModel.keepPruned()
        }
    }
    val shown = current ?: return
    val display = displays ?: return
    val key = shown.context?.key.orEmpty()
    LaunchedEffect(key) { if (key !in composed) composed = composed + key }
    val parent = checkNotNull(LocalViewModelStoreOwner.current) { "the root needs a ViewModelStoreOwner" }
    val owner = remember(key, parent) { ContextViewModelStoreOwner(viewModel.viewModelStore(key), parent) }
    ReaderDisplay(display[key]) {
        holder.SaveableStateProvider(key) {
            CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
                val signIn = { address: ServerAddress ->
                    viewModel.signInStarted(key)
                    onSignIn(address)
                }
                ContextRoot(
                    requestPush = requestPush,
                    key = key,
                    shown = shown,
                    onSignIn = { address -> viewModel.askTerms(address) { signIn(address) } },
                    viewModel = viewModel,
                    start = start,
                )
                val asking by viewModel.askingTerms.collectAsStateWithLifecycle()
                asking?.let(ServerAddress::parse)?.let { address ->
                    TermsDialog(
                        onAgree = { viewModel.agreeToTerms { signIn(address) } },
                        onDismiss = viewModel::declineTerms,
                    )
                }
            }
        }
    }
}

/**
 * The owner of the ViewModels of one context's screens: the context's own [viewModelStore], with the factory of
 * [parent] (the activity's, which makes Hilt's ViewModels).
 */
private class ContextViewModelStoreOwner(
    override val viewModelStore: ViewModelStore,
    private val parent: ViewModelStoreOwner,
) : ViewModelStoreOwner,
    HasDefaultViewModelProviderFactory {
    override val defaultViewModelProviderFactory: ViewModelProvider.Factory
        get() = (parent as HasDefaultViewModelProviderFactory).defaultViewModelProviderFactory

    override val defaultViewModelCreationExtras: CreationExtras
        get() = (parent as HasDefaultViewModelProviderFactory).defaultViewModelCreationExtras
}

/**
 * The navigation of the context [key]: the top-level destinations in the adaptive navigation (ADR-0010 §4), a
 * navigation bar on a compact width and a navigation rail on a medium width and wider, whatever the height, and the
 * shown back stacks in one NavDisplay (ADR-0010 §2).
 */
@Composable
private fun ContextRoot(
    requestPush: (() -> Unit)?,
    key: String,
    shown: ShownContext,
    onSignIn: (ServerAddress) -> Unit,
    viewModel: RootViewModel,
    start: (RootNavigationState) -> Unit,
) {
    val windowSizeClass = currentWindowAdaptiveInfoV2().windowSizeClass
    val account = (shown as? ShownContext.SignedIn)?.account
    val reader = account?.takeUnless { it.needsSignIn }?.context
    val edit = viewModel.editing(account?.context)
    val order = if (edit != null) edit.order else account?.navigationOrder
    val inCall = reader != null && viewModel.voice.current?.context == reader
    val layout = remember(shown, order, inCall) { NavigationLayout.resolve(shown, inCall, order) }
    val state = rememberRootNavigationState(
        barLayout = !windowSizeClass.isWidthAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_MEDIUM_LOWER_BOUND),
        layout = layout,
        launching = viewModel::launching,
    )
    var waitingForServer by rememberSaveable { mutableStateOf(shown.navigation == null && shown.context != null) }
    LaunchedEffect(layout, state.barLayout, shown.navigation != null) {
        if (waitingForServer && shown.navigation != null) {
            waitingForServer = false
            if (!state.showingMore && state.selected == TopLevelDestination.HOME &&
                state.shownStacks.last().size == 1 && order == null
            ) {
                state.select(layout.start)
            }
        }
        state.reconcile()
    }
    LaunchedEffect(shown.navigation != null) { if (shown.navigation != null) start(state) }
    val snackbars = remember { SnackbarHostState() }
    val signInStatus by viewModel.signInStatus.collectAsStateWithLifecycle()
    val failedMessage = (signInStatus as? SignInStatus.Finished)?.result?.let { it as? SignInResult.Failed }
        ?.failure?.takeUnless { it is SignInFailure.AccountUnread }?.let { signInFailureMessage(it) }
    LaunchedEffect(signInStatus) {
        val finished = signInStatus as? SignInStatus.Finished ?: return@LaunchedEffect
        // Its dialog stays until the reader answers it.
        if (finished.accountUnread != null) return@LaunchedEffect
        when (val result = finished.result) {
            is SignInResult.SignedIn -> viewModel.signedIn(result.account)
            is SignInResult.Failed -> failedMessage?.let { snackbars.showSnackbar(it) }
        }
        // Last: the status it changes is this effect's key.
        viewModel.acknowledgeSignIn(finished)
    }
    // After a sign-in, the context it started from closes the server screen it was started on, whether or not that
    // context is still shown, and the account signed in to opens its first destination.
    val closing by viewModel.closingServerChoice.collectAsStateWithLifecycle()
    val showingHome by viewModel.showingHome.collectAsStateWithLifecycle()
    LaunchedEffect(key in closing) {
        if (key !in closing) return@LaunchedEffect
        state.closeServerChoice()
        viewModel.closedServerChoice(key)
    }
    LaunchedEffect(key in showingHome) {
        if (key !in showingHome) return@LaunchedEffect
        state.showStart()
        viewModel.showedHome(key)
    }
    val proposal by viewModel.pendingLogin.collectAsStateWithLifecycle()
    proposal?.let(LoginLink::parse)?.let { link ->
        LoginConfirmation(
            link = link,
            onDismiss = viewModel::dismissLogin,
            onConfirm = { address ->
                viewModel.dismissLogin()
                onSignIn(address)
            },
            onSwitch = {
                viewModel.dismissLogin()
                state.closeServerChoice()
            },
        )
    }
    val held = (signInStatus as? SignInStatus.Finished)?.accountUnread
    val expired by viewModel.expired.collectAsStateWithLifecycle()
    val asked = expired
    if (held != null) {
        AccountUnreadDialog(held, viewModel::retryAccount, viewModel::abandonAccount)
    } else if (asked != null && proposal == null && signInStatus == SignInStatus.Idle) {
        ExpiredDialog(
            asked,
            onSignIn = {
                viewModel.signInAsked(asked)
                ServerAddress.parse(asked.origin)?.let(onSignIn)
            },
            onLater = { viewModel.signInAsked(asked) },
        )
    }
    if (shown == ShownContext.None) {
        Box(Modifier.fillMaxSize()) {
            ChooseServerRoute(
                onUp = null,
                onRead = viewModel::readServer,
                onSignIn = onSignIn,
                onReviewLogin = viewModel::reviewLogin,
                onboarding = true,
            )
            SnackbarHost(
                snackbars,
                Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing),
            )
        }
        return
    }
    // Read by the destinations' screens themselves, so that they follow the context as it changes.
    val signingIn = signInStatus is SignInStatus.InProgress
    val accessState = rememberUpdatedState(
        accountAccess(shown, signingIn, onSignIn, onChooseServer = { state.navigate(ChooseServerKey) }),
    )
    val access = { accessState.value }

    val notifications = hiltViewModel<NotificationsViewModel>()
    val lifecycle = LocalLifecycleOwner.current
    val messages = hiltViewModel<MessagesViewModel>()
    val unread = if (reader != null) {
        LaunchedEffect(reader, lifecycle) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { messages.follow(reader) }
                notifications.follow(reader)
            }
        }
        val news = remember(reader) { notifications.state(reader).map { it.unreadCount }.distinctUntilChanged() }
            .collectAsStateWithLifecycle(0)
        val conversations = remember(reader) { messages.unread(reader) }.collectAsStateWithLifecycle(0)
        remember(news, conversations) {
            mapOf(
                TopLevelDestination.NOTIFICATIONS to news,
                TopLevelDestination.MESSAGES to conversations,
            )
        }
    } else {
        emptyMap()
    }
    // Read the current access in the entry, not while composing the root that updates it.
    val notificationAccess = rememberUpdatedState(
        account?.takeIf { it.needsSignIn }?.let { expired ->
            AccountAccess.SignedOut(signingIn) { ServerAddress.parse(expired.origin)?.let(onSignIn) }
        },
    )

    val app = LocalContext.current
    val voiceTap by viewModel.voice.returnToCall.collectAsStateWithLifecycle()
    LaunchedEffect(reader, voiceTap) {
        val tap = voiceTap ?: return@LaunchedEffect
        val session = viewModel.voice.current ?: return@LaunchedEffect
        if (session.token == tap.token && session.context == reader) {
            state.showVoice(session.room?.id ?: session.target)
            viewModel.voice.returnToCall.compareAndSet(tap, null)
            // Android lets only an app in front start to record.
            if (tap.unmute && app.checkSelfPermission(RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                lifecycle.withResumed { session.microphone(true) }
            }
        }
    }

    val pushTap by viewModel.pushTap.collectAsStateWithLifecycle()
    LaunchedEffect(reader, pushTap) {
        val tap = pushTap?.takeIf { it.context == reader } ?: return@LaunchedEffect
        state.showNotifications()
        val item = viewModel.resolve(tap)
        if (item != null && viewModel.pushTap.value === tap &&
            state.selected == TopLevelDestination.NOTIFICATIONS && state.shownStacks.last().size == 1
        ) {
            notifications.open(tap.context, item, state::openDetail)
        }
        viewModel.handled(tap)
    }

    val entryProvider = entryProvider<NavKey> {
        timelineEntries(
            state::navigateUp,
            state::navigate,
            state::selectKey,
            state::openDetail,
            onSignIn,
        )
        notificationsEntries(state::navigateUp, {
            notificationAccess.value ?: access()
        }, reader, notifications, requestPush, {
            pushTap?.context == reader
        }, { state.shownStacks.last().size == 1 }, state::openDetail)
        val signedInAccess = { notificationAccess.value ?: access() }
        eventsEntries(state::navigateUp, signedInAccess, reader, state::navigate)
        voiceEntries(state::navigateUp, signedInAccess, reader, state::navigate)
        searchEntries(state::navigateUp, signedInAccess, reader, state::navigate)
        messagesEntries(state::navigateUp, signedInAccess, reader, state::navigate)
        profileEntries(state::navigateUp, signedInAccess, reader, state::navigate)
        bookmarksEntries(state::navigateUp, signedInAccess, reader, state::navigate)
        settingsEntries(
            onReviewLogin = viewModel::reviewLogin,
            navigateUp = state::navigateUp,
            navigate = state::navigate,
            readServer = { address ->
                viewModel.readServer(address)
                state.showStart()
            },
            signIn = onSignIn,
            onNavigation = { state.navigate(NavigationEditorKey) },
            appIconSetting = { AppIconSetting() },
            context = reader,
            shownContext = shown.context,
        )
        entry<NavigationEditorKey> {
            if (account != null) {
                NavigationEditor(state.layout, order != null, edit?.failed == true, state::back) {
                    viewModel.saveNavigation(account.context, it)
                }
            }
        }
        entry<FundingKey> {
            val context = shown.context
            if (context != null) {
                shown.navigation?.funding?.let {
                    FundingScreen(it, context.origin, state.navigateUp(FundingKey), state::navigate)
                }
            }
        }
        entry<SupportersKey> {
            val server = shown.navigation
            val context = shown.context
            if (context != null && server != null) SupportersScreen(context, server, state.navigateUp(SupportersKey))
        }
        entry<MoreKey> { MoreScreen(state.moreItems, state::select, unread) }
    }
    // Inside the other two, so that what the rows of a screen open keeps its state and models with it.
    val openOver by rememberUpdatedState<(NavKey) -> Unit>(state::navigate)
    val rowDialogs = remember {
        NavEntryDecorator<NavKey>(decorate = { entry ->
            RowDialogHost {
                SocialDialogs()
                PostMenus({ openOver(it) }) { entry.Content() }
            }
        })
    }
    val currentEntries = rememberCurrentEntries(entryProvider)
    // Each back stack keeps the saved state and the ViewModels of its entries while another one is shown.
    val entries = (state.stacks.values + listOf(state.moreStack)).associateWith { stack ->
        rememberDecoratedNavEntries(
            backStack = stack,
            entryDecorators = listOf(
                rememberSaveableStateHolderNavEntryDecorator(),
                rememberViewModelStoreNavEntryDecorator(),
                rowDialogs,
            ),
            entryProvider = currentEntries,
        )
    }

    val shownEntries = state.shownStacks.flatMap { entries.getValue(it) }
    // The same NavDisplay moves between the two layouts, keeping its state when the window changes size. At
    // every width it shows one screen, and back closes the one on top.
    val display = remember {
        movableContentOf { shown: List<NavEntry<NavKey>> ->
            ReaderNavDisplay(shown, switched = { state.switched }, onBack = state::back)
        }
    }
    // The editor and media viewer take the whole window, without the navigation.
    val top = state.shownStacks.last().lastOrNull()
    val immersive = top is MediaViewerKey || top is ComposeKey
    Box(Modifier.fillMaxSize()) {
        var under by remember { mutableIntStateOf(0) }
        var switching by rememberSaveable(key) { mutableStateOf(false) }
        val unreadElsewhere = viewModel.unreadElsewhere.collectAsStateWithLifecycle()
        val actions = remember(state, account) {
            ReaderActions(
                account = account,
                switchAccount = { switching = true },
                compose = { id ->
                    reader?.accountId?.let { state.navigate(ComposeKey(reader.origin, it, replyId = id)) }
                },
                quote = { post ->
                    reader?.accountId?.let {
                        state.navigate(
                            ComposeKey(reader.origin, it, quotedStatusId = post.id, quotedVisibility = post.visibility),
                        )
                    }
                },
                profile = { state.navigate(AccountProfileKey(it)) },
                hashtag = { state.navigate(HashtagKey(it)) },
                voice = { state.navigate(VoiceRoomKey(it)) },
                reselected = state.reselections,
                unreadElsewhere = { unreadElsewhere.value },
            )
        }
        val call = viewModel.voice.current?.takeIf { it.joined }
        val callBar: (@Composable (WindowInsets) -> Unit)? =
            if (call != null && showsCallBar(call.context, call.room?.id, reader, top)) {
                { insets -> VoiceCallBar(call, insets, onReturn = viewModel::returnToCall) }
            } else {
                null
            }
        CompositionLocalProvider(LocalReaderActions provides actions, LocalInCall provides (call != null)) {
            RootLayout(state, immersive, unread, callBar, { under = it }) { display(shownEntries) }
        }
        if (switching) {
            dev.mycroblog.feature.settings.impl.AccountSwitcher(
                onDismiss = { switching = false },
                onAppSettings = { state.navigate(AppSettingsShortcutKey) },
                onAddAccount = { state.navigate(ChooseServerKey) },
                onSignIn = onSignIn,
                navigate = state::navigate,
            )
        }
        val clear = Modifier
            .align(Alignment.BottomCenter)
            .windowInsetsPadding(WindowInsets.safeDrawing.union(WindowInsets(bottom = under)))
        SnackbarHost(snackbars, clear)
        // Clear of the button that most screens float there, as their own messages are.
        WriteFailures(if (immersive) clear else clear.padding(bottom = ButtonSpace))
    }
}

/** The sign-in that waits only for its account to be read, when this is how it ended. */
private val SignInStatus.Finished.accountUnread: SignInFailure.AccountUnread?
    get() = (result as? SignInResult.Failed)?.failure as? SignInFailure.AccountUnread

/**
 * How the shown context reaches a destination that needs an account: with one, it does; without one, it signs in to
 * the server it reads ([onSignIn]), or first chooses a server ([onChooseServer]), as Home does.
 */
private fun accountAccess(
    shown: ShownContext?,
    signingIn: Boolean,
    onSignIn: (ServerAddress) -> Unit,
    onChooseServer: () -> Unit,
): AccountAccess = when (shown) {
    null -> AccountAccess.Loading
    ShownContext.None -> AccountAccess.NoServer(onChooseServer)
    is ShownContext.Anonymous -> AccountAccess.SignedOut(signingIn) { onSignIn(shown.reader.server) }
    is ShownContext.SignedIn -> AccountAccess.SignedIn
}

/**
 * The navigation bar under [content] on a compact width, the rail beside it otherwise, and neither when [immersive].
 * The [callBar] has a place of its own under [content], above the navigation bar; it is given the insets it must stay
 * clear of itself. [onUnder] tells the height of what is under [content], from the bottom of the window.
 */
@Composable
private fun RootLayout(
    state: RootNavigationState,
    immersive: Boolean,
    unread: Unread,
    callBar: (@Composable (WindowInsets) -> Unit)?,
    onUnder: (Int) -> Unit,
    content: @Composable () -> Unit,
) {
    if (state.barLayout) {
        val sides = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
        AboveBars(
            if (immersive) NoInsets else NavigationBarDefaults.windowInsets.only(WindowInsetsSides.Bottom),
            onUnder,
            Modifier.fillMaxSize(),
            bars = {
                callBar?.invoke(if (immersive) WindowInsets.systemBars.only(BarSides).union(sides) else sides)
                if (!immersive) RootNavigationBar(state, unread)
            },
            content = content,
        )
    } else {
        val railInsets = NavigationRailDefaults.windowInsets.only(WindowInsetsSides.Start)
        Row(Modifier.fillMaxSize()) {
            if (!immersive) RootNavigationRail(state, unread)
            AboveBars(
                NoInsets,
                onUnder,
                Modifier.weight(1f).then(if (immersive) Modifier else Modifier.consumeWindowInsets(railInsets)),
                bars = { callBar?.invoke(WindowInsets.systemBars.union(WindowInsets.displayCutout).only(BarSides)) },
                content = content,
            )
        }
    }
}

/**
 * [content] over [bars]. What the bars cover from the bottom of the window is consumed for the content, so that it adds
 * neither their insets nor, while the keyboard is over them, their height again; [insets] are the least they cover,
 * for the first frame, before they are measured. The content keeps its place and state while bars come and go.
 */
@Composable
private fun AboveBars(
    insets: WindowInsets,
    onHeight: (Int) -> Unit,
    modifier: Modifier,
    bars: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    var height by remember { mutableIntStateOf(0) }
    Column(modifier) {
        Box(Modifier.weight(1f).consumeWindowInsets(insets.union(WindowInsets(bottom = height)))) { content() }
        Column(
            Modifier.fillMaxWidth().onSizeChanged {
                height = it.height
                onHeight(it.height)
            },
        ) { bars() }
    }
}

private val NoInsets = WindowInsets(0)
private val BarSides = WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom

/**
 * The navigation bar: the destinations that fit and "More", every one labeled. The labels grow with the font scale
 * only as far as every label still fits its item on one line, so that no label is broken or cut and the icons stay
 * level.
 */
@Composable
private fun RootNavigationBar(state: RootNavigationState, unread: Unread) {
    val labels = state.items.map { stringResource(it.label) } +
        if (state.moreItems.isNotEmpty()) listOf(stringResource(R.string.destination_more)) else emptyList()
    val style = MaterialTheme.typography.labelMedium
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints {
        // The bar pads its row and spaces its items by BarItemSpacing; a label may take its item's whole width.
        val itemWidth = (maxWidth - BarItemSpacing * 2 - BarItemSpacing * (labels.size - 1)) / labels.size
        val widest = labels.maxOf { measurer.measure(it, style, maxLines = 1, softWrap = false).size.width }
        val labelStyle = with(density) {
            val fits = itemWidth.toPx() / widest
            if (fits >= 1f) style else style.copy(fontSize = (style.fontSize.toPx() * fits * 0.98f).toSp())
        }
        NavigationBar {
            state.items.forEachIndexed { index, destination ->
                val selected = !state.moreSelected && state.selected == destination
                NavigationBarItem(
                    selected = selected,
                    onClick = { state.tap(destination) },
                    icon = { DestinationIcon(destination, selected, unread) },
                    label = { Text(labels[index], style = labelStyle, maxLines = 1, softWrap = false) },
                )
            }
            if (state.moreItems.isNotEmpty()) {
                NavigationBarItem(
                    selected = state.moreSelected,
                    onClick = state::openMore,
                    icon = { MoreIcon(state, unread) },
                    label = { Text(labels.last(), style = labelStyle, maxLines = 1, softWrap = false) },
                )
            }
        }
    }
}

private val BarItemSpacing = 8.dp

/** The room that the floating button of a screen and its margin take. */
private val ButtonSpace = 72.dp

/**
 * The navigation rail shows all places above the divider and More for the others. Its items scroll when the
 * window is too short for them all, as on a phone in landscape, and the selected one is scrolled into view.
 */
@Composable
private fun RootNavigationRail(state: RootNavigationState, unread: Unread) {
    Surface(color = NavigationRailDefaults.ContainerColor, modifier = Modifier.fillMaxHeight()) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                // Above the keyboard too, so that the items it would cover can still be scrolled into view.
                .windowInsetsPadding(
                    NavigationRailDefaults.windowInsets.union(WindowInsets.ime.only(WindowInsetsSides.Bottom)),
                )
                .widthIn(min = RailWidth)
                .verticalScroll(rememberScrollState())
                // A label wider than the rail at a large font scale keeps a margin from the screen's edge.
                .padding(horizontal = 8.dp, vertical = 4.dp)
                .selectableGroup(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            state.items.forEach { destination ->
                val selected = !state.moreSelected && state.selected == destination
                val requester = remember { BringIntoViewRequester() }
                if (selected) LaunchedEffect(destination) { requester.bringIntoView() }
                NavigationRailItem(
                    selected = selected,
                    onClick = { state.tap(destination) },
                    icon = { DestinationIcon(destination, selected, unread) },
                    label = { Text(stringResource(destination.label), textAlign = TextAlign.Center) },
                    modifier = Modifier.bringIntoViewRequester(requester),
                )
            }
            if (state.moreItems.isNotEmpty()) {
                val requester = remember { BringIntoViewRequester() }
                if (state.moreSelected) LaunchedEffect(state.items) { requester.bringIntoView() }
                NavigationRailItem(
                    selected = state.moreSelected,
                    onClick = state::openMore,
                    icon = { MoreIcon(state, unread) },
                    label = { Text(stringResource(R.string.destination_more)) },
                    modifier = Modifier.bringIntoViewRequester(requester),
                )
            }
        }
    }
}

private val RailWidth = 80.dp

/** The unread things of the destinations that have any to count. Only the icon that shows a number reads it. */
internal typealias Unread = Map<TopLevelDestination, State<Int>>

@Composable
private fun MoreIcon(state: RootNavigationState, unread: Unread) {
    BadgedIcon(Icons.Filled.MoreHoriz, unread.filterKeys { it in state.moreItems })
}

@Composable
internal fun DestinationIcon(destination: TopLevelDestination, selected: Boolean, unread: Unread) {
    val icon = if (selected) destination.selectedIcon else destination.icon
    BadgedIcon(icon, unread.filterKeys { it == destination })
}

@Composable
private fun BadgedIcon(icon: androidx.compose.ui.graphics.vector.ImageVector, unread: Unread) {
    val counts = unread.mapValues { it.value.value }.filterValues { it > 0 }
    if (counts.isEmpty()) {
        Icon(icon, contentDescription = null)
        return
    }
    val total = counts.values.sum()
    val label = counts.map { (destination, count) ->
        val plural = if (destination == TopLevelDestination.MESSAGES) {
            R.plurals.message_count
        } else {
            DesignR.plurals.notification_count
        }
        pluralStringResource(plural, count, count)
    }.joinToString()
    BadgedBox(
        badge = {
            UnreadBadge(total, label)
        },
    ) { Icon(icon, contentDescription = null) }
}
