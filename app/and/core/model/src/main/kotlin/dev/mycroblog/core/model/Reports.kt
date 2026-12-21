package dev.mycroblog.core.model

enum class ReportReason { SPAM, LEGAL, VIOLATION, OTHER }

data class ReportRule(val id: String, val text: String, val hint: String?)
data class ReportPosts(val posts: List<TimelinePost>, val next: String?)

sealed interface ReportTarget {
    val accountId: String
    val title: String

    data class Person(val account: Account, private val evidence: TimelinePost? = null) : ReportTarget {
        val post = evidence?.takeIf { it.post.accountId == account.id }
        override val accountId = account.id
        override val title = account.handle ?: account.id
        val remote = account.handle?.removePrefix("@")?.substringAfter('@', "")?.takeIf { it.isNotEmpty() }
    }

    data class Event(override val accountId: String, override val title: String, val id: String) : ReportTarget
    data class Voice(override val accountId: String, override val title: String, val id: String) : ReportTarget
}

data class ReportDraft(
    val target: ReportTarget,
    val reason: ReportReason = ReportReason.OTHER,
    val posts: Set<String> = setOfNotNull((target as? ReportTarget.Person)?.post?.post?.id),
    val rules: Set<String> = emptySet(),
    val comment: String = "",
    val forward: Boolean = false,
) {
    fun valid() = posts.size <= 20 && (posts.isEmpty() || target is ReportTarget.Person) &&
        (!forward || (target as? ReportTarget.Person)?.remote != null) &&
        (if (reason == ReportReason.VIOLATION) rules.size in 1..20 else rules.isEmpty()) &&
        comment.codePointCount(0, comment.length) <= 1000
}

interface Reports {
    suspend fun rules(context: ReaderContext): List<ReportRule>
    suspend fun posts(context: ReaderContext, account: String, cursor: String?): ReportPosts
    suspend fun submit(context: ReaderContext, report: ReportDraft, key: String)
}
