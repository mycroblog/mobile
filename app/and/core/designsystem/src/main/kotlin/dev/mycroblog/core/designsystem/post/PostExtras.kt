package dev.mycroblog.core.designsystem.post

import android.icu.text.CompactDecimalFormat
import android.icu.text.RelativeDateTimeFormatter
import android.text.format.DateUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import dev.mycroblog.core.designsystem.R
import dev.mycroblog.core.designsystem.rememberMinute
import dev.mycroblog.core.model.Article
import dev.mycroblog.core.model.PollChoice
import dev.mycroblog.core.model.PostPoll
import dev.mycroblog.core.model.PostVoiceRoom
import java.text.NumberFormat
import java.util.Locale

private val Sentence = TextStyle(textDirection = TextDirection.Content)

/** A count as short as a row needs it, such as 1.2K. */
@Composable
fun compactCount(count: Int): String {
    val locale = LocalConfiguration.current.locales[0]
    return remember(count, locale) {
        CompactDecimalFormat.getInstance(locale, CompactDecimalFormat.CompactStyle.SHORT).format(count.toLong())
    }
}

/** The title and summary that stand for an article, with the way to its body unless that follows. */
@Composable
internal fun ArticleHeading(article: Article, open: OpenAction?) {
    Column(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) { open?.let { onClick(it.label) { it.run() } } },
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(article.title, style = MaterialTheme.typography.titleMedium.merge(Sentence))
        if (article.summary.isNotBlank()) {
            Text(article.summary, style = MaterialTheme.typography.bodyMedium.merge(Sentence))
        }
        if (open != null) {
            Text(
                stringResource(R.string.post_read_article),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

/** A voice room that the post announces. */
@Composable
internal fun VoiceRoomRow(room: PostVoiceRoom, open: ((String) -> Unit)?) {
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.secondaryContainer) {
        Row(
            Modifier.fillMaxWidth()
                .then(if (open == null) Modifier else Modifier.clickable { open(room.id) })
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.Mic, null)
            Column(Modifier.weight(1f)) {
                Text(room.name, style = MaterialTheme.typography.titleSmall.merge(Sentence))
                val count = room.count ?: 0
                Text(
                    if (room.open) {
                        pluralStringResource(R.plurals.voice_participants, count, count)
                    } else {
                        stringResource(R.string.voice_ended)
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (open != null && room.open) {
                Text(
                    stringResource(R.string.voice_join),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

/** The part of [total] that chose this option, or null while the server keeps the result back. */
fun PollChoice.share(total: Int?): Float? {
    val count = votes ?: return null
    return if (total == null || total <= 0) 0f else (count.toFloat() / total).coerceIn(0f, 1f)
}

/**
 * A poll. Whoever can still answer it with [vote] chooses first; everyone else sees how it stands, as a bar behind
 * each option, with a mark on the own choice.
 */
@Composable
fun PollBlock(poll: PostPoll, vote: ((List<Int>) -> Unit)?) {
    val now = rememberMinute(poll.id)
    val closed = poll.expired || poll.expiresAt.let { it != null && it <= now }
    var selected by rememberSaveable(poll.id) { mutableStateOf(listOf<Int>()) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (vote != null && !poll.voted && !closed) {
            poll.options.forEachIndexed { index, option ->
                Choice(option.title, index in selected, poll.multiple) {
                    selected = when {
                        index in selected -> selected - index
                        poll.multiple -> selected + index
                        else -> listOf(index)
                    }
                }
            }
            FilledTonalButton({ vote(selected) }, enabled = selected.isNotEmpty()) {
                Text(stringResource(R.string.poll_vote))
            }
        } else {
            poll.options.forEach { option -> Result(option, option.share(poll.total)) }
        }
        val count = poll.voters ?: poll.votes
        val facts = listOfNotNull(
            count?.let {
                val people = if (poll.voters != null) R.plurals.poll_people else R.plurals.poll_votes
                pluralStringResource(people, it, it)
            },
            if (closed) {
                stringResource(R.string.poll_closed)
            } else {
                poll.expiresAt?.let { stringResource(R.string.poll_closes, untilTime(it, now)) }
            },
        )
        if (facts.isNotEmpty()) {
            Text(
                facts.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun Choice(title: String, chosen: Boolean, multiple: Boolean, choose: () -> Unit) {
    val action = if (multiple) {
        Modifier.toggleable(chosen, role = Role.Checkbox) { choose() }
    } else {
        Modifier.selectable(chosen, role = Role.RadioButton, onClick = choose)
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).then(action),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (multiple) Checkbox(chosen, null) else RadioButton(chosen, null)
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge.merge(Sentence))
    }
}

@Composable
private fun Result(option: PollChoice, share: Float?) {
    val locale = LocalConfiguration.current.locales[0]
    Box(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).semantics(mergeDescendants = true) {},
    ) {
        Surface(Modifier.matchParentSize(), color = MaterialTheme.colorScheme.surfaceContainerHighest) {}
        if (share != null && share > 0f) {
            Box(Modifier.matchParentSize()) {
                Surface(
                    Modifier.fillMaxWidth(share).fillMaxHeight(),
                    color = MaterialTheme.colorScheme.primaryContainer,
                ) {}
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                option.title,
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyLarge.merge(Sentence),
                fontWeight = if (option.chosen) FontWeight.SemiBold else null,
            )
            if (option.chosen) Icon(Icons.Filled.Check, stringResource(R.string.poll_own), Modifier.size(20.dp))
            if (share != null) Text(percent(share, locale), style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun percent(share: Float, locale: Locale): String =
    remember(share, locale) { NumberFormat.getPercentInstance(locale).format(share.toDouble()) }

/** How long it is until [time], as a part of a sentence: "in 3 hours". */
@Composable
private fun untilTime(time: Long, now: Long): String {
    val locale = LocalConfiguration.current.locales[0]
    return remember(time, now, locale) {
        val (amount, unit) = remaining(time - now)
        RelativeDateTimeFormatter.getInstance(locale)
            .format(amount.toDouble(), RelativeDateTimeFormatter.Direction.NEXT, unit)
    }
}

private fun remaining(millis: Long): Pair<Long, RelativeDateTimeFormatter.RelativeUnit> = when {
    millis >= 2 * DateUtils.DAY_IN_MILLIS ->
        millis / DateUtils.DAY_IN_MILLIS to RelativeDateTimeFormatter.RelativeUnit.DAYS

    millis >= 2 * DateUtils.HOUR_IN_MILLIS ->
        millis / DateUtils.HOUR_IN_MILLIS to RelativeDateTimeFormatter.RelativeUnit.HOURS

    else -> (millis / DateUtils.MINUTE_IN_MILLIS).coerceAtLeast(1) to RelativeDateTimeFormatter.RelativeUnit.MINUTES
}
