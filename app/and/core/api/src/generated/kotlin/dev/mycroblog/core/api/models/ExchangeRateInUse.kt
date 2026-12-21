package dev.mycroblog.core.api.models

import java.net.URI
import kotlin.String
import kotlinx.serialization.Contextual
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The exchange rate that converts a currency to the base currency, in the direction it was
 * recorded: one unit of `from` is worth `rate` units of `to`, and one of the two is the base
 * currency. Where `to` is the other currency, the totals apply its inverse.
 */
@Serializable
public data class ExchangeRateInUse(
  /**
   * An ISO 4217 alphabetic currency code, such as `JPY` or `USD`.
   */
  @SerialName("from")
  public val from: String,
  /**
   * An ISO 4217 alphabetic currency code, such as `JPY` or `USD`.
   */
  @SerialName("to")
  public val to: String,
  /**
   * An exchange rate as a decimal string above zero, never a JSON number: at most 12
   * digits before the point and 12 after it, such as `150` or `0.0067`. The server answers it
   * without leading or trailing zeros.
   */
  @SerialName("rate")
  public val rate: String,
  /**
   * The date the rate is in effect from.
   */
  @SerialName("effective_on")
  public val effectiveOn: String,
  /**
   * `native` for a rate the operator entered; `plugin` for one that a plugin gave, from
   * `provider_name`.
   */
  @SerialName("source")
  public val source: ExchangeRateSource,
  /**
   * The provider that the plugin named for a `plugin` rate; omitted for `native`.
   */
  @SerialName("provider_name")
  public val providerName: String? = null,
  /**
   * The `https` URL of the provider of a `plugin` rate; omitted when it gave none and for
   * `native`. The server never fetches it.
   */
  @Contextual
  @SerialName("provider_url")
  public val providerUrl: URI? = null,
)
