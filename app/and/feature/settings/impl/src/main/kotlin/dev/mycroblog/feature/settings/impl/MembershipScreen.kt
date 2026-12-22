package dev.mycroblog.feature.settings.impl

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.mycroblog.core.designsystem.LocalTimeZone
import dev.mycroblog.core.designsystem.SectionHeader
import dev.mycroblog.core.model.BillingInterval
import dev.mycroblog.core.model.MembershipEnd
import dev.mycroblog.core.model.MembershipRefusal
import dev.mycroblog.core.model.MembershipState
import dev.mycroblog.core.model.Price
import java.math.BigDecimal
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Currency
import java.util.Date
import java.util.Locale
import kotlin.time.Instant

/** The account's subscription to its server's support. */
@Composable
internal fun MembershipScreen(model: AccountToolsViewModel, up: () -> Unit) {
    val state by model.membership.uiState.collectAsStateWithLifecycle()
    SectionScreen(
        stringResource(R.string.tools_membership),
        model.membership,
        up,
        empty = EmptySection(
            stringResource(R.string.membership_none),
            state.value?.refusal?.let { stringResource(it.label) },
        ) { it.subscription == null },
    ) { membership, _ ->
        val item = membership.subscription ?: return@SectionScreen
        item { ValueRow(stringResource(R.string.membership_plan), item.plan) }
        item { ValueRow(stringResource(R.string.membership_state), stringResource(item.state.label)) }
        item.end?.let { end ->
            item { ValueRow(stringResource(R.string.membership_end), stringResource(end.label)) }
        }
        item { ValueRow(stringResource(R.string.membership_price), priceText(item.price, item.interval)) }
        item { ValueRow(stringResource(R.string.membership_started), readerDay(item.startedAt)) }
        item.periodEndsAt?.let {
            val label = when (item.state) {
                MembershipState.ACTIVE -> R.string.membership_renews
                MembershipState.CANCELING -> R.string.membership_ends
                else -> R.string.membership_period
            }
            item { ValueRow(stringResource(label), readerDay(it)) }
        }
        item.graceEndsAt?.let {
            item { ValueRow(stringResource(R.string.membership_grace), readerDay(it)) }
        }
        item.next?.let { next ->
            item { SectionHeader(stringResource(R.string.membership_next, readerDay(next.at))) }
            item { ValueRow(next.plan, priceText(next.price, next.interval)) }
        }
    }
}

@Composable
private fun priceText(price: Price, interval: BillingInterval): String {
    val amount = formatPrice(price, LocalConfiguration.current.locales[0])
    return when (interval) {
        BillingInterval.MONTH -> stringResource(R.string.membership_monthly, amount)
        BillingInterval.YEAR -> stringResource(R.string.membership_yearly, amount)
        BillingInterval.UNKNOWN -> amount
    }
}

/** [price] as people write it in [locale], such as "¥500". */
internal fun formatPrice(price: Price, locale: Locale): String {
    val amount = price.amount.toBigDecimalOrNull()
    val currency = runCatching { Currency.getInstance(price.currency) }.getOrNull()
    if (amount == null || currency == null) return "${price.amount} ${price.currency}"
    return NumberFormat.getCurrencyInstance(locale).apply {
        this.currency = currency
        minimumFractionDigits = currency.defaultFractionDigits.coerceAtLeast(0)
        maximumFractionDigits = maxOf(minimumFractionDigits, amount.fraction)
    }.format(amount)
}

private val BigDecimal.fraction: Int get() = stripTrailingZeros().scale().coerceAtLeast(0)

/** The date of [moment] in the reader's language and time zone. */
@Composable
internal fun readerDay(moment: Instant): String {
    val locale = LocalConfiguration.current.locales[0]
    val zone = LocalTimeZone.current
    return remember(moment, locale, zone) {
        DateFormat.getDateInstance(DateFormat.LONG, locale).apply { timeZone = zone }
            .format(Date(moment.toEpochMilliseconds()))
    }
}

private val MembershipState.label: Int
    @StringRes get() = when (this) {
        MembershipState.PENDING -> R.string.membership_pending
        MembershipState.ACTIVE -> R.string.membership_active
        MembershipState.CANCELING -> R.string.membership_canceling
        MembershipState.PAST_DUE -> R.string.membership_past_due
        MembershipState.LAPSED -> R.string.membership_lapsed
        MembershipState.EXPIRED -> R.string.membership_expired
        MembershipState.REVOKED -> R.string.membership_revoked
        MembershipState.ABANDONED -> R.string.membership_abandoned
        MembershipState.UNKNOWN -> R.string.pref_unknown
    }

private val MembershipEnd.label: Int
    @StringRes get() = when (this) {
        MembershipEnd.LAPSED -> R.string.membership_end_lapsed
        MembershipEnd.REVERSED -> R.string.membership_end_reversed
        MembershipEnd.PLAN_RETIRED -> R.string.membership_end_retired
        MembershipEnd.ACCOUNT_SUSPENDED -> R.string.membership_end_suspended
        MembershipEnd.ACCOUNT_CLOSED -> R.string.membership_end_closed
        MembershipEnd.STAFF -> R.string.membership_end_staff
        MembershipEnd.CANCELED -> R.string.membership_end_canceled
        MembershipEnd.UNKNOWN -> R.string.pref_unknown
    }

private val MembershipRefusal.label: Int
    @StringRes get() = when (this) {
        MembershipRefusal.NOT_LOCAL -> R.string.membership_not_local
        MembershipRefusal.EMAIL_UNVERIFIED -> R.string.membership_email
        MembershipRefusal.RESTRICTED -> R.string.membership_restricted
        MembershipRefusal.UNKNOWN -> R.string.membership_refused
    }
