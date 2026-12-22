package dev.mycroblog.app.navigation

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith

/**
 * How one screen gives way to another, by the patterns of Material motion. The values are those of the navigation
 * transitions of androidx.compose.material3, which no stable release has yet.
 */
internal object ScreenTransitions {
    /**
     * Between destinations of the navigation, which have no relation: one fades out before the other fades in, so that
     * what stands in the same place never shows through.
     */
    fun fadeThrough(): ContentTransform =
        fadeIn(tween(210, delayMillis = 90, easing = LinearEasing)) + scaleIn(initialScale = 0.8f) togetherWith
            fadeOut(tween(90, easing = LinearEasing)) + scaleOut(targetScale = 1.05f)

    /** To a screen opened from the one shown. Both move against the reading direction, whose sign is [reading]. */
    fun forward(reading: Int): ContentTransform = sharedAxis(reading)

    /** Back to the screen under the one shown. */
    fun backward(reading: Int): ContentTransform = sharedAxis(-reading).apply { targetContentZIndex = -1f }

    /** While the back gesture is held: the screen shrinks, and shows the one under it from 35 % of the way. */
    fun predictiveBack(): ContentTransform =
        fadeIn(tween(195, delayMillis = 105)) + scaleIn(tween(300), initialScale = 1.1f) togetherWith
            fadeOut(tween(105)) + scaleOut(tween(300), targetScale = 0.9f)

    private fun sharedAxis(direction: Int): ContentTransform {
        val fade = tween<Float>(90, delayMillis = 50, easing = LinearEasing)
        return slideInHorizontally { direction * it / 5 } + fadeIn(fade) togetherWith
            slideOutHorizontally { -direction * it / 5 } + fadeOut(fade)
    }
}
