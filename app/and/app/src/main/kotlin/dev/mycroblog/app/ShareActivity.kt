package dev.mycroblog.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Process
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Login
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.IntentCompat
import dagger.hilt.android.AndroidEntryPoint
import dev.mycroblog.core.data.SharedContent
import dev.mycroblog.core.designsystem.Avatar
import dev.mycroblog.core.designsystem.DisplayActivity
import dev.mycroblog.core.designsystem.LoadingState
import dev.mycroblog.core.designsystem.MycroblogTheme
import dev.mycroblog.core.designsystem.ReadingList
import dev.mycroblog.core.designsystem.StateMessage
import dev.mycroblog.core.model.SignedInAccount
import dev.mycroblog.feature.timeline.impl.PostEditor

/** A standard activity returns to the sending app on finish. It never navigates the main activity's stacks. */
@AndroidEntryPoint
class ShareActivity : DisplayActivity() {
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
    if (mime.startsWith("text/")) {
        val titled = withTitle(getStringExtra(Intent.EXTRA_SUBJECT), text)
        return SharedContent(mime, titled, emptyList(), multiple)
    }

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

/** A browser sends the title of a page beside its link. Any other text already says what it is. */
internal fun withTitle(subject: String?, text: String): String {
    val title = subject?.trim().orEmpty()
    val link = text.trim()
    val bare = Regex("https?://\\S+", RegexOption.IGNORE_CASE).matches(link)
    return if (bare && title.isNotEmpty() && title != link) "$title\n$link" else text
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShareScreen(model: ShareViewModel, onClose: () -> Unit) {
    val destination = model.destination
    if (destination != null) {
        PostEditor(destination, onClose = onClose)
        return
    }
    val context = LocalContext.current
    var opensApp by rememberSaveable { mutableStateOf(false) }
    BackHandler { model.cancel() }
    LaunchedEffect(model.closed) {
        if (!model.closed) return@LaunchedEffect
        if (opensApp) context.startActivity(Intent(context, MainActivity::class.java).addFlags(NEW_TASK))
        onClose()
    }
    val open = { account: SignedInAccount? ->
        opensApp = true
        model.cancel(account)
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    if (model.choices.isNotEmpty()) Text(stringResource(R.string.share_choose_account))
                },
                navigationIcon = {
                    IconButton({ model.cancel() }) {
                        Icon(Icons.Filled.Close, stringResource(R.string.share_close))
                    }
                },
            )
        },
    ) { padding ->
        val modifier = Modifier.padding(padding)
        val error = model.error
        when {
            error == R.string.share_sign_in -> StateMessage(
                stringResource(error),
                modifier,
                Icons.AutoMirrored.Outlined.Login,
                action = stringResource(R.string.share_open),
                onAction = { open(null) },
            )

            error != null -> StateMessage(stringResource(error), modifier, Icons.Outlined.ErrorOutline)

            model.choices.isEmpty() -> LoadingState(modifier)

            else -> ReadingList(modifier) {
                items(model.choices, key = { it.context.key }) { account ->
                    ShareAccount(account) { if (account.needsSignIn) open(account) else model.choose(account) }
                }
            }
        }
    }
}

@Composable
private fun ShareAccount(account: SignedInAccount, choose: () -> Unit) {
    ListItem(
        onClick = choose,
        leadingContent = { Avatar(account.avatar) },
        supportingContent = { Text(account.handle) },
        trailingContent = if (account.needsSignIn) {
            { Text(stringResource(R.string.share_sign_in_again), color = MaterialTheme.colorScheme.primary) }
        } else {
            null
        },
    ) { Text(account.displayName) }
}

private const val NEW_TASK = Intent.FLAG_ACTIVITY_NEW_TASK
