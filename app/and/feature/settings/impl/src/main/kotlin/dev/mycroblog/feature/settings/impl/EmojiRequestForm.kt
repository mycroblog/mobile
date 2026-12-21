package dev.mycroblog.feature.settings.impl

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.mycroblog.core.model.AccountTools
import dev.mycroblog.core.model.EmojiSubmission
import dev.mycroblog.core.model.ReaderContext
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val imageTypes = arrayOf("image/png", "image/gif", "image/webp")

@Composable
internal fun EmojiRequestForm(
    context: ReaderContext,
    tools: AccountTools,
    target: String?,
    cancel: () -> Unit,
    submitted: () -> Unit,
) {
    var image by remember { mutableStateOf<Uri?>(null) }
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val resolver = LocalContext.current.contentResolver
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri?.scheme == "content") image = uri
    }
    val request = EmojiSubmission(code, target)
    fun submit() {
        val source = image ?: return
        busy = true
        failed = false
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val mime = checkNotNull(resolver.getType(source))
                    require(mime in imageTypes)
                    val output = ByteArrayOutputStream()
                    checkNotNull(resolver.openInputStream(source)).use { input ->
                        val buffer = ByteArray(8192)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            require(output.size() + read <= 32 * 1024 * 1024)
                            output.write(buffer, 0, read)
                        }
                    }
                    tools.submitEmoji(context, request, output.toByteArray(), mime)
                }
                submitted()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                failed = true
            } finally {
                busy = false
            }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) cancel() },
        title = {
            Text(
                stringResource(
                    if (target ==
                        null
                    ) {
                        R.string.tools_request_emoji
                    } else {
                        R.string.tools_replace_image
                    },
                ),
            )
        },
        text = {
            Column {
                if (target == null) {
                    OutlinedTextField(code, { code = it }, enabled = !busy, singleLine = true, label = {
                        Text(stringResource(R.string.tools_shortcode))
                    })
                }
                TextButton(onClick = { picker.launch(imageTypes) }, enabled = !busy) {
                    Text(stringResource(R.string.tools_pick_image))
                }
                if (image != null) Text(stringResource(R.string.tools_emoji_image))
                if (failed) Text(stringResource(R.string.tools_emoji_failed))
            }
        },
        confirmButton = {
            TextButton(onClick = ::submit, enabled = request.valid && image != null && !busy) {
                Text(stringResource(R.string.tools_request_emoji))
            }
        },
        dismissButton = {
            TextButton(onClick = cancel, enabled = !busy) { Text(stringResource(R.string.tools_cancel)) }
        },
    )
}
