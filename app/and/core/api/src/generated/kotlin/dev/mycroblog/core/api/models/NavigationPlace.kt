package dev.mycroblog.core.api.models

import kotlin.String
import kotlin.collections.Map
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder

/**
 * A place of the navigation that readers may sort. The places of the reader's
 * rights (moderation, admin, finance) and "about this server" are not among them. New places may
 * be added; clients leave out the ones they do not know.
 */
@Serializable(with = NavigationPlace.Serializer::class)
public enum class NavigationPlace(
  public val `value`: String,
) {
  @SerialName("home")
  HOME("home"),
  @SerialName("local")
  LOCAL("local"),
  @SerialName("federated")
  FEDERATED("federated"),
  @SerialName("notifications")
  NOTIFICATIONS("notifications"),
  @SerialName("direct_messages")
  DIRECT_MESSAGES("direct_messages"),
  @SerialName("search")
  SEARCH("search"),
  @SerialName("profile")
  PROFILE("profile"),
  @SerialName("bookmarks")
  BOOKMARKS("bookmarks"),
  @SerialName("favourites")
  FAVOURITES("favourites"),
  @SerialName("settings")
  SETTINGS("settings"),
  @SerialName("lists")
  LISTS("lists"),
  @SerialName("announcements")
  ANNOUNCEMENTS("announcements"),
  @SerialName("voice_rooms")
  VOICE_ROOMS("voice_rooms"),
  @SerialName("events")
  EVENTS("events"),
  @SerialName("supporters")
  SUPPORTERS("supporters"),
  @SerialName("funding")
  FUNDING("funding"),
  @SerialName("UNRECOGNIZED")
  UNRECOGNIZED("UNRECOGNIZED"),
  ;

  override fun toString(): String = value

  public object Serializer : KSerializer<NavigationPlace> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("dev.mycroblog.core.api.models.NavigationPlace", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, `value`: NavigationPlace) {
      encoder.encodeString(value.value)
    }

    override fun deserialize(decoder: Decoder): NavigationPlace {
      val value = decoder.decodeString()
      val ignoreCase = (decoder as? JsonDecoder)?.json?.configuration?.decodeEnumsCaseInsensitive == true
      return entries.firstOrNull { it.value.equals(value, ignoreCase) } ?: UNRECOGNIZED
    }
  }

  public companion object {
    private val mapping: Map<String, NavigationPlace> = entries.associateBy(NavigationPlace::value)

    public fun fromValue(`value`: String): NavigationPlace = mapping[value] ?: UNRECOGNIZED
  }
}
