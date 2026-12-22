package dev.mycroblog.core.model

import kotlinx.serialization.Serializable

/** Account tools keep only metadata in the page. Accounts and posts are read from the common store. */
@Serializable
sealed interface CommunityDetails {
    @Serializable
    data object Member : CommunityDetails

    @Serializable
    data class Mute(val notifications: Boolean, val until: Long?) : CommunityDetails

    @Serializable
    data class NamedList(val name: String, val count: Int, val member: Boolean = false) : CommunityDetails

    @Serializable
    data class Hashtag(
        val name: String,
        val count: Long? = null,
        val lastAt: Long? = null,
        val url: String? = null,
        val following: Boolean = false,
    ) : CommunityDetails

    @Serializable
    data class Filter(
        val title: String,
        val hide: Boolean,
        val contexts: List<String>,
        val words: List<FilterWord>,
        val expires: Long?,
        val expired: Boolean = false,
    ) : CommunityDetails

    @Serializable
    data class Announcement(
        val title: String,
        val body: List<ContentBlock>,
        val published: Long,
        val read: Boolean,
        val ended: Boolean = false,
        val endsAt: Long? = null,
        val revisedAt: Long? = null,
    ) : CommunityDetails

    @Serializable
    data class NotificationRequest(val count: Long, val latest: String?) : CommunityDetails

    @Serializable
    data class RequestSummary(val accounts: Long, val notifications: Long) : CommunityDetails

    @Serializable
    data class PendingNotification(val time: Long, val type: String, val event: String?, val room: String?) :
        CommunityDetails

    @Serializable
    data class Interaction(val kind: String, val original: String) : CommunityDetails

    @Serializable
    data class Report(
        val category: String,
        val comment: String,
        val filed: Long,
        val resolved: Boolean,
        val forwarded: Boolean,
        val posts: List<String>,
        val room: String?,
        val event: String?,
    ) : CommunityDetails
}

@Serializable
data class FilterWord(val text: String, val whole: Boolean)

data class CommunityItem(val id: String, val details: CommunityDetails, val account: Account?, val post: TimelinePost?)

sealed interface CommunityAction {
    data class Note(val id: String, val text: String) : CommunityAction
    data class ShowBoosts(val id: String, val enabled: Boolean) : CommunityAction
    data class Subscribe(val id: String, val subscribe: Boolean) : CommunityAction
    data class RemoveFollower(val id: String) : CommunityAction
    data class NameList(val id: String?, val name: String) : CommunityAction
    data class DeleteList(val id: String) : CommunityAction
    data class Membership(val list: String, val account: String, val add: Boolean) : CommunityAction
    data class Hashtag(val name: String, val follow: Boolean) : CommunityAction
    data class SaveFilter(val id: String?, val filter: CommunityDetails.Filter) : CommunityAction
    data class DeleteFilter(val id: String) : CommunityAction
    data class Read(val id: String) : CommunityAction
    data class Decide(val id: String, val accept: Boolean) : CommunityAction
    data class Restore(val id: String) : CommunityAction
}

/** Whether the change makes an entry that only the server can describe. */
val CommunityAction.adds: Boolean
    get() = when (this) {
        is CommunityAction.NameList -> id == null
        is CommunityAction.SaveFilter -> id == null
        is CommunityAction.Hashtag -> follow
        is CommunityAction.Membership -> add
        else -> false
    }
