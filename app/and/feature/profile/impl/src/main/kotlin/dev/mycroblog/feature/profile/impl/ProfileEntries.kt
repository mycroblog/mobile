package dev.mycroblog.feature.profile.impl

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Group
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.designsystem.AccountAccess
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.social.EmptyFeed
import dev.mycroblog.core.social.FeedRows
import dev.mycroblog.core.social.SocialList
import dev.mycroblog.core.social.WithAccount
import dev.mycroblog.feature.profile.api.AccountProfileKey
import dev.mycroblog.feature.profile.api.ConnectionsKey
import dev.mycroblog.feature.profile.api.ModerationKey
import dev.mycroblog.feature.profile.api.ProfileKey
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
            SocialList(
                title,
                reader,
                SocialFeed(if (key.followers) SocialKind.FOLLOWERS else SocialKind.FOLLOWING, key.accountId),
                model,
                up,
                EmptyFeed(
                    stringResource(
                        if (key.followers) R.string.profile_no_followers else R.string.profile_no_following,
                    ),
                    Icons.Outlined.Group,
                    // Some people keep these lists to themselves, and the server then answers an empty one.
                    message = stringResource(R.string.profile_hidden_connections)
                        .takeIf { key.accountId != reader.accountId },
                ),
                FeedRows(person = { navigate(AccountProfileKey(it)) }),
            )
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
    WithAccount(stringResource(R.string.profile_title), context, access, up) { reader, model ->
        ProfileScreen(reader, checkNotNull(id), tag, model, up, navigate)
    }
}
