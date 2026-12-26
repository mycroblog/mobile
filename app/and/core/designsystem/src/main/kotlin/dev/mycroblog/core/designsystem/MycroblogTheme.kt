package dev.mycroblog.core.designsystem

import android.animation.ValueAnimator
import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.format.DateUtils
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.edit
import dev.mycroblog.core.model.DisplayOptions
import java.util.TimeZone
import kotlinx.coroutines.delay

val LocalReaderOptions = staticCompositionLocalOf { DisplayOptions() }
val LocalTimeZone = staticCompositionLocalOf { TimeZone.getDefault() }
internal val LocalSystemReduced = staticCompositionLocalOf { !ValueAnimator.areAnimatorsEnabled() }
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
    var textSize by mutableStateOf(
        TextSize.entries.firstOrNull { it.name == store.getString("text-size", null) }
            ?: TextSize.SYSTEM,
    )
        private set

    /** Whether the lists of posts leave out the row of actions, which come out with a swipe (#246). */
    var compactPosts by mutableStateOf(store.getBoolean("compact-posts", false))
        private set

    /** How large the images, GIFs and videos of a post are drawn (#262). */
    var pictureSize by mutableStateOf(
        PictureSize.entries.firstOrNull { it.name == store.getString("picture-size", null) } ?: PictureSize.LARGE,
    )
        private set

    fun choose(value: PictureSize) {
        pictureSize = value
        store.edit { putString("picture-size", value.name) }
    }

    fun choose(value: Appearance) {
        appearance = value
        store.edit { putString("theme", value.name) }
    }

    fun choose(value: Motion) {
        motion = value
        store.edit { putString("motion", value.name) }
    }

    fun choose(value: TextSize) {
        textSize = value
        store.edit { putString("text-size", value.name) }
    }

    fun chooseCompactPosts(value: Boolean) {
        compactPosts = value
        store.edit { putBoolean("compact-posts", value) }
    }
}

/** [LARGE] is as wide as the post, and [SMALL] a small tile for each, in one row. */
enum class PictureSize { LARGE, SMALL }

val LocalDeviceDisplay = staticCompositionLocalOf<DeviceDisplay?> { null }

/** Whether the lists of posts are compact on this device. */
val compactPosts: Boolean
    @Composable get() = LocalDeviceDisplay.current?.compactPosts == true

/** The Material 3 theme of the app: the dynamic colors of the wallpaper, which every supported version has. */
@Composable
fun MycroblogTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val context = LocalContext.current
    val display = remember(context) { DeviceDisplay(context.applicationContext) }
    val activity = LocalActivity.current as? DisplayActivity
    LaunchedEffect(activity, display.textSize) { activity?.follow(display.textSize) }
    val dark = when (display.appearance) {
        Appearance.SYSTEM -> darkTheme
        Appearance.LIGHT -> false
        Appearance.DARK -> true
    }
    var systemReduced by remember { mutableStateOf(!ValueAnimator.areAnimatorsEnabled()) }
    DisposableEffect(context) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                systemReduced =
                    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
            }
        }
        context.contentResolver.registerContentObserver(
            Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),
            false,
            observer,
        )
        observer.onChange(false)
        onDispose { context.contentResolver.unregisterContentObserver(observer) }
    }
    val reduce = (systemReduced && display.motion == Motion.SYSTEM) || display.motion == Motion.REDUCE
    val colorScheme = if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    CompositionLocalProvider(
        LocalSystemReduced provides systemReduced,
        LocalDeviceDisplay provides display,
        LocalReduceMotion provides reduce,
    ) {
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

/** The current time, read again every minute while the caller is shown, and at once for another [key]. */
@Composable
fun rememberMinute(key: Any?): Long {
    var now by remember(key) { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(key) {
        while (true) {
            delay(DateUtils.MINUTE_IN_MILLIS)
            now = System.currentTimeMillis()
        }
    }
    return now
}

/** How long ago [timestamp] was, short enough for the end of a row; the date once it is more than a week old. */
@Composable
fun relativeTime(timestamp: Long): String {
    val zone = LocalTimeZone.current
    val locale = LocalConfiguration.current.locales[0]
    val now = rememberMinute(timestamp)
    val moment = stringResource(R.string.time_now)
    return remember(timestamp, now, zone, locale) {
        if (now - timestamp in 0 until DateUtils.MINUTE_IN_MILLIS) {
            moment
        } else if (now - timestamp in 0..DateUtils.WEEK_IN_MILLIS) {
            DateUtils.getRelativeTimeSpanString(
                timestamp,
                now,
                DateUtils.MINUTE_IN_MILLIS,
                DateUtils.FORMAT_ABBREV_RELATIVE,
            ).toString()
        } else {
            java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM, locale)
                .apply { timeZone = zone }.format(java.util.Date(timestamp))
        }
    }
}
