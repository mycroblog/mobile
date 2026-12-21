package dev.mycroblog.feature.settings.impl

import androidx.compose.runtime.Composable
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.model.AccountSection
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ServerAddress
import dev.mycroblog.feature.settings.api.AccountGroupKey
import dev.mycroblog.feature.settings.api.AccountSectionKey
import dev.mycroblog.feature.settings.api.AccountSettingsKey
import dev.mycroblog.feature.settings.api.AppSettingsShortcutKey
import dev.mycroblog.feature.settings.api.ChooseServerKey
import dev.mycroblog.feature.settings.api.SettingsKey

/**
 * The destinations of the settings feature, for the app's NavDisplay. [navigateUp] says what the Up button
 * of the screen of a key does, or null when it has none, [navigate] opens a key over the shown destination,
 * [readServer] makes a server the one the reader reads without an account, and [signIn] signs in to a server.
 */
fun EntryProviderScope<NavKey>.settingsEntries(
    navigateUp: (NavKey) -> (() -> Unit)?,
    navigate: (NavKey) -> Unit,
    readServer: (ServerAddress) -> Unit,
    onNavigation: () -> Unit,
    appIconSetting: @Composable () -> Unit,
    onReviewLogin: (String) -> Unit,
    context: ReaderContext?,
    signIn: (ServerAddress) -> Unit = {},
) {
    entry<SettingsKey> { key ->
        AccountSettingsScreen(context, null, navigate, navigateUp(key))
    }
    entry<AppSettingsShortcutKey> { key ->
        SettingsRoute(onNavigation, navigateUp(key), appIconSetting)
    }
    entry<AccountSettingsKey> { key ->
        AccountSettingsScreen(context, null, navigate, navigateUp(key))
    }
    entry<AccountGroupKey> { key ->
        AccountSettingsScreen(
            context,
            AccountGroup.entries.firstOrNull {
                it.name == key.group
            },
            navigate,
            navigateUp(key),
        )
    }
    entry<AccountSectionKey> { key ->
        val up = navigateUp(key)
        val section = AccountSection.entries.firstOrNull { it.name == key.section }
        if (up != null && context != null && section != null && section !in retiredSections) {
            AccountSectionScreen(
                context,
                section,
                up,
                key.preferenceGroup?.let(PreferenceGroup::valueOf),
            )
        } else {
            AccountSettingsScreen(null, null, navigate, up)
        }
    }
    entry<ChooseServerKey> { key ->
        ChooseServerRoute(onUp = navigateUp(key), onRead = readServer, onSignIn = signIn, onReviewLogin = onReviewLogin)
    }
}

// A restored stack can still contain keys from older app versions.
private val retiredSections = setOf(
    AccountSection.COSTS,
    AccountSection.INCOME,
    AccountSection.RATES,
    AccountSection.FINANCE,
    AccountSection.TIPS,
    AccountSection.PLANS,
)
