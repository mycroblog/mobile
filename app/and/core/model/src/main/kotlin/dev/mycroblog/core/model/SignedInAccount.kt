package dev.mycroblog.core.model

import kotlinx.serialization.Serializable

/**
 * An account the user signed in to (ADR-0007 §3): the account [id] of the server at [origin], and what the app shows
 * of it. Its secrets are kept apart, in the Keystore-protected store (ADR-0007 §4).
 */
@Serializable
data class SignedInAccount(
    /** The server's origin, such as `https://example.social`. */
    val origin: String,
    /** The account's id on that server. */
    val id: String,
    /** The username, without the domain. */
    val username: String,
    /** The display name, or the username when it has none. */
    val displayName: String,
    /** The small avatar, or null when the account has none. */
    val avatar: String? = null,
    /** The server's timelines this account is offered (ADR-0002 §6), empty until the instance is read. */
    val timelines: List<PublicTimeline> = emptyList(),
    /**
     * Whether the account must be signed in to again: its refresh token expired or was revoked, and its push
     * subscription ended with it (ADR-0007 §4).
     */
    val needsSignIn: Boolean = false,
    val navigation: ServerNavigation? = null,
    val navigationOrder: NavigationOrder? = null,
    /** Whether the reader was told of [needsSignIn], and answered. */
    val signInAsked: Boolean = false,
    /** What the server lets this account open, or null until it is read: the server then decides. */
    val rights: AccountRights? = null,
) {
    /** The context of this account: the store keys its records by it, apart from every other account's. */
    val context: ReaderContext
        get() = ReaderContext(origin, id)

    /** The host of [origin] with its port when it has one, such as `example.social` or `localhost:8790`. */
    val host: String
        get() = origin.substringAfter("://")

    /** `@username@host`, which names the account on every server. */
    val handle: String
        get() = "@$username@$host"
}

@Serializable
data class AccountRights(val createsEvents: Boolean, val startsRooms: Boolean)

/**
 * The timelines offered to an account signed in to a server: each whose audience is [TimelineAudience.EVERYONE] or
 * [TimelineAudience.SIGNED_IN], none on a [singleUser] server. In the order of [PublicTimeline].
 */
fun offeredSignedInTimelines(
    local: TimelineAudience,
    federated: TimelineAudience,
    singleUser: Boolean,
): List<PublicTimeline> {
    if (singleUser) return emptyList()
    val offered = setOf(TimelineAudience.EVERYONE, TimelineAudience.SIGNED_IN)
    return buildList {
        if (local in offered) add(PublicTimeline.LOCAL)
        if (federated in offered) add(PublicTimeline.FEDERATED)
    }
}

/** The outcome of signing in. */
sealed interface SignInResult {
    /** The user signed in to [account]. */
    data class SignedIn(val account: SignedInAccount) : SignInResult

    /** Signing in did not finish, for [failure]. */
    data class Failed(val failure: SignInFailure) : SignInResult
}

/** Why signing in did not finish, as the screen tells the user. */
sealed interface SignInFailure {
    /** The user closed the browser before the server answered. */
    data object Cancelled : SignInFailure

    /** The user declined on the server's consent screen. */
    data object Denied : SignInFailure

    /** No browser can open the server's sign-in page, or it could not confirm that the answer goes to this app. */
    data object NoBrowser : SignInFailure

    /**
     * The answer was not for the sign-in this app started: its state or its issuer (RFC 9207) did not match, or no
     * sign-in was under way.
     */
    data object Mismatch : SignInFailure

    /** The server did not answer. */
    data object NoAnswer : SignInFailure

    /** The server refused, with [reason] when it gave one. */
    data class Refused(val reason: String?) : SignInFailure

    /** This device could not keep the account. */
    data object NotSaved : SignInFailure

    /**
     * The server at [host] accepted the sign-in, and only the account could not be read, for [cause]. Trying again
     * needs no browser.
     */
    data class AccountUnread(val host: String, val cause: SignInFailure) : SignInFailure
}

/**
 * What the app shows (ADR-0007 §3): an account the user signed in to, the server a reader chose without an account
 * when there is no account, or nothing before either. Screens read it as their state; the data layer never does.
 */
sealed interface ShownContext {
    /** The context the screens read in, or null for [None]. */
    val context: ReaderContext?

    /** The server-provided timelines offered in it (ADR-0002 §6). */
    val timelines: List<PublicTimeline>

    /** No account, and no server chosen. */
    data object None : ShownContext {
        override val context: ReaderContext? get() = null
        override val timelines: List<PublicTimeline> get() = emptyList()
    }

    /** The server of [reader], read without an account. */
    data class Anonymous(val reader: Reader) : ShownContext {
        override val context: ReaderContext get() = reader.context
        override val timelines: List<PublicTimeline> get() = reader.timelines
    }

    /** The account [account]. */
    data class SignedIn(val account: SignedInAccount) : ShownContext {
        override val context: ReaderContext get() = account.context
        override val timelines: List<PublicTimeline> get() = account.timelines
    }
}

/** Where signing in is, for the screens. */
sealed interface SignInStatus {
    /** No sign-in is under way, and the last one was acknowledged. */
    data object Idle : SignInStatus

    /** The sign-in to the server at [origin] is under way: in the browser, or exchanging its code. */
    data class InProgress(val origin: String) : SignInStatus

    /** The last sign-in ended with [result]. */
    data class Finished(val result: SignInResult) : SignInStatus
}
