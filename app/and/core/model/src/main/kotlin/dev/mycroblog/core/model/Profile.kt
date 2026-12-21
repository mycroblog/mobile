package dev.mycroblog.core.model

import kotlinx.serialization.Serializable

@Serializable
data class ProfileFieldInput(val name: String = "", val value: String = "")

@Serializable
data class ProfileDraft(
    val name: String = "",
    val bio: String = "",
    val fields: List<ProfileFieldInput> = emptyList(),
    val locked: Boolean = false,
    val bot: Boolean = false,
    val discoverable: Boolean = false,
    val indexable: Boolean = false,
    val aiOptOut: Boolean = false,
    /** null keeps the feed coupled to search indexing. */
    val feed: Boolean? = null,
    val follows: String = "public",
    val domains: String = "",
    val aiPolicy: String? = null,
) {
    val websites get() = domains.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
    val valid get() = name.lengthInPoints() <= 30 && bio.lengthInPoints() <= 500 &&
        fields.size <= 4 && fields.all { it.name.lengthInPoints() <= 255 && it.value.lengthInPoints() <= 255 } &&
        websites.size <= 100

    private fun String.lengthInPoints() = codePointCount(0, length)
}

@Serializable
data class ProfileField(val name: String, val value: List<ContentBlock>)

@Serializable
data class ProfileRoom(val id: String, val name: String, val role: String, val participants: Int)

@Serializable
data class ProfileEvent(val id: String, val title: String, val starts: String?)

@Serializable
data class ProfileDetails(
    val header: String? = null,
    val locked: Boolean = false,
    val bot: Boolean = false,
    val joined: String? = null,
    val fields: List<ProfileField> = emptyList(),
    val badges: List<String> = emptyList(),
    val movedId: String? = null,
    val movedHandle: String? = null,
    val unavailable: Boolean = false,
    val room: ProfileRoom? = null,
    val events: List<ProfileEvent> = emptyList(),
    val posts: Long? = null,
    val requests: Long? = null,
)

fun ByteArray.profileMimeType(): String = when (decodeToString(0, minOf(size, 6))) {
    "GIF87a", "GIF89a" -> "image/gif"
    else -> "image/jpeg"
}
