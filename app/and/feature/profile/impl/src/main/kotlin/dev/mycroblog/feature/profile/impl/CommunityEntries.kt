package dev.mycroblog.feature.profile.impl

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.designsystem.AccountAccess
import dev.mycroblog.core.designsystem.NavigateUpButton
import dev.mycroblog.core.model.CommunityAction
import dev.mycroblog.core.model.CommunityDetails
import dev.mycroblog.core.model.CommunityItem
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.model.SocialPage
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.TimelineLoad
import dev.mycroblog.core.social.AccountRow
import dev.mycroblog.core.social.SocialError
import dev.mycroblog.core.social.SocialList
import dev.mycroblog.core.social.SocialPost
import dev.mycroblog.core.social.SocialViewModel
import dev.mycroblog.core.social.WithAccount
import dev.mycroblog.core.social.plain
import dev.mycroblog.feature.events.api.EventKey
import dev.mycroblog.feature.profile.api.AccountProfileKey
import dev.mycroblog.feature.profile.api.ProfileFeedKey
import dev.mycroblog.feature.profile.api.ProfileToolsKey
import dev.mycroblog.feature.search.api.HashtagKey
import dev.mycroblog.feature.timeline.api.MediaViewerKey
import dev.mycroblog.feature.timeline.api.ThreadKey
import dev.mycroblog.feature.voice.api.VoiceRoomKey
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private val tools = linkedMapOf(
    SocialKind.LISTS to R.string.community_lists,
    SocialKind.FOLLOWED_TAGS to R.string.community_tags,
    SocialKind.SUGGESTIONS to R.string.community_suggestions,
    SocialKind.FOLLOW_REQUESTS to R.string.community_follow_requests,
    SocialKind.NOTIFICATION_REQUESTS to R.string.community_notifications,
    SocialKind.INTERACTION_REQUESTS to R.string.community_interactions,
    SocialKind.ANNOUNCEMENTS to R.string.community_announcements,
    SocialKind.FILTERS to R.string.community_filters,
    SocialKind.BLOCKS to R.string.community_blocks,
    SocialKind.MUTES to R.string.community_mutes,
    SocialKind.REPORTS to R.string.community_reports,
)

internal fun EntryProviderScope<NavKey>.communityEntries(
    up: (NavKey) -> (() -> Unit)?,
    access: () -> AccountAccess,
    context: ReaderContext?,
    navigate: (NavKey) -> Unit,
) {
    entry<ProfileToolsKey> { key ->
        val title = stringResource(R.string.community_tools)
        WithAccount(title, context, access, up(key)) { reader, _ -> Menu(title, up(key), navigate, reader) }
    }
    entry<ProfileFeedKey> { key ->
        val label = when (key.kind) {
            SocialKind.FAVOURITES -> R.string.community_favourites
            SocialKind.REQUEST_ITEMS -> R.string.community_request_items
            SocialKind.LIST_ACCOUNTS -> R.string.community_members
            SocialKind.LIST_POSTS -> R.string.community_timeline
            SocialKind.FEATURED_TAGS -> R.string.community_featured
            else -> tools.getValue(key.kind)
        }
        val title = if (key.kind == SocialKind.ANNOUNCEMENTS && key.value == "history") {
            stringResource(R.string.community_history)
        } else {
            stringResource(label)
        }
        WithAccount(title, context, access, up(key)) { reader, model ->
            val feed = SocialFeed(key.kind, key.value)
            var decision by rememberSaveable { mutableStateOf(false) }
            LaunchedEffect(decision, model.writing) {
                if (decision && !model.writing) {
                    decision = false
                    if (model.writeFailure == null) up(key)?.invoke()
                }
            }
            val screen = Management(reader, model, feed, navigate) { decision = true }
            SocialList(
                title, reader, feed, model, up(key),
                header = { screen.Header() },
                open = { navigate(ThreadKey(reader, it)) },
                media = { id, index -> navigate(MediaViewerKey(reader, id, index)) },
                tool = { screen.Item(it) },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Menu(title: String, up: (() -> Unit)?, navigate: (NavKey) -> Unit, reader: ReaderContext) {
    val model = hiltViewModel<SocialViewModel>()
    LaunchedEffect(reader) { model.checkSearch(reader) }
    Scaffold(topBar = {
        TopAppBar(title = { Text(title) }, navigationIcon = {
            if (up !=
                null
            ) {
                NavigateUpButton(onClick = up)
            }
        })
    }) { padding ->
        Column(Modifier.padding(padding).verticalScroll(rememberScrollState())) {
            for ((kind, label) in tools) {
                if (kind == SocialKind.SUGGESTIONS && !model.options.suggestions) continue
                ListItem(
                    modifier = Modifier.clickable { navigate(ProfileFeedKey(kind)) },
                    content = { Text(stringResource(label)) },
                )
                HorizontalDivider()
            }
        }
    }
}

private class Management(
    val reader: ReaderContext,
    val model: SocialViewModel,
    val feed: SocialFeed,
    val navigate: (NavKey) -> Unit,
    val decided: () -> Unit,
) {
    private fun submit(action: CommunityAction) {
        if (feed.kind == SocialKind.REQUEST_ITEMS && action is CommunityAction.Decide) {
            model.manage(reader, SocialFeed(SocialKind.NOTIFICATION_REQUESTS), action)
            decided()
        } else {
            model.manage(reader, feed, action)
        }
    }

    @Composable
    private fun Option(label: Int, click: () -> Unit) {
        TextButton(enabled = !model.writing, onClick = click) { Text(stringResource(label)) }
    }

    @Composable
    fun Header() {
        var editing by rememberSaveable { mutableStateOf(false) }
        when (feed.kind) {
            SocialKind.ANNOUNCEMENTS -> if (feed.value.isBlank()) {
                Option(R.string.community_history) { navigate(ProfileFeedKey(feed.kind, "history")) }
            }

            SocialKind.LISTS -> {
                Option(R.string.community_new_list) { editing = true }
                if (editing) {
                    NameDialog("") { name ->
                        editing = false
                        if (name != null) submit(CommunityAction.NameList(null, name))
                    }
                }
            }

            SocialKind.LIST_POSTS -> Option(R.string.community_members) {
                navigate(ProfileFeedKey(SocialKind.LIST_ACCOUNTS, feed.value))
            }

            SocialKind.LIST_ACCOUNTS -> {
                Option(R.string.community_add) { editing = true }
                if (editing) {
                    SelectAccount(reader, model) { account ->
                        editing = false
                        if (account != null) submit(CommunityAction.Membership(feed.value, account, true))
                    }
                }
            }

            SocialKind.FOLLOWED_TAGS -> {
                var name by rememberSaveable { mutableStateOf("") }
                OutlinedTextField(
                    name,
                    { name = it },
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    singleLine = true,
                    label = { Text(stringResource(R.string.community_tag)) },
                    trailingIcon = {
                        val value = name.trim().removePrefix("#")
                        TextButton(enabled = !model.writing && value.isNotBlank(), onClick = {
                            submit(CommunityAction.Hashtag(value, true))
                        }) { Text(stringResource(R.string.community_follow)) }
                    },
                )
            }

            SocialKind.FILTERS -> {
                Option(R.string.community_add_filter) { editing = true }
                if (editing) {
                    FilterEditor(null) { filter ->
                        editing = false
                        if (filter != null) submit(CommunityAction.SaveFilter(null, filter))
                    }
                }
            }

            else -> Unit
        }
    }

    @Composable
    fun Item(item: CommunityItem) {
        val id = item.id
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            item.account?.let { account -> AccountRow(account) { navigate(AccountProfileKey(account.id)) } }
            when (val info = item.details) {
                CommunityDetails.Member -> when (feed.kind) {
                    SocialKind.FOLLOW_REQUESTS -> Decide(id)

                    SocialKind.BLOCKS -> Option(R.string.profile_unblock) { submit(CommunityAction.Restore(id)) }

                    SocialKind.LIST_ACCOUNTS -> Option(R.string.community_remove) {
                        submit(CommunityAction.Membership(feed.value, id, false))
                    }

                    else -> Unit
                }

                is CommunityDetails.Mute -> {
                    if (info.notifications) Text(stringResource(R.string.community_silenced))
                    info.until?.let { Text(stringResource(R.string.community_until, date(it))) }
                    Option(R.string.profile_unmute) { submit(CommunityAction.Restore(id)) }
                }

                is CommunityDetails.NamedList -> ListEntry(id, info)

                is CommunityDetails.Hashtag -> {
                    info.count?.let { Text(stringResource(R.string.profile_tag_count, it)) }
                    info.lastAt?.let { Text(stringResource(R.string.profile_last_used, date(it))) }
                    FlowRow {
                        TextButton(onClick = {
                            if (feed.kind == SocialKind.FEATURED_TAGS) {
                                navigate(AccountProfileKey(feed.value, info.name))
                            } else {
                                navigate(HashtagKey(info.name))
                            }
                        }) { Text("#${info.name}") }
                        if (feed.kind == SocialKind.FEATURED_TAGS) {
                            TextButton(onClick = { navigate(HashtagKey(info.name)) }) {
                                Text(stringResource(R.string.profile_tag_all, info.name))
                            }
                        }
                        if (feed.kind ==
                            SocialKind.FOLLOWED_TAGS
                        ) {
                            Option(R.string.community_unfollow) {
                                submit(CommunityAction.Hashtag(info.name, false))
                            }
                        }
                    }
                }

                is CommunityDetails.Filter -> FilterEntry(id, info)

                is CommunityDetails.Announcement -> {
                    Text(info.title, style = MaterialTheme.typography.titleMedium)
                    Text(date(info.published))
                    Text(info.body.joinToString("\n") { it.runs.plain() })
                    if (feed.value.isEmpty() || feed.value == "history") {
                        Option(R.string.community_announcement_detail) { navigate(ProfileFeedKey(feed.kind, id)) }
                    } else {
                        info.revisedAt?.takeIf { it > info.published }?.let {
                            Text(stringResource(R.string.community_revised, date(it)))
                        }
                        info.endsAt?.let { Text(stringResource(R.string.community_end, date(it))) }
                    }
                    when {
                        info.ended -> Text(stringResource(R.string.community_ended))
                        info.read -> Text(stringResource(R.string.community_seen))
                        else -> Option(R.string.community_read) { submit(CommunityAction.Read(id)) }
                    }
                }

                is CommunityDetails.RequestSummary -> Text(
                    stringResource(R.string.community_request_total, info.accounts, info.notifications),
                )

                is CommunityDetails.PendingNotification -> {
                    Text(info.type.replace('_', ' ') + " · " + date(info.time))
                    Post(item)
                    info.event?.let { event -> Option(R.string.community_open_event) { navigate(EventKey(event)) } }
                    info.room?.let { room -> Option(R.string.community_open_room) { navigate(VoiceRoomKey(room)) } }
                }

                is CommunityDetails.NotificationRequest -> {
                    if (feed.kind == SocialKind.NOTIFICATION_REQUESTS) {
                        Option(R.string.community_request_items) {
                            navigate(ProfileFeedKey(SocialKind.REQUEST_ITEMS, id))
                        }
                    }
                    Text(stringResource(R.string.community_count, info.count))
                    info.latest?.let { Text(it.replace('_', ' ')) }
                    Post(item)
                    Decide(id)
                }

                is CommunityDetails.Interaction -> {
                    Text(
                        stringResource(
                            when (info.kind) {
                                "reply" -> R.string.community_reply
                                "announce" -> R.string.community_boost
                                else -> R.string.community_quote
                            },
                        ),
                    )
                    Post(item)
                    Option(R.string.community_original) { navigate(ThreadKey(reader, info.original)) }
                    Decide(id)
                }

                is CommunityDetails.Report -> {
                    val state =
                        stringResource(if (info.resolved) R.string.community_resolved else R.string.community_open)
                    Text(state + " · " + date(info.filed), style = MaterialTheme.typography.titleMedium)
                    Text(info.category)
                    if (info.forwarded) Text(stringResource(R.string.community_forwarded))
                    if (info.comment.isNotEmpty()) Text(info.comment)
                    info.posts.forEachIndexed { index, post ->
                        TextButton(onClick = { navigate(ThreadKey(reader, post)) }) {
                            Text(
                                stringResource(
                                    R.string.community_post,
                                    index + 1,
                                ),
                            )
                        }
                    }
                    info.room?.let { room -> Option(R.string.community_room) { navigate(VoiceRoomKey(room)) } }
                    info.event?.let { event -> Option(R.string.community_event) { navigate(EventKey(event)) } }
                }
            }
        }
        HorizontalDivider()
    }

    @Composable
    private fun Post(item: CommunityItem) {
        item.post?.let { post ->
            SocialPost(post, {
                navigate(ThreadKey(reader, it))
            }, { id, index -> navigate(MediaViewerKey(reader, id, index)) }, showDivider = false)
        }
    }

    @Composable
    private fun Decide(id: String) {
        FlowRow {
            Option(R.string.community_accept) { submit(CommunityAction.Decide(id, true)) }
            Option(
                if (feed.kind in listOf(SocialKind.NOTIFICATION_REQUESTS, SocialKind.REQUEST_ITEMS)) {
                    R.string.community_dismiss
                } else {
                    R.string.community_reject
                },
            ) {
                submit(CommunityAction.Decide(id, false))
            }
        }
    }

    @Composable
    private fun ListEntry(id: String, info: CommunityDetails.NamedList) {
        var editing by rememberSaveable { mutableStateOf(false) }
        Text(info.name, style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.community_members_count, info.count))
        FlowRow {
            Option(R.string.community_timeline) { navigate(ProfileFeedKey(SocialKind.LIST_POSTS, id)) }
            Option(R.string.community_members) { navigate(ProfileFeedKey(SocialKind.LIST_ACCOUNTS, id)) }
            Option(R.string.community_rename) { editing = true }
            Delete(info.name) { submit(CommunityAction.DeleteList(id)) }
        }
        if (editing) {
            NameDialog(info.name) { name ->
                editing = false
                if (name != null) submit(CommunityAction.NameList(id, name))
            }
        }
    }

    @Composable
    private fun FilterEntry(id: String, info: CommunityDetails.Filter) {
        var editing by rememberSaveable { mutableStateOf(false) }
        Text(info.title, style = MaterialTheme.typography.titleMedium)
        Text(stringResource(if (info.hide) R.string.community_hide else R.string.community_warn))
        Text(info.words.joinToString { it.text })
        if (info.expired) {
            Text(stringResource(R.string.community_expired))
        } else {
            info.expires?.let { Text(stringResource(R.string.community_until, date(it))) }
        }
        FlowRow {
            Option(R.string.community_edit) { editing = true }
            Delete(info.title) { submit(CommunityAction.DeleteFilter(id)) }
        }
        if (editing) {
            FilterEditor(info) { filter ->
                editing = false
                if (filter != null) submit(CommunityAction.SaveFilter(id, filter))
            }
        }
    }

    @Composable
    private fun Delete(name: String, confirm: () -> Unit) {
        var open by rememberSaveable { mutableStateOf(false) }
        Option(R.string.community_delete) { open = true }
        if (open) {
            AlertDialog(
                onDismissRequest = { open = false },
                title = { Text(stringResource(R.string.community_confirm, name)) },
                confirmButton = {
                    Option(R.string.community_delete) {
                        open = false
                        confirm()
                    }
                },
                dismissButton = { Option(android.R.string.cancel) { open = false } },
            )
        }
    }
}

@Composable
private fun date(timestamp: Long): String = Instant.ofEpochMilli(timestamp)
    .atZone(dev.mycroblog.core.designsystem.LocalTimeZone.current.toZoneId())
    .format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT))

@Composable
internal fun NameDialog(initial: String, close: (String?) -> Unit) {
    var value by rememberSaveable { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = { close(null) },
        title = { Text(stringResource(R.string.community_name)) },
        text = { OutlinedTextField(value, { value = it }, singleLine = true) },
        confirmButton = {
            TextButton(enabled = value.isNotBlank() && value.trim().length <= 50, onClick = { close(value.trim()) }) {
                Text(stringResource(R.string.profile_save))
            }
        },
        dismissButton = { TextButton(onClick = { close(null) }) { Text(stringResource(android.R.string.cancel)) } },
    )
}

@Composable
private fun SelectAccount(reader: ReaderContext, model: SocialViewModel, close: (String?) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var search by rememberSaveable { mutableStateOf("") }
    val lookup = SocialFeed(SocialKind.ACCOUNTS, search)
    val results by remember(lookup) { model.observe(reader, lookup) }.collectAsStateWithLifecycle(SocialPage())
    var failure by remember { mutableStateOf<TimelineFailure?>(null) }
    LaunchedEffect(lookup) {
        if (search.isNotEmpty()) failure = (model.search(reader, lookup) as? TimelineLoad.Failed)?.failure
    }
    AlertDialog(
        onDismissRequest = { close(null) },
        title = { Text(stringResource(R.string.community_add)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(query, {
                    query = it
                }, singleLine = true, label = { Text(stringResource(R.string.community_account)) })
                TextButton(enabled = query.isNotBlank(), onClick = {
                    search = query.trim()
                }) { Text(stringResource(R.string.community_search)) }
                SocialError(failure)
                if (results.loaded && results.accounts.isEmpty()) Text(stringResource(R.string.community_none))
                for (account in results.accounts) AccountRow(account) { close(account.id) }
            }
        },
        confirmButton = { TextButton(onClick = { close(null) }) { Text(stringResource(android.R.string.cancel)) } },
    )
}
