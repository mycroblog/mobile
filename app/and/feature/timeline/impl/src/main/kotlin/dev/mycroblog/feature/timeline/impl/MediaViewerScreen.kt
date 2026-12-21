package dev.mycroblog.feature.timeline.impl

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowInsets as ViewInsets
import android.view.WindowInsetsController
import androidx.annotation.OptIn
import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player as MediaPlayer
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.compose.material3.Player
import coil3.compose.AsyncImage
import dev.mycroblog.core.designsystem.LocalReduceMotion
import dev.mycroblog.core.model.Media
import dev.mycroblog.core.model.MediaType
import kotlin.math.abs

/** The media viewer with its ViewModel. */
@Composable
internal fun MediaViewerRoute(viewModel: MediaViewerViewModel, onClose: () -> Unit) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    MediaViewerScreen(uiState = uiState, onClose = onClose)
}

/**
 * The media of a post full screen, over a dark backdrop with the system bars hidden: swipe between them; zoom an image
 * with a pinch or a double tap and pan it; play a video or an audio file with the player's controls; an animation
 * loops muted, and waits on a still frame with a play button when the system removes animations. The description of
 * the medium shown reads at the bottom. A close button, back, and a swipe down dismiss it ([onClose]).
 */
@Composable
fun MediaViewerScreen(uiState: MediaViewerUiState, onClose: () -> Unit, modifier: Modifier = Modifier) {
    HideSystemBars()
    val media = uiState.post?.media.orEmpty()
    var dismiss by remember { mutableFloatStateOf(0f) }
    val dismissDistance = with(LocalDensity.current) { DismissDistance.toPx() }
    var zoomed by remember { mutableStateOf(false) }
    val fade = (abs(dismiss) / (dismissDistance * DISMISS_FADE)).coerceIn(0f, MAX_FADE)
    // The swipe down that dismisses the viewer is detected on each page, inside the pager, so that the pager's
    // horizontal swipe has no gesture above it to compete with.
    val dismissDrag = Modifier.draggable(
        orientation = Orientation.Vertical,
        enabled = !zoomed,
        state = rememberDraggableState { delta -> dismiss += delta },
        onDragStopped = { velocity ->
            if (abs(dismiss) > dismissDistance || abs(velocity) > DISMISS_VELOCITY) {
                onClose()
            } else {
                animate(dismiss, 0f) { value, _ -> dismiss = value }
            }
        },
    )
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Backdrop.copy(alpha = 1f - fade)),
    ) {
        when {
            uiState.read && media.isEmpty() -> Text(
                text = stringResource(R.string.media_gone),
                color = OnBackdrop,
                textAlign = TextAlign.Center,
                modifier = Modifier.align(Alignment.Center).padding(24.dp),
            )

            media.isNotEmpty() -> {
                val pager = rememberPagerState(initialPage = uiState.initialIndex.coerceIn(0, media.lastIndex)) {
                    media.size
                }
                HorizontalPager(
                    state = pager,
                    userScrollEnabled = !zoomed,
                    key = { it },
                    // A slow swipe past a quarter of the page turns it, not only one past half.
                    flingBehavior = PagerDefaults.flingBehavior(pager, snapPositionalThreshold = PAGE_THRESHOLD),
                    modifier = Modifier.fillMaxSize().graphicsLayer { translationY = dismiss },
                ) { page ->
                    MediaPage(
                        medium = media[page],
                        active = pager.settledPage == page,
                        onZoomed = { if (pager.currentPage == page) zoomed = it },
                        modifier = dismissDrag,
                    )
                }
                Chrome(media, pager, onClose)
            }
        }
        if (media.isEmpty()) {
            CloseButton(onClose, Modifier.align(Alignment.TopStart).windowInsetsPadding(viewerInsets()))
        }
    }
}

/**
 * The insets the viewer's controls and text keep clear of: the system bars even while they are hidden (a swipe shows
 * them over the viewer, and the gesture handle stays), and the display cutout.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun viewerInsets(): WindowInsets = WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout)

@Composable
private fun Chrome(media: List<Media>, pager: PagerState, onClose: () -> Unit) {
    val insets = viewerInsets()
    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(insets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .padding(4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CloseButton(onClose)
            if (media.size > 1) {
                Text(
                    text = stringResource(R.string.media_position, pager.currentPage + 1, media.size),
                    color = OnBackdrop,
                    style = MaterialTheme.typography.titleMedium,
                )
            }
        }
        Box(Modifier.weight(1f))
        media.getOrNull(pager.currentPage)?.description?.let { description ->
            Text(
                text = description,
                color = OnBackdrop,
                style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content),
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Scrim)
                    // Above the gesture handle and the navigation buttons, which the viewer hides only for a while.
                    .windowInsetsPadding(insets.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .heightIn(max = DescriptionMaxHeight)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
            )
        }
    }
}

@Composable
private fun CloseButton(onClose: () -> Unit, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.media_close)
    IconButton(
        onClick = onClose,
        colors = IconButtonDefaults.iconButtonColors(contentColor = OnBackdrop),
        modifier = modifier.semantics { contentDescription = label },
    ) {
        Icon(Icons.Filled.Close, contentDescription = null)
    }
}

/** One medium of the viewer; only the [active] page plays, so that a page swiped away stops and frees its player. */
@Composable
private fun MediaPage(medium: Media, active: Boolean, onZoomed: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val url = medium.url
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        when (medium.type) {
            MediaType.IMAGE -> ZoomableImage(url ?: medium.still ?: medium.preview, onZoomed)

            MediaType.VIDEO -> if (active && url != null) PlayerPage(url, loop = false) else Still(medium)

            MediaType.AUDIO -> Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { Still(medium) }
                if (active && url != null) {
                    Box(Modifier.fillMaxWidth().windowInsetsPadding(viewerInsets()).height(AudioControlsHeight)) {
                        PlayerPage(url, loop = false)
                    }
                }
            }

            MediaType.GIFV -> Animation(medium, active)

            MediaType.UNKNOWN -> Still(medium)
        }
    }
}

/** A medium's still: its large still, or its preview; with none, or one that does not load, a line that says so. */
@Composable
private fun Still(medium: Media) {
    val still = medium.still ?: medium.preview
    var failed by remember(still) { mutableStateOf(still == null) }
    if (still != null) {
        AsyncImage(
            model = still,
            contentDescription = null,
            contentScale = ContentScale.Fit,
            onError = { failed = true },
            onSuccess = { failed = false },
            modifier = Modifier.fillMaxSize(),
        )
    }
    if (failed) NotShown()
}

/** What shows of a medium whose picture is not there or does not load. */
@Composable
private fun NotShown() {
    Text(
        text = stringResource(R.string.media_not_loaded),
        color = OnBackdrop,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(24.dp),
    )
}

/**
 * An animation, which loops muted without taking the audio focus; when the system removes animations, its still frame
 * with a play button, which plays it.
 */
@Composable
private fun Animation(medium: Media, active: Boolean) {
    val reduce = LocalReduceMotion.current
    var playing by rememberSaveable(reduce) { mutableStateOf(!reduce) }
    val url = medium.url
    if (active && playing && url != null) {
        PlayerPage(url, loop = true)
    } else {
        Still(medium)
        if (url != null) {
            val play = stringResource(R.string.media_play)
            FilledTonalIconButton(
                onClick = { playing = true },
                modifier = Modifier.size(64.dp).semantics { contentDescription = play },
            ) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(36.dp))
            }
        }
    }
}

/**
 * A player of [url]: a video or an audio file with the player's controls, taking the audio focus so that a call or
 * another app pauses it; or, with [loop], an animation that loops muted, without controls or audio focus. It pauses
 * when the app goes to the background, and is released when it leaves.
 */
@OptIn(UnstableApi::class, ExperimentalApi::class)
@Composable
private fun PlayerPage(url: String, loop: Boolean) {
    val context = LocalContext.current
    val player = remember(url, loop) {
        ExoPlayer.Builder(context).build().apply {
            if (loop) {
                repeatMode = MediaPlayer.REPEAT_MODE_ONE
                volume = 0f
                playWhenReady = true
            } else {
                val attributes = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).build()
                setAudioAttributes(attributes, true)
                setHandleAudioBecomingNoisy(true)
            }
            setMediaItem(MediaItem.fromUri(url))
            prepare()
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    LifecycleStartEffect(player) {
        if (loop) player.play()
        onStopOrDispose { player.pause() }
    }
    if (loop) {
        Player(player = player, modifier = Modifier.fillMaxSize())
    } else {
        Player(player = player, modifier = Modifier.fillMaxSize(), showControls = true)
    }
}

/**
 * An image that a pinch zooms and a double tap zooms in or out, and that pans while zoomed. While it is not zoomed, a
 * one-finger drag is left to the pager and to the swipe that dismisses the viewer. It tells [onZoomed] whether it is
 * zoomed.
 */
@Composable
private fun ZoomableImage(url: String?, onZoomed: (Boolean) -> Unit) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    fun clamp(value: Offset, at: Float): Offset {
        val maxX = size.width * (at - 1f) / 2f
        val maxY = size.height * (at - 1f) / 2f
        return Offset(value.x.coerceIn(-maxX, maxX), value.y.coerceIn(-maxY, maxY))
    }
    fun zoomTo(value: Float) {
        scale = value.coerceIn(1f, MAX_ZOOM)
        offset = if (scale == 1f) Offset.Zero else clamp(offset, scale)
        onZoomed(scale > 1f)
    }
    var failed by remember(url) { mutableStateOf(url == null) }
    if (failed) {
        NotShown()
        return
    }
    AsyncImage(
        model = url,
        contentDescription = null,
        contentScale = ContentScale.Fit,
        onError = { failed = true },
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { size = it }
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = { zoomTo(if (scale > 1f) 1f else DOUBLE_TAP_ZOOM) })
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val fingers = event.changes.count { it.pressed }
                        if (fingers >= 2 || scale > 1f) {
                            zoomTo(scale * event.calculateZoom())
                            offset = clamp(offset + event.calculatePan(), scale)
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationX = offset.x
                translationY = offset.y
            },
    )
}

/** Hides the system bars while the viewer shows; a swipe from an edge shows them for a moment. */
@Composable
private fun HideSystemBars() {
    val view = LocalView.current
    DisposableEffect(view) {
        val controller = view.context.findActivity()?.window?.insetsController
        controller?.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(ViewInsets.Type.systemBars())
        onDispose { controller?.show(ViewInsets.Type.systemBars()) }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** The viewer is dark in both themes, as photos read best on it. */
private val Backdrop = Color.Black
private val OnBackdrop = Color.White
private val Scrim = Color.Black.copy(alpha = 0.6f)

/** How far a swipe down goes before it dismisses the viewer, and how fast a fling must be to dismiss it at once. */
private val DismissDistance = 120.dp
private const val DISMISS_VELOCITY = 2000f

/** The backdrop fades as the media are swiped down, over three times the dismiss distance, to 60%. */
private const val DISMISS_FADE = 3f
private const val MAX_FADE = 0.6f
private val DescriptionMaxHeight = 160.dp
private val AudioControlsHeight = 160.dp
private const val PAGE_THRESHOLD = 0.25f
private const val MAX_ZOOM = 5f
private const val DOUBLE_TAP_ZOOM = 2.5f
