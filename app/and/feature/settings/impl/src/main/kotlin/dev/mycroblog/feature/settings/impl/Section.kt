package dev.mycroblog.feature.settings.impl

import dev.mycroblog.core.model.AccountToolFailure
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.ToolPage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** How one change of a section stands. */
sealed interface Save {
    data object Sending : Save
    data object Done : Save
    data class Failed(val failure: TimelineFailure) : Save
}

data class SectionState<T>(
    /** What the server said last, with the changes on their way already in it; null until the first answer. */
    val value: T? = null,
    val loading: Boolean = false,
    /** Why the last read failed, and whether the server keeps the section from this account or app. */
    val failure: TimelineFailure? = null,
    val unavailable: Boolean = false,
    val loadingOlder: Boolean = false,
    val olderFailure: TimelineFailure? = null,
    /** The changes that are sending, and the forms that ended and were not closed yet, by their target. */
    val saves: Map<Any, Save> = emptyMap(),
    /** Why the last change that has no form was taken back, until the screen has said so. */
    val rejected: TimelineFailure? = null,
) {
    fun sending(target: Any): Boolean = saves[target] == Save.Sending
}

/**
 * One section of an account's settings: what [read] answers, and the changes of it. Reads and writes run one after
 * another in [scope], so that an older answer never replaces a newer one. A section in pages gives the cursor after
 * what it [has][next], and how it reads [older] entries: the result adds them.
 */
class Section<T : Any>(
    private val scope: CoroutineScope,
    private val next: (T) -> String? = { null },
    private val older: suspend (String) -> (T) -> T = { { value -> value } },
    private val read: suspend () -> T,
) {
    private val state = MutableStateFlow(SectionState<T>())
    val uiState: StateFlow<SectionState<T>> = state.asStateFlow()

    private val order = Mutex()
    private var known: T? = null
    private val guesses = LinkedHashMap<Any, (T) -> T>()

    private fun show(change: SectionState<T>.() -> SectionState<T>) {
        val value = known?.let { guesses.values.fold(it) { value, guess -> guess(value) } }
        state.update { it.change().copy(value = value) }
    }

    /** Reads the section when its screen opens. */
    fun start() {
        if (known == null && state.value.failure == null && !state.value.unavailable) refresh()
    }

    fun refresh() {
        if (state.value.loading) return
        show { copy(loading = true) }
        scope.launch {
            val failure = order.withLock { attempt { known = read() } }
            show {
                copy(
                    loading = false,
                    failure = failure?.failure,
                    unavailable = failure?.unavailable == true,
                    olderFailure = olderFailure.takeIf { failure != null },
                )
            }
        }
    }

    val hasOlder: Boolean get() = known?.let(next) != null

    fun loadOlder() {
        if (state.value.loadingOlder || !hasOlder) return
        show { copy(loadingOlder = true, olderFailure = null) }
        scope.launch {
            val failure = order.withLock {
                attempt {
                    known?.let(next)?.let { cursor ->
                        val add = older(cursor)
                        known = known?.let(add)
                    }
                }
            }
            show { copy(loadingOlder = false, olderFailure = failure?.failure) }
        }
    }

    /**
     * Changes [target] and shows [guess] at once. [send] gets what the server said last and answers how its answer
     * changes that. A change the server refuses is taken back, and [SectionState.rejected] says why.
     */
    fun change(target: Any, guess: (T) -> T = { it }, send: suspend (T) -> (T) -> T) = save(target, guess, false, send)

    /** Sends the form of [target], which stays open until the change is done, and closes by [settle]. */
    fun submit(target: Any, send: suspend (T) -> (T) -> T) = save(target, { it }, true, send)

    private fun save(target: Any, guess: (T) -> T, form: Boolean, send: suspend (T) -> (T) -> T) {
        if (known == null || state.value.sending(target)) return
        guesses[target] = guess
        show { copy(saves = saves + (target to Save.Sending)) }
        scope.launch {
            val failure = order.withLock {
                attempt {
                    known?.let { before ->
                        val merge = send(before)
                        known = known?.let(merge)
                    }
                }
            }
            guesses -= target
            show {
                when {
                    form -> copy(saves = saves + (target to (failure?.let { Save.Failed(it.failure) } ?: Save.Done)))
                    else -> copy(saves = saves - target, rejected = failure?.failure ?: rejected)
                }
            }
        }
    }

    /** The form of [target] closed. */
    fun settle(target: Any) {
        if (!state.value.sending(target)) show { copy(saves = saves - target) }
    }

    /** The screen said why a change was taken back. */
    fun acknowledge() = show { copy(rejected = null) }

    private suspend fun attempt(request: suspend () -> Unit): AccountToolFailure? = try {
        request()
        null
    } catch (failure: AccountToolFailure) {
        failure
    }
}

/** This page and the next one, without the entries that moved from one to the other. */
internal fun <T> ToolPage<T>.with(older: ToolPage<T>, key: (T) -> Any): ToolPage<T> =
    ToolPage((items + older.items).distinctBy(key), older.next)

/** This page without the entry of [id]. */
internal fun <T> ToolPage<T>.without(id: Any, key: (T) -> Any): ToolPage<T> =
    copy(items = items.filterNot { key(it) == id })

/** This page with [item] in the place of the entry with the same key. */
internal fun <T> ToolPage<T>.replacing(item: T, key: (T) -> Any): ToolPage<T> =
    copy(items = items.map { if (key(it) == key(item)) item else it })
