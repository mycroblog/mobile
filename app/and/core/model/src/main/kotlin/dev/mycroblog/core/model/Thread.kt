package dev.mycroblog.core.model

/** The place of a post in a thread: a post it replies to, the post opened, or a reply. */
enum class ThreadRole {
    ANCESTOR,
    FOCUS,
    DESCENDANT,
}

/** A post of a thread by its [id], in the place [role], at the reply [depth] the thread shows it at. */
data class ThreadEntry(val id: String, val role: ThreadRole, val depth: Int)

/** A reply of a thread: the post [id], and the post it replies to, or null when it is not known. */
data class ThreadReply(val id: String, val inReplyToId: String?)

/**
 * The order of a thread (`shared/fixtures/thread/expected.json`): the [ancestors] oldest first at depth 0, the
 * [focus] at depth 0, then the [descendants] in the server's order, each one deeper by one than the post or
 * descendant it replies to, and at depth 1 when that one is not in the thread.
 */
fun arrangeThread(ancestors: List<String>, focus: String, descendants: List<ThreadReply>): List<ThreadEntry> {
    val depths = mutableMapOf(focus to 0)
    val replies = descendants.map { reply ->
        val depth = reply.inReplyToId?.let(depths::get)?.plus(1) ?: 1
        depths.putIfAbsent(reply.id, depth)
        ThreadEntry(reply.id, ThreadRole.DESCENDANT, depth)
    }
    return ancestors.map { ThreadEntry(it, ThreadRole.ANCESTOR, 0) } +
        ThreadEntry(focus, ThreadRole.FOCUS, 0) + replies
}

/** A post of a thread as it is shown: the [post], in the place [role], at the reply [depth]. */
data class ThreadPost(val post: TimelinePost, val role: ThreadRole, val depth: Int) {
    val id: String get() = post.id
}

/**
 * What the store holds of the thread of a post: its [posts] in order, or the post alone as the focus before the
 * thread was loaded ([loaded] false); no posts when the store holds not even the post.
 */
data class StoredThread(val posts: List<ThreadPost>, val loaded: Boolean)

/** The outcome of loading a thread into the store. */
sealed interface ThreadLoad {
    /** The store holds the thread. */
    data object Loaded : ThreadLoad

    /** Nothing was stored, for [failure]. */
    data class Failed(val failure: ThreadFailure) : ThreadLoad
}

/** Why a thread could not be loaded, as the screen tells the reader. */
sealed interface ThreadFailure {
    /** No answer came: the host is unreachable, the connection failed, or it timed out. */
    data object NoAnswer : ThreadFailure

    /** Something this app cannot handle: an answer it cannot read, or a store that failed. */
    data object Unexpected : ThreadFailure

    /** The server answered with an RFC 9457 problem, whose title says why. */
    data class Problem(val title: String) : ThreadFailure

    /** The server limits the rate of requests (429): try again no sooner than [retryAtMillis] (since the epoch). */
    data class RateLimited(val retryAtMillis: Long?) : ThreadFailure

    /** The post is gone, or the reader may not see it (404). */
    data object Gone : ThreadFailure
}
