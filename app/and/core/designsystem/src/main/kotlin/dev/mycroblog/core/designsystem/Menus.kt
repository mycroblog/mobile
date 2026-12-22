package dev.mycroblog.core.designsystem

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource

/** One entry of an [OverflowMenu]. A [destructive] one is drawn in the error color. */
class MenuAction(
    val label: String,
    val icon: ImageVector? = null,
    val enabled: Boolean = true,
    val destructive: Boolean = false,
    val onClick: () -> Unit,
)

/**
 * The secondary actions of a row or a screen, in [groups] parted by dividers. Without any action it draws nothing. A
 * [button] of its own opens it where the standard one is too large.
 */
@Composable
fun OverflowMenu(
    vararg groups: List<MenuAction>,
    modifier: Modifier = Modifier,
    label: String = stringResource(R.string.menu_more),
    button: @Composable (open: () -> Unit) -> Unit = { open ->
        IconButton(onClick = open) { Icon(Icons.Filled.MoreVert, label) }
    },
) {
    val shown = groups.filter { it.isNotEmpty() }
    if (shown.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    if (open) LocalRowDialogs.current?.HoldMenu()
    Box(modifier) {
        button { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            shown.forEachIndexed { index, group ->
                if (index > 0) HorizontalDivider()
                group.forEach { action ->
                    MenuItem(action) {
                        open = false
                        action.onClick()
                    }
                }
            }
        }
    }
}

@Composable
private fun MenuItem(action: MenuAction, onClick: () -> Unit) {
    val colors = if (action.destructive) {
        MenuDefaults.itemColors(
            textColor = MaterialTheme.colorScheme.error,
            leadingIconColor = MaterialTheme.colorScheme.error,
        )
    } else {
        MenuDefaults.itemColors()
    }
    DropdownMenuItem(
        text = { Text(action.label) },
        onClick = onClick,
        leadingIcon = action.icon?.let { { Icon(it, null) } },
        enabled = action.enabled,
        colors = colors,
    )
}
