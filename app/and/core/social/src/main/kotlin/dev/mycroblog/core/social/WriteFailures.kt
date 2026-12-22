package dev.mycroblog.core.social

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.designsystem.failureMessage
import javax.inject.Inject

@HiltViewModel
internal class WritesModel @Inject constructor(val writes: Writes) : ViewModel()

/** Tells of the changes that failed, over every screen, as the one they were made on may have closed. */
@Composable
fun WriteFailures(modifier: Modifier = Modifier) = WriteFailures(hiltViewModel<WritesModel>().writes, modifier)

@Composable
internal fun WriteFailures(writes: Writes, modifier: Modifier = Modifier) {
    val snackbars = remember { SnackbarHostState() }
    val failed = writes.failures.firstOrNull()
    val message = failed?.let { failureMessage(it.failure) }
    val retry = stringResource(R.string.social_retry)
    LaunchedEffect(failed) {
        if (failed == null || message == null) return@LaunchedEffect
        val result = snackbars.showSnackbar(
            message,
            retry.takeIf { failed.again != null },
            withDismissAction = true,
            SnackbarDuration.Long,
        )
        writes.told(failed)
        if (result == SnackbarResult.ActionPerformed) failed.again?.invoke()
    }
    SnackbarHost(snackbars, modifier)
}
