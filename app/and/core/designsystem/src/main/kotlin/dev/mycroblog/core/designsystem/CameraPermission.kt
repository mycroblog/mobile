package dev.mycroblog.core.designsystem

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource

/** Request access only for an explicit camera action, including capture by the system camera app. */
@Composable
fun rememberCameraAction(onGranted: () -> Unit): () -> Unit {
    val context = LocalContext.current
    var denied by rememberSaveable { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) onGranted() else denied = true
    }
    if (denied) {
        AlertDialog(
            onDismissRequest = { denied = false },
            text = { Text(stringResource(R.string.camera_permission_message)) },
            confirmButton = {
                TextButton(onClick = {
                    denied = false
                    context.openAppSettings()
                }) { Text(stringResource(R.string.camera_open_settings)) }
            },
            dismissButton = {
                TextButton(onClick = { denied = false }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
    return {
        if (context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            onGranted()
        } else {
            request.launch(Manifest.permission.CAMERA)
        }
    }
}

/** Opens the system's page of this app, where its permissions are granted. */
fun Context.openAppSettings() {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
    try {
        startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        // A system without that page: the message still says how to grant the permission.
    }
}
