package dev.mycroblog.core.api.models

import kotlin.String
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The amount of a cost item, or of a service of the imported costs, in a currency over a
 * period, with the provider and the category of its breakdown line. `provider` is the spelling
 * that the period's breakdown lines of the item's grouped provider show (`CostBreakdownLine`).
 * `name` is the item's name or the service, present only while the instance shows the names;
 * `memo` is the item's memo, present only while the instance shows the memos and the item has
 * one (an imported cost has none).
 */
@Serializable
public data class FinanceCostItemLine(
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
  @SerialName("name")
  public val name: String? = null,
  @SerialName("memo")
  public val memo: String? = null,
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
