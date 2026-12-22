package dev.mycroblog.app.navigation

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import dev.mycroblog.app.MainActivity
import dev.mycroblog.app.R

internal enum class AppIcon(
    val alias: String,
    @StringRes val title: Int,
    @DrawableRes val mark: Int,
    @ColorRes val background: Int,
) {
    DEFAULT(
        "Default",
        R.string.icon_default,
        R.drawable.launcher_mark,
        R.color.launcher_background,
    ),
    AMBER_TERMINAL(
        "AmberTerminal",
        R.string.icon_amber_terminal,
        R.drawable.launcher_mark_amber_terminal,
        R.color.launcher_background_amber_terminal,
    ),
    DEEP_SEA(
        "DeepSea",
        R.string.icon_deep_sea,
        R.drawable.launcher_mark_deep_sea,
        R.color.launcher_background_deep_sea,
    ),
    LAVENDER_READING(
        "LavenderReading",
        R.string.icon_lavender_reading,
        R.drawable.launcher_mark_lavender_reading,
        R.color.launcher_background_lavender_reading,
    ),
    MATCHA(
        "Matcha",
        R.string.icon_matcha,
        R.drawable.launcher_mark_matcha,
        R.color.launcher_background_matcha,
    ),
    SAKURA(
        "Sakura",
        R.string.icon_sakura,
        R.drawable.launcher_mark_sakura,
        R.color.launcher_background_sakura,
    ),
    SUMI(
        "Sumi",
        R.string.icon_sumi,
        R.drawable.launcher_mark_sumi,
        R.color.launcher_background_sumi,
    ),
}

/** Matches the manifest. Returning to the primary icon clears the component overrides. */
internal fun AppIcon.stateFor(selected: AppIcon): Int = when {
    selected == AppIcon.DEFAULT -> PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
    this == selected -> PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    this == AppIcon.DEFAULT -> PackageManager.COMPONENT_ENABLED_STATE_DISABLED
    else -> PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
}

internal class LauncherIcons(private val context: Context) {
    private val manager = context.packageManager
    private val names = AppIcon.entries.associateWith {
        ComponentName(context, context.packageName + ".launcher." + it.alias)
    }

    private fun enabled(icon: AppIcon) = when (manager.getComponentEnabledSetting(names.getValue(icon))) {
        PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> icon == AppIcon.DEFAULT
        PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
        else -> false
    }

    fun current(): AppIcon? = AppIcon.entries.singleOrNull(::enabled)

    fun select(selected: AppIcon) = synchronized(lock) {
        // A launcher alias can be disabled without disabling the sign-in or notification activity.
        val changes = (listOf(selected) + (AppIcon.entries - selected)).filter {
            manager.getComponentEnabledSetting(names.getValue(it)) != it.stateFor(selected)
        }
        val flags = PackageManager.DONT_KILL_APP
        if (changes.isNotEmpty()) {
            nameTaskByActivity()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                manager.setComponentEnabledSettings(
                    changes.map {
                        PackageManager.ComponentEnabledSetting(names.getValue(it), it.stateFor(selected), flags)
                    },
                )
            } else {
                // Android 12 has no batch API. The requested launcher must exist before retiring the old one.
                for (icon in changes) {
                    if (icon != selected) check(enabled(selected))
                    manager.setComponentEnabledSetting(names.getValue(icon), icon.stateFor(selected), flags)
                }
            }
        }
        check(current() == selected)
    }

    /**
     * Android removes a task named by a component that is disabled, DONT_KILL_APP or not, and a task opened from the
     * launcher is named by its alias. Starting the activity on top of it by its own name renames the task: the
     * activity is singleTop, so it stays as it is and only receives the intent.
     */
    private fun nameTaskByActivity() {
        context.startActivity(
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
    }

    private companion object {
        val lock = Any()
    }
}
