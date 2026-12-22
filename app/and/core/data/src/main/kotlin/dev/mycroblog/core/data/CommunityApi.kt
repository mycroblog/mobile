package dev.mycroblog.core.data

import dev.mycroblog.core.api.client.AccountsClient
import dev.mycroblog.core.api.client.AnnouncementsClient
import dev.mycroblog.core.api.client.FiltersClient
import dev.mycroblog.core.api.client.ListsClient
import dev.mycroblog.core.api.client.NotificationsClient
import dev.mycroblog.core.api.client.ReportsClient
import dev.mycroblog.core.api.client.StatusesClient
import dev.mycroblog.core.api.models.Account
import dev.mycroblog.core.api.models.AccountNoteUpdate
import dev.mycroblog.core.api.models.Announcement
import dev.mycroblog.core.api.models.FollowAccountRequest
import dev.mycroblog.core.api.models.KeywordFilterAction
import dev.mycroblog.core.api.models.KeywordFilterContext
import dev.mycroblog.core.api.models.KeywordFilterKeyword
import dev.mycroblog.core.api.models.KeywordFilterRequest
import dev.mycroblog.core.api.models.ListRequest
import dev.mycroblog.core.api.models.Relationship
import dev.mycroblog.core.api.models.ReportState
import dev.mycroblog.core.api.models.Status
import dev.mycroblog.core.api.pathValue
import dev.mycroblog.core.model.CommunityAction
import dev.mycroblog.core.model.CommunityDetails
import dev.mycroblog.core.model.FilterWord
import dev.mycroblog.core.model.PostContentParser
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialKind
import io.ktor.client.HttpClient
import java.util.UUID
import kotlin.time.Instant

internal data class CommunityResponse(val items: List<CommunityEntry>, val cursor: String? = null)
internal data class CommunityEntry(
    val id: String,
    val details: CommunityDetails,
    val person: Account? = null,
    val post: Status? = null,
)

private fun Announcement.entry() = CommunityEntry(
    id.toString(),
    CommunityDetails.Announcement(
        title,
        PostContentParser.parseHtml(content, emptyList()),
        publishedAt.toEpochMilliseconds(),
        read,
        ended,
        endsAt?.toEpochMilliseconds(),
        revisedAt.toEpochMilliseconds(),
    ),
)

internal suspend fun HttpClient.community(feed: SocialFeed, cursor: String?): CommunityResponse {
    val users = AccountsClient(this)
    val lists = ListsClient(this)
    return when (feed.kind) {
        SocialKind.SUGGESTIONS -> CommunityResponse(
            users.listAccountSuggestions().socialResult().items.map {
                CommunityEntry(it.account.id.toString(), CommunityDetails.Member, it.account)
            },
        )

        SocialKind.FEATURED_TAGS -> CommunityResponse(
            users.listAccountFeaturedTags(UUID.fromString(feed.value)).socialResult().items.map {
                CommunityEntry(
                    it.name,
                    CommunityDetails.Hashtag(it.name, it.statusesCount, it.lastStatusAt?.toEpochMilliseconds()),
                )
            },
        )

        SocialKind.LISTS -> {
            val memberships = if (feed.value.isBlank()) {
                emptySet()
            } else {
                lists.listAccountLists(UUID.fromString(feed.value)).socialResult().items.map { it.id }.toSet()
            }
            CommunityResponse(
                lists.listLists().socialResult().items.map {
                    val details = CommunityDetails.NamedList(it.name, it.membersCount, it.id in memberships)
                    CommunityEntry(it.id.toString(), details)
                },
            )
        }

        SocialKind.LIST_ACCOUNTS, SocialKind.BLOCKS, SocialKind.FOLLOW_REQUESTS -> {
            val page = when (feed.kind) {
                SocialKind.LIST_ACCOUNTS -> lists.listListAccounts(UUID.fromString(feed.value), cursor = cursor)
                SocialKind.BLOCKS -> users.listBlocks(cursor = cursor)
                else -> users.listFollowRequests(cursor = cursor)
            }.socialResult()
            CommunityResponse(
                page.items.map {
                    CommunityEntry(it.id.toString(), CommunityDetails.Member, it)
                },
                page.nextCursor,
            )
        }

        SocialKind.MUTES -> users.listMutes(cursor = cursor).socialResult().let { page ->
            CommunityResponse(
                page.items.map {
                    CommunityEntry(
                        it.account.id.toString(),
                        CommunityDetails.Mute(it.hideNotifications, it.expiresAt?.toEpochMilliseconds()),
                        it.account,
                    )
                },
                page.nextCursor,
            )
        }

        SocialKind.FOLLOWED_TAGS -> {
            val posts = StatusesClient(this)
            if (feed.value.isBlank()) {
                CommunityResponse(
                    posts.listFollowedTags().socialResult().items.map {
                        val info = CommunityDetails.Hashtag(it.name, url = it.url.toString(), following = true)
                        CommunityEntry(it.name, info)
                    },
                )
            } else {
                val name = feed.value.removePrefix("#")
                val tag = posts.getTag(pathValue(if (name.equals("search", true)) "#$name" else name)).socialResult()
                val info = CommunityDetails.Hashtag(tag.name, url = tag.url.toString(), following = tag.following)
                CommunityResponse(listOf(CommunityEntry(tag.name, info)))
            }
        }

        SocialKind.FILTERS -> CommunityResponse(
            FiltersClient(this).listKeywordFilters().socialResult().items.map { filter ->
                val details = CommunityDetails.Filter(
                    filter.title,
                    filter.action == KeywordFilterAction.HIDE,
                    filter.contexts.map { it.value },
                    filter.keywords.map { FilterWord(it.keyword, it.wholeWord) },
                    filter.expiresAt?.toEpochMilliseconds(),
                    filter.expired,
                )
                CommunityEntry(filter.id.toString(), details)
            },
        )

        SocialKind.ANNOUNCEMENTS -> {
            val announcements = AnnouncementsClient(this)
            when (feed.value) {
                "" -> CommunityResponse(announcements.listAnnouncements().socialResult().items.map { it.entry() })

                "history" -> {
                    val page = announcements.listAnnouncementHistory(cursor = cursor).socialResult()
                    CommunityResponse(page.items.map { it.entry() }, page.nextCursor)
                }

                else -> {
                    val item = announcements.getAnnouncement(UUID.fromString(feed.value)).socialResult()
                    CommunityResponse(listOf(item.entry()))
                }
            }
        }

        SocialKind.NOTIFICATION_REQUESTS -> {
            val api = NotificationsClient(this)
            val page = api.listNotificationRequests(cursor = cursor).socialResult()
            val requests = buildList {
                if (cursor == null) {
                    val counts = api.getNotificationRequestSummary().socialResult()
                    add(
                        CommunityEntry(
                            REQUEST_SUMMARY,
                            CommunityDetails.RequestSummary(counts.accountsCount, counts.notificationsCount),
                        ),
                    )
                }
                for (request in page.items) {
                    val details = CommunityDetails.NotificationRequest(
                        request.notificationsCount,
                        request.lastNotification?.type?.value,
                    )
                    add(
                        CommunityEntry(
                            request.id.toString(),
                            details,
                            request.account,
                            request.lastNotification?.status,
                        ),
                    )
                }
            }
            CommunityResponse(requests, page.nextCursor)
        }

        SocialKind.REQUEST_ITEMS -> {
            val api = NotificationsClient(this)
            val id = UUID.fromString(feed.value)
            val page = api.listNotificationRequestNotifications(id, cursor = cursor).socialResult()
            val items = buildList {
                if (cursor == null) {
                    val request = api.getNotificationRequest(id).socialResult()
                    val info = CommunityDetails.NotificationRequest(request.notificationsCount, null)
                    add(CommunityEntry(feed.value, info, request.account))
                }
                for (item in page.items) {
                    val info = CommunityDetails.PendingNotification(
                        item.createdAt.toEpochMilliseconds(),
                        item.type.value,
                        item.eventId ?: item.event?.id?.toString(),
                        item.voiceRoomId ?: item.voiceRoom?.id?.toString(),
                    )
                    add(CommunityEntry(item.id.toString(), info, item.account, item.status))
                }
            }
            CommunityResponse(items, page.nextCursor)
        }

        SocialKind.INTERACTION_REQUESTS -> StatusesClient(
            this,
        ).listInteractionRequests(cursor = cursor).socialResult().let { page ->
            CommunityResponse(
                page.items.map {
                    val details = CommunityDetails.Interaction(it.kind.value, it.status.id.toString())
                    CommunityEntry(it.id.toString(), details, it.account, it.interactingStatus ?: it.status)
                },
                page.nextCursor,
            )
        }

        SocialKind.REPORTS -> ReportsClient(this).listOwnReports(cursor = cursor).socialResult().let { page ->
            CommunityResponse(
                page.items.map {
                    val details = CommunityDetails.Report(
                        it.category.value,
                        it.comment,
                        it.filedAt.toEpochMilliseconds(),
                        it.state == ReportState.RESOLVED,
                        it.forwarded,
                        it.statusIds.map(UUID::toString),
                        it.voiceRoomId,
                        it.eventId,
                    )
                    CommunityEntry(it.id.toString(), details, it.targetAccount)
                },
                page.nextCursor,
            )
        }

        else -> error("Expected an account tool")
    }
}

internal suspend fun HttpClient.manageCommunity(kind: SocialKind, action: CommunityAction, key: String): Relationship? {
    val lists = ListsClient(this)
    val users = AccountsClient(this)
    val posts = StatusesClient(this)
    val filters = FiltersClient(this)
    val notifications = NotificationsClient(this)
    when (action) {
        is CommunityAction.ShowBoosts -> {
            val id = UUID.fromString(action.id)
            // The follow endpoint can also start a follow. Avoid doing so from a stale profile.
            val current = users.getRelationships(listOf(id)).socialResult().items.first { it.id == id }
            if (current.following != true) return current
            return users.followAccount(FollowAccountRequest(showBoosts = action.enabled), id, key).socialResult()
        }

        is CommunityAction.NameList -> {
            val request = ListRequest(action.name.trim())
            if (action.id == null) {
                lists.createList(request, key).socialResult()
            } else {
                lists.updateList(request, UUID.fromString(action.id), key).socialResult()
            }
        }

        is CommunityAction.DeleteList -> lists.deleteList(UUID.fromString(action.id), key).socialResult()

        is CommunityAction.Membership -> {
            val list = UUID.fromString(action.list)
            val account = UUID.fromString(action.account)
            if (action.add) {
                lists.addListAccount(list, account, key).socialResult()
            } else {
                lists.removeListAccount(list, account, key).socialResult()
            }
        }

        is CommunityAction.Hashtag -> {
            val tag = pathValue(action.name.trim().removePrefix("#"))
            if (action.follow) posts.followTag(tag, key).socialResult() else posts.unfollowTag(tag, key).socialResult()
        }

        is CommunityAction.SaveFilter -> {
            val value = action.filter
            val request =
                KeywordFilterRequest(
                    value.title.trim(),
                    if (value.hide) KeywordFilterAction.HIDE else KeywordFilterAction.WARN,
                    value.contexts.map(KeywordFilterContext::fromValue),
                    value.words.map {
                        KeywordFilterKeyword(it.text.trim(), it.whole)
                    },
                    value.expires?.let(Instant::fromEpochMilliseconds),
                )
            if (action.id == null) {
                filters.createKeywordFilter(request, key).socialResult()
            } else {
                filters.updateKeywordFilter(request, UUID.fromString(action.id), key).socialResult()
            }
        }

        is CommunityAction.DeleteFilter -> filters.deleteKeywordFilter(UUID.fromString(action.id), key).socialResult()

        is CommunityAction.Read -> AnnouncementsClient(
            this,
        ).markAnnouncementRead(UUID.fromString(action.id), key).socialResult()

        is CommunityAction.Decide -> {
            val id = UUID.fromString(action.id)
            when (kind) {
                SocialKind.FOLLOW_REQUESTS -> return if (action.accept) {
                    users.acceptFollowRequest(id, key).socialResult()
                } else {
                    users.rejectFollowRequest(id, key).socialResult()
                }

                SocialKind.NOTIFICATION_REQUESTS -> if (action.accept) {
                    notifications.acceptNotificationRequest(id, key).socialResult()
                } else {
                    notifications.dismissNotificationRequest(id, key).socialResult()
                }

                SocialKind.INTERACTION_REQUESTS -> if (action.accept) {
                    posts.acceptInteractionRequest(id, key).socialResult()
                } else {
                    posts.rejectInteractionRequest(id, key).socialResult()
                }

                else -> error("Expected a request")
            }
        }

        is CommunityAction.Note -> {
            val id = UUID.fromString(action.id)
            return if (action.text.isBlank()) {
                users.deleteAccountNote(id, key).socialResult()
            } else {
                users.setAccountNote(AccountNoteUpdate(action.text), id, key).socialResult()
            }
        }

        is CommunityAction.Subscribe -> {
            val id = UUID.fromString(action.id)
            return if (action.subscribe) {
                users.subscribeAccount(
                    id,
                    key,
                ).socialResult()
            } else {
                users.unsubscribeAccount(id, key).socialResult()
            }
        }

        is CommunityAction.RemoveFollower -> return users.removeFollower(UUID.fromString(action.id), key).socialResult()

        is CommunityAction.Restore -> {
            val id = UUID.fromString(action.id)
            return when (kind) {
                SocialKind.BLOCKS -> users.unblockAccount(id, key).socialResult()
                SocialKind.MUTES -> users.unmuteAccount(id, key).socialResult()
                else -> error("Expected a block or mute")
            }
        }
    }
    return null
}
