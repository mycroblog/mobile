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
 * Where exchange rates come from: `native` (entered by the holders of the
 * `manage_finance` permission) or `plugin` (given by a plugin of the operator's). The
 * server's configuration chooses it, never an API.
 */
@Serializable(with = ExchangeRateSource.Serializer::class)
public enum class ExchangeRateSource(
  public val `value`: String,
) {
  @SerialName("native")
  NATIVE("native"),
  @SerialName("plugin")
  PLUGIN("plugin"),
  @SerialName("UNRECOGNIZED")
  UNRECOGNIZED("UNRECOGNIZED"),
  ;

  override fun toString(): String = value

  public object Serializer : KSerializer<ExchangeRateSource> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("dev.mycroblog.core.api.models.ExchangeRateSource", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, `value`: ExchangeRateSource) {
      encoder.encodeString(value.value)
    }

    override fun deserialize(decoder: Decoder): ExchangeRateSource {
      val value = decoder.decodeString()
      val ignoreCase = (decoder as? JsonDecoder)?.json?.configuration?.decodeEnumsCaseInsensitive == true
      return entries.firstOrNull { it.value.equals(value, ignoreCase) } ?: UNRECOGNIZED
    }
  }

  public companion object {
    private val mapping: Map<String, ExchangeRateSource> =
        entries.associateBy(ExchangeRateSource::value)

    public fun fromValue(`value`: String): ExchangeRateSource = mapping[value] ?: UNRECOGNIZED
  }
}
