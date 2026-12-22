package dev.mycroblog.feature.profile.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MoveUp
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.designsystem.Avatar
import dev.mycroblog.core.designsystem.HandleText
import dev.mycroblog.core.designsystem.LocalTimeZone
import dev.mycroblog.core.designsystem.MotionImage
import dev.mycroblog.core.designsystem.SectionHeader
import dev.mycroblog.core.designsystem.post.BlocksText
import dev.mycroblog.core.designsystem.post.RunsText
import dev.mycroblog.core.model.ActionKind
import dev.mycroblog.core.model.ProfileDetails
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialAction
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.model.SocialProfile
import dev.mycroblog.core.model.SocialRelation
import dev.mycroblog.core.social.FollowButton
import dev.mycroblog.core.social.FollowFailure
import dev.mycroblog.core.social.SocialViewModel
import dev.mycroblog.feature.events.api.EventKey
import dev.mycroblog.feature.profile.api.AccountProfileKey
import dev.mycroblog.feature.profile.api.ConnectionsKey
import dev.mycroblog.feature.profile.api.ProfileFeedKey
import dev.mycroblog.feature.profile.api.ProfileToolsKey
import dev.mycroblog.feature.timeline.api.ComposeKey
import dev.mycroblog.feature.voice.api.VoiceRoomKey
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
internal fun ProfileHeader(
    reader: ReaderContext,
    profile: SocialProfile,
    model: SocialViewModel,
    navigate: (NavKey) -> Unit,
    edit: () -> Unit,
) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 600.dp).padding(bottom = 8.dp)) {
            Pictures(profile)
            Column(
                Modifier.padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Names(profile)
                if (profile.account.id == reader.accountId) {
                    OwnActions(profile, navigate, edit)
                } else {
                    profile.relation?.let { OtherActions(reader, profile, it, model, navigate) }
                }
                Notices(profile, navigate, edit)
                if (profile.bio.isNotEmpty()) BlocksText(profile.bio, profile.account.emojis)
                Fields(profile)
                Joined(profile.details)
                Counts(profile, navigate)
            }
            Activity(profile.details, navigate)
        }
    }
}

@Composable
private fun Pictures(profile: SocialProfile) {
    Box(Modifier.fillMaxWidth()) {
        Box(
            Modifier.padding(bottom = 48.dp).fillMaxWidth().aspectRatio(3f)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        ) {
            profile.details.header?.let {
                MotionImage(it, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
            }
        }
        Avatar(
            profile.account.avatar,
            Modifier.align(Alignment.BottomStart).padding(start = 12.dp)
                .background(MaterialTheme.colorScheme.surface, CircleShape).padding(4.dp),
            size = 88.dp,
        )
    }
}

@Composable
private fun Names(profile: SocialProfile) {
    val details = profile.details
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        RunsText(
            profile.account.displayName,
            profile.account.emojis,
            style = MaterialTheme.typography.headlineSmall,
        )
        profile.account.handle?.let { HandleText(it) }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (profile.relation?.followedBy == true) Label(stringResource(R.string.profile_follows_you))
            if (profile.relation?.muting == true) Label(stringResource(R.string.profile_muted))
            if (profile.relation?.blocking == true) Label(stringResource(R.string.profile_blocked))
            if (details.locked) Label(stringResource(R.string.profile_locked), Icons.Outlined.Lock)
            if (details.bot) Label(stringResource(R.string.profile_automated), Icons.Outlined.SmartToy)
            for (badge in details.badges) Label(badge)
        }
    }
}

@Composable
private fun Label(text: String, icon: ImageVector? = null) {
    Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.secondaryContainer) {
        Row(
            Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) Icon(icon, null, Modifier.size(16.dp))
            Text(text, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun OwnActions(profile: SocialProfile, navigate: (NavKey) -> Unit, edit: () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilledTonalButton(onClick = edit, enabled = profile.editor != null) {
            Text(stringResource(R.string.profile_edit))
        }
        OutlinedButton(onClick = { navigate(ProfileToolsKey) }) { Text(stringResource(R.string.community_tools)) }
    }
}

@Composable
private fun OtherActions(
    reader: ReaderContext,
    profile: SocialProfile,
    relation: SocialRelation,
    model: SocialViewModel,
    navigate: (NavKey) -> Unit,
) {
    val account = profile.account
    val details = profile.details
    val remote = account.handle.orEmpty().count { it == '@' } > 1
    if (remote) LaunchedEffect(reader) { model.checkSearch(reader) }
    val allowed = !remote || model.options?.remoteFollows != false
    if (relation.blocking) {
        OutlinedButton(
            onClick = { model.act(reader, SocialAction(ActionKind.UNBLOCK, account.id)) },
            enabled = !model.sending(reader, account.id),
        ) { Text(stringResource(R.string.profile_unblock)) }
        return
    }
    if (details.unavailable) return
    Column {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // A moved account takes no new followers, but one can still leave it.
            if (details.movedId == null || relation.following || relation.requested) {
                FollowButton(
                    reader,
                    account,
                    relation,
                    model,
                    main = true,
                    locked = details.locked,
                    allowed = allowed && details.movedId == null,
                )
            }
            if (details.movedId == null) {
                OutlinedButton(
                    onClick = {
                        navigate(ComposeKey(reader.origin, checkNotNull(reader.accountId), directTo = account.id))
                    },
                ) { Text(stringResource(R.string.profile_message)) }
            }
        }
        FollowFailure(reader, account.id, model)
        if (!allowed && !relation.following) {
            Text(
                stringResource(R.string.community_federation),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun Notices(profile: SocialProfile, navigate: (NavKey) -> Unit, edit: () -> Unit) {
    val details = profile.details
    if (details.unavailable) {
        Text(stringResource(R.string.profile_unavailable), color = MaterialTheme.colorScheme.error)
    }
    details.movedId?.let { moved ->
        Card(onClick = { navigate(AccountProfileKey(moved)) }) {
            Row(
                Modifier.fillMaxWidth().padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.MoveUp, null)
                Text(stringResource(R.string.profile_moved, details.movedHandle.orEmpty()), Modifier.weight(1f))
                Icon(Icons.Outlined.ChevronRight, null)
            }
        }
    }
    profile.relation?.note?.takeIf { it.isNotEmpty() }?.let { note ->
        Card(onClick = edit) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.community_note), style = MaterialTheme.typography.labelMedium)
                Text(note, style = Sentence)
            }
        }
    }
}

@Composable
private fun Fields(profile: SocialProfile) {
    val fields = profile.details.fields
    if (fields.isEmpty()) return
    OutlinedCard {
        fields.forEachIndexed { index, field ->
            if (index > 0) HorizontalDivider()
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    field.name,
                    Modifier.weight(NAME_WEIGHT),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelLarge.merge(Sentence),
                )
                BlocksText(
                    field.value,
                    profile.account.emojis,
                    Modifier.weight(1f - NAME_WEIGHT),
                    MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

@Composable
private fun Joined(details: ProfileDetails) {
    val joined = details.joined ?: return
    val date = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withZone(LocalTimeZone.current.toZoneId())
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        val color = MaterialTheme.colorScheme.onSurfaceVariant
        Icon(Icons.Outlined.CalendarMonth, null, Modifier.size(18.dp), tint = color)
        Text(
            stringResource(R.string.profile_joined, date.format(Instant.parse(joined))),
            color = color,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun Counts(profile: SocialProfile, navigate: (NavKey) -> Unit) {
    val id = profile.account.id
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.Center) {
        profile.details.posts?.let {
            Text(
                pluralStringResource(R.plurals.profile_post_count, it.quantity(), it),
                Modifier.align(Alignment.CenterVertically).padding(end = 8.dp),
                style = MaterialTheme.typography.labelLarge,
            )
        }
        TextButton(onClick = { navigate(ConnectionsKey(id, false)) }) {
            Text(
                profile.following?.let { pluralStringResource(R.plurals.profile_following_count, it, it) }
                    ?: stringResource(R.string.profile_following),
            )
        }
        TextButton(onClick = { navigate(ConnectionsKey(id, true)) }) {
            Text(
                profile.followers?.let { pluralStringResource(R.plurals.profile_follower_count, it, it) }
                    ?: stringResource(R.string.profile_followers),
            )
        }
    }
}

internal fun Long.quantity() = coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

/** What waits for the reader or happens around the person now, as rows that open it. */
@Composable
private fun Activity(details: ProfileDetails, navigate: (NavKey) -> Unit) {
    details.requests?.takeIf { it > 0 }?.let {
        ActivityRow(
            Icons.Outlined.PersonAdd,
            pluralStringResource(R.plurals.profile_request_count, it.quantity(), it),
            null,
        ) { navigate(ProfileFeedKey(SocialKind.FOLLOW_REQUESTS)) }
    }
    details.room?.let {
        val people = pluralStringResource(R.plurals.profile_room_people, it.participants, it.participants)
        ActivityRow(Icons.Outlined.Headphones, it.name, stringResource(R.string.profile_in_room, people)) {
            navigate(VoiceRoomKey(it.id))
        }
    }
    if (details.events.isEmpty()) return
    SectionHeader(stringResource(R.string.profile_upcoming))
    val zone = LocalTimeZone.current.toZoneId()
    val date = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withZone(zone)
    for (event in details.events) {
        val starts = event.starts?.let { date.format(Instant.parse(it)) } ?: stringResource(R.string.profile_event_poll)
        ActivityRow(Icons.Outlined.Event, event.title, starts) { navigate(EventKey(event.id)) }
    }
}

@Composable
private fun ActivityRow(icon: ImageVector, title: String, detail: String?, onClick: () -> Unit) {
    ListItem(
        modifier = Modifier.clickable(onClick = onClick),
        leadingContent = { Icon(icon, null) },
        content = { Text(title, style = Sentence) },
        supportingContent = detail?.let { { Text(it) } },
        trailingContent = { Icon(Icons.Outlined.ChevronRight, null) },
    )
}

/** Text of people takes the direction of its own words. */
private val Sentence = TextStyle(textDirection = TextDirection.Content)
private const val NAME_WEIGHT = 0.35f
