package dev.mycroblog.feature.timeline.api

import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.model.PostVisibility
import dev.mycroblog.core.model.ReaderContext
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
 * The thread of the post [postId] of the server at [origin], read as its account [accountId], or without an account
 * when it is null (the context, ADR-0007 §3): the detail of a timeline at an expanded width (ADR-0010 §4), pushed on
 * the stack otherwise.
 */
@Serializable
data class ThreadKey(val origin: String, val postId: String, val accountId: String? = null) : NavKey {
    constructor(context: ReaderContext, postId: String) : this(context.origin, postId, context.accountId)

    val context: ReaderContext
        get() = ReaderContext(origin, accountId)
}

/**
 * The full-screen viewer of the media of the post [postId] of the server at [origin], read as its account
 * [accountId] or without one, opened at the medium [index].
 */
@Serializable
data class MediaViewerKey(val origin: String, val postId: String, val index: Int, val accountId: String? = null) :
    NavKey {
    constructor(context: ReaderContext, postId: String, index: Int) :
        this(context.origin, postId, index, context.accountId)

    val context: ReaderContext
        get() = ReaderContext(origin, accountId)
}

/** The route holds no post body. A share gets its own draft in the selected account. */
@Serializable
data class ComposeKey(
    val origin: String,
    val accountId: String,
    val replyId: String? = null,
    val shareId: String? = null,
    val direct: Boolean = false,
    val directTo: String? = null,
    val quotedStatusId: String? = null,
    val quotedVisibility: PostVisibility? = null,
    val serverDraftId: String? = null,
    /** The published post or article to edit. */
    val editPostId: String? = null,
    val recoveryId: String? = null,
    /** The event whose board the post is for. A reply to a post of a board finds its event by itself. */
    val eventId: String? = null,
) : NavKey {
    val context: ReaderContext get() = ReaderContext(origin, accountId)
}

@Serializable
data class ServerDraftsKey(val origin: String, val accountId: String) : NavKey
