package dev.mycroblog.feature.profile.impl

import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.designsystem.MotionImage
import dev.mycroblog.core.model.ContentBlock
import dev.mycroblog.core.model.SocialProfile
import dev.mycroblog.core.social.plain
import dev.mycroblog.feature.events.api.EventKey
import dev.mycroblog.feature.profile.api.AccountProfileKey
import dev.mycroblog.feature.voice.api.VoiceRoomKey
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
internal fun ProfileBanner(url: String?) {
    if (url != null) {
        MotionImage(
            url,
            null,
            Modifier.fillMaxWidth().heightIn(max = 152.dp).aspectRatio(3f),
            contentScale = ContentScale.Crop,
        )
    }
}

@Composable
internal fun ProfileMetadata(profile: SocialProfile, navigate: (NavKey) -> Unit) {
    val data = profile.details
    val zone = dev.mycroblog.core.designsystem.LocalTimeZone.current.toZoneId()
    val style = MaterialTheme.typography.labelLarge
    if (data.unavailable) Text(stringResource(R.string.profile_unavailable))
    data.movedId?.let {
        TextButton(onClick = { navigate(AccountProfileKey(it)) }) {
            Text(stringResource(R.string.profile_moved, data.movedHandle.orEmpty()))
        }
    }
    if (data.locked) Text(stringResource(R.string.profile_locked), style = style)
    if (data.bot) Text(stringResource(R.string.profile_automated), style = style)
    if (data.badges.isNotEmpty()) Text(data.badges.joinToString(" · "), style = style)
    data.joined?.let {
        val date = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withZone(zone)
        Text(stringResource(R.string.profile_joined, date.format(Instant.parse(it))), style = style)
    }
    data.posts?.let { Text(stringResource(R.string.profile_totals, it, data.requests ?: 0L), style = style) }
    ProfileText(profile.bio)
    for (field in data.fields) {
        Text(field.name, style = style)
        ProfileText(field.value)
    }
    data.room?.let {
        TextButton(onClick = { navigate(VoiceRoomKey(it.id)) }) {
            Text(stringResource(R.string.profile_room, it.role, it.name, it.participants))
        }
    }
    if (data.events.isNotEmpty()) Text(stringResource(R.string.profile_upcoming), style = style)
    for (event in data.events) {
        val date = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withZone(zone)
        TextButton(onClick = { navigate(EventKey(event.id)) }) {
            val starts = event.starts?.let { date.format(Instant.parse(it)) }
                ?: stringResource(R.string.profile_event_poll)
            Text(event.title + " · " + starts)
        }
    }
}

@Composable
private fun ProfileText(blocks: List<ContentBlock>) {
    val styles = TextLinkStyles(style = SpanStyle(color = MaterialTheme.colorScheme.primary))
    for (block in blocks) {
        Text(
            buildAnnotatedString {
                for (run in block.runs) {
                    val text = listOf(run).plain()
                    val href = run.link?.href
                    if (href != null && (href.startsWith("https://") || href.startsWith("http://"))) {
                        withLink(LinkAnnotation.Url(href, styles)) { append(text) }
                    } else {
                        append(text)
                    }
                }
            },
        )
    }
}
