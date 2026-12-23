package dev.mycroblog.core.social

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PersonSearch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.designsystem.FailureState
import dev.mycroblog.core.designsystem.LoadingState
import dev.mycroblog.core.designsystem.PersonRow
import dev.mycroblog.core.designsystem.ReadingList
import dev.mycroblog.core.designsystem.SearchField
import dev.mycroblog.core.designsystem.StateMessage
import dev.mycroblog.core.designsystem.readingColumn
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.model.Socials
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.TimelineLoad
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** The people of the server that match what is typed. */
@HiltViewModel
class PeopleSearchModel @Inject constructor(private val repository: Socials) : ViewModel() {
    private var job: Job? = null
    private var shown: Pair<ReaderContext, String>? = null

    /** The people found, or null until the answer for the present text is there. */
    var found by mutableStateOf<List<Account>?>(null)
        private set
    var failure by mutableStateOf<TimelineFailure?>(null)
        private set

    /** Searches [text] once the typing pauses, or [now]. A failed search can be sent again as it is. */
    fun search(context: ReaderContext, text: String, now: Boolean = false) {
        val term = text.trim()
        if (!now && shown == context to term) return
        shown = context to term
        job?.cancel()
        found = null
        failure = null
        if (term.isEmpty()) return
        job = viewModelScope.launch {
            if (!now) delay(TYPING_MILLIS)
            val feed = SocialFeed(SocialKind.ACCOUNTS, term)
            when (val result = repository.load(context, feed)) {
                is TimelineLoad.Failed -> failure = result.failure
                TimelineLoad.Loaded -> found = repository.observe(context, feed).first().accounts.filter { it.local }
            }
        }
    }

    private val Account.local get() = handle?.count { it == '@' } == 1

    private companion object {
        const val TYPING_MILLIS = 300L
    }
}

/** Finds people of this server while a name is typed. Until then, [content] stands under the field. */
@Composable
fun PeopleSearch(
    context: ReaderContext,
    onOpen: (Account) -> Unit,
    trailing: @Composable (Account) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val model = hiltViewModel<PeopleSearchModel>()
    var text by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(context, text) { model.search(context, text) }
    Column(modifier.fillMaxSize()) {
        SearchField(text, stringResource(R.string.people_search), {
            text = it
        }, Modifier.readingColumn().padding(16.dp, 8.dp))
        val failure = model.failure
        val found = model.found
        when {
            text.isBlank() -> content()

            failure != null -> FailureState(failure, { model.search(context, text, now = true) })

            found == null -> LoadingState()

            found.isEmpty() -> StateMessage(
                stringResource(R.string.people_none),
                icon = Icons.Outlined.PersonSearch,
                message = stringResource(R.string.people_none_hint),
            )

            else -> ReadingList(Modifier.fillMaxSize()) {
                items(found, key = { it.id }) { person ->
                    PersonRow(person, trailing = { trailing(person) }) { onOpen(person) }
                }
            }
        }
    }
}
