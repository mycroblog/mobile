package dev.mycroblog.feature.profile.impl

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.designsystem.AccountAccess
import dev.mycroblog.core.designsystem.LocalReaderActions
import dev.mycroblog.core.model.ActionKind
import dev.mycroblog.core.model.CommunityAction
import dev.mycroblog.core.model.ProfileScope
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ReportTarget
import dev.mycroblog.core.model.SocialAction
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.model.SocialProfile
import dev.mycroblog.core.model.SocialRelation
import dev.mycroblog.core.social.AccountRow
import dev.mycroblog.core.social.ReportButton
import dev.mycroblog.core.social.ShareLink
import dev.mycroblog.core.social.SocialError
import dev.mycroblog.core.social.SocialList
import dev.mycroblog.core.social.SocialViewModel
import dev.mycroblog.core.social.WithAccount
import dev.mycroblog.core.social.plain
import dev.mycroblog.feature.profile.api.AccountProfileKey
import dev.mycroblog.feature.profile.api.ConnectionsKey
import dev.mycroblog.feature.profile.api.ModerationKey
import dev.mycroblog.feature.profile.api.ProfileFeedKey
import dev.mycroblog.feature.profile.api.ProfileKey
import dev.mycroblog.feature.profile.api.ProfileToolsKey
import dev.mycroblog.feature.settings.api.AccountSettingsKey
import dev.mycroblog.feature.timeline.api.ComposeKey
import dev.mycroblog.feature.timeline.api.MediaViewerKey
import dev.mycroblog.feature.timeline.api.ThreadKey

fun EntryProviderScope<NavKey>.profileEntries(
    navigateUp: (NavKey) -> (() -> Unit)?,
    access: () -> AccountAccess,
    context: ReaderContext?,
    navigate: (NavKey) -> Unit,
) {
    communityEntries(navigateUp, access, context, navigate)
    entry<ModerationKey> { key ->
        val up = navigateUp(key)
        WithAccount(stringResource(R.string.moderation_history), context, access, up) { reader, _ ->
            ModerationScreen(reader, up, { navigate(ThreadKey(reader, it)) })
        }
    }
    entry<ProfileKey> { key -> Profile(context, context?.accountId, access, navigateUp(key), navigate) }
    entry<AccountProfileKey> { key -> Profile(context, key.accountId, access, navigateUp(key), navigate, key.tag) }
    entry<ConnectionsKey> { key ->
        val title = stringResource(if (key.followers) R.string.profile_followers else R.string.profile_following)
        val up = navigateUp(key)
        WithAccount(title, context, access, up) { reader, model ->
            val kind = if (key.followers) SocialKind.FOLLOWERS else SocialKind.FOLLOWING
            SocialList(title, reader, SocialFeed(kind, key.accountId), model, up, person = {
                navigate(AccountProfileKey(it))
            })
        }
    }
}

@Composable
private fun Profile(
    context: ReaderContext?,
    id: String?,
    access: () -> AccountAccess,
    up: (() -> Unit)?,
    navigate: (NavKey) -> Unit,
    tag: String? = null,
) {
    val title = stringResource(R.string.profile_title)
    WithAccount(title, context, access, up) { reader, model ->
        var scope by rememberSaveable(id, tag) {
            mutableStateOf(if (tag == null) ProfileScope.POSTS else ProfileScope.TAGGED)
        }
        val feed = SocialFeed(SocialKind.PROFILE, checkNotNull(id), scope, tag.takeIf { scope == ProfileScope.TAGGED })
        val own = reader.accountId == id
        val handle = LocalReaderActions.current?.account?.takeIf { own && it.context == reader }?.handle
        SocialList(
            handle ?: title,
            reader,
            feed,
            model,
            up,
            titleAction = {
                if (own) {
                    TextButton(onClick = {
                        navigate(AccountSettingsKey)
                    }, modifier = Modifier.padding(horizontal = 8.dp)) {
                        Text(stringResource(R.string.profile_account_settings))
                    }
                }
            },
            profile = { profile ->
                ProfileHeader(reader, profile, model, feed, navigate)
                FlowRow(Modifier.padding(horizontal = 16.dp)) {
                    for (option in ProfileScope.entries) {
                        val title = when (option) {
                            ProfileScope.POSTS -> stringResource(R.string.profile_posts)
                            ProfileScope.REPLIES -> stringResource(R.string.profile_replies)
                            ProfileScope.MEDIA -> stringResource(R.string.profile_media)
                            ProfileScope.LINKS -> stringResource(R.string.profile_links)
                            ProfileScope.ARTICLES -> stringResource(R.string.profile_articles)
                            ProfileScope.TAGGED -> if (tag != null) "#$tag" else continue
                        }
                        FilterChip(scope == option, { scope = option }, { Text(title) })
                    }
                }
            },
            open = { navigate(ThreadKey(reader, it)) },
            media = { post, index -> navigate(MediaViewerKey(reader, post, index)) },
        )
    }
}

@Composable
private fun ProfileHeader(
    context: ReaderContext,
    profile: SocialProfile,
    model: SocialViewModel,
    feed: SocialFeed,
    navigate: (NavKey) -> Unit,
) {
    val id = profile.account.id
    var editing by rememberSaveable { mutableStateOf(false) }
    var blocking by rememberSaveable { mutableStateOf(false) }
    var choosingMute by rememberSaveable(id) { mutableStateOf(false) }
    var unfollow by rememberSaveable(id) { mutableStateOf(false) }
    val remote = profile.account.handle.orEmpty().count { it == '@' } > 1
    if (remote) LaunchedEffect(context) { model.checkSearch(context) }
    val pending by remember(context) { model.pending(context) }.collectAsStateWithLifecycle(emptyList())
    val change = pending.firstOrNull { it.action.id == id && !it.failed }
    fun act(kind: ActionKind) = model.act(context, SocialAction(kind, id))
    ProfileBanner(profile.details.header)
    AccountRow(profile.account)
    profile.account.url?.let { ShareLink(it) }
    Column(Modifier.padding(horizontal = 16.dp)) {
        ProfileMetadata(profile, navigate)
        FlowRow {
            TextButton(onClick = {
                navigate(ProfileFeedKey(SocialKind.FEATURED_TAGS, id))
            }) { Text(stringResource(R.string.community_featured)) }
            TextButton(onClick = { navigate(ConnectionsKey(id, true)) }) {
                Text(listOfNotNull(profile.followers, stringResource(R.string.profile_followers)).joinToString(" "))
            }
            TextButton(onClick = { navigate(ConnectionsKey(id, false)) }) {
                Text(listOfNotNull(profile.following, stringResource(R.string.profile_following)).joinToString(" "))
            }
        }
        if (id == context.accountId) {
            FlowRow {
                Button(onClick = { editing = true }, enabled = profile.editor != null) {
                    Text(stringResource(R.string.profile_edit))
                }
                TextButton(onClick = { navigate(ProfileToolsKey) }) { Text(stringResource(R.string.community_tools)) }
            }
        } else {
            dev.mycroblog.core.social.MuteServerButton(context, profile.account)
            ReportButton(context, ReportTarget.Person(profile.account))
            profile.relation?.let { relation ->
                AccountActions(context, id, relation, model)
                if (relation.following) ProfileLists(context, id)
                if (remote && !model.options.remoteFollows && !relation.following) {
                    Text(stringResource(R.string.community_federation))
                }
                if (relation.followedBy) Text(stringResource(R.string.profile_follows_you))
                if (relation.requested) Text(stringResource(R.string.profile_request_sent))
                val following = when (change?.action?.kind) {
                    ActionKind.FOLLOW -> true
                    ActionKind.UNFOLLOW -> false
                    else -> relation.following || relation.requested
                }
                FlowRow {
                    if (!relation.blocking && !profile.details.unavailable && profile.details.movedId == null) {
                        Button(
                            onClick = {
                                when {
                                    !following -> act(ActionKind.FOLLOW)
                                    relation.requested -> act(ActionKind.UNFOLLOW)
                                    else -> unfollow = true
                                }
                            },
                            enabled = !model.writing && (following || !remote || model.options.remoteFollows),
                        ) {
                            val label = when {
                                !following && profile.details.locked -> R.string.profile_request
                                !following && relation.followedBy -> R.string.profile_follow_back
                                !following -> R.string.profile_follow
                                relation.requested -> R.string.profile_cancel_request
                                else -> R.string.profile_unfollow
                            }
                            Text(stringResource(label))
                        }
                        TextButton(
                            onClick = {
                                navigate(ComposeKey(context.origin, checkNotNull(context.accountId), directTo = id))
                            },
                        ) { Text(stringResource(R.string.profile_message)) }
                    }
                    TextButton(
                        enabled = !model.writing,
                        onClick = { if (relation.muting) act(ActionKind.UNMUTE) else choosingMute = true },
                    ) { Text(stringResource(if (relation.muting) R.string.profile_unmute else R.string.profile_mute)) }
                    TextButton(
                        enabled = !model.writing,
                        onClick = { if (relation.blocking) act(ActionKind.UNBLOCK) else blocking = true },
                    ) {
                        Text(
                            stringResource(if (relation.blocking) R.string.profile_unblock else R.string.profile_block),
                        )
                    }
                }
            }
        }
    }
    if (choosingMute) {
        dev.mycroblog.core.social.AccountMuteDialog(context, profile.account, model) { choosingMute = false }
    }
    if (unfollow) {
        AlertDialog(
            onDismissRequest = { unfollow = false },
            title = { Text(stringResource(R.string.community_stop, profile.account.handle.orEmpty())) },
            confirmButton = {
                TextButton(onClick = {
                    unfollow = false
                    act(ActionKind.UNFOLLOW)
                }) { Text(stringResource(R.string.profile_unfollow)) }
            },
            dismissButton = {
                TextButton(onClick = { unfollow = false }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
    if (blocking) {
        AlertDialog(
            onDismissRequest = { blocking = false },
            title = { Text(stringResource(R.string.profile_confirm, profile.account.handle.orEmpty())) },
            confirmButton = {
                TextButton(onClick = {
                    blocking = false
                    act(ActionKind.BLOCK)
                }) { Text(stringResource(R.string.profile_block)) }
            },
            dismissButton = {
                TextButton(onClick = { blocking = false }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
    if (editing && profile.editor != null) EditProfile(profile, context, model, feed) { editing = false }
}

@Composable
private fun AccountActions(reader: ReaderContext, id: String, relation: SocialRelation, model: SocialViewModel) {
    var edit by rememberSaveable { mutableStateOf(false) }
    var confirm by rememberSaveable { mutableStateOf(false) }
    fun submit(action: CommunityAction) = model.manage(reader, SocialFeed(SocialKind.PROFILE, id), action)
    if (relation.note.isNotEmpty()) Text(stringResource(R.string.community_note_saved, relation.note))
    FlowRow {
        TextButton(onClick = {
            edit = true
        }, enabled = !model.writing) { Text(stringResource(R.string.community_note)) }
        if (relation.following) {
            TextButton(onClick = {
                submit(CommunityAction.ShowBoosts(id, !relation.showBoosts))
            }, enabled = !model.writing) {
                Text(
                    stringResource(
                        if (relation.showBoosts) R.string.community_hide_boosts else R.string.community_show_boosts,
                    ),
                )
            }
        }
        if (!relation.blocking) {
            TextButton(onClick = {
                submit(CommunityAction.Subscribe(id, !relation.subscribed))
            }, enabled = !model.writing) {
                Text(
                    stringResource(
                        if (relation.subscribed) R.string.community_unsubscribe else R.string.community_subscribe,
                    ),
                )
            }
        }
        if (relation.followedBy) {
            TextButton(onClick = {
                confirm = true
            }, enabled = !model.writing) { Text(stringResource(R.string.community_remove_follower)) }
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = {
                confirm = false
            },
            title = { Text(stringResource(R.string.community_remove_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    submit(CommunityAction.RemoveFollower(id))
                }) { Text(stringResource(R.string.community_remove)) }
            },
            dismissButton = {
                TextButton(onClick = { confirm = false }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
    if (edit) {
        var text by rememberSaveable { mutableStateOf(relation.note) }
        AlertDialog(
            onDismissRequest = { edit = false },
            title = { Text(stringResource(R.string.community_note)) },
            text = {
                Column {
                    OutlinedTextField(text, { text = it }, minLines = 3)
                    if (relation.note.isNotEmpty()) {
                        TextButton(onClick = {
                            edit = false
                            submit(CommunityAction.Note(id, ""))
                        }) { Text(stringResource(R.string.community_delete)) }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        edit = false
                        submit(CommunityAction.Note(id, text))
                    },
                    enabled =
                        text.length <= 2000,
                ) { Text(stringResource(R.string.profile_save)) }
            },
            dismissButton = {
                TextButton(onClick = { edit = false }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
}
