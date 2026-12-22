package dev.mycroblog.feature.events.impl

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.HowToVote
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.mycroblog.core.designsystem.ConfirmDialog
import dev.mycroblog.core.designsystem.MenuAction
import dev.mycroblog.core.designsystem.OverflowMenu
import dev.mycroblog.core.designsystem.PersonRow
import dev.mycroblog.core.designsystem.SectionHeader
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.EventChange
import dev.mycroblog.core.model.EventFeed
import dev.mycroblog.core.model.EventInfo
import dev.mycroblog.core.model.EventMember
import dev.mycroblog.core.model.EventSection
import dev.mycroblog.core.social.EmptyFeed
import dev.mycroblog.core.social.PeopleSearch
import dev.mycroblog.feature.profile.api.AccountProfileKey

@Composable
internal fun EventScreen.Attendees(id: String) {
    val feed = EventFeed(EventSection.ATTENDEES, id)
    val page = page(feed)
    val event = event(id)
    var revoking by rememberSaveable { mutableStateOf<String?>(null) }
    page.people.find { it.account.id == revoking }?.let { person ->
        ConfirmDialog(
            title = stringResource(R.string.event_revoke_approval_title, person.account.handle.orEmpty()),
            confirm = stringResource(R.string.event_revoke_approval),
            onConfirm = {
                revoking = null
                model.change(feed, person.account.id, EventChange.Approval(person.account.id, false))
            },
            onDismiss = { revoking = null },
            destructive = true,
        )
    }
    EventFrame(R.string.event_attendees) {
        EventRows(
            feed,
            page,
            page.people.size,
            EmptyFeed(stringResource(R.string.event_no_attendees), Icons.Outlined.Group),
        ) {
            items(page.people, key = { it.account.id }) { person ->
                PersonRow(
                    person.account,
                    supporting = {
                        Text(
                            listOfNotNull(
                                answers[person.response]?.let { stringResource(it) },
                                if (person.approved) stringResource(R.string.event_approved) else null,
                            ).joinToString(" · "),
                        )
                    },
                    trailing = { Approval(feed, event, person) { revoking = person.account.id } },
                ) { navigate(AccountProfileKey(person.account.id)) }
            }
        }
    }
}

/** An organizer approves those who come, or may. */
@Composable
private fun EventScreen.Approval(feed: EventFeed, event: EventInfo?, person: EventMember, revoke: () -> Unit) {
    if (event?.active != true || !event.manager || person.organizer) return
    if (person.response != "going" && person.response != "maybe") return
    val id = person.account.id
    val enabled = id !in model.pending
    if (person.approved) {
        OverflowMenu(
            listOf(
                MenuAction(
                    stringResource(R.string.event_revoke_approval),
                    enabled = enabled,
                    destructive = true,
                    onClick = revoke,
                ),
            ),
        )
    } else {
        FilledTonalButton({ model.change(feed, id, EventChange.Approval(id, true)) }, enabled = enabled) {
            Text(stringResource(R.string.event_approve))
        }
    }
}

/** The co-organizers and the invited people, and the search that adds to them. */
@Composable
internal fun EventScreen.Invitations(id: String) {
    val feed = EventFeed(EventSection.INVITATIONS, id)
    val page = page(feed)
    val event = event(id)
    val details = page(EventFeed(EventSection.DETAILS, id))
    val hosts = details.people
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    val host = hosts.drop(1).find { it.account.id == removing }
    val removed = host ?: page.people.find { it.account.id == removing }
    if (removed != null) {
        val person = removed.account
        ConfirmDialog(
            title = stringResource(
                if (host != null) R.string.event_remove_host_title else R.string.event_revoke_title,
                person.handle.orEmpty(),
            ),
            confirm = stringResource(if (host != null) R.string.event_remove_host else R.string.event_revoke),
            onConfirm = {
                removing = null
                val action = if (host != null) {
                    EventChange.Organizer(person.id, false)
                } else {
                    EventChange.Invitation(person.id, false)
                }
                model.change(feed, person.id, action)
            },
            onDismiss = { removing = null },
            destructive = true,
        )
    }
    val list = @Composable { InvitedPeople(feed, event, hosts.drop(1)) { removing = it } }
    EventFrame(R.string.event_invitations) {
        if (event?.manager == true && event.active) {
            PeopleSearch(
                reader,
                onOpen = { navigate(AccountProfileKey(it.id)) },
                trailing = { person ->
                    val invited = page.people.any { it.account.id == person.id }
                    FoundPerson(feed, event, person, hosts, invited)
                },
                content = list,
            )
        } else {
            list()
        }
    }
}

@Composable
private fun EventScreen.FoundPerson(
    feed: EventFeed,
    event: EventInfo,
    person: Account,
    hosts: List<EventMember>,
    invited: Boolean,
) {
    if (hosts.any { it.account.id == person.id }) {
        Text(stringResource(R.string.event_organizes))
        return
    }
    val enabled = person.id !in model.pending
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (invited) {
            Text(stringResource(R.string.event_already_invited))
        } else {
            FilledTonalButton(
                { model.change(feed, person.id, EventChange.Invitation(person.id, true)) },
                enabled = enabled,
            ) { Text(stringResource(R.string.event_invite)) }
        }
        if (event.organizer && hosts.size < MAX_HOSTS) {
            OverflowMenu(
                listOf(
                    MenuAction(stringResource(R.string.event_add_host), enabled = enabled) {
                        model.change(feed, person.id, EventChange.Organizer(person.id, true))
                    },
                ),
            )
        }
    }
}

@Composable
private fun EventScreen.InvitedPeople(
    feed: EventFeed,
    event: EventInfo?,
    hosts: List<EventMember>,
    remove: (String) -> Unit,
) {
    val page = page(feed)

    @Composable
    fun row(person: Account, label: Int, removable: Boolean) = PersonRow(
        person,
        trailing = if (!removable) {
            null
        } else {
            {
                OverflowMenu(
                    listOf(
                        MenuAction(
                            stringResource(label),
                            enabled = person.id !in model.pending,
                            destructive = true,
                        ) { remove(person.id) },
                    ),
                )
            }
        },
    ) { navigate(AccountProfileKey(person.id)) }
    EventRows(
        feed,
        page,
        page.people.size + hosts.size,
        EmptyFeed(
            stringResource(R.string.event_nobody_invited),
            Icons.Outlined.PersonAdd,
            stringResource(R.string.event_nobody_invited_hint),
        ),
    ) {
        if (hosts.isNotEmpty()) {
            item(key = "hosts") { SectionHeader(stringResource(R.string.event_coorganizers)) }
            items(hosts, key = { "host:${it.account.id}" }) {
                row(it.account, R.string.event_remove_host, event?.organizer == true && event.active)
            }
        }
        if (page.people.isNotEmpty()) {
            item(key = "invited") { SectionHeader(stringResource(R.string.event_invited)) }
            items(page.people, key = { it.account.id }) {
                row(it.account, R.string.event_revoke, event?.manager == true && event.active)
            }
        }
    }
}

/** Who voted for one date, all of them or those of one answer. */
@Composable
internal fun EventScreen.Ballots(id: String, candidate: String) {
    var vote by rememberSaveable { mutableStateOf<String?>(null) }
    val feed = EventFeed(EventSection.VOTES, id, candidate, vote = vote)
    val page = page(feed)
    EventFrame(R.string.event_ballots) {
        key(feed) {
            EventRows(
                feed,
                page,
                page.people.size,
                EmptyFeed(stringResource(R.string.event_no_votes), Icons.Outlined.HowToVote),
                header = {
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(vote == null, { vote = null }, { Text(stringResource(R.string.event_all)) })
                        for ((value, label) in votes) {
                            FilterChip(vote == value, { vote = value }, { Text(stringResource(label)) })
                        }
                    }
                },
            ) {
                items(page.people, key = { it.account.id }) { person ->
                    PersonRow(
                        person.account,
                        trailing = votes[person.response]?.let { { Text(stringResource(it)) } },
                    ) { navigate(AccountProfileKey(person.account.id)) }
                }
            }
        }
    }
}

/** The organizer and three more. */
private const val MAX_HOSTS = 4
