package dev.mycroblog.feature.voice.impl

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.designsystem.ConfirmDialog
import dev.mycroblog.core.designsystem.FailureSnackbar
import dev.mycroblog.core.designsystem.FailureState
import dev.mycroblog.core.designsystem.LoadOlderAtEnd
import dev.mycroblog.core.designsystem.LoadingState
import dev.mycroblog.core.designsystem.MenuAction
import dev.mycroblog.core.designsystem.NavigateUpButton
import dev.mycroblog.core.designsystem.OverflowMenu
import dev.mycroblog.core.designsystem.PersonRow
import dev.mycroblog.core.designsystem.ReadingList
import dev.mycroblog.core.designsystem.StateMessage
import dev.mycroblog.core.designsystem.pageFooter
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.social.PeopleSearch
import dev.mycroblog.feature.profile.api.AccountProfileKey

/** The people invited to a room, and the search that invites more. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VoiceInvitations(
    context: ReaderContext,
    model: VoiceInvitationsViewModel,
    up: (() -> Unit)?,
    navigate: (NavKey) -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.voice_invitations)) },
                navigationIcon = { if (up != null) NavigateUpButton(onClick = up) },
            )
        },
        snackbarHost = { FailureSnackbar(model.changes.failure) { model.changes.failure = null } },
    ) { padding ->
        PeopleSearch(
            context,
            onOpen = { navigate(AccountProfileKey(it.id)) },
            trailing = { person ->
                when {
                    person.id == context.accountId -> Unit

                    model.page?.entries?.any { it.account.id == person.id } == true ->
                        Text(stringResource(R.string.voice_invited))

                    else -> InviteButton(person.id !in model.changes.pending) { model.invite(person, it) }
                }
            },
            modifier = Modifier.padding(padding),
        ) { Invited(model, navigate) }
    }
}

@Composable
private fun InviteButton(enabled: Boolean, invite: (speaker: Boolean) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilledTonalButton({ open = true }, enabled = enabled) { Text(stringResource(R.string.voice_invite)) }
        DropdownMenu(open, { open = false }) {
            for (speaker in listOf(false, true)) {
                val label = if (speaker) R.string.voice_invite_speaker else R.string.voice_invite_listener
                DropdownMenuItem({ Text(stringResource(label)) }, {
                    open = false
                    invite(speaker)
                })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Invited(model: VoiceInvitationsViewModel, navigate: (NavKey) -> Unit) {
    val load = model.load
    val page = model.page
    val failure = load.failure
    val list = rememberLazyListState()
    var revoking by rememberSaveable { mutableStateOf<String?>(null) }
    page?.entries?.find { it.account.id == revoking }?.let { invitation ->
        ConfirmDialog(
            title = stringResource(R.string.voice_revoke_title, invitation.account.handle.orEmpty()),
            confirm = stringResource(R.string.voice_revoke_invitation),
            onConfirm = {
                revoking = null
                model.revoke(invitation.account.id)
            },
            onDismiss = { revoking = null },
            destructive = true,
        )
    }
    LoadOlderAtEnd(
        list,
        canLoad = page?.next != null && !load.loading && !load.loadingOlder && load.olderFailure == null,
        onLoadOlder = model::loadOlder,
    )
    PullToRefreshBox(load.refreshing, { model.refresh() }, Modifier.fillMaxSize()) {
        when {
            page == null && failure != null -> FailureState(failure, { model.refresh(pulled = false) })

            page == null -> LoadingState()

            page.entries.isEmpty() -> StateMessage(
                stringResource(R.string.voice_nobody_invited),
                icon = Icons.Outlined.PersonAdd,
                message = stringResource(R.string.voice_nobody_invited_hint),
            )

            else -> ReadingList(Modifier.fillMaxSize(), list) {
                items(page.entries, key = { it.account.id }) { invitation ->
                    val id = invitation.account.id
                    PersonRow(
                        invitation.account,
                        supporting = {
                            Text(
                                stringResource(
                                    if (invitation.speaker) R.string.voice_speaker else R.string.voice_listener,
                                ),
                            )
                        },
                        trailing = {
                            OverflowMenu(
                                listOf(
                                    MenuAction(
                                        stringResource(R.string.voice_revoke_invitation),
                                        enabled = id !in model.changes.pending,
                                        destructive = true,
                                    ) { revoking = id },
                                ),
                            )
                        },
                    ) { navigate(AccountProfileKey(id)) }
                }
                pageFooter(load.loadingOlder, load.olderFailure, model::loadOlder)
            }
        }
    }
}
