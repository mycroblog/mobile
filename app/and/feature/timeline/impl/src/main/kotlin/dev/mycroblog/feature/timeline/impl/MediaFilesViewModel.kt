package dev.mycroblog.feature.timeline.impl

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.model.MediaCopy
import dev.mycroblog.core.model.MediaFiles
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Shares and saves the files of the media viewer, one at a time. */
@HiltViewModel
internal class MediaFilesViewModel @Inject constructor(private val files: MediaFiles) : ViewModel() {
    var busy by mutableStateOf(false)
        private set

    /** The copy to hand to another app, until [shared]. */
    var copy by mutableStateOf<MediaCopy?>(null)
        private set

    /** What to tell the reader, a string resource, until [told]. */
    var message by mutableStateOf<Int?>(null)
        private set
    private var job: Job? = null

    fun share(url: String) = run(R.string.media_share_failed) { copy = files.copy(url) }

    fun save(url: String) = run(R.string.media_save_failed) {
        files.save(url)
        message = R.string.media_saved
    }

    fun cancel() {
        job?.cancel()
    }

    fun shared() {
        copy = null
    }

    fun told() {
        message = null
    }

    private fun run(failure: Int, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        job = viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message = failure
            } finally {
                busy = false
            }
        }
    }
}

internal fun Context.shareFile(copy: MediaCopy) {
    val uri = FileProvider.getUriForFile(this, "$packageName.capture", copy.file)
    val send = Intent(Intent.ACTION_SEND).setType(copy.mimeType).putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        startActivity(Intent.createChooser(send, null))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(this, R.string.media_share_failed, Toast.LENGTH_SHORT).show()
    }
}
