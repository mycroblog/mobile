package dev.mycroblog.feature.profile.impl

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FilterAlt
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.PersonRemove
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.designsystem.Avatar
import dev.mycroblog.core.designsystem.ConfirmDialog
import dev.mycroblog.core.designsystem.HandleText
import dev.mycroblog.core.designsystem.MenuAction
import dev.mycroblog.core.designsystem.OverflowMenu
import dev.mycroblog.core.designsystem.PersonRow
import dev.mycroblog.core.designsystem.RowDialog
import dev.mycroblog.core.designsystem.RowDialogs
import dev.mycroblog.core.designsystem.post.BlocksText
import dev.mycroblog.core.designsystem.post.RunsText
import dev.mycroblog.core.designsystem.readerDate
import dev.mycroblog.core.designsystem.rowDialogKind
import dev.mycroblog.core.designsystem.rowDialogs
import dev.mycroblog.core.model.CommunityAction
import dev.mycroblog.core.model.CommunityDetails
import dev.mycroblog.core.model.CommunityItem
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.social.HashtagRow
import dev.mycroblog.core.social.SocialPost
import dev.mycroblog.core.social.SocialViewModel
import dev.mycroblog.core.social.noticeText
import dev.mycroblog.core.social.reportCategory
import dev.mycroblog.feature.events.api.EventKey
import dev.mycroblog.feature.profile.api.AccountProfileKey
import dev.mycroblog.feature.profile.api.ProfileFeedKey
import dev.mycroblog.feature.search.api.HashtagKey
import dev.mycroblog.feature.timeline.api.MediaViewerKey
import dev.mycroblog.feature.timeline.api.ThreadKey
import dev.mycroblog.feature.voice.api.VoiceRoomKey
import kotlinx.serialization.Serializable

/** An entry as it was when its editor or question was opened. */
@Serializable
private data class Entry(val id: String, val details: CommunityDetails)

private val EditEntry = rowDialogKind<Entry>("edit")
private val DeleteEntry = rowDialogKind<Entry>("delete")
private val DeclineRequest = rowDialogKind<String>("decline")

/** What the entries of [feed] open. */
@Composable
internal fun CommunityDialogs(
    feed: SocialFeed,
    reader: ReaderContext,
    model: SocialViewModel,
    submit: (CommunityAction) -> Unit,
) {
    RowDialog(EditEntry) { entry, close ->
        when (val info = entry.details) {
            is CommunityDetails.NamedList -> NameDialog(info.name, model, close) { name, form ->
                model.manage(reader, feed, CommunityAction.NameList(entry.id, name), form)
            }

            is CommunityDetails.Filter -> FilterEditor(info, model, close) { filter, form ->
                model.manage(reader, feed, CommunityAction.SaveFilter(entry.id, filter), form)
            }

            else -> Unit
        }
    }
    RowDialog(DeleteEntry) { entry, close ->
        val info = entry.details
        ConfirmDialog(
            title = stringResource(
                R.string.community_confirm,
                (info as? CommunityDetails.NamedList)?.name ?: (info as? CommunityDetails.Filter)?.title.orEmpty(),
            ),
            confirm = stringResource(R.string.community_delete),
            destructive = true,
            onConfirm = {
                close()
                submit(
                    if (info is CommunityDetails.Filter) {
                        CommunityAction.DeleteFilter(entry.id)
                    } else {
                        CommunityAction.DeleteList(entry.id)
                    },
                )
            },
            onDismiss = close,
        )
    }
    RowDialog(DeclineRequest) { id, close ->
        val held = feed.holdsNotifications
        ConfirmDialog(
            title = stringResource(
                if (held) R.string.community_dismiss_question else R.string.community_reject_question,
            ),
            confirm = stringResource(if (held) R.string.community_dismiss else R.string.community_reject),
            destructive = true,
            onConfirm = {
                close()
                submit(CommunityAction.Decide(id, false))
            },
            onDismiss = close,
        )
    }
}

private val SocialFeed.holdsNotifications
    get() = kind == SocialKind.NOTIFICATION_REQUESTS || kind == SocialKind.REQUEST_ITEMS

/** One entry of an account tool, with the actions of its kind. */
@Composable
internal fun CommunityRow(
    item: CommunityItem,
    feed: SocialFeed,
    reader: ReaderContext,
    model: SocialViewModel,
    navigate: (NavKey) -> Unit,
    submit: (CommunityAction) -> Unit,
) {
    val row = Rows(item, feed, reader, model, rowDialogs(), navigate, submit)
    when (val info = item.details) {
        CommunityDetails.Member -> row.Member()
        is CommunityDetails.Mute -> row.Mute(info)
        is CommunityDetails.NamedList -> row.NamedList(info)
        is CommunityDetails.Hashtag -> row.Hashtag(info)
        is CommunityDetails.Filter -> row.Filter(info)
        is CommunityDetails.Announcement -> row.Announcement(info)
        is CommunityDetails.RequestSummary -> row.Summary(info)
        is CommunityDetails.NotificationRequest -> row.NotificationRequest(info)
        is CommunityDetails.PendingNotification -> row.PendingNotification(info)
        is CommunityDetails.Interaction -> row.Interaction(info)
        is CommunityDetails.Report -> row.Report(info)
    }
}

private class Rows(
    private val item: CommunityItem,
    private val feed: SocialFeed,
    private val reader: ReaderContext,
    private val model: SocialViewModel,
    private val dialogs: RowDialogs,
    private val navigate: (NavKey) -> Unit,
    private val submit: (CommunityAction) -> Unit,
) {
    private val id = item.id
    private val enabled = !model.sending(reader, id)

    @Composable
    private fun Person(
        supporting: (@Composable () -> Unit)? = null,
        trailing: (@Composable () -> Unit)? = null,
        open: ((String) -> Unit)? = { navigate(AccountProfileKey(it)) },
    ) {
        val account = item.account ?: return
        PersonRow(account, supporting = supporting, trailing = trailing, onClick = open?.let { { it(account.id) } })
    }

    @Composable
    fun Member() = when (feed.kind) {
        SocialKind.FOLLOW_REQUESTS -> Column {
            Person()
            Decide()
        }

        SocialKind.BLOCKS -> Person(trailing = { Restore(R.string.profile_unblock) })

        SocialKind.LIST_ACCOUNTS -> Person(
            trailing = {
                IconButton(
                    onClick = { submit(CommunityAction.Membership(feed.value, id, false)) },
                    enabled = !model.sending(reader, feed.value to id),
                ) { Icon(Icons.Outlined.PersonRemove, stringResource(R.string.community_remove_member)) }
            },
        )

        else -> Person()
    }

    @Composable
    fun Mute(info: CommunityDetails.Mute) = Person(
        supporting = {
            Column {
                item.account?.handle?.let { HandleText(it) }
                info.until?.let { Text(stringResource(R.string.community_until, readerDate(it))) }
                if (info.notifications) Text(stringResource(R.string.community_silenced))
            }
        },
        trailing = { Restore(R.string.profile_unmute) },
    )

    @Composable
    private fun Restore(label: Int) {
        OutlinedButton(onClick = { submit(CommunityAction.Restore(id)) }, enabled = enabled) {
            Text(stringResource(label))
        }
    }

    @Composable
    fun NamedList(info: CommunityDetails.NamedList) {
        ListItem(
            modifier = Modifier.clickable { navigate(ProfileFeedKey(SocialKind.LIST_POSTS, id)) },
            leadingContent = { Icon(Icons.AutoMirrored.Outlined.List, null) },
            content = { Text(info.name) },
            supportingContent = {
                Text(pluralStringResource(R.plurals.community_member_count, info.count, info.count))
            },
            trailingContent = {
                OverflowMenu(
                    listOf(
                        MenuAction(stringResource(R.string.community_members), Icons.Outlined.Group) {
                            navigate(ProfileFeedKey(SocialKind.LIST_ACCOUNTS, id))
                        },
                        MenuAction(stringResource(R.string.community_rename), Icons.Outlined.Edit, onClick = {
                            edit(info)
                        }),
                    ),
                    listOf(deleteAction(info)),
                )
            },
        )
    }

    @Composable
    fun Filter(info: CommunityDetails.Filter) {
        ListItem(
            modifier = Modifier.clickable { edit(info) },
            leadingContent = { Icon(Icons.Outlined.FilterAlt, null) },
            content = { Text(info.title) },
            supportingContent = {
                Column {
                    Text(info.words.joinToString { it.text }, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(stringResource(if (info.hide) R.string.community_hide else R.string.community_warn))
                    if (info.expired) {
                        Text(stringResource(R.string.community_expired), color = MaterialTheme.colorScheme.error)
                    } else {
                        info.expires?.let { Text(stringResource(R.string.community_until, readerDate(it))) }
                    }
                }
            },
            trailingContent = {
                OverflowMenu(
                    listOf(
                        MenuAction(stringResource(R.string.community_edit), Icons.Outlined.Edit, onClick = {
                            edit(info)
                        }),
                    ),
                    listOf(deleteAction(info)),
                )
            },
        )
    }

    @Composable
    private fun deleteAction(info: CommunityDetails) = MenuAction(
        stringResource(R.string.community_delete),
        Icons.Outlined.Delete,
        enabled,
        destructive = true,
    ) { dialogs.open(DeleteEntry, Entry(id, info)) }

    private fun edit(info: CommunityDetails) = dialogs.open(EditEntry, Entry(id, info))

    @Composable
    fun Hashtag(info: CommunityDetails.Hashtag) {
        val featured = feed.kind == SocialKind.FEATURED_TAGS
        HashtagRow(
            info.name,
            info.count,
            more = info.lastAt?.let { stringResource(R.string.profile_last_used, readerDate(it)) },
            trailing = when {
                featured -> {
                    {
                        IconButton(onClick = { navigate(HashtagKey(info.name)) }) {
                            Icon(Icons.Outlined.Public, stringResource(R.string.profile_tag_all, info.name))
                        }
                    }
                }

                feed.kind == SocialKind.FOLLOWED_TAGS -> {
                    {
                        OutlinedButton(
                            onClick = { submit(CommunityAction.Hashtag(info.name, false)) },
                            enabled = !model.sending(reader, "#${info.name}"),
                        ) { Text(stringResource(R.string.profile_unfollow)) }
                    }
                }

                else -> null
            },
        ) { navigate(if (featured) AccountProfileKey(feed.value, info.name) else HashtagKey(info.name)) }
    }

    @Composable
    fun Announcement(info: CommunityDetails.Announcement) {
        val listed = feed.value.isEmpty() || feed.value == HISTORY
        val open = { navigate(ProfileFeedKey(feed.kind, id)) }
        val modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
        val content: @Composable ColumnScope.() -> Unit = {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(info.title, style = MaterialTheme.typography.titleMedium)
                val revised = info.revisedAt?.takeIf { it > info.published }
                Secondary(
                    listOfNotNull(
                        readerDate(info.published),
                        revised?.let { stringResource(R.string.community_revised, readerDate(it)) },
                        stringResource(R.string.community_ended).takeIf { info.ended },
                    ).joinToString(" · "),
                )
                BlocksText(info.body, emptyList())
                if (!info.ended) {
                    info.endsAt?.let { Secondary(stringResource(R.string.community_end, readerDate(it))) }
                }
                if (info.read) {
                    Secondary(stringResource(R.string.community_seen))
                } else if (!info.ended) {
                    FilledTonalButton(onClick = { submit(CommunityAction.Read(id)) }, enabled = enabled) {
                        Text(stringResource(R.string.community_read))
                    }
                }
            }
        }
        if (listed) Card(open, modifier, content = content) else Card(modifier, content = content)
    }

    @Composable
    fun Summary(info: CommunityDetails.RequestSummary) {
        val held = pluralStringResource(
            R.plurals.community_held_count,
            info.notifications.quantity(),
            info.notifications,
        )
        val people = pluralStringResource(R.plurals.community_held_people, info.accounts.quantity(), info.accounts)
        Text(
            stringResource(R.string.community_request_total, held, people),
            Modifier.padding(16.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    @Composable
    fun NotificationRequest(info: CommunityDetails.NotificationRequest) = Column {
        val listed = feed.kind == SocialKind.NOTIFICATION_REQUESTS
        Person(
            supporting = {
                Text(pluralStringResource(R.plurals.community_held_count, info.count.quantity(), info.count))
            },
            open = {
                navigate(if (listed) ProfileFeedKey(SocialKind.REQUEST_ITEMS, id) else AccountProfileKey(it))
            },
        )
        info.latest?.let {
            RunsText(
                noticeText(it, item.account),
                item.account?.emojis.orEmpty(),
                Modifier.padding(horizontal = 16.dp),
            )
        }
        Post()
        Decide()
    }

    @Composable
    fun PendingNotification(info: CommunityDetails.PendingNotification) = Column {
        ListItem(
            leadingContent = { Avatar(item.account?.avatar) },
            content = { RunsText(noticeText(info.type, item.account), item.account?.emojis.orEmpty()) },
            supportingContent = { Text(readerDate(info.time)) },
        )
        Post()
        info.event?.let { Link(R.string.community_open_event, EventKey(it)) }
        info.room?.let { Link(R.string.community_open_room, VoiceRoomKey(it)) }
        HorizontalDivider()
    }

    @Composable
    fun Interaction(info: CommunityDetails.Interaction) = Column {
        val request = when (info.kind) {
            "reply" -> R.string.community_reply
            "announce" -> R.string.community_boost
            else -> R.string.community_quote
        }
        Person(supporting = { Text(stringResource(request)) })
        Post()
        Link(R.string.community_original, ThreadKey(reader, info.original))
        Decide()
    }

    @Composable
    fun Report(info: CommunityDetails.Report) = Card(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(if (info.resolved) R.string.community_resolved else R.string.community_open),
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.labelLarge,
            )
            item.account?.let { account ->
                RunsText(
                    account.displayName,
                    account.emojis,
                    Modifier.clickable { navigate(AccountProfileKey(account.id)) },
                    style = MaterialTheme.typography.titleMedium,
                )
                account.handle?.let { HandleText(it) }
            }
            Text(reportCategory(info.category))
            if (info.comment.isNotEmpty()) Text(info.comment)
            Secondary(
                listOfNotNull(
                    readerDate(info.filed),
                    stringResource(R.string.community_forwarded).takeIf { info.forwarded },
                ).joinToString(" · "),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                info.posts.forEachIndexed { index, post ->
                    TextButton(onClick = { navigate(ThreadKey(reader, post)) }) {
                        Text(stringResource(R.string.community_post, index + 1))
                    }
                }
                info.room?.let { Link(R.string.community_room, VoiceRoomKey(it)) }
                info.event?.let { Link(R.string.community_event, EventKey(it)) }
            }
        }
    }

    @Composable
    private fun Secondary(text: String) =
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)

    @Composable
    private fun Link(label: Int, key: NavKey) {
        TextButton(onClick = { navigate(key) }) { Text(stringResource(label)) }
    }

    @Composable
    private fun Post() {
        item.post?.let { post ->
            SocialPost(
                post,
                { navigate(ThreadKey(reader, it)) },
                { id, index -> navigate(MediaViewerKey(reader, id, index)) },
                reader,
                showDivider = false,
                actions = false,
            )
        }
    }

    /** Accepts a request, or turns it down after a question: the other side is not asked again. */
    @Composable
    private fun Decide() {
        val held = feed.holdsNotifications
        val decline = stringResource(if (held) R.string.community_dismiss else R.string.community_reject)
        FlowRow(
            Modifier.padding(start = 72.dp, end = 16.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilledTonalButton(onClick = { submit(CommunityAction.Decide(id, true)) }, enabled = enabled) {
                Text(stringResource(R.string.community_accept))
            }
            OutlinedButton(onClick = { dialogs.open(DeclineRequest, id) }, enabled = enabled) { Text(decline) }
        }
        HorizontalDivider()
    }
}
