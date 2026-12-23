package dev.mycroblog.feature.profile.impl

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Campaign
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.FilterAlt
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.GroupAdd
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.Tag
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.designsystem.AccountAccess
import dev.mycroblog.core.designsystem.NavigateUpButton
import dev.mycroblog.core.designsystem.SectionHeader
import dev.mycroblog.core.designsystem.besideReading
import dev.mycroblog.core.designsystem.readingColumn
import dev.mycroblog.core.model.CommunityAction
import dev.mycroblog.core.model.CommunityDetails
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.social.EmptyFeed
import dev.mycroblog.core.social.FeedRows
import dev.mycroblog.core.social.SocialList
import dev.mycroblog.core.social.SocialViewModel
import dev.mycroblog.core.social.WithAccount
import dev.mycroblog.feature.profile.api.AccountProfileKey
import dev.mycroblog.feature.profile.api.ProfileFeedKey
import dev.mycroblog.feature.profile.api.ProfileToolsKey
import dev.mycroblog.feature.timeline.api.MediaViewerKey
import dev.mycroblog.feature.timeline.api.ThreadKey

/** An account tool: its name, its icon, and what its list says when it is empty. */
private class Tool(val label: Int, val icon: ImageVector, val empty: Int)

private val tools = mapOf(
    SocialKind.LISTS to
        Tool(R.string.community_lists, Icons.AutoMirrored.Outlined.List, R.string.community_no_lists),
    SocialKind.FOLLOWED_TAGS to Tool(R.string.community_tags, Icons.Outlined.Tag, R.string.community_no_tags),
    SocialKind.SUGGESTIONS to
        Tool(R.string.community_suggestions, Icons.Outlined.GroupAdd, R.string.community_no_suggestions),
    SocialKind.FOLLOW_REQUESTS to
        Tool(R.string.community_follow_requests, Icons.Outlined.PersonAdd, R.string.community_no_requests),
    SocialKind.NOTIFICATION_REQUESTS to
        Tool(R.string.community_notifications, Icons.Outlined.Inbox, R.string.community_no_held),
    SocialKind.INTERACTION_REQUESTS to
        Tool(R.string.community_interactions, Icons.Outlined.TaskAlt, R.string.community_no_requests),
    SocialKind.ANNOUNCEMENTS to
        Tool(R.string.community_announcements, Icons.Outlined.Campaign, R.string.community_no_announcements),
    SocialKind.FILTERS to Tool(R.string.community_filters, Icons.Outlined.FilterAlt, R.string.community_no_filters),
    SocialKind.BLOCKS to Tool(R.string.community_blocks, Icons.Outlined.Block, R.string.community_no_blocks),
    SocialKind.MUTES to
        Tool(R.string.community_mutes, Icons.AutoMirrored.Outlined.VolumeOff, R.string.community_no_mutes),
    SocialKind.REPORTS to Tool(R.string.community_reports, Icons.Outlined.Flag, R.string.community_no_reports),
    SocialKind.FAVOURITES to
        Tool(R.string.community_favourites, Icons.Outlined.StarBorder, R.string.community_no_favourites),
    SocialKind.REQUEST_ITEMS to
        Tool(R.string.community_request_items, Icons.Outlined.Inbox, R.string.community_no_held),
    SocialKind.LIST_ACCOUNTS to Tool(R.string.community_members, Icons.Outlined.Group, R.string.community_no_members),
    SocialKind.LIST_POSTS to
        Tool(R.string.community_timeline, Icons.AutoMirrored.Outlined.List, R.string.community_no_list_posts),
    SocialKind.FEATURED_TAGS to Tool(R.string.community_featured, Icons.Outlined.Tag, R.string.community_no_featured),
)

private val menu = listOf(
    R.string.community_group_follow to
        listOf(SocialKind.LISTS, SocialKind.FOLLOWED_TAGS, SocialKind.SUGGESTIONS),
    R.string.community_group_inbox to listOf(
        SocialKind.FOLLOW_REQUESTS,
        SocialKind.NOTIFICATION_REQUESTS,
        SocialKind.INTERACTION_REQUESTS,
        SocialKind.ANNOUNCEMENTS,
    ),
    R.string.community_group_safety to
        listOf(SocialKind.FILTERS, SocialKind.BLOCKS, SocialKind.MUTES, SocialKind.REPORTS),
)

internal fun EntryProviderScope<NavKey>.communityEntries(
    up: (NavKey) -> (() -> Unit)?,
    access: () -> AccountAccess,
    context: ReaderContext?,
    navigate: (NavKey) -> Unit,
) {
    entry<ProfileToolsKey> { key ->
        val title = stringResource(R.string.community_tools)
        WithAccount(title, context, access, up(key)) { reader, model ->
            ToolMenu(title, up(key), reader, model) { navigate(ProfileFeedKey(it)) }
        }
    }
    entry<ProfileFeedKey> { key ->
        val history = key.kind == SocialKind.ANNOUNCEMENTS && key.value == HISTORY
        val label = if (history) R.string.community_history else tools.getValue(key.kind).label
        WithAccount(stringResource(label), context, access, up(key)) { reader, model ->
            CommunityFeed(stringResource(label), SocialFeed(key.kind, key.value), reader, model, up(key), navigate)
        }
    }
}

/** The value of the feed of all announcements; the feed without one has only the current ones. */
internal const val HISTORY = "history"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ToolMenu(
    title: String,
    up: (() -> Unit)?,
    reader: ReaderContext,
    model: SocialViewModel,
    open: (SocialKind) -> Unit,
) {
    LaunchedEffect(reader) { model.checkSearch(reader) }
    Scaffold(
        topBar = {
            TopAppBar(title = { Text(title) }, navigationIcon = { if (up != null) NavigateUpButton(onClick = up) })
        },
    ) { padding ->
        Column(Modifier.padding(padding).verticalScroll(rememberScrollState()).readingColumn()) {
            for ((group, kinds) in menu) {
                SectionHeader(stringResource(group))
                for (kind in kinds) {
                    if (kind == SocialKind.SUGGESTIONS && model.options?.suggestions != true) continue
                    val tool = tools.getValue(kind)
                    ListItem(
                        modifier = Modifier.clickable { open(kind) },
                        leadingContent = { Icon(tool.icon, null) },
                        content = { Text(stringResource(tool.label)) },
                        trailingContent = { Icon(Icons.Outlined.ChevronRight, null) },
                    )
                }
            }
        }
    }
}

@Composable
private fun CommunityFeed(
    label: String,
    feed: SocialFeed,
    reader: ReaderContext,
    model: SocialViewModel,
    up: (() -> Unit)?,
    navigate: (NavKey) -> Unit,
) {
    var creating by rememberSaveable { mutableStateOf(false) }
    var decided by rememberSaveable { mutableStateOf(false) }
    val deciding = model.sending(reader, feed.value)
    LaunchedEffect(decided, deciding) {
        if (decided && !deciding) {
            decided = false
            if (model.failure(reader, feed.value) == null) up?.invoke()
        }
    }
    val submit = { action: CommunityAction ->
        if (feed.kind == SocialKind.REQUEST_ITEMS && action is CommunityAction.Decide) {
            // The held notifications of an account end with its request.
            model.manage(reader, SocialFeed(SocialKind.NOTIFICATION_REQUESTS), action)
            decided = true
        } else {
            model.manage(reader, feed, action)
        }
    }
    CommunityDialogs(feed, reader, model, submit)
    val tool = tools.getValue(feed.kind)
    val create = when (feed.kind) {
        SocialKind.LISTS -> R.string.community_new_list
        SocialKind.FILTERS -> R.string.community_add_filter
        SocialKind.LIST_ACCOUNTS -> R.string.community_add
        else -> null
    }
    SocialList(
        title = listName(reader, feed, model) ?: label,
        context = reader,
        feed = feed,
        model = model,
        up = up,
        empty = EmptyFeed(
            stringResource(tool.empty),
            tool.icon,
            action = create?.let { stringResource(it) },
            onAction = { creating = true },
        ),
        rows = FeedRows(
            open = { navigate(ThreadKey(reader, it)) },
            media = { id, index -> navigate(MediaViewerKey(reader, id, index)) },
            person = { navigate(AccountProfileKey(it)) },
            tool = { CommunityRow(it, feed, reader, model, navigate, submit) },
        ),
        actions = {
            when (feed.kind) {
                SocialKind.LIST_POSTS -> IconButton(
                    onClick = { navigate(ProfileFeedKey(SocialKind.LIST_ACCOUNTS, feed.value)) },
                ) { Icon(Icons.Outlined.Group, stringResource(R.string.community_members)) }

                SocialKind.ANNOUNCEMENTS -> if (feed.value.isEmpty()) {
                    IconButton(onClick = { navigate(ProfileFeedKey(feed.kind, HISTORY)) }) {
                        Icon(Icons.Outlined.History, stringResource(R.string.community_history))
                    }
                }

                else -> Unit
            }
        },
        below = { if (feed.kind == SocialKind.FOLLOWED_TAGS) FollowHashtag(reader, feed, model) },
        floatingActionButton = create?.let {
            {
                ExtendedFloatingActionButton(
                    modifier = Modifier.besideReading(),
                    text = { Text(stringResource(it)) },
                    icon = { Icon(Icons.Filled.Add, null) },
                    onClick = { creating = true },
                )
            }
        },
    )
    if (!creating) return
    val close = { creating = false }
    when (feed.kind) {
        SocialKind.LISTS -> NameDialog("", model, close) { name, form ->
            model.manage(reader, feed, CommunityAction.NameList(null, name), form)
        }

        SocialKind.FILTERS -> FilterEditor(null, model, close) { filter, form ->
            model.manage(reader, feed, CommunityAction.SaveFilter(null, filter), form)
        }

        SocialKind.LIST_ACCOUNTS -> MemberPicker(reader, feed, model, close)

        else -> Unit
    }
}

/** The name of the list whose posts are shown, once the lists are known. */
@Composable
private fun listName(reader: ReaderContext, feed: SocialFeed, model: SocialViewModel): String? {
    if (feed.kind != SocialKind.LIST_POSTS) return null
    val lists by remember(reader) { model.observe(reader, SocialFeed(SocialKind.LISTS)) }
        .collectAsStateWithLifecycle()
    return (lists?.tools?.find { it.id == feed.value }?.details as? CommunityDetails.NamedList)?.name
}

@Composable
private fun FollowHashtag(reader: ReaderContext, feed: SocialFeed, model: SocialViewModel) {
    var entered by rememberSaveable { mutableStateOf("") }
    val name = entered.trim().removePrefix("#")
    val form = rememberForm(model, "hashtag") { entered = "" }
    fun follow() {
        if (name.isNotEmpty() && !form.sending) {
            model.manage(reader, feed, CommunityAction.Hashtag(name, true), form.name)
        }
    }
    val failure = form.failure
    OutlinedTextField(
        entered,
        { entered = it },
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        enabled = !form.sending,
        singleLine = true,
        label = { Text(stringResource(R.string.community_tag)) },
        prefix = { Text("#") },
        isError = failure != null,
        supportingText = if (failure == null) null else ({ ErrorText(failure) }),
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = { follow() }),
        trailingIcon = {
            TextButton(onClick = ::follow, enabled = name.isNotEmpty() && !form.sending) {
                Text(stringResource(R.string.community_follow))
            }
        },
    )
}
