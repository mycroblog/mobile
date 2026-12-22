package dev.mycroblog.core.model

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

@Serializable
enum class SocialKind {
    ACCOUNTS,
    SEARCH_ACCOUNTS,
    POSTS,
    TAGS,
    HASHTAG,
    MESSAGES,

    /** The person of a profile, apart from the lists of their posts. */
    ACCOUNT,
    PROFILE,
    FOLLOWERS,
    FOLLOWING,
    BOOKMARKS,
    FAVOURITES,
    LISTS,
    LIST_POSTS,
    LIST_ACCOUNTS,
    BLOCKS,
    MUTES,
    FOLLOW_REQUESTS,
    FOLLOWED_TAGS,
    FILTERS,
    ANNOUNCEMENTS,
    NOTIFICATION_REQUESTS,
    REQUEST_ITEMS,
    INTERACTION_REQUESTS,
    REPORTS,
    SUGGESTIONS,
    FEATURED_TAGS,
}

enum class ProfileScope { POSTS, REPLIES, MEDIA, LINKS, ARTICLES, TAGGED }

data class SocialFeed(
    val kind: SocialKind,
    val value: String = "",
    val scope: ProfileScope = ProfileScope.POSTS,
    val tag: String? = null,
    val resolve: Boolean = false,
    /** Searches only the accounts that the reader follows. A server before 0.4.1 searches all. */
    val followed: Boolean = false,
) {
    val key: String get() = if (kind == SocialKind.PROFILE) {
        "${kind.name}:$value:$scope:${tag.orEmpty()}"
    } else {
        val scope = if (resolve) {
            "resolve:"
        } else if (followed) {
            "followed:"
        } else {
            ""
        }
        "$scope${kind.name}:$value"
    }
}

@Serializable
data class SocialRelation(
    val following: Boolean = false,
    val requested: Boolean = false,
    val blocking: Boolean = false,
    val muting: Boolean = false,
    val note: String = "",
    val subscribed: Boolean = false,
    val followedBy: Boolean = false,
    val showBoosts: Boolean = true,
)

data class SocialProfile(
    val account: Account,
    val bio: List<ContentBlock>,
    val followers: Int?,
    val following: Int?,
    val relation: SocialRelation?,
    val name: String,
    val source: String?,
    val details: ProfileDetails = ProfileDetails(),
    val editor: ProfileDraft? = null,
)

data class SocialTag(val name: String, val count: Long)
data class SocialMessage(val id: String, val participants: List<Account>, val post: TimelinePost, val unread: Boolean)

data class SocialPage(
    val loaded: Boolean = false,
    val hasOlder: Boolean = false,
    val accounts: List<Account> = emptyList(),
    val posts: List<TimelinePost> = emptyList(),
    val tags: List<SocialTag> = emptyList(),
    val messages: List<SocialMessage> = emptyList(),
    val profile: SocialProfile? = null,
    val tools: List<CommunityItem> = emptyList(),
    val pinnedIds: Set<String> = emptySet(),
    val relationships: Map<String, SocialRelation> = emptyMap(),
) {
    val empty: Boolean get() = accounts.isEmpty() && posts.isEmpty() && tags.isEmpty() && messages.isEmpty() &&
        tools.isEmpty()
}

data class SearchOptions(
    val posts: Boolean = false,
    val suggestions: Boolean = false,
    val remoteFollows: Boolean = true,
)

/** What the server offers a search. A [failure] leaves the last known [options], or null when none was ever read. */
data class SearchOptionsResult(val options: SearchOptions?, val failure: TimelineFailure? = null)

/** Whether the reader follows each of the accounts the server told of. A [failure] leaves the others unknown. */
data class FollowedResult(val known: Map<String, Boolean>, val failure: TimelineFailure? = null)

interface Socials {
    /**
     * Sends a change and applies it to the stored lists. Its result is the server's answer to the change alone: load
     * the feed again for one that [adds][CommunityAction.adds] an entry.
     */
    suspend fun manage(context: ReaderContext, feed: SocialFeed, action: CommunityAction, key: String): TimelineLoad
    fun observe(context: ReaderContext, feed: SocialFeed): Flow<SocialPage>
    suspend fun load(context: ReaderContext, feed: SocialFeed, older: Boolean = false): TimelineLoad
    suspend fun updateProfile(
        context: ReaderContext,
        original: ProfileDraft,
        changes: ProfileDraft,
        avatar: ByteArray?,
        header: ByteArray?,
    ): TimelineLoad
    suspend fun conversation(context: ReaderContext, id: String, hide: Boolean): TimelineLoad
    suspend fun searchOptions(context: ReaderContext): SearchOptionsResult

    /** Which of the accounts [ids] the reader follows or asked to follow. */
    suspend fun followed(context: ReaderContext, ids: List<String>): FollowedResult

    /** How many of the stored conversations are unread. */
    fun unreadConversations(context: ReaderContext): Flow<Int>

    /** Keeps the stored conversations current while the app is visible, also outside their list. */
    suspend fun followConversations(context: ReaderContext)
}
