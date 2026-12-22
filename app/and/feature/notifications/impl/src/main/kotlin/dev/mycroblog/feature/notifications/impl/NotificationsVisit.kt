package dev.mycroblog.feature.notifications.impl

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.mycroblog.core.model.ReaderContext

/**
 * Tells the [model] when the reader comes to the list and leaves it. A list that shows behind a back gesture is started
 * but not resumed, so it is not visited yet; one whose app goes to the background, or whose window turns, is not left. An alert that [passes] opens its notification from the list, which the reader has not come for.
 */
@Composable
internal fun ReadsWhileVisited(
    context: ReaderContext,
    model: NotificationsViewModel,
    isOnTop: Boolean,
    passes: Boolean,
) {
    LaunchedEffect(context, passes) { if (passes) model.leave() }
    LifecycleResumeEffect(context, isOnTop, passes) {
        if (isOnTop && !passes) model.arrive(context)
        onPauseOrDispose {}
    }
    LeaveEffect(context) { model.leave() }
}

/** The list under its present filter is on screen. */
@Composable
internal fun LooksAt(context: ReaderContext, model: NotificationsViewModel, mentions: Boolean) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(context, model, mentions, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { model.look(context, mentions) }
    }
}

/** Runs [leave] when the screen goes away, but not when it is only built anew because the window turned. */
@Composable
internal fun LeaveEffect(context: ReaderContext, leave: () -> Unit) {
    val activity = LocalActivity.current
    DisposableEffect(context) { onDispose { if (activity?.isChangingConfigurations != true) leave() } }
}
