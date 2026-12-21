package dev.mycroblog.core.api.models

import kotlin.String
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The amount of a provider, category, and currency in a period. The costs group by the provider
 * in NFKC and lower case, so `ConoHa`, `conoha`, and `ＣｏｎｏＨａ` share a line.
 */
@Serializable
public data class CostBreakdownLine(
  /**
   * The provider as entered, one spelling for every line of the same grouped provider
   * in the period: the provider of the cost item whose current label was revised last among the
   * items with payments in the period (the larger revision ID on a tie), or, for a provider of
   * imported costs only, the import's provider name (`AWS`, `Google Cloud`).
   */
  @SerialName("provider")
  public val provider: String,
  /**
   * The fixed category of a cost; clients translate its name.
   */
  @SerialName("category")
  public val category: CostCategory,
  /**
   * An amount of money: a decimal string in the major unit with the digits of
   * its currency (`12.34` USD, `1650` JPY), never a JSON number, and its ISO 4217 code.
   */
  @SerialName("amount")
  public val amount: Money,
  /**
   * An amount converted to the instance's base currency (the instance setting
   * `finance_base_currency`), present only while one is set. It is an estimate: each day's
   * amount is converted at the exchange rate in effect that day, the days are summed exactly, and
   * the sum is rounded once to the minor unit of the base currency, half to even. `amount` is in
   * the base currency; `unconverted` holds the amounts of the currencies with no rate to the base
   * currency, which `amount` leaves out, sorted by currency code.
   */
  @SerialName("converted")
  public val converted: ConvertedMoney? = null,
)
