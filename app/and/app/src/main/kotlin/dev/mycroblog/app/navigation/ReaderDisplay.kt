package dev.mycroblog.app.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import dev.mycroblog.core.designsystem.LocalReaderOptions
import dev.mycroblog.core.designsystem.LocalTimeZone
import dev.mycroblog.core.model.DisplayOptions
import java.util.TimeZone

/** Shows [content] as the reader chose it on their server, or with the defaults while nothing is known. */
@Composable
internal fun ReaderDisplay(options: DisplayOptions?, content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalReaderOptions provides (options ?: DisplayOptions()),
        LocalTimeZone provides (options?.zone?.let { TimeZone.getTimeZone(it) } ?: TimeZone.getDefault()),
        content = content,
    )
}
