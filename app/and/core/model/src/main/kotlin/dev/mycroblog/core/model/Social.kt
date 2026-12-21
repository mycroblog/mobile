package dev.mycroblog.core.model

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

enum class SocialKind { ACCOUNTS, POSTS, TAGS, HASHTAG, MESSAGES, PROFILE, FOLLOWERS, FOLLOWING, BOOKMARKS, FAVOURITES }

data class SocialFeed(val kind: SocialKind, val value: String = "") {
    val key: String get() = "${kind.name}:$value"
}

@Serializable
data class SocialRelation(
    val following: Boolean = false,
    val requested: Boolean = false,
    val blocking: Boolean = false,
    val muting: Boolean = false,
)

data class SocialProfile(
    val account: Account,
    val bio: List<ContentBlock>,
    val followers: Int?,
    val following: Int?,
    val relation: SocialRelation?,
    val name: String,
    val source: String?,
)

data class SocialTag(val name: String, val count: Long)
data class SocialMessage(val id: String, val participants: List<String>, val post: TimelinePost, val unread: Boolean)

data class SocialPage(
    val loaded: Boolean = false,
    val hasOlder: Boolean = false,
    val accounts: List<Account> = emptyList(),
    val posts: List<TimelinePost> = emptyList(),
    val tags: List<SocialTag> = emptyList(),
    val messages: List<SocialMessage> = emptyList(),
    val profile: SocialProfile? = null,
) {
    val empty: Boolean get() = accounts.isEmpty() && posts.isEmpty() && tags.isEmpty() && messages.isEmpty()
}

interface Socials {
    fun observe(context: ReaderContext, feed: SocialFeed): Flow<SocialPage>
    suspend fun load(context: ReaderContext, feed: SocialFeed, older: Boolean = false): TimelineLoad
    suspend fun updateProfile(context: ReaderContext, name: String, bio: String): TimelineLoad
    suspend fun conversation(context: ReaderContext, id: String, hide: Boolean): TimelineLoad
    suspend fun searchable(context: ReaderContext): Boolean
}
