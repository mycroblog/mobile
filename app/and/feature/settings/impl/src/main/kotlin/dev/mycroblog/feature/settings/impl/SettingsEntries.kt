package dev.mycroblog.feature.settings.impl

import androidx.compose.runtime.Composable
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ServerAddress
import dev.mycroblog.feature.settings.api.AboutAppKey
import dev.mycroblog.feature.settings.api.AccountGroupKey
import dev.mycroblog.feature.settings.api.AccountSection
import dev.mycroblog.feature.settings.api.AccountSectionKey
import dev.mycroblog.feature.settings.api.AccountSettingsKey
import dev.mycroblog.feature.settings.api.AppSettingsShortcutKey
import dev.mycroblog.feature.settings.api.ChooseServerKey
import dev.mycroblog.feature.settings.api.SettingsKey

/**
 * The destinations of the settings feature, for the app's NavDisplay. [navigateUp] says what the Up button
 * of the screen of a key does, or null when it has none, [navigate] opens a key over the shown destination,
 * [context] is the shown account that is signed in, [shownContext] also a server read without one,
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
    shownContext: ReaderContext?,
    signIn: (ServerAddress) -> Unit = {},
) {
    entry<SettingsKey> { key ->
        AccountSettingsScreen(context, null, navigate, navigateUp(key))
    }
    entry<AppSettingsShortcutKey> { key ->
        SettingsRoute(onNavigation, { navigate(AboutAppKey) }, navigateUp(key), appIconSetting)
    }
    entry<AboutAppKey> { key ->
        AboutAppScreen(navigateUp(key))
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
        val public = section == AccountSection.ABOUT || section == AccountSection.RESTRICTIONS
        val reader = if (public) shownContext else context
        if (up != null && reader != null && section != null) {
            AccountSectionScreen(accountTools(reader), reader, section, key.preferenceGroup, up)
        } else {
            AccountSettingsScreen(null, null, navigate, up)
        }
    }
    entry<ChooseServerKey> { key ->
        ChooseServerRoute(onUp = navigateUp(key), onRead = readServer, onSignIn = signIn, onReviewLogin = onReviewLogin)
    }
}

@Composable
private fun AccountSectionScreen(
    model: AccountToolsViewModel,
    context: ReaderContext,
    section: AccountSection,
    preferenceGroup: String?,
    up: () -> Unit,
) {
    when (section) {
        AccountSection.PUBLISHING -> {
            val group = PreferenceGroup.entries.firstOrNull { it.name == preferenceGroup } ?: PreferenceGroup.WRITING
            PreferencesScreen(model, group, up)
        }

        AccountSection.DELIVERY -> DeliveryScreen(model, up)

        AccountSection.REQUESTS -> NoticeRulesScreen(model, up)

        AccountSection.SUBSCRIPTIONS -> SubscriptionsScreen(model, up)

        AccountSection.DOMAINS -> MutedDomainsScreen(model, up)

        AccountSection.TAGS -> FeaturedTagsScreen(model, up)

        AccountSection.BADGES -> BadgesScreen(model, up)

        AccountSection.LISTING -> ListingScreen(model, up)

        AccountSection.ALIASES -> AliasesScreen(model, context.origin, up)

        AccountSection.RETENTION -> RetentionScreen(model, context.origin, up)

        AccountSection.EMOJIS -> OwnEmojiScreen(model, context.origin, up)

        AccountSection.EMOJI_REQUESTS -> EmojiRequestsScreen(model, context.origin, up)

        AccountSection.DIRECTORY -> EmojiDirectoryScreen(context, up)

        AccountSection.MEMBERSHIP -> MembershipScreen(model, up)

        AccountSection.SUPPORTERS -> SupportersScreen(model, up)

        AccountSection.ABOUT -> AboutScreen(model, up)

        AccountSection.RESTRICTIONS -> RestrictionsScreen(model, up)
    }
}
