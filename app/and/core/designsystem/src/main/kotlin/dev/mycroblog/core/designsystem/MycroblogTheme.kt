package dev.mycroblog.core.designsystem

import android.animation.ValueAnimator
import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit
import dev.mycroblog.core.model.DisplayOptions
import java.util.TimeZone

val LocalReaderOptions = staticCompositionLocalOf { DisplayOptions() }
val LocalTimeZone = staticCompositionLocalOf { TimeZone.getDefault() }
val LocalUpdateDisplay = staticCompositionLocalOf<(DisplayOptions) -> Unit> { {} }
val LocalReduceMotion = staticCompositionLocalOf { !ValueAnimator.areAnimatorsEnabled() }

enum class Appearance { SYSTEM, LIGHT, DARK }
enum class Motion { SYSTEM, REDUCE, ALLOW }

class DeviceDisplay(context: Context) {
    private val store = context.getSharedPreferences("device-display", Context.MODE_PRIVATE)
    var appearance by mutableStateOf(
        Appearance.entries.firstOrNull { it.name == store.getString("theme", null) }
            ?: Appearance.SYSTEM,
    )
        private set
    var motion by mutableStateOf(
        Motion.entries.firstOrNull { it.name == store.getString("motion", null) }
            ?: Motion.SYSTEM,
    )
        private set

    fun choose(value: Appearance) {
        appearance = value
        store.edit { putString("theme", value.name) }
    }

    fun choose(value: Motion) {
        motion = value
        store.edit { putString("motion", value.name) }
    }
}

val LocalDeviceDisplay = staticCompositionLocalOf<DeviceDisplay?> { null }

/** The Material 3 theme of the app: the dynamic colors of the wallpaper, which every supported version has. */
@Composable
fun MycroblogTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val context = LocalContext.current
    val display = remember(context) { DeviceDisplay(context.applicationContext) }
    val dark = when (display.appearance) {
        Appearance.SYSTEM -> darkTheme
        Appearance.LIGHT -> false
        Appearance.DARK -> true
    }
    val reduce = when (display.motion) {
        Motion.SYSTEM -> !ValueAnimator.areAnimatorsEnabled()
        Motion.REDUCE -> true
        Motion.ALLOW -> false
    }
    val colorScheme = if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    CompositionLocalProvider(LocalDeviceDisplay provides display, LocalReduceMotion provides reduce) {
        MaterialTheme(colorScheme = colorScheme, content = content)
    }
}

@Composable
fun readerDate(timestamp: Long): String {
    val locale = LocalConfiguration.current.locales[0]
    val zone = LocalTimeZone.current
    return remember(locale, zone, timestamp) {
        java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT, locale)
            .apply { timeZone = zone }.format(java.util.Date(timestamp))
    }
}
