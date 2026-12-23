package dev.mycroblog.feature.settings.impl

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.outlined.AddReaction
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.AutoDelete
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.CardMembership
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.EmojiEmotions
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.FilterAlt
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Gavel
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.MarkChatUnread
import androidx.compose.material.icons.outlined.MilitaryTech
import androidx.compose.material.icons.outlined.MoveUp
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Password
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.PersonOff
import androidx.compose.material.icons.outlined.Pin
import androidx.compose.material.icons.outlined.PublicOff
import androidx.compose.material.icons.outlined.Rule
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Tag
import androidx.compose.material.icons.outlined.VolunteerActivism
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.designsystem.Avatar
import dev.mycroblog.core.designsystem.NavigateUpButton
import dev.mycroblog.core.designsystem.ReadingList
import dev.mycroblog.core.designsystem.SectionHeader
import dev.mycroblog.core.designsystem.StateMessage
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.feature.profile.api.ModerationKey
import dev.mycroblog.feature.profile.api.ProfileFeedKey
import dev.mycroblog.feature.settings.api.AccountGroupKey
import dev.mycroblog.feature.settings.api.AccountSection
import dev.mycroblog.feature.settings.api.AccountSectionKey

internal enum class AccountGroup(@param:StringRes val label: Int, val icon: ImageVector) {
    NOTIFICATIONS(R.string.account_notifications, Icons.Outlined.Notifications),
    PROFILE(R.string.account_profile, Icons.Outlined.Person),
    EMOJI(R.string.account_emoji, Icons.Outlined.EmojiEmotions),
    SECURITY(R.string.account_security, Icons.Outlined.Security),
    DATA(R.string.account_data, Icons.Outlined.Storage),
    SERVER(R.string.tools_public, Icons.Outlined.Dns),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AccountSettingsScreen(
    context: ReaderContext?,
    group: AccountGroup?,
    navigate: (NavKey) -> Unit,
    up: (() -> Unit)?,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val account = state.selected?.takeIf { it.context == context }
    Scaffold(topBar = {
        TopAppBar(
            title = { Text(stringResource(group?.label ?: R.string.account_settings_title)) },
            navigationIcon = { if (up != null) NavigateUpButton(up) },
        )
    }) { padding ->
        if (account == null) {
            if (state.loaded) StateMessage(stringResource(R.string.tools_unavailable), Modifier.padding(padding))
            return@Scaffold
        }
        ReadingList(contentPadding = padding) {
            fun page(@StringRes title: Int, icon: ImageVector, route: NavKey) = item {
                ListItem(
                    modifier = Modifier.clickable { navigate(route) },
                    leadingContent = { Icon(icon, null) },
                ) { Text(stringResource(title)) }
            }
            fun section(@StringRes title: Int, icon: ImageVector, section: AccountSection) =
                page(title, icon, AccountSectionKey(section.name))
            fun feed(@StringRes title: Int, icon: ImageVector, kind: SocialKind) =
                page(title, icon, ProfileFeedKey(kind))
            fun web(@StringRes title: Int, icon: ImageVector, path: String) = item {
                BrowserRow(settingsPage(account.origin, path), stringResource(title), icon)
            }
            fun header(@StringRes title: Int) = item { SectionHeader(stringResource(title)) }
            val server = account.navigation
            item {
                ListItem(
                    leadingContent = { Avatar(account.avatar) },
                    supportingContent = { Text(stringResource(R.string.account_stored_at, account.host.isolated())) },
                ) { HostText(account.handle) }
            }
            when (group) {
                null -> {
                    PreferenceGroup.entries.forEach {
                        page(it.label, it.icon, AccountSectionKey(AccountSection.PUBLISHING.name, it.name))
                    }
                    fun group(entry: AccountGroup) = page(entry.label, entry.icon, AccountGroupKey(entry.name))
                    group(AccountGroup.PROFILE)
                    group(AccountGroup.NOTIFICATIONS)
                    group(AccountGroup.EMOJI)
                    if (server?.plans != false) {
                        section(
                            R.string.tools_membership,
                            Icons.Outlined.CardMembership,
                            AccountSection.MEMBERSHIP,
                        )
                    }
                    header(R.string.account_relationships)
                    feed(R.string.account_blocks, Icons.Outlined.Block, SocialKind.BLOCKS)
                    feed(R.string.account_mutes, Icons.AutoMirrored.Outlined.VolumeOff, SocialKind.MUTES)
                    section(R.string.tools_domains, Icons.Outlined.PublicOff, AccountSection.DOMAINS)
                    feed(R.string.account_followed_tags, Icons.Outlined.Tag, SocialKind.FOLLOWED_TAGS)
                    feed(R.string.account_filters, Icons.Outlined.FilterAlt, SocialKind.FILTERS)
                    header(R.string.account_access)
                    group(AccountGroup.SECURITY)
                    web(R.string.tools_web_apps, Icons.Outlined.Apps, "apps")
                    web(R.string.tools_web_linked, Icons.Outlined.Link, "linked-accounts")
                    web(R.string.tools_invites, Icons.Outlined.PersonAdd, "invites")
                    header(R.string.account_general)
                    group(AccountGroup.DATA)
                    group(AccountGroup.SERVER)
                }

                AccountGroup.NOTIFICATIONS -> {
                    section(R.string.tools_delivery, Icons.Outlined.Notifications, AccountSection.DELIVERY)
                    section(R.string.tools_requests, Icons.Outlined.Rule, AccountSection.REQUESTS)
                    section(
                        R.string.tools_subscriptions,
                        Icons.Outlined.NotificationsActive,
                        AccountSection.SUBSCRIPTIONS,
                    )
                    header(R.string.account_requests)
                    feed(
                        R.string.account_notification_requests,
                        Icons.Outlined.MarkChatUnread,
                        SocialKind.NOTIFICATION_REQUESTS,
                    )
                    feed(R.string.account_follows, Icons.Outlined.PersonAdd, SocialKind.FOLLOW_REQUESTS)
                    feed(R.string.account_interactions, Icons.Outlined.Forum, SocialKind.INTERACTION_REQUESTS)
                }

                AccountGroup.PROFILE -> {
                    section(R.string.tools_tags, Icons.Outlined.Tag, AccountSection.TAGS)
                    section(R.string.tools_badges, Icons.Outlined.MilitaryTech, AccountSection.BADGES)
                    if (server?.plans != false) {
                        section(R.string.tools_listing, Icons.Outlined.VolunteerActivism, AccountSection.LISTING)
                    }
                }

                AccountGroup.EMOJI -> {
                    section(R.string.tools_emojis, Icons.Outlined.AddReaction, AccountSection.EMOJIS)
                    section(R.string.tools_emoji_requests, Icons.Outlined.Inbox, AccountSection.EMOJI_REQUESTS)
                    section(R.string.tools_directory, Icons.Outlined.EmojiEmotions, AccountSection.DIRECTORY)
                }

                AccountGroup.SECURITY -> {
                    web(R.string.tools_web_security, Icons.Outlined.Security, "security")
                    web(R.string.tools_web_security_passkey, Icons.Outlined.Key, "security/passkey")
                    web(R.string.tools_web_security_two_factor, Icons.Outlined.Pin, "security/two-factor")
                    web(R.string.tools_web_security_password, Icons.Outlined.Password, "security/password")
                }

                AccountGroup.DATA -> {
                    header(R.string.account_decisions)
                    feed(R.string.account_reports, Icons.Outlined.Flag, SocialKind.REPORTS)
                    page(R.string.account_history, Icons.Outlined.History, ModerationKey)
                    web(R.string.tools_web_status, Icons.Outlined.Gavel, "account/status")
                    header(R.string.account_migration)
                    section(
                        R.string.tools_web_account_auto_delete,
                        Icons.Outlined.AutoDelete,
                        AccountSection.RETENTION,
                    )
                    web(R.string.tools_web_account_export, Icons.Outlined.FileDownload, "account/export")
                    web(R.string.tools_web_account_import, Icons.Outlined.FileUpload, "account/import")
                    section(R.string.tools_aliases, Icons.Outlined.People, AccountSection.ALIASES)
                    web(R.string.tools_web_account_move, Icons.Outlined.MoveUp, "account/move")
                    header(R.string.account_close)
                    item { Note(stringResource(R.string.account_close_notice, account.handle.isolated())) }
                    web(R.string.tools_web_deactivate, Icons.Outlined.PersonOff, "account/deactivate")
                    web(R.string.tools_web_delete, Icons.Outlined.DeleteForever, "account/delete")
                }

                AccountGroup.SERVER -> {
                    item { ServerInformation(account.origin, navigate) }
                    if (server?.supporters == true) {
                        section(
                            R.string.tools_supporters,
                            Icons.Outlined.VolunteerActivism,
                            AccountSection.SUPPORTERS,
                        )
                    }
                }
            }
            if (group == AccountGroup.SECURITY || group == AccountGroup.DATA || group == null) {
                item { Note(stringResource(R.string.account_browser_notice)) }
            }
        }
    }
}
