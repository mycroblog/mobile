package dev.mycroblog.core.model

import kotlin.time.Instant

data class ServerProfile(
    val name: String,
    val domain: String,
    val introduction: String?,
    val image: String?,
    val imageAlt: String?,
    val members: Int?,
    val startedAt: Instant?,
    val closure: Closure?,
    val rules: List<Rule>,
    val contact: String?,
    val email: String?,
    val terms: String?,
    val privacy: String?,
    val commerce: String?,
    val status: String?,
    val source: String?,
    val version: String,
) {
    data class Closure(val message: String?, val closesAt: Instant, val exportUntil: Instant)
    data class Rule(val text: String, val hint: String?)
}
