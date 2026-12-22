package dev.mycroblog.core.designsystem

import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import dev.mycroblog.core.model.TimelineFailure

/** Tells once why a change was refused. */
@Composable
fun FailureSnackbar(failure: TimelineFailure?, told: () -> Unit) {
    val snackbars = remember { SnackbarHostState() }
    val message = failure?.let { failureMessage(it) }
    LaunchedEffect(failure) {
        if (message == null) return@LaunchedEffect
        snackbars.showSnackbar(message, withDismissAction = true)
        told()
    }
    SnackbarHost(snackbars)
}
