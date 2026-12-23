package dev.mycroblog.core.designsystem.post

import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import dev.mycroblog.core.model.ContentBlock
import dev.mycroblog.core.model.CustomEmoji

/** Formatted text beside posts, such as a bio or an announcement, with its links and emoji. */
@Composable
fun BlocksText(
    blocks: List<ContentBlock>,
    emojis: List<CustomEmoji>,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
) {
    val colors = postTextColors()
    val openLink = LocalOpenLink.current
    val text = remember(blocks, colors, openLink) { postAnnotatedString(blocks, colors, openLink) }
    Text(text, modifier, style = style, inlineContent = rememberEmojiContent(emojis))
}
