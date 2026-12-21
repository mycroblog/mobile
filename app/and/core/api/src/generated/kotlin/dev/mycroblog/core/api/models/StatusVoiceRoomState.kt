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
 * Whether the room is open or ended.
 */
@Serializable(with = StatusVoiceRoomState.Serializer::class)
public enum class StatusVoiceRoomState(
  public val `value`: String,
) {
  @SerialName("open")
  OPEN("open"),
  @SerialName("ended")
  ENDED("ended"),
  @SerialName("UNRECOGNIZED")
  UNRECOGNIZED("UNRECOGNIZED"),
  ;

  override fun toString(): String = value

  public object Serializer : KSerializer<StatusVoiceRoomState> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("dev.mycroblog.core.api.models.StatusVoiceRoomState", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, `value`: StatusVoiceRoomState) {
      encoder.encodeString(value.value)
    }

    override fun deserialize(decoder: Decoder): StatusVoiceRoomState {
      val value = decoder.decodeString()
      val ignoreCase = (decoder as? JsonDecoder)?.json?.configuration?.decodeEnumsCaseInsensitive == true
      return entries.firstOrNull { it.value.equals(value, ignoreCase) } ?: UNRECOGNIZED
    }
  }

  public companion object {
    private val mapping: Map<String, StatusVoiceRoomState> =
        entries.associateBy(StatusVoiceRoomState::value)

    public fun fromValue(`value`: String): StatusVoiceRoomState = mapping[value] ?: UNRECOGNIZED
  }
}
