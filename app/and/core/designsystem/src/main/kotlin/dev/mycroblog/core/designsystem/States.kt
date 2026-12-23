package dev.mycroblog.core.designsystem

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import dev.mycroblog.core.model.TimelineFailure
import kotlinx.coroutines.flow.distinctUntilChanged

/** A sentence takes the direction of its own words, whatever the layout's direction. */
private val Sentence = TextStyle(textDirection = TextDirection.Content)

/** What went wrong with a request, for a person to read. */
@Composable
fun failureMessage(failure: TimelineFailure): String = when (failure) {
    TimelineFailure.NoAnswer -> stringResource(R.string.state_no_answer)
    TimelineFailure.Unexpected -> stringResource(R.string.state_unexpected)
    is TimelineFailure.Problem -> failure.title
    is TimelineFailure.RateLimited -> stringResource(R.string.state_rate_limited)
    TimelineFailure.NotOffered -> stringResource(R.string.state_not_offered)
}

/** The first load of a screen, in its middle. */
@Composable
fun LoadingState(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
}

/**
 * What a screen says in its middle instead of content: that it is empty, or what to do first. It scrolls, so that a
 * pull to refresh around it works.
 */
@Composable
fun StateMessage(
    title: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    message: String? = null,
    action: String? = null,
    actionEnabled: Boolean = true,
    onAction: () -> Unit = {},
    secondary: String? = null,
    onSecondary: () -> Unit = {},
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .readingColumn()
            .padding(24.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(title, style = MaterialTheme.typography.titleMedium.merge(Sentence), textAlign = TextAlign.Center)
        if (message != null) {
            Text(
                message,
                style = MaterialTheme.typography.bodyMedium.merge(Sentence),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        if (action != null) Button(onClick = onAction, enabled = actionEnabled) { Text(action) }
        if (secondary != null) OutlinedButton(onClick = onSecondary) { Text(secondary) }
    }
}

/** A screen that has nothing to show because its first load failed. */
@Composable
fun FailureState(failure: TimelineFailure, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    StateMessage(
        title = failureMessage(failure),
        modifier = modifier,
        action = stringResource(R.string.state_retry),
        onAction = onRetry,
    )
}

/** A failed refresh above content that is still shown. */
@Composable
fun FailureBanner(failure: TimelineFailure, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    Surface(modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.errorContainer) {
        Row(
            Modifier.readingColumn().padding(start = 16.dp, top = 4.dp, end = 8.dp, bottom = 4.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                failureMessage(failure),
                Modifier.weight(1f).padding(vertical = 8.dp),
                style = MaterialTheme.typography.bodyMedium.merge(Sentence),
            )
            TextButton(onClick = onRetry) { Text(stringResource(R.string.state_retry)) }
        }
    }
}

/** The heading of a group of rows. */
@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier.fillMaxWidth().padding(start = 16.dp, top = 24.dp, end = 16.dp, bottom = 8.dp)
            .semantics { heading() },
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
    )
}

/**
 * Loads the next page as the reader nears the end of a list. [canLoad] is whether an older page exists, none is
 * loading and the last one did not fail: a failed page waits for the retry of [pageFooter].
 */
@Composable
fun LoadOlderAtEnd(list: LazyListState, canLoad: Boolean, onLoadOlder: () -> Unit) {
    val load by rememberUpdatedState(onLoadOlder)
    LaunchedEffect(list, canLoad) {
        if (!canLoad) return@LaunchedEffect
        snapshotFlow {
            val last = list.layoutInfo.visibleItemsInfo.lastOrNull()?.index
            last != null && last >= list.layoutInfo.totalItemsCount - OLDER_THRESHOLD
        }.distinctUntilChanged().collect { nearEnd -> if (nearEnd) load() }
    }
}

/** Tells the keys of the entries on the screen, whenever they are others. */
@Composable
fun ReadingPlace(list: LazyListState, onPlace: (List<String>) -> Unit) {
    val tell by rememberUpdatedState(onPlace)
    LaunchedEffect(list) {
        snapshotFlow { list.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String } }
            .distinctUntilChanged().collect { if (it.isNotEmpty()) tell(it) }
    }
}

/** The end of a list of pages: the progress of the next page, or why it failed with a retry. */
fun LazyListScope.pageFooter(loading: Boolean, failure: TimelineFailure?, onRetry: () -> Unit) {
    if (!loading && failure == null) return
    item(key = "page-footer", contentType = "page-footer") {
        Column(
            Modifier.fillMaxWidth().padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (failure == null) {
                CircularProgressIndicator()
            } else {
                Text(
                    failureMessage(failure),
                    style = MaterialTheme.typography.bodyMedium.merge(Sentence),
                    textAlign = TextAlign.Center,
                )
                OutlinedButton(onClick = onRetry) { Text(stringResource(R.string.state_retry)) }
            }
        }
    }
}

private const val OLDER_THRESHOLD = 5
