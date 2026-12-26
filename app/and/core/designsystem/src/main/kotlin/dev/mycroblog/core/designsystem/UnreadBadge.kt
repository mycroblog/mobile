package dev.mycroblog.core.designsystem

import androidx.compose.material3.Badge
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription

/** The number of unread things, which [label] tells in words. */
@Composable
fun UnreadBadge(count: Int, label: String = pluralStringResource(R.plurals.notification_count, count, count)) {
    Badge(Modifier.clearAndSetSemantics { contentDescription = label }) {
        Text(if (count > 99) stringResource(R.string.notification_many) else count.toString())
    }
}
