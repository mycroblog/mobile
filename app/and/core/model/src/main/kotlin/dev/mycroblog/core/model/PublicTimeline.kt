package dev.mycroblog.core.model

import kotlinx.serialization.Serializable

/** Timelines share storage and paging. Only the public ones are offered by the server's instance. */
sealed interface Timeline {
    val apiName: String
}

data object HomeTimeline : Timeline {
    override val apiName = "home"
}

/** A timeline that a server provides to everyone (ADR-0002 §6), by its name in the API. */
enum class PublicTimeline(override val apiName: String) : Timeline {
    LOCAL("local"),
    FEDERATED("federated"),
}

/** Who may read a timeline of a server (`InstanceAudience`). */
enum class TimelineAudience {
    OFF,
    SIGNED_IN,
    EVERYONE,

    /** A value this app does not know, which it treats as not offered. */
    UNKNOWN,
}

/**
 * The timelines offered to a reader who has not signed in (`shared/fixtures/public-timelines/cases.json`): each whose
 * audience is [TimelineAudience.EVERYONE], none on a [singleUser] server. In the order of [PublicTimeline].
 */
fun offeredPublicTimelines(
    local: TimelineAudience,
    federated: TimelineAudience,
    singleUser: Boolean,
): List<PublicTimeline> {
    if (singleUser) return emptyList()
    return buildList {
        if (local == TimelineAudience.EVERYONE) add(PublicTimeline.LOCAL)
        if (federated == TimelineAudience.EVERYONE) add(PublicTimeline.FEDERATED)
    }
}

/**
 * The context the app reads in (ADR-0007 §3): the server at [origin], as a reader who has not signed in when
 * [accountId] is null, or as the account [accountId] of that server. The store keys its records by [key], so that the
 * posts of two servers, or of two accounts, never mix.
 */
@Serializable
data class ReaderContext(val origin: String, val accountId: String? = null) {
    /** The key of the context's records in the store: the origin alone without an account. */
    val key: String
        get() = if (accountId == null) origin else "$origin#$accountId"
}

/** The server a reader chose, and the timelines it offers them; [timelines] is empty until the instance is read. */
data class Reader(
    val server: ServerAddress,
    val timelines: List<PublicTimeline>,
    val navigation: ServerNavigation? = null,
) {
    val context: ReaderContext
        get() = ReaderContext(server.origin)
}
