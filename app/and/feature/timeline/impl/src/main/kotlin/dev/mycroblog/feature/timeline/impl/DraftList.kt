package dev.mycroblog.feature.timeline.impl

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.CancelScheduleSend
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Drafts
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Notes
import androidx.compose.material.icons.outlined.Poll
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.designsystem.ConfirmDialog
import dev.mycroblog.core.designsystem.LoadOlderAtEnd
import dev.mycroblog.core.designsystem.LoadingState
import dev.mycroblog.core.designsystem.MenuAction
import dev.mycroblog.core.designsystem.NavigateUpButton
import dev.mycroblog.core.designsystem.OverflowMenu
import dev.mycroblog.core.designsystem.ReadingList
import dev.mycroblog.core.designsystem.RowDialog
import dev.mycroblog.core.designsystem.StateMessage
import dev.mycroblog.core.designsystem.pageFooter
import dev.mycroblog.core.designsystem.readerDate
import dev.mycroblog.core.designsystem.readingColumn
import dev.mycroblog.core.designsystem.rowDialogKind
import dev.mycroblog.core.designsystem.rowDialogs
import dev.mycroblog.core.model.ComposerSource
import dev.mycroblog.core.model.DraftAction
import dev.mycroblog.core.model.DraftPage
import dev.mycroblog.core.model.PostDraft
import dev.mycroblog.core.model.PostVisibility
import dev.mycroblog.core.model.PostingDefaults
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ServerDraft
import dev.mycroblog.core.model.ServerDrafts
import dev.mycroblog.core.model.TimelineFailure
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@HiltViewModel
internal class DraftListModel @Inject constructor(val drafts: ServerDrafts, private val composer: ComposerSource) :
    ViewModel() {
    var defaults by mutableStateOf(PostingDefaults())
        private set
    var refreshing by mutableStateOf(false)
        private set
    var loadingOlder by mutableStateOf(false)
        private set
    var acting by mutableStateOf(false)
        private set

    /** Whether the newest drafts could not be read. */
    var failure by mutableStateOf(false)
        private set
    var olderFailure by mutableStateOf(false)
        private set
    var actionFailure by mutableStateOf(false)
        private set

    /** An action whose answer was lost is repeated with its key, so that it happens once. */
    private val keys = mutableMapOf<Pair<String, DraftAction>, String>()

    fun open(reader: ReaderContext) {
        refresh(reader)
        viewModelScope.launch {
            defaults = composer.cached(reader)
            attempt { defaults = composer.defaults(reader) }
        }
    }

    fun refresh(reader: ReaderContext) {
        if (refreshing) return
        refreshing = true
        viewModelScope.launch {
            failure = !attempt { drafts.refresh(reader) }
            if (!failure) olderFailure = false
            refreshing = false
        }
    }

    fun loadOlder(reader: ReaderContext) {
        if (loadingOlder || refreshing) return
        loadingOlder = true
        olderFailure = false
        viewModelScope.launch {
            olderFailure = !attempt { drafts.refresh(reader, older = true) }
            loadingOlder = false
        }
    }

    fun apply(reader: ReaderContext, id: String, action: DraftAction) {
        if (acting) return
        acting = true
        viewModelScope.launch {
            val request = id to action
            val done = attempt {
                drafts.act(reader, id, action, keys.getOrPut(request) { UUID.randomUUID().toString() })
            }
            acting = false
            if (done) {
                keys -= request
                failure = !attempt { drafts.refresh(reader) }
            } else {
                actionFailure = true
            }
        }
    }

    fun failureShown() {
        actionFailure = false
    }

    private suspend fun attempt(block: suspend () -> Unit): Boolean = try {
        block()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DraftList(reader: ReaderContext, up: (() -> Unit)?, edit: (String) -> Unit) {
    val model = hiltViewModel<DraftListModel>()
    val page by remember(reader) { model.drafts.observe(reader) }.collectAsStateWithLifecycle(DraftPage())
    LaunchedEffect(reader) { model.open(reader) }
    DraftDialogs(page, model.defaults) { id, action -> model.apply(reader, id, action) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val snackbar = remember { SnackbarHostState() }
    val failed = stringResource(R.string.drafts_failed)
    LaunchedEffect(model.actionFailure) {
        if (model.actionFailure) {
            snackbar.showSnackbar(failed)
            model.failureShown()
        }
    }
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            Column {
                TopAppBar(
                    title = { Text(stringResource(R.string.drafts_title_list)) },
                    navigationIcon = { if (up != null) NavigateUpButton(onClick = up) },
                )
                PrimaryTabRow(tab, Modifier.readingColumn()) {
                    Tab(tab == 0, { tab = 0 }, text = { Text(stringResource(R.string.drafts_tab_drafts)) })
                    Tab(tab == 1, { tab = 1 }, text = { Text(stringResource(R.string.drafts_tab_scheduled)) })
                }
            }
        },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = model.refreshing && page.loaded,
            onRefresh = { model.refresh(reader) },
            modifier = Modifier.padding(padding).fillMaxSize(),
        ) {
            val rows = page.rows.filter { (it.scheduled != null) == (tab == 1) }
            DraftRows(model, reader, page, rows, scheduled = tab == 1, edit)
        }
    }
}

@Composable
private fun DraftRows(
    model: DraftListModel,
    reader: ReaderContext,
    page: DraftPage,
    rows: List<ServerDraft>,
    scheduled: Boolean,
    edit: (String) -> Unit,
) {
    // The two lists come from the same pages: an empty one may have its first draft further on.
    val more = page.more && !model.loadingOlder && !model.refreshing && !model.olderFailure
    LaunchedEffect(more, rows.isEmpty()) { if (more && rows.isEmpty()) model.loadOlder(reader) }
    when {
        rows.isEmpty() && model.failure -> StateMessage(
            stringResource(R.string.drafts_load_failed),
            action = stringResource(R.string.compose_retry),
            onAction = { model.refresh(reader) },
        )

        rows.isEmpty() && model.olderFailure -> StateMessage(
            stringResource(R.string.drafts_load_failed),
            action = stringResource(R.string.compose_retry),
            onAction = { model.loadOlder(reader) },
        )

        rows.isEmpty() && (!page.loaded || page.more) -> LoadingState()

        rows.isEmpty() -> StateMessage(
            stringResource(if (scheduled) R.string.drafts_empty_scheduled else R.string.drafts_empty),
            icon = if (scheduled) Icons.Outlined.Schedule else Icons.Outlined.Drafts,
        )

        else -> {
            val list = rememberLazyListState()
            LoadOlderAtEnd(list, more) { model.loadOlder(reader) }
            ReadingList(Modifier.fillMaxSize(), state = list) {
                items(rows, key = { it.id }) { item ->
                    DraftRow(item, model.defaults, !model.acting, { edit(item.id) }) { action ->
                        model.apply(reader, item.id, action)
                    }
                    HorizontalDivider()
                }
                pageFooter(
                    model.loadingOlder,
                    if (model.olderFailure) TimelineFailure.NoAnswer else null,
                ) { model.loadOlder(reader) }
            }
        }
    }
}

private val PostDraft.kindIcon: ImageVector
    get() = when {
        article != null -> Icons.AutoMirrored.Outlined.Article
        poll != null -> Icons.Outlined.Poll
        media.isNotEmpty() -> Icons.Outlined.Image
        else -> Icons.Outlined.Notes
    }

/** What a draft is about in a line or two. One without words names its poll or its attachments. */
@Composable
internal fun draftExcerpt(draft: PostDraft): String {
    val title = draft.article?.title.orEmpty()
    val poll = draft.poll
    val words = listOf(draft.spoilerText, title, draft.text).firstOrNull { it.isNotBlank() }
    return when {
        words != null -> words.trim()

        poll != null -> stringResource(
            R.string.drafts_poll_excerpt,
            poll.options.filter { it.isNotBlank() }.joinToString(" / "),
        )

        draft.media.isNotEmpty() -> pluralStringResource(
            R.plurals.drafts_attachments,
            draft.media.size,
            draft.media.size,
        )

        else -> stringResource(R.string.drafts_blank)
    }
}

/** Why a schedule published nothing, by the reason that the API names. */
internal fun scheduleFailure(reason: String): Int = when (reason) {
    "restricted" -> R.string.schedule_restricted
    "reply_unavailable" -> R.string.schedule_reply
    "quote_unavailable" -> R.string.schedule_quote
    "media_unavailable" -> R.string.schedule_media
    "invalid" -> R.string.schedule_invalid
    "rejected" -> R.string.schedule_rejected
    else -> R.string.schedule_unknown
}

private val PublishDialog = rowDialogKind<String>("publish")
private val ScheduleDialog = rowDialogKind<String>("schedule")
private val DeleteDialog = rowDialogKind<String>("delete")

/** What the drafts of [page] open. */
@Composable
private fun DraftDialogs(page: DraftPage, defaults: PostingDefaults, act: (String, DraftAction) -> Unit) {
    val find = { id: String -> page.rows.find { it.id == id } }
    RowDialog(ScheduleDialog, page.loaded, find) { item, close ->
        ScheduleDialog(defaults, item.scheduled, { act(item.id, DraftAction.Schedule(it)) }, close)
    }
    RowDialog(PublishDialog, page.loaded, find) { item, close ->
        ConfirmDialog(
            title = stringResource(R.string.drafts_confirm_publish),
            confirm = stringResource(R.string.drafts_publish),
            onConfirm = {
                close()
                act(item.id, DraftAction.Publish)
            },
            onDismiss = close,
        )
    }
    RowDialog(DeleteDialog, page.loaded, find) { item, close ->
        ConfirmDialog(
            title = stringResource(R.string.drafts_confirm_delete),
            confirm = stringResource(R.string.drafts_delete),
            destructive = true,
            onConfirm = {
                close()
                act(item.id, DraftAction.Delete)
            },
            onDismiss = close,
        )
    }
}

@Composable
private fun DraftRow(
    item: ServerDraft,
    defaults: PostingDefaults,
    enabled: Boolean,
    edit: () -> Unit,
    act: (DraftAction) -> Unit,
) {
    val scheduled = item.scheduled
    val dialogs = rowDialogs()
    ListItem(
        modifier = Modifier.clickable(enabled = enabled, onClick = edit),
        leadingContent = { Icon(item.draft.kindIcon, null) },
        content = { Text(draftExcerpt(item.draft), maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Column {
                val time = if (scheduled == null) {
                    stringResource(R.string.drafts_updated, readerDate(item.updated))
                } else {
                    stringResource(R.string.drafts_scheduled, scheduleTime(scheduled, defaults.scheduleZone))
                }
                val marks = listOfNotNull(
                    time,
                    stringResource(R.string.compose_reply).takeIf { item.reply != null },
                    stringResource(item.draft.visibility.label).takeIf {
                        item.draft.visibility != PostVisibility.PUBLIC
                    },
                )
                Text(marks.joinToString(" · "))
                item.failure?.let {
                    Text(stringResource(scheduleFailure(it)), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        trailingContent = {
            Box {
                OverflowMenu(
                    listOfNotNull(
                        MenuAction(
                            stringResource(R.string.drafts_publish),
                            Icons.AutoMirrored.Outlined.Send,
                            enabled,
                        ) { dialogs.open(PublishDialog, item.id) },
                        MenuAction(
                            stringResource(
                                if (scheduled == null) R.string.drafts_schedule else R.string.drafts_reschedule,
                            ),
                            Icons.Outlined.Schedule,
                            enabled,
                        ) { dialogs.open(ScheduleDialog, item.id) },
                        MenuAction(
                            stringResource(R.string.drafts_unschedule),
                            Icons.Outlined.CancelScheduleSend,
                            enabled,
                        ) { act(DraftAction.Schedule(null)) }.takeIf { scheduled != null },
                    ),
                    listOf(
                        MenuAction(
                            stringResource(R.string.drafts_delete),
                            Icons.Outlined.Delete,
                            enabled,
                            destructive = true,
                        ) { dialogs.open(DeleteDialog, item.id) },
                    ),
                )
            }
        },
    )
}
