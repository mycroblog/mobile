package dev.mycroblog.core.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.mycroblog.core.designsystem.post.RunsText
import dev.mycroblog.core.model.Account

/** A person's round picture, or a person icon on a tonal circle when there is none or it does not load. */
@Composable
fun Avatar(url: String?, modifier: Modifier = Modifier, size: Dp = 40.dp, contentDescription: String? = null) {
    Box(
        modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Filled.Person,
            if (url.isNullOrBlank()) contentDescription else null,
            Modifier.fillMaxSize().padding(size / 5),
            tint = MaterialTheme.colorScheme.onSecondaryContainer,
        )
        if (!url.isNullOrBlank()) {
            MotionImage(url, contentDescription, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}

/** A person in a list: picture, display name with its emoji, and handle or [supporting]. */
@Composable
fun PersonRow(
    account: Account,
    modifier: Modifier = Modifier,
    supporting: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    ListItem(
        modifier = if (onClick == null) modifier else modifier.clickable(onClick = onClick),
        content = { RunsText(account.displayName, account.emojis, maxLines = 1) },
        supportingContent = supporting ?: account.handle?.let { handle -> { HandleText(handle) } },
        trailingContent = trailing,
        leadingContent = { Avatar(account.avatar) },
    )
}

/** A handle reads from left to right in every language. */
@Composable
fun HandleText(handle: String, modifier: Modifier = Modifier) {
    Text(
        handle,
        modifier,
        style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Ltr),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}
