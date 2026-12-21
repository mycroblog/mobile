package dev.mycroblog.feature.settings.impl

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.designsystem.NavigateUpButton
import dev.mycroblog.core.model.AccountSection
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.feature.profile.api.ModerationKey
import dev.mycroblog.feature.profile.api.ProfileFeedKey
import dev.mycroblog.feature.settings.api.AccountGroupKey
import dev.mycroblog.feature.settings.api.AccountSectionKey

internal enum class PreferenceGroup(@param:StringRes val label: Int) {
    WRITING(R.string.account_writing),
    READING(R.string.account_reading),
    LANGUAGE(R.string.account_language),
    ;

    companion object {
        fun of(target: String) = when (target) {
            "languages", "insert", "cards" -> READING
            "zone", "locale" -> LANGUAGE
            else -> WRITING
        }
    }
}

internal enum class AccountGroup(@param:StringRes val label: Int) {
    NOTIFICATIONS(R.string.account_notifications),
    PROFILE(R.string.account_profile),
    EMOJI(R.string.account_emoji),
    SAFETY(R.string.account_safety),
    SECURITY(R.string.account_security),
    DATA(R.string.account_data),
    SERVER(R.string.tools_public),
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
        LazyColumn(contentPadding = padding) {
            if (account == null) {
                item { Text(stringResource(R.string.tools_unavailable), Modifier.padding(16.dp)) }
                return@LazyColumn
            }
            fun page(@StringRes title: Int, route: NavKey) = item {
                ListItem(modifier = Modifier.clickable { navigate(route) }) { Text(stringResource(title)) }
            }
            fun section(section: AccountSection) = page(section.label(), AccountSectionKey(section.name))
            fun feed(@StringRes title: Int, kind: SocialKind) = page(title, ProfileFeedKey(kind))
            fun web(@StringRes title: Int, path: String) = item { BrowserSetting(account.origin, path, title) }
            fun header(@StringRes title: Int) = item { SectionHeader(stringResource(title)) }
            val server = account.navigation
            item {
                ListItem(supportingContent = {
                    Text(stringResource(R.string.account_stored_at, account.host))
                }) { Text(account.handle, style = MaterialTheme.typography.titleMedium) }
            }
            when (group) {
                null -> {
                    PreferenceGroup.entries.forEach {
                        page(it.label, AccountSectionKey(AccountSection.PUBLISHING.name, it.name))
                    }
                    for (entry in AccountGroup.entries) {
                        page(entry.label, AccountGroupKey(entry.name))
                        if (entry == AccountGroup.EMOJI && server?.plans != false) section(AccountSection.MEMBERSHIP)
                    }
                }

                AccountGroup.NOTIFICATIONS -> {
                    section(AccountSection.DELIVERY)
                    section(AccountSection.REQUESTS)
                    section(AccountSection.SUBSCRIPTIONS)
                    feed(R.string.account_notification_requests, SocialKind.NOTIFICATION_REQUESTS)
                }

                AccountGroup.PROFILE -> {
                    section(AccountSection.TAGS)
                    section(AccountSection.BADGES)
                    if (server?.plans != false) section(AccountSection.LISTING)
                }

                AccountGroup.EMOJI -> {
                    section(AccountSection.EMOJIS)
                    section(AccountSection.EMOJI_REQUESTS)
                    section(AccountSection.DIRECTORY)
                }

                AccountGroup.SAFETY -> {
                    header(R.string.account_filters_blocks)
                    feed(R.string.account_filters, SocialKind.FILTERS)
                    feed(R.string.account_mutes, SocialKind.MUTES)
                    section(AccountSection.DOMAINS)
                    feed(R.string.account_blocks, SocialKind.BLOCKS)
                    header(R.string.account_requests)
                    feed(R.string.account_follows, SocialKind.FOLLOW_REQUESTS)
                    feed(R.string.account_interactions, SocialKind.INTERACTION_REQUESTS)
                    header(R.string.account_decisions)
                    feed(R.string.account_reports, SocialKind.REPORTS)
                    page(R.string.account_history, ModerationKey)
                    web(R.string.tools_web_status, "account/status")
                }

                AccountGroup.SECURITY -> {
                    header(R.string.tools_web)
                    web(R.string.tools_web_security, "security")
                    web(R.string.tools_web_security_passkey, "security/passkey")
                    web(R.string.tools_web_security_two_factor, "security/two-factor")
                    web(R.string.tools_web_security_password, "security/password")
                    web(R.string.tools_web_apps, "apps")
                    web(R.string.tools_web_linked, "linked-accounts")
                    web(R.string.tools_invites, "invites")
                }

                AccountGroup.DATA -> {
                    section(AccountSection.RETENTION)
                    web(R.string.tools_web_account_export, "account/export")
                    web(R.string.tools_web_account_import, "account/import")
                    section(AccountSection.ALIASES)
                    web(R.string.tools_web_account_move, "account/move")
                    header(R.string.account_close)
                    item {
                        Text(
                            stringResource(R.string.account_close_notice, account.handle),
                            Modifier.padding(horizontal = 16.dp),
                        )
                    }
                    web(R.string.tools_web_deactivate, "account/deactivate")
                    web(R.string.tools_web_delete, "account/delete")
                }

                AccountGroup.SERVER -> {
                    section(AccountSection.ABOUT)
                    section(AccountSection.RESTRICTIONS)
                    if (server?.plans != false) section(AccountSection.PLANS)
                    if (server?.tips != false) section(AccountSection.TIPS)
                    if (server?.supporters != false) section(AccountSection.SUPPORTERS)
                    section(AccountSection.FINANCE)
                    section(AccountSection.COSTS)
                    section(AccountSection.INCOME)
                    section(AccountSection.RATES)
                }
            }
            if (group == AccountGroup.SECURITY || group == AccountGroup.DATA || group == AccountGroup.SAFETY) {
                item {
                    Text(
                        stringResource(R.string.account_browser_notice),
                        Modifier.padding(16.dp),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}
