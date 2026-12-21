package dev.mycroblog.core.data

import dev.mycroblog.core.api.client.FinanceClient
import dev.mycroblog.core.api.client.InstanceClient
import dev.mycroblog.core.api.client.NetworkError
import dev.mycroblog.core.api.client.NetworkResult
import dev.mycroblog.core.api.models.ConvertedMoney
import dev.mycroblog.core.api.models.CostBreakdownLine
import dev.mycroblog.core.api.models.CostGranularity
import dev.mycroblog.core.api.models.ExchangeRatesInUse
import dev.mycroblog.core.api.models.IncomeTotals
import dev.mycroblog.core.api.models.Money
import dev.mycroblog.core.model.AccountItem
import dev.mycroblog.core.model.AccountPage
import dev.mycroblog.core.model.AccountSection
import dev.mycroblog.core.model.AccountToolUnavailable
import dev.mycroblog.core.model.ServerProfile
import io.ktor.client.HttpClient
import java.net.URI
import java.time.LocalDate

internal val publicInformation = setOf(
    AccountSection.ABOUT,
    AccountSection.COSTS,
    AccountSection.INCOME,
    AccountSection.RATES,
    AccountSection.RESTRICTIONS,
)

internal fun <T> NetworkResult<T>.result(): T = when (this) {
    is NetworkResult.Success -> data

    is NetworkResult.Failure -> {
        val status = (error as? NetworkError.Http)?.statusCode
        if (status == 403 || status == 404) throw AccountToolUnavailable(status)
        error("Account request failed")
    }
}

private fun Money.price() = "$amount $currency"

private fun amounts(values: List<Money>, converted: ConvertedMoney?): String {
    val original = values.joinToString { it.price() }
    if (converted == null) return original
    val all = listOf("≈ ${converted.amount.price()}") + converted.unconverted.map { it.price() }
    return all.joinToString(" + ") + " ($original)"
}

private fun cost(
    label: String,
    totals: List<Money>,
    estimated: Boolean,
    converted: ConvertedMoney?,
    breakdown: List<CostBreakdownLine>,
    details: List<String> = emptyList(),
): AccountItem {
    val lines = listOf(amounts(totals, converted)) + breakdown.map {
        "${it.category.value} · ${it.provider} · ${amounts(listOf(it.amount), it.converted)}"
    } + details
    return AccountItem(label + if (estimated) " · Estimated costs" else " · Costs", lines.joinToString("\n"))
}

private fun IncomeTotals.rows(current: Boolean) = buildList {
    if (current) {
        plans?.forEach { add(AccountItem(it.name, "Members · ${it.members}")) }
        if (tips == true) add(AccountItem("Includes tips"))
    }
    for (period in periods.asReversed()) {
        var line = amounts(period.net, period.netConverted)
        period.balance?.let { line += "\nBalance · " + amounts(it, period.balanceConverted) }
        add(AccountItem(period.label + " · Income", line))
    }
}

private fun ExchangeRatesInUse.rows() = rates.map {
    AccountItem("${it.from} → ${it.to}", "${it.rate} · ${it.effectiveOn} · ${it.providerName ?: it.source.value}")
}

private suspend fun about(instance: InstanceClient): AccountPage {
    val server = instance.getInstance().result()
    val counts = (instance.getInstanceOverview() as? NetworkResult.Success)?.data?.counts
    fun URI?.web(): String? = this?.takeIf {
        it.scheme?.lowercase() in listOf("http", "https") && it.host != null && it.userInfo == null
    }?.toString()
    val profile = ServerProfile(
        name = server.name,
        domain = server.domain,
        introduction = server.description?.takeIf { it.isNotBlank() } ?: server.shortDescription,
        image = server.thumbnail?.url.web(),
        imageAlt = server.thumbnail?.alt,
        members = counts?.members,
        startedAt = counts?.startedAt,
        closure = server.closure?.let { ServerProfile.Closure(it.message, it.closesAt, it.exportUntil) },
        rules = server.rules.map { ServerProfile.Rule(it.text, it.hint?.takeIf(String::isNotBlank)) },
        contact = server.contact?.account?.acct,
        email = server.contact?.email,
        terms = server.termsUrl.web(),
        privacy = server.privacyPolicyUrl.web(),
        commerce = server.commerceDisclosureUrl.web(),
        status = server.statusPageUrl.web(),
        source = server.sourceUrl.web(),
        version = server.version,
    )
    return AccountPage(emptyList(), about = profile)
}

internal suspend fun serverBooks(http: HttpClient, section: AccountSection, year: Int, today: LocalDate): AccountPage {
    val from = "$year-01-01"
    val to = minOf(today.toString(), "$year-12-31")
    val older = if (year > 1970) (year - 1).toString() else null
    val instance = InstanceClient(http)
    val month = CostGranularity.MONTH
    return when (section) {
        AccountSection.ABOUT -> about(instance)

        AccountSection.COSTS -> {
            val periods = instance.getInstanceCostTotals(month, from, to).result().periods
            AccountPage(
                periods.asReversed().map {
                    cost(it.label, it.totals, it.estimated, it.converted, it.breakdown)
                },
                older,
            )
        }

        AccountSection.INCOME -> {
            val value = instance.getInstanceIncomeTotals(month, from, to).result()
            AccountPage(value.rows(year == today.year), older)
        }

        AccountSection.FINANCE -> {
            val finance = FinanceClient(http)
            val periods = finance.getFinanceCostTotals(month, from, to).result().periods
            val rows = periods.asReversed().map {
                val detail = it.items.map { item ->
                    listOfNotNull(item.provider, item.name, item.memo, item.amount.price()).joinToString(" · ")
                }
                cost(it.label, it.totals, it.estimated, it.converted, it.breakdown, detail)
            }.toMutableList()
            rows += finance.getFinanceIncomeTotals(month, from, to).result().rows(year == today.year)
            if (year == today.year) {
                val rates = finance.getFinanceExchangeRates()
                if (rates is NetworkResult.Success) rows += rates.data.rows()
            }
            AccountPage(rows, older)
        }

        AccountSection.RATES -> AccountPage(instance.getInstanceExchangeRates().result().rows())

        else -> error("Unexpected section")
    }
}
