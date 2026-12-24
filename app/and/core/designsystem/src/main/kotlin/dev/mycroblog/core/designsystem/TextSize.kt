package dev.mycroblog.core.designsystem

import android.content.Context
import android.content.res.Configuration
import androidx.activity.ComponentActivity

/** The text size of the app on this device: that of the system, or the [scale] of one of its usual steps. */
enum class TextSize(internal val scale: Float?) {
    SYSTEM(null),
    SMALL(0.85f),
    STANDARD(1f),
    LARGE(1.15f),
    EXTRA_LARGE(1.3f),
}

/**
 * An activity in the chosen [TextSize]. A dialog, a sheet and a menu are windows of their own, which take their text
 * size from the activity and not from the composition around them, so the size is part of its configuration. That is
 * fixed once it is created: another choice creates it again, as a change of the system's text size does.
 */
abstract class DisplayActivity : ComponentActivity() {
    private lateinit var textSize: TextSize

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        textSize = DeviceDisplay(newBase).textSize
        textSize.scale?.let { scale -> applyOverrideConfiguration(Configuration().apply { fontScale = scale }) }
    }

    /** The size may have been chosen in another activity of the app. */
    override fun onResume() {
        super.onResume()
        follow(DeviceDisplay(this).textSize)
    }

    internal fun follow(chosen: TextSize) {
        if (chosen != textSize) recreate()
    }
}
