package dev.mycroblog.feature.settings.impl

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.mycroblog.core.designsystem.Appearance
import dev.mycroblog.core.designsystem.LocalDeviceDisplay
import dev.mycroblog.core.designsystem.Motion

@Composable
internal fun DisplaySettings() {
    val display = LocalDeviceDisplay.current ?: return
    Column(Modifier.padding(16.dp)) {
        Text(stringResource(R.string.tools_theme))
        FlowRow {
            for (choice in Appearance.entries) {
                val title = when (choice) {
                    Appearance.SYSTEM -> R.string.tools_system
                    Appearance.LIGHT -> R.string.tools_light
                    Appearance.DARK -> R.string.tools_dark
                }
                FilterChip(display.appearance == choice, { display.choose(choice) }, { Text(stringResource(title)) })
            }
        }
        Text(stringResource(R.string.tools_motion))
        FlowRow {
            for (choice in Motion.entries) {
                val title = when (choice) {
                    Motion.SYSTEM -> R.string.tools_system
                    Motion.REDUCE -> R.string.tools_reduce
                    Motion.ALLOW -> R.string.tools_allow
                }
                FilterChip(display.motion == choice, { display.choose(choice) }, { Text(stringResource(title)) })
            }
        }
    }
}
