package dev.mycroblog.feature.timeline.impl

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.FileProvider
import dev.mycroblog.core.designsystem.rememberCameraAction
import java.io.File

@Composable
internal fun PhotoButton(enabled: Boolean, takePhoto: () -> Unit) {
    IconButton(onClick = takePhoto, enabled = enabled) {
        Icon(Icons.Outlined.PhotoCamera, stringResource(R.string.compose_photo))
    }
}

@Composable
internal fun rememberPhotoCapture(view: ComposeViewModel): () -> Unit {
    val context = LocalContext.current
    val folder = File(context.cacheDir, "camera")
    fun uri(file: File) = FileProvider.getUriForFile(context, context.packageName + ".capture", file)
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    var captured by rememberSaveable { mutableStateOf<String?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        val name = pending
        pending = null
        if (saved) captured = name else name?.let { File(folder, it).delete() }
    }
    // A recreated activity may receive the result before the draft has loaded.
    LaunchedEffect(captured, view.work, view.draft != null) {
        val file = captured?.let { File(folder, it) } ?: return@LaunchedEffect
        if (view.draft != null && view.work == null) {
            captured = null
            view.attach(listOf(uri(file).toString())) { file.delete() }
        }
    }
    return rememberCameraAction {
        if (pending == null && captured == null) {
            try {
                folder.mkdirs()
                val file = File.createTempFile("photo-", ".jpg", folder)
                pending = file.name
                camera.launch(uri(file))
            } catch (_: Exception) {
                pending?.let { File(folder, it).delete() }
                pending = null
                Toast.makeText(context, R.string.compose_camera_error, Toast.LENGTH_SHORT).show()
            }
        }
    }
}
