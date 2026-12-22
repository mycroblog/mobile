package dev.mycroblog.feature.settings.impl

import android.icu.text.TimeZoneNames
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import java.text.Collator
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

/** Names the time zones in the language of [locale]: [place] is the zone's city there, or null when it has none. */
internal class ZoneNames(val locale: Locale, private val place: (String) -> String?) {
    private val names = HashMap<String, String>()

    /** The city of [zone], such as "New York", or the zone itself when it has none. */
    fun name(zone: String): String = names.getOrPut(zone) {
        place(zone)?.takeIf { it.isNotBlank() } ?: zone.substringAfterLast('/').replace('_', ' ')
    }
}

@Composable
internal fun rememberZoneNames(locale: Locale): ZoneNames = remember(locale) {
    val names = TimeZoneNames.getInstance(locale)
    ZoneNames(locale) { names.getExemplarLocationName(it) }
}

private val areas =
    listOf("Africa", "America", "Antarctica", "Arctic", "Asia", "Atlantic", "Australia", "Europe", "Indian", "Pacific")

/** The zones a person lives in, by city; the rest of the database is offsets and old names. */
private val zones: List<String> by lazy {
    ZoneId.getAvailableZoneIds().filter { it.substringBefore('/') in areas && '/' in it } + "UTC"
}

/**
 * The time zones to choose from: [first] in their order, then every other one by the name of its city. A [query]
 * matches the city or the zone's own name.
 */
internal fun zoneChoices(query: String, first: List<String>, names: ZoneNames): List<String> {
    val preferred = first.distinct()
    val others = (zones - preferred.toSet()).sortedWith(
        compareBy(Collator.getInstance(names.locale)) {
            names.name(it)
        },
    )
    val term = query.trim()
    if (term.isEmpty()) return preferred + others
    return (preferred + others).filter { zone ->
        names.name(zone).contains(term, ignoreCase = true) ||
            zone.replace('_', ' ').contains(term.replace('_', ' '), ignoreCase = true)
    }
}

/** How far [zone] is from UTC at [now], such as "GMT+09:00". */
internal fun zoneOffset(zone: String, now: Instant): String {
    val offset = runCatching { ZoneId.of(zone) }.getOrDefault(ZoneOffset.UTC).rules.getOffset(now)
    return if (offset == ZoneOffset.UTC) "GMT" else "GMT" + offset.id
}
