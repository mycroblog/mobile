package dev.mycroblog.core.api.models

import kotlin.collections.List
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * An amount converted to the instance's base currency (the instance setting
 * `finance_base_currency`), present only while one is set. It is an estimate: each day's
 * amount is converted at the exchange rate in effect that day, the days are summed exactly, and
 * the sum is rounded once to the minor unit of the base currency, half to even. `amount` is in
 * the base currency; `unconverted` holds the amounts of the currencies with no rate to the base
 * currency, which `amount` leaves out, sorted by currency code.
 */
@Serializable
public data class ConvertedMoney(
  /**
   * An amount of money: a decimal string in the major unit with the digits of
   * its currency (`12.34` USD, `1650` JPY), never a JSON number, and its ISO 4217 code.
   */
  @SerialName("amount")
  public val amount: Money,
  @SerialName("unconverted")
  public val unconverted: List<Money>,
)
