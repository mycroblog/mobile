package dev.mycroblog.core.data

import dev.mycroblog.core.api.client.EventsClient
import dev.mycroblog.core.api.client.NetworkResult
import dev.mycroblog.core.api.models.Account
import dev.mycroblog.core.api.models.AccountFieldSource
import dev.mycroblog.core.api.models.CredentialAccount
import dev.mycroblog.core.api.models.FollowsVisibility
import dev.mycroblog.core.api.models.UpdateCredentialsRequest
import dev.mycroblog.core.model.Account as AccountRecord
import dev.mycroblog.core.model.CustomEmoji
import dev.mycroblog.core.model.PostContentParser
import dev.mycroblog.core.model.ProfileDetails
import dev.mycroblog.core.model.ProfileDraft
import dev.mycroblog.core.model.ProfileEvent
import dev.mycroblog.core.model.ProfileField
import dev.mycroblog.core.model.ProfileFieldInput
import dev.mycroblog.core.model.ProfileRoom
import dev.mycroblog.core.model.profileMimeType
import io.ktor.client.HttpClient

internal fun CredentialAccount.profileDraft() = ProfileDraft(
    displayName, source.note, source.fields.map { ProfileFieldInput(it.name, it.value) }, locked,
    bot, discoverable, indexable, aiOptOut, feedEnabled.takeUnless { feedFollowsIndexable },
    followsVisibility.value, attributionDomains.joinToString("\n"),
)

internal fun CredentialAccount.toRecord(): AccountRecord {
    val emojis = emojis.map { it.toModel() }
    return AccountRecord(
        id = id.toString(),
        displayName = PostContentParser.parsePlainRuns(displayName.ifEmpty { username }, emojis),
        handle = "@$acct",
        avatar = (avatar?.animated?.small ?: avatar?.small)?.url?.toString(),
        emojis = emojis,
        url = url.toString(),
    )
}

/** The parts of [details] that the owner's own form changes. */
internal fun CredentialAccount.applyTo(details: ProfileDetails, emojis: List<CustomEmoji>) = details.copy(
    header = (header?.animated?.medium ?: header?.large)?.url?.toString(),
    locked = locked,
    bot = bot,
    fields = fields.map { ProfileField(it.name, PostContentParser.parseHtml(it.value, emojis)) },
)

internal suspend fun Account.details(client: HttpClient, owner: CredentialAccount?): ProfileDetails {
    val upcoming = if (unavailable == true || moved != null) {
        emptyList()
    } else {
        when (val response = EventsClient(client).listEvents(limit = 3, organizerId = id)) {
            is NetworkResult.Success -> response.data.items.map {
                ProfileEvent(
                    it.id.toString(),
                    it.title,
                    it.startsAt.toString().takeUnless { _ -> it.state.value == "unscheduled" },
                )
            }

            is NetworkResult.Failure -> emptyList()
        }
    }
    val custom = toAccount().emojis
    return ProfileDetails(
        (header?.animated?.medium ?: header?.large)?.url?.toString(), locked, bot, createdAt.toString(),
        fields.map { ProfileField(it.name, PostContentParser.parseHtml(it.value, custom)) },
        badges.map { it.label }, moved?.id?.toString(), moved?.acct, unavailable == true,
        voiceRoom?.let { ProfileRoom(it.id.toString(), it.name, it.role.value, it.participantsCount) },
        upcoming, owner?.statusesCount, owner?.followRequestsCount,
    )
}

internal suspend fun HttpClient.profileImageId(image: ByteArray?, purpose: String): String? = when {
    image == null -> null
    image.isEmpty() -> ""
    else -> uploadAccountImage(image, image.profileMimeType(), purpose).toString()
}

// Only send changes. Sending feed_enabled even with the same value would override inheritance.
internal fun ProfileDraft.request(original: ProfileDraft, avatar: String?, header: String?): UpdateCredentialsRequest {
    require(valid)
    return UpdateCredentialsRequest(
        displayName = name.takeIf { it != original.name },
        note = bio.takeIf { it != original.bio },
        fields = fields.takeIf { it != original.fields }?.map { AccountFieldSource(it.name, it.value) },
        avatarMediaId = avatar,
        headerMediaId = header,
        locked = locked.takeIf { it != original.locked },
        bot = bot.takeIf { it != original.bot },
        discoverable = discoverable.takeIf { it != original.discoverable },
        indexable = indexable.takeIf { it != original.indexable },
        aiOptOut = aiOptOut.takeIf { it != original.aiOptOut },
        feedEnabled = feed?.takeIf { it != original.feed },
        followsVisibility = follows.takeIf { it != original.follows }?.let { value ->
            FollowsVisibility.entries.first { it.value == value }
        },
        attributionDomains = websites.takeIf { it != original.websites },
    )
}
