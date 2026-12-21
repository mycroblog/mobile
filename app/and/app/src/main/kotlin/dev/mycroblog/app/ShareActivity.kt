package dev.mycroblog.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Process
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import dagger.hilt.android.AndroidEntryPoint
import dev.mycroblog.core.data.SharedContent
import dev.mycroblog.core.designsystem.MycroblogTheme
import dev.mycroblog.feature.timeline.impl.PostEditor

/** A standard activity returns to the sending app on finish. It never navigates the main activity's stacks. */
@AndroidEntryPoint
class ShareActivity : ComponentActivity() {
    private val model by viewModels<ShareViewModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val app = applicationContext
        val incoming = intent
        // The caller cannot supply a draft id or account through the intent.
        model.start(savedInstanceState?.getString(SHARE), savedInstanceState?.getString(OWNER)) {
            incoming.readShare(app)
        }
        setContent { MycroblogTheme { ShareScreen(model, onClose = ::finish) } }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(SHARE, model.shareId)
        outState.putString(OWNER, model.destination?.context?.key)
    }

    private companion object {
        const val SHARE = "incoming_share"
        const val OWNER = "chosen_account"
    }
}

/** Read only the documented extras and the shared clips. No nested intents or file paths are executed. */
private fun Intent.readShare(app: Context): SharedContent {
    val multiple = when (action) {
        Intent.ACTION_SEND -> false
        Intent.ACTION_SEND_MULTIPLE -> true
        else -> error("Not a share")
    }
    val mime = requireNotNull(type)
    val clip = clipData
    val first = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)
    val text = getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() ?: first?.text?.toString()
        ?: first?.uri?.takeIf { it.scheme == "http" || it.scheme == "https" }?.toString().orEmpty()
    if (mime.startsWith("text/")) return SharedContent(mime, text, emptyList(), multiple)

    require(flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
    val files: List<*> = when {
        !hasExtra(Intent.EXTRA_STREAM) && clip != null -> {
            require(clip.itemCount in 1..4)
            List(clip.itemCount) { clip.getItemAt(it).uri }
        }

        multiple -> requireNotNull(IntentCompat.getParcelableArrayListExtra(this, Intent.EXTRA_STREAM, Uri::class.java))

        else -> listOf(IntentCompat.getParcelableExtra(this, Intent.EXTRA_STREAM, Uri::class.java))
    }
    require(files.size in 1..4)
    val uris = files.map {
        require(it is Uri && it.scheme == "content")
        val authority = requireNotNull(it.authority)
        val owner = app.packageManager.resolveContentProvider(authority, 0)?.applicationInfo?.uid
        require(owner != Process.myUid())
        it.toString()
    }
    return SharedContent(mime, text, uris, multiple)
}

@Composable
private fun ShareScreen(model: ShareViewModel, onClose: () -> Unit) {
    val destination = model.destination
    if (destination != null) {
        PostEditor(destination, onClose = onClose)
        return
    }
    BackHandler { model.cancel() }
    LaunchedEffect(model.closed) { if (model.closed) onClose() }
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        ) {
            val error = model.error
            when {
                error != null -> Text(stringResource(error))

                model.choices.isEmpty() -> CircularProgressIndicator()

                else -> {
                    Text(stringResource(R.string.share_choose_account), style = MaterialTheme.typography.titleLarge)
                    model.choices.forEach { account ->
                        Button(onClick = { model.choose(account) }, enabled = !account.needsSignIn) {
                            Text(account.handle)
                        }
                    }
                }
            }
            TextButton(onClick = model::cancel) { Text(stringResource(R.string.share_close)) }
        }
    }
}
