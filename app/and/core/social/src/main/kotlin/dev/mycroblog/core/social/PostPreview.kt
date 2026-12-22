package dev.mycroblog.core.social

import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import dev.mycroblog.core.designsystem.post.RunsText
import dev.mycroblog.core.model.ContentRun
import dev.mycroblog.core.model.EmojiRun
import dev.mycroblog.core.model.MediaType
import dev.mycroblog.core.model.TextRun
import dev.mycroblog.core.model.TimelinePost

/** The words of a post in a list of other things: its warning in place of its text, and what it holds without either. */
@Composable
fun PostPreview(
    post: TimelinePost,
    modifier: Modifier = Modifier,
    prefix: String = "",
    maxLines: Int = 3,
    style: TextStyle = LocalTextStyle.current,
    color: Color = Color.Unspecified,
) {
    val runs = post.post.filterLabel?.let { listOf(TextRun(stringResource(R.string.social_filtered, it))) }
        ?: post.contentWarning
        ?: post.words()
        ?: listOf(TextRun(post.attached()))
    val shown = if (prefix.isEmpty()) runs else listOf(TextRun(prefix)) + runs
    RunsText(shown, post.post.emojis, modifier, style, color, maxLines)
}

/** The text of a post in one paragraph, whose links do nothing here. */
private fun TimelinePost.words(): List<ContentRun>? {
    val runs = content.flatMapIndexed { index, block ->
        val text = block.runs.map { run ->
            when (run) {
                is TextRun -> TextRun(run.text.replace('\n', ' '))
                is EmojiRun -> run.copy(link = null)
            }
        }
        if (index == 0) text else listOf(TextRun(" ")) + text
    }
    return runs.takeUnless { it.plain().isBlank() }
}

@Composable
private fun TimelinePost.attached(): String {
    val count = media.size + omittedMediaCount
    val images = omittedMediaCount == 0 && media.all { it.type == MediaType.IMAGE }
    return when {
        count == 0 -> post.article?.title ?: stringResource(R.string.social_post_empty)
        images -> pluralStringResource(R.plurals.social_post_images, count, count)
        else -> pluralStringResource(R.plurals.social_post_files, count, count)
    }
}
