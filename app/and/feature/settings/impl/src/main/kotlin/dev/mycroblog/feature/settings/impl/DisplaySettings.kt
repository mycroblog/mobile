package dev.mycroblog.feature.settings.impl

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.mycroblog.core.designsystem.Appearance
import dev.mycroblog.core.designsystem.ChoiceField
import dev.mycroblog.core.designsystem.LocalDeviceDisplay
import dev.mycroblog.core.designsystem.Motion
import dev.mycroblog.core.designsystem.PictureSize
import dev.mycroblog.core.designsystem.SectionHeader
import dev.mycroblog.core.designsystem.TextSize
import dev.mycroblog.core.designsystem.post.PostItem
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.PostContentParser
import dev.mycroblog.core.model.PostCounts
import dev.mycroblog.core.model.PostRecord
import dev.mycroblog.core.model.TextRun
import dev.mycroblog.core.model.TimelinePost

@Composable
internal fun DisplaySettings() {
    val display = LocalDeviceDisplay.current ?: return
    Column(Modifier.padding(bottom = 16.dp)) {
        ChoiceField(
            label = stringResource(R.string.tools_text_size),
            options = TextSize.entries,
            selected = display.textSize,
            name = { choice ->
                stringResource(
                    when (choice) {
                        TextSize.SYSTEM -> R.string.tools_system
                        TextSize.SMALL -> R.string.tools_small
                        TextSize.STANDARD -> R.string.tools_standard
                        TextSize.LARGE -> R.string.tools_large
                        TextSize.EXTRA_LARGE -> R.string.tools_extra_large
                    },
                )
            },
            onChoose = display::choose,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        SwitchRow(
            title = stringResource(R.string.tools_compact_posts),
            checked = display.compactPosts,
            modifier = Modifier.testTag("compact-posts"),
            supporting = stringResource(R.string.tools_compact_posts_hint),
            onChange = display::chooseCompactPosts,
        )
        SamplePost(display.compactPosts)
        SectionHeader(stringResource(R.string.tools_pictures))
        Segments(PictureSize.entries, display.pictureSize, display::choose) { choice ->
            stringResource(
                when (choice) {
                    PictureSize.LARGE -> R.string.tools_large
                    PictureSize.SMALL -> R.string.tools_small
                },
            )
        }
        SectionHeader(stringResource(R.string.tools_theme))
        Segments(Appearance.entries, display.appearance, display::choose) { choice ->
            stringResource(
                when (choice) {
                    Appearance.SYSTEM -> R.string.tools_system
                    Appearance.LIGHT -> R.string.tools_light
                    Appearance.DARK -> R.string.tools_dark
                },
            )
        }
        SectionHeader(stringResource(R.string.tools_motion))
        Segments(Motion.entries, display.motion, display::choose) { choice ->
            stringResource(
                when (choice) {
                    Motion.SYSTEM -> R.string.tools_system
                    Motion.REDUCE -> R.string.tools_reduce
                    Motion.ALLOW -> R.string.tools_allow
                },
            )
        }
    }
}

/** A post in the chosen text size, as a timeline shows it: [compact] without its counts. */
@Composable
private fun SamplePost(compact: Boolean) {
    val text = stringResource(R.string.tools_text_size_sample)
    val post = remember(text) {
        val author = Account("sample", listOf(TextRun("mycroblog")), "@mycroblog", null, emptyList(), null)
        val record = PostRecord(
            id = "sample",
            accountId = author.id,
            boostId = null,
            createdAt = System.currentTimeMillis(),
            url = null,
            contentWarning = null,
            content = PostContentParser.parsePlainText(text, emptyList()),
            sensitive = false,
            media = emptyList(),
            omittedMediaCount = 0,
            edited = false,
            counts = PostCounts(replies = 1, boosts = 2, favourites = 3),
            emojis = emptyList(),
        )
        TimelinePost(record.id, null, author, record)
    }
    OutlinedCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        PostItem(
            post,
            contentOpen = false,
            onToggleContent = {},
            mediaShown = false,
            onToggleMedia = {},
            compact = compact,
        )
    }
}

@Composable
private fun <T> Segments(options: List<T>, selected: T, choose: (T) -> Unit, label: @Composable (T) -> String) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        options.forEachIndexed { index, option ->
            SegmentedButton(
                selected = option == selected,
                onClick = { choose(option) },
                shape = SegmentedButtonDefaults.itemShape(index, options.size),
            ) { Text(label(option)) }
        }
    }
}
