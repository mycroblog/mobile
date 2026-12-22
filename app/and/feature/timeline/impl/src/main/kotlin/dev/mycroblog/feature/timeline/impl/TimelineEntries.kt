package dev.mycroblog.feature.timeline.impl

import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.navigation3.ListDetailSceneStrategy
import androidx.compose.material3.adaptive.navigation3.LocalListDetailSceneScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ServerAddress
import dev.mycroblog.feature.events.api.EventBoardKey
import dev.mycroblog.feature.profile.api.AccountProfileKey
import dev.mycroblog.feature.settings.api.AccountSection
import dev.mycroblog.feature.settings.api.AccountSectionKey
import dev.mycroblog.feature.settings.api.ChooseServerKey
import dev.mycroblog.feature.timeline.api.ComposeKey
import dev.mycroblog.feature.timeline.api.FederatedTimelineKey
import dev.mycroblog.feature.timeline.api.HomeTimelineKey
import dev.mycroblog.feature.timeline.api.LocalTimelineKey
import dev.mycroblog.feature.timeline.api.MediaViewerKey
import dev.mycroblog.feature.timeline.api.ServerDraftsKey
import dev.mycroblog.feature.timeline.api.ThreadKey
import dev.mycroblog.feature.voice.api.VoiceRoomKey

/**
 * The destinations of the timeline feature, for the app's NavDisplay. [navigateUp] says what the Up button
 * of the screen of a key does, or null when it has none, [navigate] opens a key over the shown destination, and
 * [openDestination] shows the top-level destination of a key, such as the local timeline's. [openDetail] opens a key
 * as the detail of the list shown, in place of the detail open, and [signIn] signs in to a server.
 *
 * A timeline is a list pane, and a thread its detail pane (ListDetailSceneStrategy): side by side at an expanded
 * width (ADR-0010 §4), one over the other otherwise. A post opened from a thread opens over it; the media viewer opens
 * over everything.
 */
@OptIn(ExperimentalMaterial3AdaptiveApi::class)
fun EntryProviderScope<NavKey>.timelineEntries(
    navigateUp: (NavKey) -> (() -> Unit)?,
    navigate: (NavKey) -> Unit,
    openDestination: (NavKey) -> Unit = navigate,
    openDetail: (NavKey) -> Unit = navigate,
    signIn: (ServerAddress) -> Unit = {},
    homeIsTimeline: Boolean = false,
) {
    val languages = { navigate(AccountSectionKey(AccountSection.PUBLISHING.name, "READING")) }
    val list = ListDetailSceneStrategy.listPane(detailPlaceholder = { ThreadPlaceholder() })
    entry<HomeTimelineKey>(metadata = if (homeIsTimeline) list else emptyMap()) { key ->
        HomeRoute(
            onChooseServer = { navigate(ChooseServerKey) },
            onOpenTimeline = openDestination,
            onTag = { navigate(dev.mycroblog.feature.search.api.HashtagKey(it)) },
            onOpenThread = openDetail,
            onLanguages = languages,
            onCompose = navigate,
            onOpenMedia = navigate,
            onSignIn = signIn,
            onUp = navigateUp(key),
        )
    }
    entry<LocalTimelineKey>(metadata = list) { key ->
        PublicTimelineRoute(
            title = stringResource(R.string.local_timeline_title),
            viewModel = hiltViewModel<LocalTimelineViewModel>(),
            onUp = navigateUp(key),
            onOpenThread = openDetail,
            onLanguages = languages,
            onCompose = navigate,
            onOpenMedia = navigate,
        )
    }
    entry<FederatedTimelineKey>(metadata = list) { key ->
        PublicTimelineRoute(
            title = stringResource(R.string.federated_timeline_title),
            viewModel = hiltViewModel<FederatedTimelineViewModel>(),
            onUp = navigateUp(key),
            onOpenThread = openDetail,
            onLanguages = languages,
            onCompose = navigate,
            onOpenMedia = navigate,
        )
    }
    entry<ThreadKey>(metadata = ListDetailSceneStrategy.detailPane()) { key ->
        val back = navigateUp(key) ?: {}
        // Beside the list, the detail needs no Up button: the list is the way back.
        val besideList = LocalListDetailSceneScope.current != null
        ThreadRoute(
            onCompose = navigate,
            viewModel = hiltViewModel<ThreadViewModel, ThreadViewModel.Factory>(
                creationCallback = { factory -> factory.create(key) },
            ),
            onOpenVoice = { navigate(VoiceRoomKey(it)) },
            onOpenBoard = { navigate(EventBoardKey(it)) },
            onOpenProfile = { navigate(AccountProfileKey(it)) },
            onOpenPost = { postId -> navigate(ThreadKey(key.context, postId)) },
            onOpenMedia = { postId, index -> navigate(MediaViewerKey(key.context, postId, index)) },
            onBack = back,
            context = key.context,
            onReply = { id -> key.accountId?.let { navigate(ComposeKey(key.origin, it, id)) } },
            onEdit = { id -> key.accountId?.let { navigate(ComposeKey(key.origin, it, editPostId = id)) } },
            onQuote = { id, visibility ->
                key.accountId?.let {
                    navigate(ComposeKey(key.origin, it, quotedStatusId = id, quotedVisibility = visibility))
                }
            },
            onUp = navigateUp(key).takeUnless { besideList },
        )
    }
    entry<ComposeKey> { key ->
        PostEditor(key, onDrafts = {
            navigate(ServerDraftsKey(key.origin, key.accountId))
        }, onClose = navigateUp(key) ?: {})
    }
    entry<ServerDraftsKey> { key ->
        DraftList(ReaderContext(key.origin, key.accountId), navigateUp(key)) { id ->
            navigate(ComposeKey(key.origin, key.accountId, serverDraftId = id))
        }
    }
    entry<MediaViewerKey> { key ->
        MediaViewerRoute(
            viewModel = hiltViewModel<MediaViewerViewModel, MediaViewerViewModel.Factory>(
                creationCallback = { factory -> factory.create(key) },
            ),
            onClose = navigateUp(key) ?: {},
        )
    }
}

/** A compose screen can be a stack entry or the share activity in the sender's task. */
@Composable
fun PostEditor(key: ComposeKey, onDrafts: (() -> Unit)? = null, onClose: () -> Unit) {
    ComposeRoute(
        viewModel = hiltViewModel<ComposeViewModel, ComposeViewModel.Factory>(
            creationCallback = { factory -> factory.create(key) },
        ),
        onClose = onClose,
        onDrafts = onDrafts,
    )
}
