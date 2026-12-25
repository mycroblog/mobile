package dev.mycroblog.core.designsystem.post

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.mycroblog.core.designsystem.Avatar
import dev.mycroblog.core.designsystem.LocalRevealedRow
import dev.mycroblog.core.designsystem.MotionImage
import dev.mycroblog.core.designsystem.R
import dev.mycroblog.core.designsystem.relativeTime
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.ContentRun
import dev.mycroblog.core.model.PostLink
import dev.mycroblog.core.model.RunLink
import dev.mycroblog.core.model.TextRun
import dev.mycroblog.core.model.TimelinePost
import dev.mycroblog.core.model.inApp

/**
 * A post as every list of posts shows it (#41): who boosted it, its author and time, its content warning, its content
 * with links and custom emoji, its media, and its counts. The header is one element for accessibility services, and
 * the content another, so that its links stay reachable.
 *
 * The reader opens a content warning with [onToggleContent] ([contentOpen]), and shows sensitive media with
 * [onToggleMedia] ([mediaShown]); both are screen state, kept apart from the post.
 *
 * A tap on the post, but not on a link or a button in it, opens its thread ([onOpen]), and a tap on a medium shown
 * opens the media full screen ([onOpenMedia], with the medium's index). The [focused] post, the one a thread was
 * opened for, shows its full time. A reply in a thread at [replyLevel] (1 for a direct reply, 0 for none) says its
 * level to accessibility services, which do not see its indent.
 *
 * A poll can be answered with [onVote], and a voice room is entered with [onOpenVoice]. The focused article shows its
 * body in [article]. A mention or a hashtag in the text opens with [onOpenLink]; every other link, and all without
 * it, opens through the LocalUriHandler. The counts stand beside the [inlineActions], which draw them; without any,
 * they have their line.
 *
 * A [compact] post (#246) has neither the counts nor a row of actions: its [inlineActions] draw what is left of them,
 * and its actions come out with a [swipe] while its content is shown. Without a [swipe] it has none.
 */
@Composable
fun PostItem(
    post: TimelinePost,
    contentOpen: Boolean,
    onToggleContent: () -> Unit,
    mediaShown: Boolean,
    onToggleMedia: () -> Unit,
    modifier: Modifier = Modifier,
    onOpen: (() -> Unit)? = null,
    onOpenMedia: ((Int) -> Unit)? = null,
    focused: Boolean = false,
    replyLevel: Int = 0,
    onOpenQuote: ((String) -> Unit)? = null,
    onProfile: (() -> Unit)? = null,
    inlineActions: (@Composable () -> Unit)? = null,
    onVote: ((List<Int>) -> Unit)? = null,
    onOpenVoice: ((String) -> Unit)? = null,
    onOpenLink: ((PostLink) -> Unit)? = null,
    article: (@Composable () -> Unit)? = null,
    compact: Boolean = false,
    swipe: PostSwipe? = null,
) {
    val filter = post.post.filterLabel
    // The stored CW choice is independent of each visit's filter reveal. The thread manages
    // the focused row together with its actions; ordinary rows keep this state locally.
    val revealed = remember(post.id, filter) { mutableStateOf(false) }
    val filteredRow = filter != null && !focused
    val expanded = if (filteredRow) revealed.value else contentOpen
    val toggle = if (filteredRow) ({ revealed.value = !revealed.value }) else onToggleContent
    if (filter != null && !expanded) {
        // Keep both the author and all post actions out of the accessibility tree until revealed.
        Column(modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(stringResource(R.string.post_filtered, filter))
            OutlinedButton(onClick = toggle) { Text(stringResource(R.string.post_show_more)) }
        }
        return
    }
    val warning = post.contentWarning
    val shown = warning == null || expanded
    dev.mycroblog.core.designsystem.MotionRegion(post.id, modifier) { input ->
        val openLabel = stringResource(R.string.post_open_thread)
        val level = if (replyLevel > 0) stringResource(R.string.post_reply_level, replyLevel) else null
        val body: @Composable (Modifier, RowSemantics?) -> Unit = { row, more ->
            Column(
                modifier = row.padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val open = onOpen?.let { OpenAction(openLabel, it) }
                post.boostedBy?.let { BoostedBy(it) }
                Header(post, open, focused, level, onProfile, more, swipe?.marks.orEmpty().takeIf { compact }.orEmpty())
                if (warning != null) {
                    ContentWarning(warning, post, expanded, toggle)
                } else if (filter != null) {
                    OutlinedButton(onClick = toggle) { Text(stringResource(R.string.post_show_less)) }
                }
                if (shown) {
                    val articleSummary = post.post.article
                    if (articleSummary != null) {
                        ArticleHeading(articleSummary, open.takeIf { article == null })
                    } else if (post.content.isNotEmpty()) {
                        WithLinks(post, onOpenLink) { Content(post, open, more) }
                    }
                    post.post.poll?.let { PollBlock(it, onVote) }
                    post.post.voiceRoom?.let { VoiceRoomRow(it, onOpenVoice) }
                    post.post.card?.let { card ->
                        PostLinkPreview(card, post.post.sensitive, mediaShown, onToggleMedia)
                    }
                    post.post.quote?.let { QuotePreview(it, onOpenQuote) }
                    if (post.hasUnshownContent) UnshownContent(post.url)
                    if (post.media.isNotEmpty()) {
                        MediaGrid(
                            media = post.media,
                            sensitive = post.post.sensitive,
                            covered = post.post.sensitive && !mediaShown,
                            onToggle = onToggleMedia,
                            onOpen = onOpenMedia,
                        )
                    }
                    article?.let { WithLinks(post, onOpenLink, it) }
                    if (post.omittedMediaCount > 0) {
                        Text(
                            text = pluralStringResource(
                                R.plurals.post_omitted_media,
                                post.omittedMediaCount,
                                post.omittedMediaCount,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (focused) FullTime(post.createdAt)
                if (!compact && (inlineActions == null || !shown)) Counts(post)
                if (shown) {
                    if (inlineActions == null) ReactionChips(post.post) else inlineActions()
                }
            }
        }
        when {
            !compact -> body(input.fillMaxWidth().then(if (onOpen != null) Modifier.onTaps(onOpen) else Modifier), null)

            // A post whose content is hidden has no actions, as its row of actions is hidden with it.
            swipe != null && shown -> SwipeRow(post.id, swipe, onOpen, input.fillMaxWidth()) { row, tap, press, more ->
                body(Modifier.fillMaxWidth().then(row).onTaps(tap, press), more)
            }

            else -> {
                val rows = LocalRevealedRow.current
                val touch = remember { TouchElsewhere() }
                val taps = if (onOpen != null) Modifier.onTaps({ if (!touch.closed) onOpen() }) else Modifier
                body(
                    input.fillMaxWidth().testTag("compact-post-${post.id}").closingRevealed(rows, post.id, touch)
                        .then(taps),
                    null,
                )
            }
        }
    }
}

/** What opens a post's thread, for the elements accessibility services offer it on. */
internal class OpenAction(val label: String, private val onOpen: () -> Unit) {
    fun run(): Boolean {
        onOpen()
        return true
    }
}

/**
 * A tap anywhere on a post that no link or button in it takes, with the ripple of a press, and a long press at a point
 * of it where the post has one. It adds no semantics, so that the header and the content stay elements of their own;
 * they carry the actions for accessibility services.
 */
@Composable
private fun Modifier.onTaps(onTap: () -> Unit, onLongPress: ((Offset) -> Unit)? = null): Modifier {
    val interactions = remember { MutableInteractionSource() }
    val tap by rememberUpdatedState(onTap)
    val press by rememberUpdatedState(onLongPress)
    return indication(interactions, ripple()).pointerInput(onLongPress != null) {
        detectTapGestures(
            onLongPress = if (press == null) null else ({ point -> press?.invoke(point) }),
            onPress = { offset ->
                val pressed = PressInteraction.Press(offset)
                interactions.emit(pressed)
                val released = tryAwaitRelease()
                interactions.emit(if (released) PressInteraction.Release(pressed) else PressInteraction.Cancel(pressed))
            },
            onTap = { tap() },
        )
    }
}

/** The date and time a post was posted, in full, as the post a thread was opened for shows it. */
@Composable
private fun FullTime(createdAt: Long) {
    val time = dev.mycroblog.core.designsystem.readerDate(createdAt)
    Text(time, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun BoostedBy(booster: Account) {
    val template = stringResource(R.string.post_boosted_by, NAME_SLOT)
    val runs = remember(template, booster) { template.aroundName(booster.displayName) }
    Row(
        modifier = Modifier.semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Outlined.Repeat,
            contentDescription = null,
            modifier = Modifier.padding(start = 24.dp).size(16.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        RunsText(
            runs = runs,
            emojis = booster.emojis,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

/** The runs of a string that names someone, with their [name]'s runs in the place of [NAME_SLOT]. */
private fun String.aroundName(name: List<ContentRun>): List<ContentRun> {
    val at = indexOf(NAME_SLOT)
    if (at < 0) return listOf(TextRun(this))
    val before = substring(0, at)
    val after = substring(at + NAME_SLOT.length)
    return listOfNotNull(before.takeIf { it.isNotEmpty() }?.let(::TextRun)) + name +
        listOfNotNull(after.takeIf { it.isNotEmpty() }?.let(::TextRun))
}

private const val NAME_SLOT = "\u0000"

@Composable
private fun Header(
    post: TimelinePost,
    open: OpenAction?,
    focused: Boolean,
    level: String?,
    onProfile: (() -> Unit)?,
    more: RowSemantics?,
    marks: List<PostMark>,
) {
    val author = post.author
    Row(
        modifier = Modifier.semantics(mergeDescendants = true) {
            open?.let { onClick(it.label) { it.run() } }
            level?.let { stateDescription = it }
            offer(more)
        },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val profile = if (onProfile == null) {
            Modifier
        } else {
            Modifier.clickable(onClickLabel = stringResource(R.string.post_open_profile), onClick = onProfile)
        }
        Row(
            modifier = Modifier.weight(1f).then(profile).heightIn(min = 48.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Avatar(author.avatar)
            Column(Modifier.weight(1f)) {
                RunsText(
                    runs = author.displayName,
                    emojis = author.emojis,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                )
                author.handle?.let {
                    Text(
                        text = it,
                        // A handle reads left to right in every language.
                        style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Ltr),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Column(horizontalAlignment = Alignment.End) {
            // The focused post shows its full time under its content instead.
            if (!focused) {
                val time = @Composable {
                    Text(
                        relativeTime(post.createdAt),
                        maxLines = 1,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (marks.isEmpty()) {
                    time()
                } else {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Marks(marks, post.id)
                        time()
                    }
                }
            }
            if (post.edited) {
                Text(
                    text = stringResource(R.string.post_edited),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ContentWarning(warning: List<ContentRun>, post: TimelinePost, open: Boolean, onToggle: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        // The indicator and the warning are one element, read as "Content warning" and the warning's text.
        Row(
            modifier = Modifier.semantics(mergeDescendants = true) {},
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Outlined.WarningAmber,
                contentDescription = stringResource(R.string.post_content_warning),
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            RunsText(
                runs = warning,
                emojis = post.post.emojis,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyLarge,
            )
        }
        val toggle = stringResource(if (open) R.string.post_show_less else R.string.post_show_more)
        OutlinedButton(onClick = onToggle, modifier = Modifier.buttonSemantics(toggle, onToggle)) {
            Text(toggle)
        }
    }
}

/** The line of a post that has a part this app does not show yet, with the action that opens the post's [url]. */
@Composable
private fun UnshownContent(url: String?) {
    val uriHandler = LocalUriHandler.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = stringResource(R.string.post_unshown_content),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (url != null) {
            val open = stringResource(R.string.post_open_on_server)
            val onOpen = { uriHandler.openUri(url) }
            TextButton(onClick = onOpen, modifier = Modifier.buttonSemantics(open, onOpen)) {
                Text(open)
            }
        }
    }
}

/** Has the text in [content] open the links of [post] with [onOpenLink] where the app can show what they lead to. */
@Composable
private fun WithLinks(post: TimelinePost, onOpenLink: ((PostLink) -> Unit)?, content: @Composable () -> Unit) {
    val browser = LocalUriHandler.current
    val current by rememberUpdatedState(onOpenLink)
    val open = remember(browser, post.post) {
        { link: RunLink ->
            val target = post.post.inApp(link)
            val inApp = current
            if (target == null || inApp == null) browser.openUri(link.href) else inApp(target)
        }
    }
    CompositionLocalProvider(LocalOpenLink provides open, content = content)
}

@Composable
private fun Content(post: TimelinePost, open: OpenAction?, more: RowSemantics?) {
    val colors = postTextColors()
    val openLink = LocalOpenLink.current
    val text = remember(post.content, colors, openLink) { postAnnotatedString(post.content, colors, openLink) }
    // Its own element for accessibility services, which offer its links. It is as wide as the post, so that a
    // paragraph aligns to the start of its own direction: a right-to-left paragraph to the right.
    Text(
        text = text,
        modifier = Modifier.fillMaxWidth().semantics {
            open?.let { onClick(it.label) { it.run() } }
            offer(more)
        },
        // Each paragraph takes the direction of its own words, whatever the layout's direction.
        style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
        inlineContent = rememberEmojiContent(post.post.emojis),
    )
}

@Composable
private fun Counts(post: TimelinePost) {
    val counts = post.counts
    val resources = LocalResources.current
    val description = listOf(
        resources.getQuantityString(R.plurals.post_replies, counts.replies, counts.replies),
        resources.getQuantityString(R.plurals.post_boosts, counts.boosts, counts.boosts),
        resources.getQuantityString(R.plurals.post_favourites, counts.favourites, counts.favourites),
    ).joinToString(", ")
    Row(
        modifier = Modifier.clearAndSetSemantics { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Count(Icons.AutoMirrored.Outlined.Reply, counts.replies)
        Spacer(Modifier.width(24.dp))
        Count(Icons.Outlined.Repeat, counts.boosts)
        Spacer(Modifier.width(24.dp))
        Count(Icons.Outlined.StarBorder, counts.favourites)
    }
}

@Composable
private fun Count(icon: ImageVector, count: Int) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        val color = MaterialTheme.colorScheme.onSurfaceVariant
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp), tint = color)
        Text(compactCount(count), style = MaterialTheme.typography.labelMedium, color = color)
    }
}

@Composable
private fun PostLinkPreview(
    card: dev.mycroblog.core.model.PostLinkCard,
    sensitive: Boolean,
    shown: Boolean,
    toggle: () -> Unit,
) {
    val handler = LocalUriHandler.current
    val small = dev.mycroblog.core.designsystem.LocalReaderOptions.current.smallCards
    val hidden = sensitive && !shown
    val preview = remember(card, small, hidden) { card.preview(small, hidden) }
    OutlinedCard(onClick = { handler.openUri(card.url) }, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            preview.banner?.let {
                MotionImage(it, card.alt, Modifier.fillMaxWidth().heightIn(max = 260.dp))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                preview.thumbnail?.let {
                    MotionImage(
                        it,
                        card.alt,
                        Modifier.size(72.dp).clip(RoundedCornerShape(6.dp)),
                        contentScale = ContentScale.Crop,
                    )
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        preview.title,
                        style = MaterialTheme.typography.titleSmall,
                        textAlign = TextAlign.Start,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    preview.summary?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = TextAlign.Start,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    preview.site?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Start,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
    if (sensitive && card.image != null) {
        TextButton(onClick = toggle) {
            Text(stringResource(if (shown) R.string.post_show_less else R.string.post_show_more))
        }
    }
}
