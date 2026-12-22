package dev.mycroblog.core.social

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.EmojiEmotions
import androidx.compose.material.icons.outlined.EmojiEvents
import androidx.compose.material.icons.outlined.EmojiFlags
import androidx.compose.material.icons.outlined.EmojiFoodBeverage
import androidx.compose.material.icons.outlined.EmojiNature
import androidx.compose.material.icons.outlined.EmojiObjects
import androidx.compose.material.icons.outlined.EmojiPeople
import androidx.compose.material.icons.outlined.EmojiSymbols
import androidx.compose.material.icons.outlined.EmojiTransportation
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.mycroblog.core.designsystem.LoadingState
import dev.mycroblog.core.designsystem.StateMessage
import dev.mycroblog.core.model.EmojiCategory
import dev.mycroblog.core.model.EmojiChoice
import dev.mycroblog.core.model.EmojiIndex
import dev.mycroblog.core.model.EmojiSection
import dev.mycroblog.core.model.EmojiShelf
import dev.mycroblog.core.model.searchEmoji
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The grid of a picker: what is on its shelf, and where the reader is. */
@Stable
internal class EmojiPlace(val grid: LazyGridState) {
    var shelf by mutableStateOf<EmojiShelf?>(null)
        private set

    /** Whether the cells in view stay long enough to be seen: the grid rests, or moves slowly. */
    val calm: StateFlow<Boolean>
        field = MutableStateFlow(true)

    suspend fun watch() = snapshotFlow { grid.isScrollInProgress }.collectLatest { moving ->
        calm.value = true
        while (moving) {
            val from = grid.firstVisibleItemIndex
            delay(WATCHED)
            val rows = abs(grid.firstVisibleItemIndex - from) / grid.layoutInfo.maxSpan.coerceAtLeast(1)
            calm.value = rows < FAST
        }
    }

    /** The category of the last heading at or above the top tenth of the grid. */
    val category: EmojiCategory? by derivedStateOf {
        val view = grid.layoutInfo
        val line = view.viewportStartOffset + view.viewportSize.height / 10
        var place = grid.firstVisibleItemIndex
        view.visibleItemsInfo.forEach { if (it.offset.y <= line && it.index > place) place = it.index }
        shelf?.sectionAt(place)?.category
    }

    /** Puts [next] on the shelf, and keeps the emoji in view when others come in above them. */
    fun show(next: EmojiShelf) {
        val before = shelf
        val place = grid.firstVisibleItemIndex
        if (before != null) {
            val now = next.follow(before, place)
            if (now != place) grid.requestScrollToItem(now, grid.firstVisibleItemScrollOffset)
        }
        shelf = next
    }

    suspend fun jump(category: EmojiCategory) {
        shelf?.let { grid.scrollToItem(it.start(category)) }
    }
}

@Composable
private fun rememberEmojiPlace(): EmojiPlace {
    val grid = rememberLazyGridState()
    return remember(grid) { EmojiPlace(grid) }
}

private class Found(val query: String, val emoji: List<EmojiChoice>)

/** Everything that [catalog] offers, in one grid under the categories, or what a search finds. */
@Composable
internal fun EmojiBoard(
    catalog: EmojiCatalog,
    ground: Color,
    modifier: Modifier = Modifier,
    onSearch: () -> Unit = {},
    select: (EmojiChoice, String) -> Unit,
) {
    val library = catalog.library
    val language = pickerLanguage()
    val unicode by produceState(library.ready(language), language) { value = library.unicode(language) }
    val frequent by produceState<List<String>?>(null, catalog.reader) { value = library.frequent(catalog.reader) }
    val place = rememberEmojiPlace()
    val server = catalog.server
    val failed = catalog.failed
    LaunchedEffect(unicode, frequent, server, failed) {
        place.show(pickerShelf(unicode ?: return@LaunchedEffect, frequent ?: return@LaunchedEffect, server, failed))
    }
    val indexes = remember(unicode, server) { listOfNotNull(server?.index, unicode?.index) }
    var query by rememberSaveable { mutableStateOf("") }
    Column(modifier) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            EmojiSearch(query, stringResource(R.string.inline_emoji_search), Modifier.weight(1f), onSearch) {
                query = it
            }
            ToneButton(library, unicode)
        }
        EmojiCategories(place, resting = query.isNotBlank())
        HorizontalDivider()
        SearchedEmoji(query, indexes, library, ground, select) {
            EmojiSections(place, library, ground, { catalog.attempt++ }, select)
        }
    }
}

/** The own emoji of the server alone. */
@Composable
internal fun ServerBoard(catalog: EmojiCatalog, modifier: Modifier, select: (EmojiChoice, String) -> Unit) {
    val place = rememberEmojiPlace()
    val server = catalog.server
    val ground = MaterialTheme.colorScheme.background
    LaunchedEffect(server) { server?.let { place.show(EmojiShelf(it.sections)) } }
    var query by rememberSaveable { mutableStateOf("") }
    Column(modifier) {
        EmojiSearch(
            query,
            stringResource(R.string.inline_emoji_directory_search),
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        ) { query = it }
        when {
            server == null && !catalog.failed -> LoadingState()

            server == null -> StateMessage(
                stringResource(R.string.inline_emoji_failed),
                action = stringResource(R.string.social_retry),
                onAction = { catalog.attempt++ },
            )

            server.items.isEmpty() -> StateMessage(stringResource(R.string.inline_emoji_none))

            else -> {
                val indexes = remember(server) { listOf(server.index) }
                SearchedEmoji(query, indexes, catalog.library, ground, select) {
                    EmojiSections(place, catalog.library, ground, {}, select)
                }
            }
        }
    }
}

@Composable
internal fun pickerLanguage(): String {
    val language = LocalConfiguration.current.locales[0].language
    return if (language == JAPANESE) JAPANESE else "en"
}

/** [frequent], the own emoji of the server, and the groups of Unicode. */
private fun pickerShelf(unicode: UnicodeEmoji, frequent: List<String>, server: ServerEmoji?, failed: Boolean) =
    EmojiShelf(
        buildList {
            val chosen = frequent.mapNotNull { code ->
                when {
                    !code.startsWith(':') -> unicode.byCode[code]

                    server != null -> server.byCode[code]

                    // Its place is kept until the server names its image.
                    else -> EmojiChoice(code, code, image = "").takeUnless { failed }
                }
            }
            val usual = USUAL.mapNotNull { unicode.byCode[it] } - chosen.toSet()
            val missing = (USUAL.size - chosen.size).coerceAtLeast(0)
            add(EmojiSection(EmojiCategory.FREQUENT, null, chosen + usual.take(missing)))
            if (server != null) {
                addAll(server.sections)
            } else if (failed) {
                add(EmojiSection(EmojiCategory.SERVER, null, emptyList(), failed = true))
            }
            addAll(unicode.sections)
        },
    )

@Composable
private fun EmojiSearch(
    query: String,
    placeholder: String,
    modifier: Modifier,
    focused: () -> Unit = {},
    change: (String) -> Unit,
) {
    OutlinedTextField(
        query,
        change,
        modifier.onFocusChanged { if (it.isFocused) focused() }.testTag("emoji-search"),
        singleLine = true,
        placeholder = { Text(placeholder, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { Icon(Icons.Outlined.Search, null) },
        trailingIcon = if (query.isEmpty()) {
            null
        } else {
            {
                IconButton(onClick = { change("") }) {
                    Icon(Icons.Filled.Clear, stringResource(R.string.inline_emoji_clear))
                }
            }
        },
    )
}

/** The tone of all emoji, shown by a hand in it. */
@Composable
private fun ToneButton(library: EmojiLibrary, unicode: UnicodeEmoji?) {
    val hand = unicode?.byCode?.get(HAND) ?: return
    val tone by library.tone.collectAsState()
    var open by rememberSaveable { mutableStateOf(false) }
    val now = stringResource(TONES[tone])
    val label = stringResource(R.string.emoji_tone)
    IconButton(
        onClick = { open = true },
        Modifier.semantics {
            contentDescription = label
            stateDescription = now
        },
    ) {
        Box(Modifier.size(CELL).emoji(library.pictures, hand, hand.toned(tone))) {
            if (open) {
                Tones(hand, hand.toned(tone), library.pictures, { open = false }) {
                    open = false
                    library.chooseTone(it)
                }
            }
        }
    }
}

/** Jumps to a category, and marks the one in view. Only this row reads which one that is. */
@Composable
private fun EmojiCategories(place: EmojiPlace, resting: Boolean) {
    val shelf = place.shelf
    val current = place.category
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val jump = remember(place, scope) {
        { category: EmojiCategory ->
            scope.launch { place.jump(category) }
            Unit
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().height(CELL).alpha(if (resting) RESTING else 1f)) {
        val categories = shelf?.categories.orEmpty()
        val width = categoryWidth(maxWidth, categories.size)
        val pixels = with(LocalDensity.current) { width.toPx() }
        LaunchedEffect(current, categories, pixels) {
            val middle = (categories.indexOf(current) + 0.5f) * pixels
            scroll.animateScrollTo((middle - scroll.viewportSize / 2).roundToInt().coerceAtLeast(0))
        }
        Row(Modifier.horizontalScroll(scroll).selectableGroup()) {
            categories.forEach { CategoryButton(it, it == current && !resting, !resting, width, jump) }
        }
    }
}

/** At least a target wide. When [count] do not fit, the last one in view is cut in half and shows that there are more. */
private fun categoryWidth(room: Dp, count: Int): Dp =
    if (CELL * count <= room) room / count.coerceAtLeast(1) else room / (floor(room / CELL - 0.5f) + 0.5f)

@Composable
private fun CategoryButton(
    category: EmojiCategory,
    selected: Boolean,
    enabled: Boolean,
    width: Dp,
    jump: (EmojiCategory) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.size(width, CELL).selectable(selected, enabled, Role.Tab) { jump(category) }
            .testTag("emoji-category-${category.name}").wrapContentSize().size(40.dp)
            .background(if (selected) colors.secondaryContainer else Color.Transparent, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            category.icon,
            stringResource(category.label),
            tint = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun EmojiSections(
    place: EmojiPlace,
    library: EmojiLibrary,
    ground: Color,
    retry: () -> Unit,
    select: (EmojiChoice, String) -> Unit,
) {
    val shelf = place.shelf ?: return
    val again by rememberUpdatedState(retry)
    val tone by library.tone.collectAsState()
    LaunchedEffect(place) { place.watch() }
    LazyVerticalGrid(
        GridCells.Adaptive(CELL),
        Modifier.fillMaxSize().testTag("emoji-grid"),
        place.grid,
        contentPadding = EDGES,
    ) {
        shelf.sections.forEach { section ->
            stickyHeader(key = section.id, contentType = HEADING) {
                EmojiHeading(section.title ?: stringResource(section.category.label), ground)
            }
            if (section.failed) {
                item("${section.id} failed", { GridItemSpan(maxLineSpan) }, FAILURE) { ServerFailure { again() } }
            }
            items(
                section.choices.size,
                key = { "${section.id} ${section.choices[it].code}" },
                contentType = { CHOICE },
            ) {
                val choice = section.choices[it]
                val tag = if (section.category == EmojiCategory.FREQUENT) {
                    Modifier.testTag("quick-reaction-${choice.code}")
                } else {
                    Modifier
                }
                EmojiCell(choice, choice.toned(tone), library.pictures, place.calm, select, tag)
            }
        }
    }
}

@Composable
private fun ServerFailure(retry: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.inline_emoji_failed),
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(retry) { Text(stringResource(R.string.social_retry)) }
    }
}

/** What [query] finds, or [all] while it asks for nothing. The answer before stays until the next one is there. */
@Composable
private fun SearchedEmoji(
    query: String,
    indexes: List<EmojiIndex>,
    library: EmojiLibrary,
    ground: Color,
    select: (EmojiChoice, String) -> Unit,
    all: @Composable () -> Unit,
) {
    var found by remember { mutableStateOf<Found?>(null) }
    val grid = rememberLazyGridState()
    LaunchedEffect(query, indexes) {
        val emoji = withContext(Dispatchers.Default) { searchEmoji(indexes, query) { ensureActive() } }
        if (emoji != null) grid.requestScrollToItem(0)
        found = emoji?.let { Found(query.trim(), it) }
    }
    val shown = found.takeIf { query.isNotBlank() }
    when {
        shown == null -> all()

        shown.emoji.isEmpty() -> StateMessage(stringResource(R.string.inline_emoji_no_match, shown.query))

        else -> Box(Modifier.background(ground)) {
            val tone by library.tone.collectAsState()
            LazyVerticalGrid(
                GridCells.Adaptive(CELL),
                Modifier.fillMaxSize().testTag("emoji-found"),
                grid,
                contentPadding = EDGES,
            ) {
                items(shown.emoji.size, key = { shown.emoji[it].code }, contentType = { CHOICE }) {
                    val choice = shown.emoji[it]
                    EmojiCell(choice, choice.toned(tone), library.pictures, CALM, select)
                }
            }
            FoundCount(shown)
        }
    }
}

/** Tells TalkBack how many were found, once the typing rests. */
@Composable
private fun FoundCount(found: Found) {
    var told by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(found) {
        delay(TYPING_RESTS)
        told = found.emoji.size
    }
    val text = told?.let { pluralStringResource(R.plurals.emoji_found, it, it) }.orEmpty()
    Box(
        Modifier.size(1.dp).semantics {
            liveRegion = LiveRegionMode.Polite
            contentDescription = text
        },
    )
}

private val EmojiCategory.icon: ImageVector
    get() = when (this) {
        EmojiCategory.FREQUENT -> Icons.Outlined.Schedule
        EmojiCategory.SERVER -> Icons.Outlined.Dns
        EmojiCategory.SMILEYS -> Icons.Outlined.EmojiEmotions
        EmojiCategory.PEOPLE -> Icons.Outlined.EmojiPeople
        EmojiCategory.NATURE -> Icons.Outlined.EmojiNature
        EmojiCategory.FOOD -> Icons.Outlined.EmojiFoodBeverage
        EmojiCategory.TRAVEL -> Icons.Outlined.EmojiTransportation
        EmojiCategory.ACTIVITIES -> Icons.Outlined.EmojiEvents
        EmojiCategory.OBJECTS -> Icons.Outlined.EmojiObjects
        EmojiCategory.SYMBOLS -> Icons.Outlined.EmojiSymbols
        EmojiCategory.FLAGS -> Icons.Outlined.EmojiFlags
    }

private val EmojiCategory.label: Int
    get() = when (this) {
        EmojiCategory.FREQUENT -> R.string.emoji_frequent
        EmojiCategory.SERVER -> R.string.inline_emoji_server
        EmojiCategory.SMILEYS -> R.string.emoji_smileys
        EmojiCategory.PEOPLE -> R.string.emoji_people
        EmojiCategory.NATURE -> R.string.emoji_nature
        EmojiCategory.FOOD -> R.string.emoji_food
        EmojiCategory.TRAVEL -> R.string.emoji_travel
        EmojiCategory.ACTIVITIES -> R.string.emoji_activities
        EmojiCategory.OBJECTS -> R.string.emoji_objects
        EmojiCategory.SYMBOLS -> R.string.emoji_symbols
        EmojiCategory.FLAGS -> R.string.emoji_flags
    }

/** The reactions that fill the first row while the reader has chosen fewer. */
private val USUAL = listOf("👍", "❤️", "😂", "🎉", "🙏", "🔥", "🥰", "😭")
private val EDGES = PaddingValues(horizontal = 4.dp)
private const val HAND = "✋"
private const val HEADING = "heading"
private const val FAILURE = "failure"
private const val CHOICE = "emoji"

/** Two rows in this time are faster than an emoji can be found by eye. */
private const val FAST = 2
private val WATCHED = 50.milliseconds
private const val RESTING = 0.38f
private val TYPING_RESTS = 800.milliseconds
