package dev.mycroblog.feature.timeline.impl

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/**
 * Decides when the next older page is asked for: as long as the reader is near the end and one can be loaded, and not
 * only at the moment that becomes true. Pages that add nothing to what is shown, because of the reader's languages,
 * are limited: after [LIMIT] of them the reader decides.
 */
internal class OlderPages {
    private var blank by mutableIntStateOf(0)
    private var shown = -1

    /** Whether it stopped to ask the reader. */
    val stopped: Boolean get() = blank >= LIMIT

    fun due(state: PublicTimelineUiState, nearEnd: Boolean): Boolean = nearEnd && state.canLoadOlder && !stopped

    /** A page is asked for while [visible] posts are shown. */
    fun loading(visible: Int) {
        blank = if (visible == shown) blank + 1 else 0
        shown = visible
    }

    /** The reader asked for more. */
    fun resume() {
        blank = 0
        shown = -1
    }

    companion object {
        const val LIMIT = 5
    }
}
