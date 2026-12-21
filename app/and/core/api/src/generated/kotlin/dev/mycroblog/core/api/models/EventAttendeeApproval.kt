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
 * How the attendees of an event are approved: `manual` the organizer or a co-organizer approves
 * each, and `automatic` an answer of `going` or `maybe` is approved when it is given (or carried
 * from the date poll), unless the organizers revoked that attendee's approval last. Turning it to
 * `automatic` approves the attendees who answer `going` or `maybe` and were not revoked; turning
 * it back to `manual` keeps every approval.
 */
@Serializable(with = EventAttendeeApproval.Serializer::class)
public enum class EventAttendeeApproval(
  public val `value`: String,
) {
  @SerialName("manual")
  MANUAL("manual"),
  @SerialName("automatic")
  AUTOMATIC("automatic"),
  @SerialName("UNRECOGNIZED")
  UNRECOGNIZED("UNRECOGNIZED"),
  ;

  override fun toString(): String = value

  public object Serializer : KSerializer<EventAttendeeApproval> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("dev.mycroblog.core.api.models.EventAttendeeApproval", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, `value`: EventAttendeeApproval) {
      encoder.encodeString(value.value)
    }

    override fun deserialize(decoder: Decoder): EventAttendeeApproval {
      val value = decoder.decodeString()
      val ignoreCase = (decoder as? JsonDecoder)?.json?.configuration?.decodeEnumsCaseInsensitive == true
      return entries.firstOrNull { it.value.equals(value, ignoreCase) } ?: UNRECOGNIZED
    }
  }

  public companion object {
    private val mapping: Map<String, EventAttendeeApproval> =
        entries.associateBy(EventAttendeeApproval::value)

    public fun fromValue(`value`: String): EventAttendeeApproval = mapping[value] ?: UNRECOGNIZED
  }
}
