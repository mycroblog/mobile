package dev.mycroblog.core.social

import android.content.Intent
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource

@Composable
fun ShareLink(url: String) {
    val context = LocalContext.current
    TextButton(onClick = {
        val share = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url)
        context.startActivity(Intent.createChooser(share, null))
    }) { Text(stringResource(R.string.social_share)) }
}
