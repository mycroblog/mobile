package dev.mycroblog.core.social

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.widget.Toast
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.net.toUri

@Composable
fun ShareLink(url: String) {
    val context = LocalContext.current
    val uri = url.toUri()
    if (uri.scheme !in setOf("http", "https") || uri.host.isNullOrEmpty() || uri.userInfo != null) return
    TextButton(onClick = {
        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(null, url))
    }) { Text(stringResource(R.string.social_copy_link)) }
    TextButton(onClick = {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (_: android.content.ActivityNotFoundException) {
            Toast.makeText(context, R.string.social_browser_missing, Toast.LENGTH_SHORT).show()
        }
    }) { Text(stringResource(R.string.social_open_link)) }
    TextButton(onClick = {
        val share = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url)
        context.startActivity(Intent.createChooser(share, null))
    }) { Text(stringResource(R.string.social_share)) }
}
