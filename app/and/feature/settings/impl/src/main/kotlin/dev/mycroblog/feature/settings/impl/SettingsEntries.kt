package dev.mycroblog.feature.settings.impl

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.model.AccountSection
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ServerAddress
import dev.mycroblog.feature.settings.api.AccountSectionKey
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
    context: ReaderContext?,
    signIn: (ServerAddress) -> Unit = {},
) {
    entry<SettingsKey> { key ->
        SettingsRoute(
            onNavigation = onNavigation,
            onChangeServer = { navigate(ChooseServerKey) },
            onAddAccount = { navigate(ChooseServerKey) },
            onSignIn = signIn,
            onUp = navigateUp(key),
        )
    }
    entry<AccountSectionKey> { key ->
        val up = navigateUp(key)
        if (context != null && up != null) AccountSectionScreen(context, AccountSection.valueOf(key.section), up)
    }
    entry<ChooseServerKey> { key ->
        ChooseServerRoute(onUp = navigateUp(key), onRead = readServer, onSignIn = signIn)
    }
}
