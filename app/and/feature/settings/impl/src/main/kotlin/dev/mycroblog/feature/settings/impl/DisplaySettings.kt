package dev.mycroblog.feature.settings.impl

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.mycroblog.core.designsystem.Appearance
import dev.mycroblog.core.designsystem.LocalDeviceDisplay
import dev.mycroblog.core.designsystem.Motion
import dev.mycroblog.core.designsystem.SectionHeader

@Composable
internal fun DisplaySettings() {
    val display = LocalDeviceDisplay.current ?: return
    Column(Modifier.padding(bottom = 16.dp)) {
        SectionHeader(stringResource(R.string.tools_theme))
        Segments(Appearance.entries, display.appearance, display::choose) { choice ->
            stringResource(
                when (choice) {
                    Appearance.SYSTEM -> R.string.tools_system
                    Appearance.LIGHT -> R.string.tools_light
                    Appearance.DARK -> R.string.tools_dark
                },
            )
        }
        SectionHeader(stringResource(R.string.tools_motion))
        Segments(Motion.entries, display.motion, display::choose) { choice ->
            stringResource(
                when (choice) {
                    Motion.SYSTEM -> R.string.tools_system
                    Motion.REDUCE -> R.string.tools_reduce
                    Motion.ALLOW -> R.string.tools_allow
                },
            )
        }
    }
}

@Composable
private fun <T> Segments(options: List<T>, selected: T, choose: (T) -> Unit, label: @Composable (T) -> String) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        options.forEachIndexed { index, option ->
            SegmentedButton(
                selected = option == selected,
                onClick = { choose(option) },
                shape = SegmentedButtonDefaults.itemShape(index, options.size),
            ) { Text(label(option)) }
        }
    }
}
