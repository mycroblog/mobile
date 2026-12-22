package dev.mycroblog.core.social

import android.content.res.Resources
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalResources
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
    val runs = LocalResources.current.preview(post)
    val shown = if (prefix.isEmpty()) runs else listOf(TextRun(prefix)) + runs
    RunsText(shown, post.post.emojis, modifier, style, color, maxLines)
}

/** What [PostPreview] says, also where nothing is composed, as in a system notification. */
fun Resources.preview(post: TimelinePost): List<ContentRun> =
    post.post.filterLabel?.let { listOf(TextRun(getString(R.string.social_filtered, it))) }
        ?: post.contentWarning
        ?: post.words()
        ?: listOf(TextRun(attached(post)))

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

private fun Resources.attached(post: TimelinePost): String {
    val count = post.media.size + post.omittedMediaCount
    val images = post.omittedMediaCount == 0 && post.media.all { it.type == MediaType.IMAGE }
    return when {
        count == 0 -> post.post.article?.title ?: getString(R.string.social_post_empty)
        images -> getQuantityString(R.plurals.social_post_images, count, count)
        else -> getQuantityString(R.plurals.social_post_files, count, count)
    }
}
