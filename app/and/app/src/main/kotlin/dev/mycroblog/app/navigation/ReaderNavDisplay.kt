package dev.mycroblog.app.navigation

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.ui.NavDisplay
import dev.mycroblog.core.designsystem.LocalReduceMotion

/**
 * The screens of [entries], moving by their relation: [switched] tells a move to another destination from one deeper or
 * back. It is one NavDisplay whether motion is reduced or not: an entry in two of them, even while one replaces the
 * other, ends the app, since its saved state has one place.
 */
@Composable
internal fun <T : Any> ReaderNavDisplay(entries: List<NavEntry<T>>, switched: () -> Boolean, onBack: () -> Unit) {
    val reduced = LocalReduceMotion.current
    val reading = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
    fun unlessReduced(transition: () -> ContentTransform) =
        if (reduced) EnterTransition.None togetherWith ExitTransition.None else transition()
    NavDisplay(
        entries,
        onBack = onBack,
        transitionSpec = {
            unlessReduced {
                if (switched()) ScreenTransitions.fadeThrough() else ScreenTransitions.forward(reading)
            }
        },
        popTransitionSpec = {
            unlessReduced {
                if (switched()) ScreenTransitions.fadeThrough() else ScreenTransitions.backward(reading)
            }
        },
        predictivePopTransitionSpec = { unlessReduced(ScreenTransitions::predictiveBack) },
    )
}
