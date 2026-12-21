package dev.mycroblog.app.navigation

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import dev.mycroblog.app.R
import dev.mycroblog.core.designsystem.NavigateUpButton
import dev.mycroblog.core.model.FundingProgress
import dev.mycroblog.core.model.NavigationOrder

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NavigationEditor(
    layout: NavigationLayout,
    customized: Boolean,
    failed: Boolean,
    up: () -> Unit,
    save: (NavigationOrder?) -> Unit,
) {
    Scaffold(topBar = {
        TopAppBar(
            title = { Text(stringResource(R.string.navigation_title)) },
            navigationIcon = { NavigateUpButton(up) },
        )
    }) { padding ->
        Column(Modifier.padding(padding).verticalScroll(rememberScrollState())) {
            Text(stringResource(R.string.navigation_help), Modifier.padding(horizontal = 16.dp))
            TextButton(onClick = { save(null) }, enabled = customized) {
                Text(stringResource(R.string.navigation_reset))
            }
            if (failed) {
                TextButton(onClick = { save(if (customized) layout.order() else null) }) {
                    Text(stringResource(R.string.navigation_retry), color = MaterialTheme.colorScheme.error)
                }
            }
            layout.visible.forEachIndexed { index, row ->
                key(row) {
                    OrderRow(row, index, layout) { save(layout.move(row, it)) }
                }
            }
        }
    }
}

@Composable
private fun OrderRow(row: TopLevelDestination?, index: Int, layout: NavigationLayout, move: (Int) -> Unit) {
    val label = stringResource(row?.label ?: R.string.navigation_divider)
    var offset by remember { mutableFloatStateOf(0f) }
    var height by remember { mutableIntStateOf(0) }
    val drag = rememberDraggableState { delta ->
        if (height > 0) {
            offset += delta
            val steps = (offset / height).toInt().coerceIn(-index, layout.visible.lastIndex - index)
            if (steps != 0) {
                offset -= steps * height
                move(steps)
            }
            if ((index == 0 && offset < 0) || (index == layout.visible.lastIndex && offset > 0)) offset = 0f
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth().onSizeChanged { height = it.height }.zIndex(if (offset == 0f) 0f else 1f)
            .graphicsLayer { translationY = offset }
            .background(
                if (row ==
                    null
                ) {
                    MaterialTheme.colorScheme.secondaryContainer
                } else {
                    MaterialTheme.colorScheme.surface
                },
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Filled.DragHandle,
            contentDescription = stringResource(R.string.navigation_drag, label),
            modifier = Modifier.draggable(drag, Orientation.Vertical, onDragStopped = { offset = 0f }).padding(12.dp),
        )
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            if (row == null) {
                Text(
                    label,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    style = MaterialTheme.typography.titleSmall,
                )
            } else {
                Text(label)
                if (row in layout.bar && row !in layout.compact) {
                    Text(stringResource(R.string.navigation_phone), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        IconButton(onClick = { move(-1) }, enabled = index > 0) {
            Icon(Icons.Filled.ArrowUpward, stringResource(R.string.navigation_up, label))
        }
        IconButton(onClick = { move(1) }, enabled = index < layout.visible.lastIndex) {
            Icon(Icons.Filled.ArrowDownward, stringResource(R.string.navigation_down, label))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FundingScreen(
    meter: FundingProgress,
    context: dev.mycroblog.core.model.ReaderContext,
    up: (() -> Unit)?,
) {
    var section by androidx.compose.runtime.saveable.rememberSaveable(context.key) {
        androidx.compose.runtime.mutableStateOf<dev.mycroblog.core.model.AccountSection?>(null)
    }
    val active = section
    if (active != null) {
        dev.mycroblog.feature.settings.impl.InformationPage(context, active) { section = null }
        return
    }
    Scaffold(topBar = {
        TopAppBar(
            title = { Text(stringResource(R.string.destination_funding)) },
            navigationIcon = { if (up != null) NavigateUpButton(up) },
        )
    }) { padding ->
        Column(
            Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            dev.mycroblog.feature.settings.impl.PublicInformation { section = it }
            Text(meter.month, style = MaterialTheme.typography.titleLarge)
            LinearProgressIndicator(progress = {
                (meter.percent / 100f).coerceIn(0f, 1f)
            }, modifier = Modifier.fillMaxWidth())
            Text(stringResource(R.string.funding_progress, meter.percent))
            if (meter.covered) Text(stringResource(R.string.funding_covered))
            if (meter.estimated) Text(stringResource(R.string.funding_estimated))
            meter.income?.let {
                ListItem(supportingContent = { Text(it) }) { Text(stringResource(R.string.funding_income)) }
            }
            meter.target?.let {
                val label = if (meter.targetIsCosts) R.string.funding_costs else R.string.funding_target
                ListItem(supportingContent = { Text(it) }) { Text(stringResource(label)) }
            }
        }
    }
}
