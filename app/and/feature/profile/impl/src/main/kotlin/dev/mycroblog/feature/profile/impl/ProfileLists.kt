package dev.mycroblog.feature.profile.impl

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.mycroblog.core.designsystem.failureMessage
import dev.mycroblog.core.model.CommunityAction
import dev.mycroblog.core.model.CommunityDetails
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.model.SocialPage
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.social.CheckRow
import dev.mycroblog.core.social.SocialViewModel

/** The lists of the reader, with those that hold the person marked. A tap puts the person in or takes them out. */
@Composable
internal fun ProfileLists(reader: ReaderContext, id: String, model: SocialViewModel, close: () -> Unit) {
    val feed = SocialFeed(SocialKind.LISTS, id)
    val stored by remember(reader, id) { model.observe(reader, feed) }.collectAsStateWithLifecycle()
    val page = stored ?: SocialPage()
    var creating by rememberSaveable { mutableStateOf(false) }
    val load = remember(reader, feed) { model.load(reader, feed) }
    val finish = {
        model.closed(MEMBERSHIP)
        close()
    }
    LaunchedEffect(reader, feed) { model.open(reader, feed, place = "lists") }
    AlertDialog(
        onDismissRequest = finish,
        title = { Text(stringResource(R.string.profile_lists)) },
        text = {
            Column {
                if ((!page.loaded && load.loading) || page.tools.any { model.sending(reader, it.id to id) }) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                ErrorText(load.failure ?: page.tools.firstNotNullOfOrNull { model.failure(reader, it.id to id) })
                if (load.failure != null) {
                    TextButton(onClick = { model.refresh(reader, feed, false) }) {
                        Text(stringResource(R.string.community_retry))
                    }
                }
                if (page.loaded && page.tools.isEmpty()) Text(stringResource(R.string.community_no_lists))
                LazyColumn(Modifier.heightIn(max = 350.dp)) {
                    items(page.tools, key = { it.id }) { item ->
                        val list = item.details as? CommunityDetails.NamedList ?: return@items
                        CheckRow(list.member, !model.sending(reader, item.id to id), { member ->
                            model.manage(reader, feed, CommunityAction.Membership(item.id, id, member), MEMBERSHIP)
                        }) { Text(list.name) }
                    }
                }
                TextButton(onClick = { creating = true }) {
                    Icon(Icons.Filled.Add, null)
                    Text(stringResource(R.string.community_new_list))
                }
            }
        },
        confirmButton = { TextButton(onClick = finish) { Text(stringResource(R.string.community_done)) } },
    )
    if (creating) {
        NameDialog("", model, { creating = false }) { name, form ->
            model.manage(reader, feed, CommunityAction.NameList(null, name), form)
        }
    }
}

private const val MEMBERSHIP = "membership"

@Composable
internal fun ErrorText(failure: TimelineFailure?) {
    if (failure != null) Text(failureMessage(failure), color = MaterialTheme.colorScheme.error)
}

/** The name of a new or a renamed list. It stays open with its text until the server has taken it. */
@Composable
internal fun NameDialog(
    initial: String,
    model: SocialViewModel,
    close: () -> Unit,
    submit: (name: String, form: String) -> Unit,
) {
    var value by rememberSaveable { mutableStateOf(initial) }
    val form = rememberForm(model, "list", close)
    val length = value.trim().length
    AlertDialog(
        onDismissRequest = { if (!form.sending && value == initial) form.close() },
        title = {
            Text(stringResource(if (initial.isEmpty()) R.string.community_new_list else R.string.community_rename))
        },
        text = {
            Column {
                if (form.sending) LinearProgressIndicator(Modifier.fillMaxWidth())
                ErrorText(form.failure)
                OutlinedTextField(
                    value,
                    { value = it },
                    Modifier.fillMaxWidth(),
                    enabled = !form.sending,
                    label = { Text(stringResource(R.string.community_name)) },
                    singleLine = true,
                    isError = length > LIST_NAME_MAX,
                    supportingText = { Text(stringResource(R.string.profile_count, length, LIST_NAME_MAX)) },
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = !form.sending && length in 1..LIST_NAME_MAX && value.trim() != initial,
                onClick = { submit(value.trim(), form.name) },
            ) { Text(stringResource(R.string.profile_save)) }
        },
        dismissButton = {
            TextButton(onClick = form.close, enabled = !form.sending) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}

private const val LIST_NAME_MAX = 50
