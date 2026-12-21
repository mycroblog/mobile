package dev.mycroblog.core.api.models

import kotlin.String
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Two currencies of an exchange rate, one unit of `from` in units of `to`.
 */
@Serializable
public data class ExchangeRatePair(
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
)
