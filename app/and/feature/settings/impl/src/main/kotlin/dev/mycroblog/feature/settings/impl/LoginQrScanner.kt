package dev.mycroblog.feature.settings.impl

import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.mycroblog.core.designsystem.rememberCameraAction
import dev.mycroblog.core.model.LoginLink
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred

@Composable
internal fun ScanLoginButton(enabled: Boolean, onReviewLogin: (String) -> Unit) {
    val focus = LocalFocusManager.current
    var scanning by rememberSaveable { mutableStateOf(false) }
    val open = rememberCameraAction { scanning = true }
    OutlinedButton(
        onClick = {
            focus.clearFocus()
            open()
        },
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(Icons.Outlined.QrCodeScanner, contentDescription = null)
        Text(stringResource(R.string.login_scan), Modifier.padding(start = 8.dp))
    }
    if (scanning && enabled) {
        LoginScanner(
            cancel = { scanning = false },
            review = { raw ->
                if (scanning) {
                    scanning = false
                    onReviewLogin(raw)
                }
            },
        )
    }
}

/** The camera over the whole window, with the area to hold the code in and what to do below it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LoginScanner(cancel: () -> Unit, review: (String) -> Unit) {
    Dialog(
        onDismissRequest = cancel,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        LightSystemIcons()
        var error by rememberSaveable { mutableStateOf<Int?>(null) }
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            if (error == null) {
                CameraPreview(Modifier.fillMaxSize()) { raw ->
                    when {
                        raw == null -> error = R.string.login_scan_unavailable
                        LoginLink.parse(raw) == null -> error = R.string.login_scan_invalid
                        else -> review(raw)
                    }
                }
                AimingFrame(Modifier.fillMaxSize())
            }
            Column(
                Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.Bottom),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    stringResource(error ?: R.string.login_scan_help),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = Color.White,
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                )
                if (error !=
                    null
                ) {
                    Button(onClick = { error = null }) { Text(stringResource(R.string.login_scan_retry)) }
                }
            }
            TopAppBar(
                title = { Text(stringResource(R.string.login_scan)) },
                navigationIcon = {
                    IconButton(cancel) { Icon(Icons.Filled.Close, stringResource(R.string.login_scan_close)) }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                    titleContentColor = Color.White,
                    navigationIconContentColor = Color.White,
                ),
            )
        }
    }
}

/** The bars of the system lie on the camera picture, whatever the theme. */
@Composable
private fun LightSystemIcons() {
    val view = LocalView.current
    SideEffect {
        val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).run {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
    }
}

/** Darkens the picture around the square to hold the code in. The whole picture is read all the same. */
@Composable
private fun AimingFrame(modifier: Modifier) {
    Canvas(modifier) {
        val side = size.minDimension * FRAME_PART
        val frame = RoundRect(Rect(center, side / 2), CornerRadius(24.dp.toPx()))
        val hole = Path().apply { addRoundRect(frame) }
        clipPath(hole, ClipOp.Difference) { drawRect(Color.Black.copy(alpha = SCRIM)) }
        drawPath(hole, Color.White, style = Stroke(3.dp.toPx()))
    }
}

private const val FRAME_PART = 0.6f
private const val SCRIM = 0.5f

@Composable
private fun CameraPreview(modifier: Modifier, onResult: (String?) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val preview = remember(context) {
        PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE }
    }
    val result by rememberUpdatedState(onResult)
    AndroidView(factory = { preview }, modifier = modifier)
    LaunchedEffect(owner, preview) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val payload = try {
                scanOne(owner, preview)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            result(payload)
        }
    }
}

private suspend fun scanOne(owner: LifecycleOwner, view: PreviewView): String? {
    val provider = ProcessCameraProvider.awaitInstance(view.context)
    val selector = if (provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) {
        CameraSelector.DEFAULT_BACK_CAMERA
    } else {
        CameraSelector.DEFAULT_FRONT_CAMERA
    }
    val preview = Preview.Builder().build().apply { setSurfaceProvider(view.surfaceProvider) }
    val analysis = ImageAnalysis.Builder()
        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
        .build()
    val worker = Executors.newSingleThreadExecutor()
    val result = CompletableDeferred<String?>()
    val decoder = LoginQrDecoder()
    try {
        val camera = provider.bindToLifecycle(owner, selector, preview, analysis)
        analysis.setAnalyzer(worker) { image ->
            try {
                val y = image.planes.first()
                decoder.decode(y.buffer, image.width, image.height, y.rowStride)?.let { result.complete(it) }
            } catch (failure: RuntimeException) {
                result.completeExceptionally(failure)
            } finally {
                image.close()
            }
        }
        val state = camera.cameraInfo.cameraState
        val observer = Observer<CameraState> { if (it.error != null) result.complete(null) }
        state.observe(owner, observer)
        try {
            return result.await()
        } finally {
            state.removeObserver(observer)
        }
    } finally {
        analysis.clearAnalyzer()
        provider.unbind(preview, analysis)
        worker.shutdown()
    }
}
