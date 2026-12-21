package dev.mycroblog.app.navigation

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.mycroblog.app.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppIconSetting() {
    val context = LocalContext.current
    val icons = remember(context) { LauncherIcons(context) }
    val scope = rememberCoroutineScope()
    var selected by remember { mutableStateOf<AppIcon?>(null) }
    var showing by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    LifecycleResumeEffect(icons) {
        selected = icons.current()
        onPauseOrDispose {}
    }

    fun choose(icon: AppIcon) {
        if (busy) return
        if (selected == icon) {
            showing = false
            return
        }
        busy = true
        failed = false
        scope.launch {
            try {
                withContext(Dispatchers.IO) { icons.select(icon) }
                showing = false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                failed = true
            } finally {
                selected = icons.current()
                busy = false
            }
        }
    }

    ListItem(
        leadingContent = { selected?.let { Preview(it) } },
        supportingContent = { selected?.let { Text(stringResource(it.title)) } },
        modifier = Modifier.clickable { showing = true },
    ) { Text(stringResource(R.string.app_icon)) }
    if (showing) {
        ModalBottomSheet(
            onDismissRequest = { showing = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            LazyColumn(Modifier.selectableGroup()) {
                item {
                    Text(
                        stringResource(R.string.app_icon),
                        Modifier.padding(horizontal = 16.dp),
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Text(
                        stringResource(if (failed) R.string.app_icon_error else R.string.app_icon_delay),
                        Modifier.padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite },
                        color = if (failed) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
                items(AppIcon.entries, key = { it.alias }) { icon ->
                    val active = selected == icon
                    ListItem(
                        leadingContent = { Preview(icon) },
                        trailingContent = { RadioButton(selected = active, onClick = null) },
                        modifier = Modifier.selectable(active, enabled = !busy, role = Role.RadioButton) {
                            choose(icon)
                        },
                    ) { Text(stringResource(icon.title)) }
                }
            }
        }
    }
}

@Composable
private fun Preview(icon: AppIcon) {
    Image(
        painterResource(icon.mark),
        contentDescription = null,
        // Match the launcher viewport: only the central 72dp of the 108dp foreground is normally visible.
        modifier = Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(colorResource(icon.background))
            .graphicsLayer {
                scaleX = 1.5f
                scaleY = 1.5f
            },
    )
}
