package dev.mycroblog.core.data

import dev.mycroblog.core.api.models.FundingMeterVisibility
import dev.mycroblog.core.api.models.Instance
import dev.mycroblog.core.api.models.InstanceAudience
import dev.mycroblog.core.api.models.Money
import dev.mycroblog.core.api.models.NavigationPlace
import dev.mycroblog.core.model.FundingProgress
import dev.mycroblog.core.model.NavigationOrder
import dev.mycroblog.core.model.ServerNavigation

internal fun Instance.serverNavigation(signedIn: Boolean) = ServerNavigation(
    order = NavigationOrder(navigation.bar.names(), navigation.menu.names()),
    voice = voiceEnabled,
    plans = supportersEnabled,
    tips = tipsEnabled,
    supporters = supporterListVisibility == InstanceAudience.EVERYONE ||
        (signedIn && supporterListVisibility == InstanceAudience.SIGNED_IN),
    funding = fundingMeter?.let {
        val amounts = it.visibility == FundingMeterVisibility.AMOUNTS
        FundingProgress(
            month = it.label,
            percent = it.percent,
            covered = it.covered,
            estimated = it.estimated,
            income = if (amounts) it.income?.price() else null,
            target = if (amounts) it.target?.price() else null,
            targetIsCosts = amounts && it.targetIsCosts == true,
        )
    },
)

private fun List<NavigationPlace>.names() = filterNot { it == NavigationPlace.UNRECOGNIZED }.map { it.value }
private fun Money.price() = "$amount $currency"
