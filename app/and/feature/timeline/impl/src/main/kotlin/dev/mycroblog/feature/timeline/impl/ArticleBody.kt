package dev.mycroblog.feature.timeline.impl

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.fromHtml
import dev.mycroblog.core.designsystem.MotionImage
import dev.mycroblog.core.model.Article
import java.net.URI

@Composable
internal fun ArticleBody(id: String, article: Article, sensitive: Boolean) {
    // List refreshes and interaction responses carry only the article summary.
    var body by remember(id, article.title, article.summary) { mutableStateOf(article.body) }
    LaunchedEffect(article.body) { if (article.body.isNotEmpty()) body = article.body }
    var opened by rememberSaveable(id) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        if (sensitive && !opened) {
            TextButton(onClick = { opened = true }) { Text(stringResource(R.string.drafts_show)) }
        } else {
            RenderArticle(body)
            if (sensitive) TextButton(onClick = { opened = false }) { Text(stringResource(R.string.drafts_hide)) }
        }
    }
}

private val imageTag = Regex("""<img\b[^>]*>""", RegexOption.IGNORE_CASE)
private val source = Regex("""\bsrc="([^"]+)"""")
private val alt = Regex("""\balt="([^"]*)"""")

private fun web(url: String) = runCatching {
    URI(url).scheme?.lowercase() in listOf("https", "http")
}.getOrDefault(false)

@Composable
internal fun RenderArticle(html: String) {
    val handler = LocalUriHandler.current
    val listener = remember(handler) {
        LinkInteractionListener { link ->
            val address = (link as? LinkAnnotation.Url)?.url
            if (address != null && web(address)) runCatching { handler.openUri(address) }
        }
    }
    var position = 0
    for (match in imageTag.findAll(html)) {
        if (match.range.first > position) ArticleText(html.substring(position, match.range.first), listener)
        val url = source.find(match.value)?.groupValues?.get(1)
        val description = alt.find(match.value)?.groupValues?.get(1)
        if (url != null && web(url)) MotionImage(url, description, Modifier.fillMaxWidth())
        position = match.range.last + 1
    }
    if (position < html.length) ArticleText(html.substring(position), listener)
}

@Composable
private fun ArticleText(html: String, listener: LinkInteractionListener) {
    val value = remember(html, listener) { AnnotatedString.fromHtml(html, linkInteractionListener = listener) }
    Text(value, style = MaterialTheme.typography.bodyLarge)
}
