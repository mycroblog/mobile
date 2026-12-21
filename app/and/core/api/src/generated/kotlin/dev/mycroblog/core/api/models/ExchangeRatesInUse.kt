package dev.mycroblog.core.api.models

import kotlin.String
import kotlin.collections.List
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The exchange rates that convert the totals to the base currency today (UTC): for each
 * currency that has a rate with the base currency, the one rate that applies, ordered by
 * that currency. Rates of pairs without the base currency convert nothing and are left out,
 * and a currency with no rate with the base currency has no entry. No history.
 */
@Serializable
public data class ExchangeRatesInUse(
  /**
   * The instance setting `finance_base_currency` that the totals are converted to.
   */
  @SerialName("base_currency")
  public val baseCurrency: String,
  @SerialName("rates")
  public val rates: List<ExchangeRateInUse>,
)
