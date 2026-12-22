package dev.mycroblog.feature.search.impl

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.designsystem.FailureBanner
import dev.mycroblog.core.designsystem.NavigateUpButton
import dev.mycroblog.core.designsystem.SectionHeader
import dev.mycroblog.core.designsystem.StateMessage
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SearchOptions
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.model.SocialRelation
import dev.mycroblog.core.social.EmptyFeed
import dev.mycroblog.core.social.FeedPane
import dev.mycroblog.core.social.FeedRows
import dev.mycroblog.core.social.FollowButton
import dev.mycroblog.core.social.SocialViewModel
import dev.mycroblog.core.social.WriteFailures
import dev.mycroblog.feature.profile.api.AccountProfileKey
import dev.mycroblog.feature.search.api.HashtagKey
import dev.mycroblog.feature.timeline.api.MediaViewerKey
import dev.mycroblog.feature.timeline.api.ThreadKey
import kotlinx.coroutines.delay

/** What the reader looks for: a term is searched for as they type, and a remote account only once they send it. */
@Composable
internal fun SearchScreen(
    reader: ReaderContext,
    model: SocialViewModel,
    up: (() -> Unit)?,
    navigate: (NavKey) -> Unit,
) {
    var entered by rememberSaveable { mutableStateOf("") }
    var submitted by rememberSaveable { mutableStateOf("") }
    var resolve by rememberSaveable { mutableStateOf(false) }
    var tab by rememberSaveable { mutableStateOf(SocialKind.ACCOUNTS) }
    LaunchedEffect(reader) { model.checkSearch(reader) }
    val options = model.options ?: SearchOptions()
    val tabs = buildList {
        add(SocialKind.ACCOUNTS)
        if (options.posts) add(SocialKind.POSTS)
        add(SocialKind.TAGS)
    }
    val current = tab.takeIf { it in tabs } ?: SocialKind.ACCOUNTS
    LaunchedEffect(entered, resolve) {
        if (!resolve && entered.trim() != submitted) {
            if (entered.isNotBlank()) delay(TYPING_MILLIS)
            submitted = entered.trim()
        }
    }
    val feed = searchFeed(current, submitted, resolve, options)
    val keyboard = LocalSoftwareKeyboardController.current
    Scaffold(
        topBar = {
            SearchBar(entered, up, change = {
                entered = it
                resolve = false
                kindOf(it)?.let { kind -> tab = kind }
            }) {
                keyboard?.hide()
                if (submitted == entered.trim() && resolve && feed != null) model.refresh(reader, feed, false)
                submitted = entered.trim()
                resolve = true
            }
        },
        snackbarHost = { WriteFailures(reader, model, rowsTell = true) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            PrimaryTabRow(tabs.indexOf(current)) {
                for (kind in tabs) {
                    Tab(
                        selected = kind == current,
                        onClick = {
                            resolve = false
                            tab = kind
                            submitted = entered.trim()
                        },
                        text = { Text(stringResource(kind.label)) },
                    )
                }
            }
            model.optionsFailure?.takeIf { model.options == null }?.let {
                FailureBanner(it, { model.checkSearch(reader) })
            }
            if (feed == null) {
                LaunchedEffect(Unit) { model.open(reader, null) }
                StateMessage(
                    stringResource(if (options.posts) R.string.search_prompt_posts else R.string.search_prompt),
                    icon = Icons.Outlined.Search,
                    message = stringResource(R.string.search_prompt_help),
                )
                return@Column
            }
            val suggesting = feed.kind == SocialKind.SEARCH_ACCOUNTS && feed.value.isEmpty()
            FeedPane(
                reader,
                feed,
                model,
                if (suggesting) {
                    EmptyFeed(stringResource(R.string.search_no_suggestions), Icons.Outlined.Search)
                } else {
                    EmptyFeed(
                        stringResource(R.string.search_none, submitted),
                        Icons.Outlined.SearchOff,
                        // Only a sent search asks other servers.
                        message = stringResource(R.string.search_none_help)
                            .takeIf { current == SocialKind.ACCOUNTS && !resolve && options.remoteFollows },
                    )
                },
                FeedRows(
                    open = { navigate(ThreadKey(reader, it)) },
                    media = { id, index -> navigate(MediaViewerKey(reader, id, index)) },
                    person = { navigate(AccountProfileKey(it)) },
                    personAction = { account, relation -> Follow(reader, account, relation, options, model) },
                    hashtag = { navigate(HashtagKey(it)) },
                ),
                header = if (suggesting) {
                    { item(key = "suggestions") { SectionHeader(stringResource(R.string.search_suggestions)) } }
                } else {
                    null
                },
            )
        }
    }
}

private val SocialKind.label: Int
    get() = when (this) {
        SocialKind.POSTS -> R.string.search_posts
        SocialKind.TAGS -> R.string.search_tags
        else -> R.string.search_accounts
    }

/** The tab that the first character of a term asks for. */
private fun kindOf(term: String): SocialKind? = when (term.firstOrNull()) {
    '#' -> SocialKind.TAGS
    '@' -> SocialKind.ACCOUNTS
    else -> null
}

private fun searchFeed(tab: SocialKind, term: String, resolve: Boolean, options: SearchOptions): SocialFeed? = when {
    tab == SocialKind.ACCOUNTS -> SocialFeed(
        SocialKind.SEARCH_ACCOUNTS,
        term,
        resolve = resolve && options.remoteFollows,
    ).takeIf { term.isNotEmpty() || options.suggestions }

    tab == SocialKind.TAGS -> term.removePrefix("#").takeIf { it.isNotBlank() }?.let { SocialFeed(tab, it) }

    else -> SocialFeed(tab, term).takeIf { term.isNotEmpty() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchBar(entered: String, up: (() -> Unit)?, change: (String) -> Unit, search: () -> Unit) {
    TopAppBar(
        navigationIcon = { if (up != null) NavigateUpButton(onClick = up) },
        title = {
            TextField(
                entered,
                change,
                Modifier.fillMaxWidth().padding(end = 12.dp),
                singleLine = true,
                // The bar would give it the style of a title.
                textStyle = MaterialTheme.typography.bodyLarge,
                shape = CircleShape,
                placeholder = { Text(stringResource(R.string.search_title)) },
                leadingIcon = { Icon(Icons.Outlined.Search, null) },
                trailingIcon = if (entered.isEmpty()) {
                    null
                } else {
                    {
                        IconButton(onClick = { change("") }) {
                            Icon(Icons.Filled.Clear, stringResource(R.string.search_clear))
                        }
                    }
                },
                colors = TextFieldDefaults.colors(
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    imeAction = ImeAction.Search,
                ),
                keyboardActions = KeyboardActions(onSearch = { if (entered.isNotBlank()) search() }),
            )
        },
    )
}

@Composable
private fun Follow(
    reader: ReaderContext,
    account: Account,
    relation: SocialRelation?,
    options: SearchOptions,
    model: SocialViewModel,
) {
    if (relation == null || relation.blocking || account.id == reader.accountId) return
    val remote = account.handle.orEmpty().count { it == '@' } > 1
    if (remote && !options.remoteFollows && !relation.following && !relation.requested) return
    FollowButton(reader, account, relation, model)
}

private const val TYPING_MILLIS = 350L
