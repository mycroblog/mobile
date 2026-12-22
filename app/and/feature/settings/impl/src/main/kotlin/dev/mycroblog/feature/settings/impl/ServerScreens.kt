package dev.mycroblog.feature.settings.impl

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.designsystem.PersonRow
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.RestrictionKind
import dev.mycroblog.core.model.ServerNavigation
import dev.mycroblog.feature.settings.api.AccountSection
import dev.mycroblog.feature.settings.api.AccountSectionKey

@Composable
internal fun AboutScreen(model: AccountToolsViewModel, up: () -> Unit) {
    SectionScreen(stringResource(R.string.tools_about), model.about, up) { server, _ -> serverProfile(server) }
}

/** The people who support the server and let it say so. */
@Composable
internal fun SupportersScreen(model: AccountToolsViewModel, up: (() -> Unit)?) {
    SectionScreen(
        stringResource(R.string.tools_supporters),
        model.supporters,
        up,
        empty = EmptySection(stringResource(R.string.supporters_empty)) { it.items.isEmpty() && it.next == null },
    ) { page, _ ->
        for (account in page.items) {
            item(key = account.id) { PersonRow(account, onClick = openProfile(account)) }
        }
    }
}

/** The supporters as a destination of the navigation, where the server has them. */
@Composable
fun SupportersScreen(context: ReaderContext, navigation: ServerNavigation, up: (() -> Unit)?) {
    if (navigation.supporters) SupportersScreen(accountTools(context), up)
}

/** What the server does about other servers. */
@Composable
internal fun RestrictionsScreen(model: AccountToolsViewModel, up: () -> Unit) {
    SectionScreen(
        stringResource(R.string.tools_restrictions),
        model.restrictions,
        up,
        empty = EmptySection(stringResource(R.string.restrictions_empty)) { it.items.isEmpty() && it.next == null },
    ) { page, _ ->
        item { Note(stringResource(R.string.restrictions_explain)) }
        for (restriction in page.items) {
            item(key = restriction.digest) {
                ListItem(supportingContent = {
                    Column {
                        Text(stringResource(restriction.kind.label))
                        restriction.comment?.takeIf { it.isNotBlank() }?.let { Text(it) }
                    }
                }) { HostText(restriction.domain) }
            }
        }
    }
}

/** What anyone may read about the server at [origin]. */
@Composable
fun ServerInformation(origin: String, navigate: (NavKey) -> Unit) {
    Column {
        ListItem(
            modifier = Modifier.clickable { navigate(AccountSectionKey(AccountSection.ABOUT.name)) },
            leadingContent = { Icon(Icons.Outlined.Info, null) },
        ) { Text(stringResource(R.string.tools_about)) }
        ListItem(
            modifier = Modifier.clickable { navigate(AccountSectionKey(AccountSection.RESTRICTIONS.name)) },
            leadingContent = { Icon(Icons.Outlined.Block, null) },
        ) { Text(stringResource(R.string.tools_restrictions)) }
        BrowserRow("$origin/about/costs", stringResource(R.string.server_finances_web), Icons.Outlined.Payments)
    }
}

@Composable
internal fun accountTools(context: ReaderContext): AccountToolsViewModel =
    hiltViewModel<AccountToolsViewModel, AccountToolsViewModel.Factory>(
        key = context.key,
        creationCallback = { it.create(context) },
    )

/** The address of a page of the settings of the server at [origin]. */
internal fun settingsPage(origin: String, path: String): String = "$origin/settings/$path"

private val RestrictionKind.label: Int
    @StringRes get() = when (this) {
        RestrictionKind.LIMIT -> R.string.restrictions_limit
        RestrictionKind.SUSPEND -> R.string.restrictions_suspend
        RestrictionKind.UNKNOWN -> R.string.pref_unknown
    }
