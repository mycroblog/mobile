package dev.mycroblog.feature.timeline.impl

import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ServerAddress
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.TimelinePosition
import dev.mycroblog.core.model.TimelinePost

/** What a pull to refresh read, for the list that was pulled. */
data class PulledPosts(
    /** The posts that the store held after it, newest first. */
    val read: List<TimelinePost>,
    /** The IDs of the posts that were there before it. */
    val before: Set<String>,
)

/** What a public timeline's screen shows, all of it read from the store and the state of its loads. */
data class PublicTimelineUiState(
    /** The server read, or null before one is chosen. */
    val server: ServerAddress? = null,
    /** The context the timeline is read in: the server, and the account when one is signed in to it. */
    val context: ReaderContext? = null,
    /** Whether the store was read. Until then nothing is known of the posts, not even that there are none. */
    val read: Boolean = false,
    /** The posts the store holds, newest first. */
    val posts: List<TimelinePost> = emptyList(),
    /** Whether the store has loaded the timeline at least once, so that no posts means it is empty. */
    val loaded: Boolean = false,
    /** Whether older posts can be loaded. */
    val hasOlder: Boolean = false,
    /** Whether this device dropped older posts, so that the last one here is not the oldest. */
    val trimmed: Boolean = false,
    /** How many of the loaded posts the reader's choice of languages leaves out of [posts]. */
    val hidden: Int = 0,
    /** Whether the newest posts are being loaded, on open or by pull to refresh. */
    val refreshing: Boolean = false,
    /** Whether an older page is being loaded. */
    val loadingOlder: Boolean = false,
    /** What the last pull to refresh read, until the list showed it. [posts] may follow a little later. */
    val pulled: PulledPosts? = null,
    /** Why the last refresh failed, until the next one starts. */
    val refreshFailure: TimelineFailure? = null,
    /** Why the last older page failed, until it is tried again. */
    val olderFailure: TimelineFailure? = null,
    /** Whether a 429 still forbids another request (its `Retry-After` has not passed). */
    val rateLimited: Boolean = false,
    /** The reading position to restore once, or null when there is none or it was restored. */
    val restore: TimelinePosition? = null,
    /** Whether the saved position was looked up (and restored, if any), so that the position may now be saved. */
    val positionReady: Boolean = false,
    /** The posts whose content warning the reader opened. */
    val openContent: Set<String> = emptySet(),
    /** The posts whose sensitive media the reader showed. */
    val shownMedia: Set<String> = emptySet(),
) {
    internal fun positionLoaded(position: TimelinePosition?): PublicTimelineUiState =
        if (positionReady) this else copy(restore = position, positionReady = position == null)

    internal fun positionResolved(): PublicTimelineUiState = copy(restore = null, positionReady = true)

    /** Nothing is read from the store yet, or nothing is stored and the first load is under way. */
    val initialLoading: Boolean
        get() = !read || (posts.isEmpty() && (refreshing || !loaded) && refreshFailure == null)

    /** Whether an older page can be asked for now. */
    val canLoadOlder: Boolean get() = hasOlder && !loadingOlder && olderFailure == null && !rateLimited

    /** The timeline was loaded and holds no posts. */
    val empty: Boolean get() = read && posts.isEmpty() && loaded && !refreshing && refreshFailure == null
}
