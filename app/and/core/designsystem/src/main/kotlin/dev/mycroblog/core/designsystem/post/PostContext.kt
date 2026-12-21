package dev.mycroblog.core.designsystem.post

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.mycroblog.core.designsystem.R
import dev.mycroblog.core.model.CustomEmoji
import dev.mycroblog.core.model.EmojiRun
import dev.mycroblog.core.model.PostQuote
import dev.mycroblog.core.model.PostReaction
import dev.mycroblog.core.model.PostRecord
import dev.mycroblog.core.model.SocialAction

@Composable
fun ReactionGlyph(reaction: PostReaction) {
    ReactionGlyph(reaction.shortcode?.let { ":$it:" } ?: reaction.name, reaction.emoji)
}

@Composable
fun ReactionGlyph(code: String, emoji: CustomEmoji?) {
    if (emoji != null) {
        RunsText(
            listOf(EmojiRun(emoji.shortcode)),
            listOf(emoji),
            modifier = Modifier.widthIn(max = 108.dp),
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
        )
    } else {
        Text(
            code,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
        )
    }
}

@Composable
fun ReactionChips(post: PostRecord, enabled: Boolean = true, send: ((SocialAction) -> Unit)? = null) {
    if (post.reactions.isEmpty()) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        post.reactions.forEach { reaction ->
            val action = reaction.action(post.id)
            val hint = when {
                send == null || action == null -> reaction.name
                reaction.me -> stringResource(R.string.reaction_undo, reaction.name)
                else -> stringResource(R.string.reaction_add, reaction.name)
            }
            FilterChip(
                selected = reaction.me,
                enabled = enabled && send != null && action != null,
                onClick = { if (action != null) send?.invoke(action) },
                leadingIcon = { ReactionGlyph(reaction) },
                label = { Text(reaction.count.toString()) },
                modifier = Modifier.testTag("reaction-${post.id}-${reaction.name}").semantics {
                    contentDescription = "$hint · ${reaction.count}"
                },
            )
        }
    }
}

@Composable
fun QuotePreview(quote: PostQuote, open: ((String) -> Unit)? = null) {
    var revealed by remember(quote) { mutableStateOf(false) }
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val author = quote.author
            val id = quote.id
            if (author == null || id == null) {
                val label = when (quote.state) {
                    "pending" -> R.string.quote_waiting
                    "revoked", "rejected" -> R.string.quote_denied
                    "deleted" -> R.string.quote_deleted
                    else -> R.string.quote_unavailable
                }
                Text(stringResource(label))
            } else if (quote.hidden && !revealed) {
                val label = when {
                    quote.state == "muted_account" -> stringResource(R.string.quote_muted)
                    quote.state == "blocked_domain" -> stringResource(R.string.quote_domain)
                    quote.filter != null -> stringResource(R.string.quote_filtered, quote.filter.orEmpty())
                    quote.warning != null -> stringResource(R.string.quote_warning, quote.warning.orEmpty())
                    else -> stringResource(R.string.quote_sensitive)
                }
                TextButton(onClick = { revealed = true }) { Text(label) }
            } else {
                RunsText(author.displayName, author.emojis, style = MaterialTheme.typography.titleSmall, maxLines = 1)
                author.handle?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                }
                if (quote.text.isNotEmpty()) Text(quote.text, maxLines = 6)
                if (quote.mediaCount > 0) Text(stringResource(R.string.quote_media, quote.mediaCount))
                FlowRow {
                    if (open != null) {
                        TextButton(onClick = { open(id) }) { Text(stringResource(R.string.quote_open)) }
                    }
                    if (quote.hidden) {
                        TextButton(onClick = { revealed = false }) { Text(stringResource(R.string.post_show_less)) }
                    }
                }
            }
        }
    }
}
