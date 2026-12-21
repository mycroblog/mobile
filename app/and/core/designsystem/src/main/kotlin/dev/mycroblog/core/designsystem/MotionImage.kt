package dev.mycroblog.core.designsystem

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil3.compose.AsyncImage
import coil3.decode.BitmapFactoryDecoder
import coil3.request.ImageRequest

private val LocalHeld = compositionLocalOf { false }
val playImages: Boolean
    @Composable get() = dev.mycroblog.core.model.shouldPlayImages(
        LocalSystemReduced.current,
        LocalDeviceDisplay.current?.motion == Motion.REDUCE,
        LocalHeld.current,
    )

// Observe the original touch without consuming a link, tap or scroll. A drag cancels the preview.
@Composable
fun MotionRegion(key: Any?, modifier: Modifier = Modifier, content: @Composable (Modifier) -> Unit) {
    var held by remember(key) { mutableStateOf(false) }
    val reduce = LocalReduceMotion.current || LocalSystemReduced.current
    val input = if (!reduce) {
        modifier
    } else {
        modifier.pointerInput(key) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                held = true
                try {
                    while (true) {
                        val change =
                            awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
                                ?: break
                        if (!change.pressed ||
                            (change.position - down.position).getDistance() > viewConfiguration.touchSlop
                        ) {
                            break
                        }
                    }
                } finally {
                    held = false
                }
            }
        }
    }
    CompositionLocalProvider(LocalHeld provides (LocalHeld.current || held)) { content(input) }
}

@Composable
fun imageModel(value: Any?): Any? {
    if (playImages || value == null) return value
    val context = LocalContext.current
    return remember(value, context) {
        ImageRequest.Builder(context).data(value)
            .decoderFactory(BitmapFactoryDecoder.Factory())
            .memoryCacheKeyExtra("motion", "still")
            .build()
    }
}

@Composable
fun MotionImage(
    model: Any?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Fit,
    error: Painter? = null,
    still: Any? = null,
) {
    MotionRegion(model, modifier) { input ->
        val source = if (!playImages && still != null) still else model
        AsyncImage(imageModel(source), contentDescription, input, contentScale = contentScale, error = error)
    }
}
