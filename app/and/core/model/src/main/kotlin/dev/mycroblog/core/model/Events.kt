package dev.mycroblog.core.model

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

@Serializable
data class EventDate(val start: Long, val end: Long)

@Serializable
data class EventPlaces(
    val venue: String = "",
    val address: String = "",
    val map: String = "",
    val linkName: String = "",
    val link: String = "",
    val speakers: String? = null,
)

@Serializable
data class EventSettings(
    val title: String,
    val description: String,
    val timeZone: String,
    val capacity: Int,
    val visibility: String,
    val disclosure: String,
    val writers: String,
    val approval: String,
    val places: EventPlaces,
)

@Serializable
data class EventInfo(
    val id: String,
    val settings: EventSettings,
    val date: EventDate,
    val state: String,
    val going: Int,
    val organizer: Boolean,
    val coorganizer: Boolean,
    val approved: Boolean,
    val invited: Boolean,
    val answer: String?,
    val boardReadable: Boolean,
    val boardWritable: Boolean,
    val hiddenPlaces: List<String>,
    val voiceRoom: String?,
    val unavailable: String?,
    val cancellation: String?,
    val reason: String?,
    val organizerId: String? = null,
) {
    val active get() = state != "canceled"
    val manager get() = organizer || coorganizer
}

@Serializable
data class EventCandidateInfo(
    val id: String,
    val date: EventDate,
    val yes: Int,
    val maybe: Int,
    val no: Int,
    val vote: String?,
    val confirmed: Boolean,
)

@Serializable
data class EventReminderSettings(val minutes: List<Int>, val defaults: Boolean = false)

@Serializable
data class EventPoll(val options: List<String>, val seconds: Int, val multiple: Boolean, val hideTotals: Boolean)

data class EventMember(val account: Account, val response: String?, val approved: Boolean, val organizer: Boolean)

enum class EventSection { LIST, DETAILS, ATTENDEES, INVITATIONS, BOARD, DATES, VOTES, REMINDERS }

data class EventFeed(
    val section: EventSection,
    val eventId: String? = null,
    val candidate: String? = null,
    val organizer: String? = null,
    val vote: String? = null,
    /** Lists the events that have ended, the latest first, in place of those that have not. */
    val ended: Boolean = false,
) {
    val key get() = "events:${section.name}:$eventId:$candidate:$organizer:$vote${if (ended) ":ended" else ""}"
}

data class EventPage(
    val loaded: Boolean = false,
    val more: Boolean = false,
    val events: List<EventInfo> = emptyList(),
    val people: List<EventMember> = emptyList(),
    val dates: List<EventCandidateInfo> = emptyList(),
    val posts: List<TimelinePost> = emptyList(),
    val reminders: EventReminderSettings? = null,
)

sealed interface EventChange {
    data class Create(val settings: EventSettings, val dates: List<EventDate>, val poll: Boolean) : EventChange
    data class Edit(val original: EventInfo, val settings: EventSettings, val date: EventDate?) : EventChange
    data class Cancel(val reason: String) : EventChange
    data class Respond(val answer: String) : EventChange
    data class Approval(val account: String, val approved: Boolean) : EventChange
    data class Invitation(val account: String, val invite: Boolean) : EventChange
    data class Organizer(val account: String, val assign: Boolean) : EventChange
    data class AddDate(val date: EventDate) : EventChange
    data class Withdraw(val candidate: String) : EventChange
    data class Vote(val candidate: String, val answer: String) : EventChange
    data class Confirm(val candidate: String) : EventChange
    data class Reminders(val settings: EventReminderSettings) : EventChange
}

data class EventResult(val outcome: TimelineLoad, val id: String? = null)

interface Events {
    fun observe(context: ReaderContext, feed: EventFeed): Flow<EventPage>
    suspend fun load(context: ReaderContext, feed: EventFeed, older: Boolean = false): TimelineLoad
    suspend fun change(context: ReaderContext, id: String?, change: EventChange, key: String): EventResult
    suspend fun calendar(context: ReaderContext, id: String): String?
}
