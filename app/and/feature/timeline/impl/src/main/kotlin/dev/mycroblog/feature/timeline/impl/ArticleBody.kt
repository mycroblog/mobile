package dev.mycroblog.feature.timeline.impl

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import dev.mycroblog.core.designsystem.post.ArticleBlocks
import dev.mycroblog.core.model.PostRecord

/** The body of the article [post], a tap on whose images calls [onOpenMedia] with their index in the media viewer. */
@Composable
internal fun ArticleBody(post: PostRecord, onOpenMedia: (Int) -> Unit) {
    val article = post.article ?: return
    // List refreshes and interaction responses carry only the article summary.
    var body by remember(post.id, article.title, article.summary) { mutableStateOf(article.body) }
    LaunchedEffect(article.body) { if (article.body.isNotEmpty()) body = article.body }
    var opened by rememberSaveable(post.id) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        if (post.sensitive && !opened) {
            TextButton(onClick = { opened = true }) { Text(stringResource(R.string.drafts_show)) }
        } else {
            ArticleBlocks(
                body,
                post.emojis,
                onOpenImage = { image ->
                    onOpenMedia(post.media.size + body.mapNotNull { it.image }.indexOf(image))
                },
            )
            if (post.sensitive) TextButton(onClick = { opened = false }) { Text(stringResource(R.string.drafts_hide)) }
        }
    }
}
