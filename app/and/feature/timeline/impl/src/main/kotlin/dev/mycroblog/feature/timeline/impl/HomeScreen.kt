package dev.mycroblog.feature.timeline.impl

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation3.runtime.NavKey
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.designsystem.NavigateUpButton
import dev.mycroblog.core.designsystem.ProgressButton
import dev.mycroblog.core.designsystem.readingColumn
import dev.mycroblog.core.model.Accounts
import dev.mycroblog.core.model.PublicTimeline
import dev.mycroblog.core.model.ServerAddress
import dev.mycroblog.core.model.ShownContext
import dev.mycroblog.core.model.SignInSource
import dev.mycroblog.core.model.SignInStatus
import dev.mycroblog.feature.timeline.api.ComposeKey
import dev.mycroblog.feature.timeline.api.FederatedTimelineKey
import dev.mycroblog.feature.timeline.api.LocalTimelineKey
import dev.mycroblog.feature.timeline.api.MediaViewerKey
import dev.mycroblog.feature.timeline.api.ThreadKey
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** What Home shows. */
sealed interface HomeUiState {
    /** The remembered reader and accounts are being read. */
    data object Loading : HomeUiState

    /** No account, and no server chosen yet. */
    data object NoServer : HomeUiState

    /**
     * The server at [server] is read without an account; [firstTimeline] is the first timeline it offers, or null for
     * none.
     */
    data class Reading(val server: ServerAddress, val firstTimeline: PublicTimeline?) : HomeUiState

    /** The home timeline of the account with [handle]. */
    data class SignedIn(val handle: String) : HomeUiState

    /** The account [handle] of the server at [server] must sign in again: its refresh token expired (ADR-0007 §4). */
    data class NeedsSignIn(val handle: String, val server: ServerAddress) : HomeUiState
}

@HiltViewModel
class HomeViewModel @Inject constructor(accounts: Accounts, signIn: SignInSource) : ViewModel() {
    val signingIn: StateFlow<Boolean> = signIn.status
        .map { it is SignInStatus.InProgress }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), false)

    val uiState: StateFlow<HomeUiState> = accounts.shown
        .map { shown ->
            when (shown) {
                ShownContext.None -> HomeUiState.NoServer

                is ShownContext.Anonymous -> HomeUiState.Reading(shown.reader.server, shown.timelines.firstOrNull())

                is ShownContext.SignedIn -> {
                    val account = shown.account
                    val server = ServerAddress.parse(account.origin)
                    if (account.needsSignIn && server != null) {
                        HomeUiState.NeedsSignIn(account.handle, server)
                    } else {
                        HomeUiState.SignedIn(account.handle)
                    }
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), HomeUiState.Loading)

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}

/**
 * Home: before a server is chosen, the way to choose one ([onChooseServer]); with a server read without an account,
 * the way to sign in to it ([onSignIn]) and to the first timeline it offers ([onOpenTimeline]); signed in, the home
 * timeline, or the way to sign in again when the account must.
 */
@Composable
internal fun HomeRoute(
    onChooseServer: () -> Unit,
    onOpenTimeline: (NavKey) -> Unit,
    onOpenThread: (ThreadKey) -> Unit,
    onTag: (String) -> Unit,
    onCompose: (ComposeKey) -> Unit,
    onOpenMedia: (MediaViewerKey) -> Unit,
    onSignIn: (ServerAddress) -> Unit,
    onUp: (() -> Unit)?,
    onLanguages: () -> Unit,
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val signingIn by viewModel.signingIn.collectAsStateWithLifecycle()
    HomeScreen(
        uiState,
        onChooseServer,
        onOpenTimeline,
        onSignIn = onSignIn,
        signingIn = signingIn,
        onUp = onUp,
    ) { handle ->
        PublicTimelineRoute(
            title = stringResource(R.string.home_timeline_title),
            viewModel = hiltViewModel<HomeTimelineViewModel>(),
            onUp = onUp,
            onOpenThread = onOpenThread,
            onTag = onTag,
            onLanguages = onLanguages,
            onCompose = onCompose,
            onOpenMedia = onOpenMedia,
            subtitle = stringResource(R.string.home_signed_in_message, handle.isolated()),
        )
    }
}

@Composable
fun HomeScreen(
    uiState: HomeUiState,
    onChooseServer: () -> Unit,
    onOpenTimeline: (NavKey) -> Unit,
    modifier: Modifier = Modifier,
    onSignIn: (ServerAddress) -> Unit = {},
    signingIn: Boolean = false,
    onUp: (() -> Unit)? = null,
    timeline: @Composable (String) -> Unit,
) {
    when (uiState) {
        HomeUiState.Loading -> HomeMessage(message = null, modifier = modifier, onUp = onUp)

        HomeUiState.NoServer -> HomeMessage(
            message = stringResource(R.string.home_choose_server_message),
            action = stringResource(R.string.home_choose_server),
            onAction = onChooseServer,
            modifier = modifier,
            onUp = onUp,
        )

        is HomeUiState.Reading -> HomeMessage(
            message = stringResource(
                if (uiState.firstTimeline == null) {
                    R.string.home_signed_out_no_timeline_message
                } else {
                    R.string.home_signed_out_message
                },
            ),
            action = stringResource(R.string.home_sign_in),
            onAction = { onSignIn(uiState.server) },
            busy = signingIn,
            secondary = uiState.firstTimeline?.let { stringResource(it.openLabel) },
            onSecondary = { uiState.firstTimeline?.let { onOpenTimeline(it.key) } },
            modifier = modifier,
            onUp = onUp,
        )

        is HomeUiState.SignedIn -> timeline(uiState.handle)

        is HomeUiState.NeedsSignIn -> HomeMessage(
            message = stringResource(R.string.home_needs_sign_in_message, uiState.handle.isolated()),
            action = stringResource(R.string.home_sign_in_again),
            onAction = { onSignIn(uiState.server) },
            busy = signingIn,
            modifier = modifier,
            onUp = onUp,
        )
    }
}

private val PublicTimeline.openLabel: Int
    get() = when (this) {
        PublicTimeline.LOCAL -> R.string.home_open_local
        PublicTimeline.FEDERATED -> R.string.home_open_federated
    }

private val PublicTimeline.key: NavKey
    get() = when (this) {
        PublicTimeline.LOCAL -> LocalTimelineKey
        PublicTimeline.FEDERATED -> FederatedTimelineKey
    }

/** An account's handle as a left-to-right isolate in the sentence it is put in, so that it reads the same anywhere. */
private fun String.isolated(): String = "\u2066$this\u2069"

/** Home's title, a [message] in the middle (none while loading), an optional [action] and a [secondary] one. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomeMessage(
    message: String?,
    modifier: Modifier = Modifier,
    action: String? = null,
    onAction: () -> Unit = {},
    busy: Boolean = false,
    secondary: String? = null,
    onSecondary: () -> Unit = {},
    onUp: (() -> Unit)? = null,
) {
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.home_timeline_title)) },
                navigationIcon = {
                    if (onUp != null) {
                        NavigateUpButton(onClick = onUp)
                    } else {
                        dev.mycroblog.core.designsystem.ReaderControls()
                    }
                },
                actions = { if (onUp != null) dev.mycroblog.core.designsystem.ReaderControls() },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).readingColumn()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        ) {
            if (message != null) {
                Text(
                    message,
                    style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
                    textAlign = TextAlign.Center,
                )
            }
            if (action != null) ProgressButton(action, busy, onClick = onAction)
            if (secondary != null) OutlinedButton(onClick = onSecondary) { Text(secondary) }
        }
    }
}
