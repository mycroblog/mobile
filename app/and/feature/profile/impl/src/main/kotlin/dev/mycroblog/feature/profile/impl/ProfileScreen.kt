package dev.mycroblog.feature.profile.impl

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Tag
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.designsystem.FailureBanner
import dev.mycroblog.core.designsystem.FailureState
import dev.mycroblog.core.designsystem.LoadingState
import dev.mycroblog.core.designsystem.LocalReaderActions
import dev.mycroblog.core.designsystem.NavigateUpButton
import dev.mycroblog.core.designsystem.OnTabReselected
import dev.mycroblog.core.model.ProfileScope
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.model.SocialPage
import dev.mycroblog.core.social.EmptyFeed
import dev.mycroblog.core.social.FeedPane
import dev.mycroblog.core.social.FeedRows
import dev.mycroblog.core.social.SocialViewModel
import dev.mycroblog.core.social.WriteFailures
import dev.mycroblog.feature.settings.api.AccountSettingsKey
import dev.mycroblog.feature.timeline.api.MediaViewerKey
import dev.mycroblog.feature.timeline.api.ThreadKey

/** A person above the lists of their posts. The person and each list load, fail and refresh apart. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProfileScreen(
    reader: ReaderContext,
    id: String,
    tag: String?,
    model: SocialViewModel,
    up: (() -> Unit)?,
    navigate: (NavKey) -> Unit,
) {
    val scopes = ProfileScope.entries.filter { it != ProfileScope.TAGGED || tag != null }
    var scope by rememberSaveable(id, tag) {
        mutableStateOf(if (tag == null) ProfileScope.POSTS else ProfileScope.TAGGED)
    }
    val lists = ProfileScope.entries.associateWith {
        rememberSaveable(id, tag, it, saver = LazyListState.Saver) { LazyListState() }
    }
    val feed = SocialFeed(SocialKind.PROFILE, id, scope, tag.takeIf { scope == ProfileScope.TAGGED })
    val person = SocialFeed(SocialKind.ACCOUNT, id)
    LaunchedEffect(reader, person) { model.open(reader, person, place = "person") }
    val load = remember(reader, person) { model.load(reader, person) }
    val page by remember(reader, person) { model.observe(reader, person) }.collectAsStateWithLifecycle(SocialPage())
    val profile = page.profile
    val own = reader.accountId == id
    val handle = profile?.account?.handle
        ?: LocalReaderActions.current?.account?.takeIf { own && it.context == reader }?.handle
    val list = lists.getValue(scope)
    OnTabReselected { list.animateScrollToItem(0) }
    val actions = profile?.let { profileActions(reader, it, model, navigate) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        handle ?: stringResource(R.string.profile_title),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = { if (up != null) NavigateUpButton(onClick = up) },
                actions = {
                    if (own) {
                        IconButton(onClick = { navigate(AccountSettingsKey) }) {
                            Icon(Icons.Outlined.Settings, stringResource(R.string.profile_account_settings))
                        }
                    }
                    actions?.Menu()
                },
            )
        },
        snackbarHost = { WriteFailures(reader, model) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            val failure = load.failure
            if (profile == null) {
                if (failure == null) {
                    LoadingState()
                } else {
                    FailureState(failure, { model.refresh(reader, person, false) })
                }
                return@Column
            }
            // Below, the posts tell of their own failure, which has the same cause when both have one.
            if (failure != null && model.load(reader, feed).failure == null) {
                FailureBanner(failure, { model.refresh(reader, person, false) })
            }
            FeedPane(
                reader,
                feed,
                model,
                emptyPosts(scope),
                FeedRows(
                    open = { navigate(ThreadKey(reader, it)) },
                    media = { post, index -> navigate(MediaViewerKey(reader, post, index)) },
                ),
                list,
                header = {
                    item(key = "person", contentType = "person") {
                        ProfileHeader(reader, profile, model, navigate) { actions?.edit() }
                    }
                    stickyHeader(key = "tabs", contentType = "tabs") {
                        PrimaryScrollableTabRow(scopes.indexOf(scope), edgePadding = 0.dp) {
                            for (option in scopes) {
                                Tab(
                                    selected = scope == option,
                                    onClick = {
                                        lists.getValue(option).follow(list)
                                        scope = option
                                    },
                                    text = { Text(scopeLabel(option, tag)) },
                                )
                            }
                        }
                    }
                },
                onRefresh = {
                    model.refresh(reader, person)
                    model.refresh(reader, feed)
                },
            )
        }
    }
}

/** A list that was not read yet starts where the shown one leaves the header, so that the tabs stay in place. */
private fun LazyListState.follow(shown: LazyListState) {
    if (firstVisibleItemIndex > 0) return
    if (shown.firstVisibleItemIndex > 0) {
        requestScrollToItem(1)
    } else {
        requestScrollToItem(0, shown.firstVisibleItemScrollOffset)
    }
}

@Composable
private fun scopeLabel(scope: ProfileScope, tag: String?): String = when (scope) {
    ProfileScope.POSTS -> stringResource(R.string.profile_posts)
    ProfileScope.REPLIES -> stringResource(R.string.profile_replies)
    ProfileScope.MEDIA -> stringResource(R.string.profile_media)
    ProfileScope.LINKS -> stringResource(R.string.profile_links)
    ProfileScope.ARTICLES -> stringResource(R.string.profile_articles)
    ProfileScope.TAGGED -> "#${tag.orEmpty()}"
}

@Composable
private fun emptyPosts(scope: ProfileScope): EmptyFeed = when (scope) {
    ProfileScope.MEDIA -> EmptyFeed(stringResource(R.string.profile_no_media), Icons.Outlined.PhotoLibrary)

    ProfileScope.LINKS -> EmptyFeed(stringResource(R.string.profile_no_links), Icons.Outlined.Link)

    ProfileScope.ARTICLES -> EmptyFeed(
        stringResource(R.string.profile_no_articles),
        Icons.AutoMirrored.Outlined.Article,
    )

    ProfileScope.TAGGED -> EmptyFeed(stringResource(R.string.profile_no_posts), Icons.Outlined.Tag)

    else -> EmptyFeed(stringResource(R.string.profile_no_posts), Icons.AutoMirrored.Outlined.Article)
}
