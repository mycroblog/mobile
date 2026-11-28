package dev.mycroblog.feature.timeline.api

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

/** The home timeline. */
@Serializable
data object HomeTimelineKey : NavKey

/** The server's local timeline. */
@Serializable
data object LocalTimelineKey : NavKey

/** The server's federated timeline. */
@Serializable
data object FederatedTimelineKey : NavKey

/**
 * The thread of the post [postId] of the server at [origin] (the reader's context, ADR-0007 §3): the detail of a
 * timeline at an expanded width (ADR-0010 §4), pushed on the stack otherwise.
 */
@Serializable
data class ThreadKey(val origin: String, val postId: String) : NavKey

/** The full-screen viewer of the media of the post [postId] of the server at [origin], opened at the medium [index]. */
@Serializable
data class MediaViewerKey(val origin: String, val postId: String, val index: Int) : NavKey
