package dev.mycroblog.core.data

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dev.mycroblog.core.api.RetryAfterRecorder
import dev.mycroblog.core.api.client.ApiConfiguration
import dev.mycroblog.core.api.client.EventsClient
import dev.mycroblog.core.api.client.NetworkError
import dev.mycroblog.core.api.client.NetworkResult
import dev.mycroblog.core.api.client.PreferencesClient
import dev.mycroblog.core.api.models.Account as ApiAccount
import dev.mycroblog.core.api.models.Event
import dev.mycroblog.core.api.models.EventAnswer
import dev.mycroblog.core.api.models.EventCancelRequest
import dev.mycroblog.core.api.models.EventInvitationCreate
import dev.mycroblog.core.api.models.EventRSVP
import dev.mycroblog.core.api.models.EventReminders
import dev.mycroblog.core.api.models.EventRemindersUpdate
import dev.mycroblog.core.api.models.EventVote
import dev.mycroblog.core.api.models.EventVoteUpdate
import dev.mycroblog.core.api.queryValue
import dev.mycroblog.core.data.store.SocialEntity
import dev.mycroblog.core.data.store.SocialRow
import dev.mycroblog.core.data.store.StoreDatabase
import dev.mycroblog.core.data.store.TimelineRow
import dev.mycroblog.core.data.store.WriteJournal.Part
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.EventCandidateInfo
import dev.mycroblog.core.model.EventChange
import dev.mycroblog.core.model.EventFeed
import dev.mycroblog.core.model.EventInfo
import dev.mycroblog.core.model.EventMember
import dev.mycroblog.core.model.EventPage
import dev.mycroblog.core.model.EventReminderSettings
import dev.mycroblog.core.model.EventResult
import dev.mycroblog.core.model.EventSection
import dev.mycroblog.core.model.Events
import dev.mycroblog.core.model.PostRecord
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.TimelineLoad
import dev.mycroblog.core.model.TimelinePost
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

@Module
@InstallIn(SingletonComponent::class)
abstract class EventModule {
    @Binds abstract fun events(repository: EventRepository): Events
}

@Singleton
class EventRepository @Inject constructor(
    private val engine: HttpClientEngine,
    database: StoreDatabase,
    private val accounts: AccountRepository,
) : Events {
    private val dao = database.timelines()
    private val json = storeJson()
    private val authors = DecodedCache(Account.serializer())
    private val posts = DecodedCache(PostRecord.serializer())

    @Serializable
    private data class Membership(val answer: String?, val approved: Boolean, val organizer: Boolean)

    override fun observe(context: ReaderContext, feed: EventFeed) = dao.socialRows(context.key, feed.key).paced()
        .map { page(feed, it) }.distinctUntilChanged().flowOn(Dispatchers.Default)

    private fun TimelineRow.decode(): TimelinePost? {
        val post = posts.decode(post) ?: return null
        val author = authors.decode(account) ?: return null
        return timelinePost(post, author, null) { null }
    }

    private fun page(feed: EventFeed, rows: List<SocialRow>): EventPage {
        val header = rows.firstOrNull { it.entry.position == -1 }?.entry ?: return EventPage()
        val events = mutableListOf<EventInfo>()
        val people = mutableListOf<EventMember>()
        val dates = mutableListOf<EventCandidateInfo>()
        val board = mutableListOf<TimelinePost>()
        for (row in rows.drop(1)) {
            val member = json.stored<Membership>(row.entry.relation)
            row.person?.let(authors::decode)?.let {
                people += EventMember(it, member?.answer, member?.approved == true, member?.organizer == true)
            }
            row.status?.decode()?.let(board::add)
            val data = row.entry.metadata
            when (feed.section) {
                EventSection.LIST, EventSection.DETAILS -> json.stored<EventInfo>(data)?.let(events::add)
                EventSection.DATES -> json.stored<EventCandidateInfo>(data)?.let(dates::add)
                else -> Unit
            }
        }
        return EventPage(
            true,
            header.cursor != null,
            events,
            people,
            dates,
            board,
            json.stored<EventReminderSettings>(header.metadata),
        )
    }

    private inner class Batch(val context: ReaderContext, val feed: EventFeed) {
        val rows = mutableListOf<SocialEntity>()
        val people = mutableListOf<Account>()
        val board = mutableListOf<PostRecord>()
        var header = SocialEntity(context.key, feed.key, -1, "", loadedAt = System.currentTimeMillis())

        fun addEvent(event: Event) {
            val host = event.organizer.toAccount()
            people += host
            rows += row(event.id.toString()).copy(accountId = host.id, metadata = json.encodeToString(event.info()))
            if (feed.section == EventSection.DETAILS) event.coorganizers.forEach { member(it) }
        }

        fun reminders(value: EventReminders) {
            header =
                header.copy(metadata = json.encodeToString(EventReminderSettings(value.minutesBefore, value.defaults)))
        }

        private fun row(id: String) = SocialEntity(context.key, feed.key, 0, id)

        private fun member(
            person: ApiAccount,
            answer: String? = null,
            approved: Boolean = false,
            organizer: Boolean = false,
        ) {
            val account = person.toAccount()
            people += account
            rows +=
                row(
                    account.id,
                ).copy(accountId = account.id, relation = json.encodeToString(Membership(answer, approved, organizer)))
        }

        suspend fun fetch(client: HttpClient, cursor: String?): String? {
            val api = EventsClient(client)
            fun id() = UUID.fromString(feed.eventId)
            return when (feed.section) {
                EventSection.LIST -> {
                    val page = api.listEvents(
                        ended = true.takeIf { feed.ended },
                        organizerId = feed.organizer?.let(UUID::fromString),
                        cursor = cursor,
                    ).result()
                    // A server before 0.4.1 does not know the ended ones and answers with the others.
                    val latest = Clock.System.now() + CLOCK_DIFFERENCE
                    val events = if (feed.ended) page.items.filter { it.endsAt <= latest } else page.items
                    events.forEach(::addEvent)
                    page.nextCursor.takeIf { events.size == page.items.size }
                }

                EventSection.DETAILS -> {
                    addEvent(api.getEvent(id()).result())
                    null
                }

                EventSection.ATTENDEES -> api.listEventAttendees(id(), cursor = cursor).result().also { page ->
                    page.items.forEach { member(it.account, it.answer.value, it.approved, it.organizes) }
                }.nextCursor

                EventSection.INVITATIONS -> api.listEventInvitations(id(), cursor = cursor).result().also { page ->
                    page.items.forEach { member(it.account) }
                }.nextCursor

                EventSection.BOARD -> api.listEventBoard(id(), cursor = cursor).result().also { page ->
                    for (item in page.items) {
                        val records = item.toRecords()
                        people += records.accounts
                        board += records.posts
                        rows += row(item.id.toString()).copy(postId = item.id.toString())
                    }
                }.nextCursor

                EventSection.DATES -> {
                    api.listEventCandidates(id()).result().items.forEach {
                        rows += row(it.id.toString()).copy(metadata = json.encodeToString(it.info()))
                    }
                    null
                }

                EventSection.VOTES -> api.listEventCandidateVotes(
                    id(),
                    UUID.fromString(feed.candidate),
                    vote = feed.vote?.let(EventVote::fromValue),
                    cursor = cursor,
                ).result().also { page ->
                    page.items.forEach { member(it.account, it.vote.value) }
                }.nextCursor

                EventSection.REMINDERS -> {
                    reminders(PreferencesClient(client).getEventReminders().result())
                    null
                }
            }
        }

        /** Writes what the server answered to a change: nothing newer is known. */
        suspend fun save() {
            accounts.writeIfSignedIn(context) {
                dao.atomically {
                    upsert(null)
                    dao.writeSocial(header, rows.distinctBy { it.id }, emptyList(), emptyList())
                    dao.journal.wrote(context.key, Part.Order(feed.key))
                }
            }
        }

        private suspend fun upsert(asked: Long?) {
            dao.upsertAccounts(people.distinctBy { it.id }.map { it.toEntity(context) }, asked)
            dao.upsertPosts(board.distinctBy { it.id }.map { it.toEntity(context) }, asked)
        }

        /** Writes the page after [requested], or without it the newest, as it was asked for at [asked]. */
        suspend fun merge(requested: String?, cursor: String?, asked: Long) = accounts.writeIfSignedIn(context) {
            dao.atomically {
                val stored = dao.social(context.key, feed.key)
                val previous = stored.drop(1)
                val order = Part.Order(feed.key)
                // The list started again during the request: this page no longer follows its last one.
                if (requested != null && stored.firstOrNull()?.cursor != requested) return@atomically
                upsert(asked)
                if (dao.journal.isNewer(context.key, order, asked)) return@atomically
                if (requested == null) dao.journal.answered(context.key, order, asked)
                val answered = rows.filterNot { row ->
                    row.postId?.let { dao.journal.isRemoved(context.key, Part.Post(it), asked) } == true
                }
                val seen = answered.mapTo(mutableSetOf()) { it.id }
                val overlap = previous.indexOfLast { it.id in seen }
                val tail = if (cursor != null && overlap >= 0) previous.drop(overlap + 1) else emptyList()
                val (list, next) = when {
                    requested != null -> previous + answered to cursor
                    tail.isEmpty() -> answered to cursor
                    else -> answered + tail to stored.first().cursor
                }
                dao.writeSocial(header.copy(cursor = next), list.distinctBy { it.id }, emptyList(), emptyList())
            }
        }
    }

    override suspend fun load(context: ReaderContext, feed: EventFeed, older: Boolean) = request(context) { client ->
        dao.journal.asking { asked ->
            val requested = if (older) {
                dao.social(context.key, feed.key).firstOrNull()?.cursor ?: return@request
            } else {
                null
            }
            val batch = Batch(context, feed)
            batch.merge(requested, batch.fetch(client, requested?.let(::queryValue)), asked)
        }
    }

    override suspend fun change(context: ReaderContext, id: String?, change: EventChange, key: String): EventResult {
        var resultId = id
        val outcome = request(context) { client ->
            val api = EventsClient(client)
            fun event() = UUID.fromString(id)
            val response = when (change) {
                is EventChange.Create -> api.createEvent(change.request(), key).result()

                is EventChange.Edit -> api.updateEvent(change.request(), event(), key).result()

                is EventChange.Cancel -> api.cancelEvent(
                    EventCancelRequest(
                        change.reason.ifBlank {
                            null
                        },
                    ),
                    event(),
                    key,
                ).result()

                is EventChange.Respond -> api.answerEvent(
                    EventRSVP(EventAnswer.fromValue(change.answer)),
                    event(),
                    key,
                ).result()

                is EventChange.Organizer -> {
                    val person = UUID.fromString(change.account)
                    if (change.assign) {
                        api.assignEventCoorganizer(event(), person, key).result()
                    } else {
                        api.removeEventCoorganizer(event(), person, key).result()
                    }
                }

                is EventChange.Confirm -> api.confirmEventCandidate(
                    event(),
                    UUID.fromString(change.candidate),
                    key,
                ).result()

                is EventChange.Reminders -> {
                    val settings = change.settings
                    val body =
                        EventRemindersUpdate(settings.minutes.takeUnless { settings.defaults }, settings.defaults)
                    val updated = PreferencesClient(client).updateEventReminders(body, key).result()
                    Batch(context, EventFeed(EventSection.REMINDERS)).apply { reminders(updated) }.save()
                    null
                }

                is EventChange.Approval -> {
                    val person = UUID.fromString(change.account)
                    if (change.approved) {
                        api.approveEventAttendee(event(), person, key).result()
                    } else {
                        api.revokeEventAttendeeApproval(event(), person, key).result()
                    }
                    null
                }

                is EventChange.Invitation -> {
                    val person = UUID.fromString(change.account)
                    if (change.invite) {
                        api.inviteToEvent(EventInvitationCreate(person), event(), key).result()
                    } else {
                        api.revokeEventInvitation(event(), person, key).result()
                    }
                    null
                }

                is EventChange.AddDate -> {
                    api.addEventCandidate(change.date.candidate(), event(), key).result()
                    null
                }

                is EventChange.Withdraw -> {
                    api.withdrawEventCandidate(event(), UUID.fromString(change.candidate), key).result()
                    null
                }

                is EventChange.Vote -> {
                    api.voteEventCandidate(
                        EventVoteUpdate(EventVote.fromValue(change.answer)),
                        event(),
                        UUID.fromString(change.candidate),
                        key,
                    ).result()
                    null
                }
            }
            if (response != null) {
                resultId = response.id.toString()
                Batch(context, EventFeed(EventSection.DETAILS, resultId)).apply { addEvent(response) }.save()
            }
        }
        return EventResult(outcome, resultId)
    }

    override suspend fun calendar(context: ReaderContext, id: String): String? {
        var output: String? = null
        request(context) {
            val config = ApiConfiguration(customHeaders = mapOf("Accept" to "text/calendar"))
            output = EventsClient(it).getEventCalendar(UUID.fromString(id), config).result()
        }
        return output
    }

    private suspend fun request(context: ReaderContext, block: suspend (HttpClient) -> Unit): TimelineLoad =
        withContext(Dispatchers.Default) {
            val retry = RetryAfterRecorder()
            try {
                val session =
                    accounts.session(context) ?: return@withContext TimelineLoad.Failed(TimelineFailure.Unexpected)
                authorizedClient(engine, session, retry).use { block(it) }
                TimelineLoad.Loaded
            } catch (e: CancellationException) {
                throw e
            } catch (e: Failed) {
                TimelineLoad.Failed(e.error.toFailure(retry.value))
            } catch (_: Exception) {
                TimelineLoad.Failed(TimelineFailure.Unexpected)
            }
        }

    private class Failed(val error: NetworkError) : Exception()

    private fun <T> NetworkResult<T>.result(): T = when (this) {
        is NetworkResult.Success -> data
        is NetworkResult.Failure -> throw Failed(error)
    }
}

/** How far the clock of this device may be behind the server's. */
private val CLOCK_DIFFERENCE = 5.minutes
