package dev.mycroblog.app.navigation

import android.content.pm.PackageManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppIconTest {
    @Test
    fun everyChoiceEnablesOnlyItsOwnAliasAndDefaultResetsAllOverrides() {
        assertEquals(AppIcon.entries.size, AppIcon.entries.distinctBy { it.alias }.size)
        for (selected in AppIcon.entries) {
            val enabled = AppIcon.entries.filter {
                when (it.stateFor(selected)) {
                    PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> it == AppIcon.DEFAULT
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
                    else -> false
                }
            }
            assertEquals(listOf(selected), enabled)
        }
        assertTrue(
            AppIcon.entries.all {
                it.stateFor(AppIcon.DEFAULT) == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
            },
        )
    }
}
