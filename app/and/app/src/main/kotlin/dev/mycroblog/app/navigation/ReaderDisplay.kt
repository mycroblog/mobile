package dev.mycroblog.app.navigation

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import dev.mycroblog.core.designsystem.LocalReaderOptions
import dev.mycroblog.core.designsystem.LocalTimeZone
import dev.mycroblog.core.designsystem.LocalUpdateDisplay
import dev.mycroblog.core.model.DisplayOptions
import java.util.Locale
import java.util.TimeZone

@Composable
internal fun ReaderDisplay(key: String, load: suspend () -> DisplayOptions?, content: @Composable () -> Unit) {
    var options by remember(key) { mutableStateOf(DisplayOptions()) }
    var edited by remember(key) { mutableStateOf(false) }
    LaunchedEffect(key) {
        val result = load()
        if (!edited && result != null) options = result
    }
    val current = LocalConfiguration.current
    val configuration = remember(options.language, current) {
        Configuration(current).apply { options.language?.let { setLocale(Locale.forLanguageTag(it)) } }
    }
    val base = LocalContext.current
    val localized = remember(configuration, base) { base.createConfigurationContext(configuration) }
    val update: (DisplayOptions) -> Unit = remember(key) {
        { value ->
            options = value
            edited = true
        }
    }
    CompositionLocalProvider(
        LocalReaderOptions provides options,
        LocalTimeZone provides (options.zone?.let { TimeZone.getTimeZone(it) } ?: TimeZone.getDefault()),
        LocalUpdateDisplay provides update,
        LocalConfiguration provides configuration,
        androidx.compose.ui.platform.LocalResources provides localized.resources,
        content = content,
    )
}
