package dev.mycroblog.feature.timeline.impl

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import dev.mycroblog.core.designsystem.MycroblogTheme
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.Media
import dev.mycroblog.core.model.MediaType
import dev.mycroblog.core.model.PostContentParser
import dev.mycroblog.core.model.PostCounts
import dev.mycroblog.core.model.PostRecord
import dev.mycroblog.core.model.ServerAddress
import dev.mycroblog.core.model.TextRun
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.TimelinePost

/** In-memory fixtures for Studio. A preview has neither the network nor access to fixture files. */
class TimelineSamples : PreviewParameterProvider<PublicTimelineUiState> {
    private val initial = PublicTimelineUiState(server = ServerAddress.parse("my.example"), read = true)
    private val empty = initial.copy(loaded = true)
    private val author = Account("carol", listOf(TextRun("Carol")), "@carol@remote.example", null, emptyList(), null)
    private val cover = Media(MediaType.IMAGE, "A book cover", null, "LEHV6nWB2yk8pyo0adR*.7kCMdnj")
    private val review = PostRecord(
        id = "review",
        accountId = author.id,
        boostId = null,
        createdAt = 1_700_000_000_000L,
        url = null,
        contentWarning = listOf(TextRun("Book spoilers")),
        content = PostContentParser.parsePlainText("The butler did it.", emptyList()),
        sensitive = true,
        media = listOf(cover),
        omittedMediaCount = 0,
        edited = false,
        counts = PostCounts(replies = 1, boosts = 2, favourites = 3),
        emojis = emptyList(),
    )
    private val longPost = review.copy(
        id = "excerpt",
        contentWarning = null,
        content = PostContentParser.parsePlainText(
            "A footprint in the mud. A train that never came. An umbrella left behind. ".repeat(6),
            emptyList(),
        ),
        sensitive = false,
        media = emptyList(),
    )
    private val page = empty.copy(
        posts = listOf(review, longPost).map { TimelinePost(it.id, null, author, it) },
    )

    private val samples = listOf(
        "Content warning and long text" to page,
        "Image" to page.copy(openContent = setOf(review.id), shownMedia = setOf(review.id)),
        "Loading" to initial.copy(refreshing = true),
        "Empty" to empty,
        "Offline" to initial.copy(refreshFailure = TimelineFailure.NoAnswer),
    )

    override val values = samples.asSequence().map { it.second }

    override fun getDisplayName(index: Int): String = samples[index].first
}

@Preview
@Composable
private fun PublicTimelinePreview(@PreviewParameter(TimelineSamples::class) sample: PublicTimelineUiState) {
    TimelineSample(sample)
}

@Preview(name = "Dark", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Large text", fontScale = 2f)
@Composable
private fun TimelineAppearancePreview() {
    TimelineSample(TimelineSamples().values.first())
}

@Composable
private fun TimelineSample(sample: PublicTimelineUiState) {
    var state by remember(sample) { mutableStateOf(sample) }
    MycroblogTheme {
        PublicTimelineScreen(
            title = stringResource(R.string.local_timeline_title),
            uiState = state,
            onRefresh = {},
            onLoadOlder = {},
            onRetryOlder = {},
            onPositionRestored = {},
            onScrolled = { _, _ -> },
            onToggleContent = { id -> state = state.copy(openContent = state.openContent.toggle(id)) },
            onToggleMedia = { id -> state = state.copy(shownMedia = state.shownMedia.toggle(id)) },
        )
    }
}

private fun Set<String>.toggle(id: String): Set<String> = if (id in this) this - id else this + id
