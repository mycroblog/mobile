package dev.mycroblog.core.data

import dev.mycroblog.core.api.client.InstanceClient
import dev.mycroblog.core.api.client.NetworkResult
import dev.mycroblog.core.model.ServerProfile
import java.net.URI

/** What the server at [instance] says about itself; its statistics are left out when it does not show them. */
internal suspend fun serverProfile(instance: InstanceClient): ServerProfile {
    val server = instance.getInstance().socialResult()
    val counts = (instance.getInstanceOverview() as? NetworkResult.Success)?.data?.counts
    fun URI?.web(): String? = this?.takeIf {
        it.scheme?.lowercase() in listOf("http", "https") && it.host != null && it.userInfo == null
    }?.toString()
    return ServerProfile(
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
}
