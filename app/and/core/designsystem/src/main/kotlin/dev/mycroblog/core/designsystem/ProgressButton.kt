package dev.mycroblog.core.designsystem

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** A button that waits for what it started: while it is [busy], it shows the progress and cannot be pressed again. */
@Composable
fun ProgressButton(label: String, busy: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Button(onClick = onClick, modifier = modifier, enabled = !busy) {
        if (busy) {
            CircularProgressIndicator(
                Modifier.padding(end = 8.dp).size(18.dp),
                color = LocalContentColor.current,
                strokeWidth = 2.dp,
            )
        }
        Text(label)
    }
}
