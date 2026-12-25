package dev.mycroblog.core.social

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.net.toUri
import dev.mycroblog.core.designsystem.MenuAction

/** What a person can do with the web address of an account, a hashtag or an event; nothing when it is not one. */
@Composable
fun linkActions(url: String?): List<MenuAction> {
    val context = LocalContext.current
    val link = webLink(url) ?: return emptyList()
    return listOf(
        MenuAction(stringResource(R.string.social_copy_link), Icons.Outlined.ContentCopy) { context.copyLink(link) },
        MenuAction(stringResource(R.string.social_open_link), Icons.AutoMirrored.Outlined.OpenInNew) {
            context.openLink(link)
        },
        MenuAction(stringResource(R.string.social_share), Icons.Outlined.Share) { context.shareLink(link) },
    )
}

/** The [url] when it is a web address that a person can copy, open and share. */
internal fun webLink(url: String?): String? {
    val uri = url?.toUri() ?: return null
    return url.takeUnless { uri.scheme !in setOf("http", "https") || uri.host.isNullOrEmpty() || uri.userInfo != null }
}

@Composable
fun ShareLink(url: String) {
    for (action in linkActions(url)) TextButton(onClick = action.onClick) { Text(action.label) }
}

private fun Context.copyLink(url: String) {
    getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(null, url))
}

fun Context.openLink(url: String) {
    try {
        startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(this, R.string.social_browser_missing, Toast.LENGTH_SHORT).show()
    }
}

fun Context.shareLink(url: String) {
    val share = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url)
    startActivity(Intent.createChooser(share, null))
}
