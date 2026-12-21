package dev.mycroblog.feature.profile.impl

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.mycroblog.core.model.CommunityAction
import dev.mycroblog.core.model.CommunityDetails
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.model.SocialPage
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.TimelineLoad
import dev.mycroblog.core.social.SocialError
import dev.mycroblog.core.social.SocialViewModel

@Composable
internal fun ProfileLists(reader: ReaderContext, id: String, model: SocialViewModel = hiltViewModel()) {
    var open by rememberSaveable(id) { mutableStateOf(false) }
    TextButton(onClick = { open = true }) { Text(stringResource(R.string.community_lists)) }
    if (!open) return
    val feed = SocialFeed(SocialKind.LISTS, id)
    val page by remember(reader, id) { model.observe(reader, feed) }.collectAsStateWithLifecycle(SocialPage())
    var creating by rememberSaveable { mutableStateOf(false) }
    var failed by remember { mutableStateOf<TimelineFailure?>(null) }
    LaunchedEffect(reader, feed) {
        failed = (model.search(reader, feed) as? TimelineLoad.Failed)?.failure
    }
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(stringResource(R.string.community_lists)) },
        text = {
            Column {
                SocialError(failed ?: model.writeFailure)
                if ((!page.loaded && failed == null) || model.writing) LinearProgressIndicator()
                LazyColumn(Modifier.heightIn(max = 350.dp)) {
                    items(page.tools, key = { it.id }) { item ->
                        val list = item.details as CommunityDetails.NamedList
                        FilterChip(
                            selected = list.member,
                            onClick = {
                                model.manage(reader, feed, CommunityAction.Membership(item.id, id, !list.member))
                            },
                            enabled = !model.writing,
                            label = { Text(list.name) },
                        )
                    }
                }
                TextButton(onClick = { creating = true }, enabled = !model.writing) {
                    Text(stringResource(R.string.community_new_list))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { open = false }) { Text(stringResource(android.R.string.ok)) }
        },
    )
    if (creating) {
        NameDialog("") {
            creating = false
            if (it != null) model.manage(reader, feed, CommunityAction.NameList(null, it))
        }
    }
}
