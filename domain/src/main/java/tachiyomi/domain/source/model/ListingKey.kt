package tachiyomi.domain.source.model

import eu.kanade.tachiyomi.animesource.model.AnimeFilter
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList

// AM (A_COVERAGE_IS_OBSERVED_NOT_INFERRED) -->
/**
 * The identity of one listing ORDERING, which is what coverage is relative to.
 *
 * A filtered listing is a different ordering, so it gets its own key and its
 * own rows - which is what stops one listing's coverage from ever being applied
 * to another. [AnimeFilter.Sort] is itself a filter, so changing the sort
 * changes the key without anything having to detect that the order changed.
 *
 * Built from each filter's name and state rather than from equality:
 * [AnimeFilterList.equals] always returns false by design, so it cannot be used
 * for this. Filters left at their default contribute nothing, so that merely
 * opening the filter sheet does not create a new key.
 *
 * ONE KNOWN WEAKNESS. [AnimeFilter.Group] carries a `List<V>` of
 * source-defined types, and if an extension's element class has no toString of
 * its own the state stringifies by identity and the key changes between
 * processes. That costs a record that is never read again - the key fails to
 * MATCH rather than failing to be distinct - so it loses a reuse and can never
 * apply the wrong coverage to the wrong listing. Worth knowing before trusting
 * a hit rate on sources with group filters.
 */
fun listingKeyOf(query: String?, filters: AnimeFilterList): String {
    val filterPart = filters
        .mapNotNull { filter -> filter.keyPart() }
        .sorted()
        .joinToString(",")
    return "${query.orEmpty()}|$filterPart"
}

private fun AnimeFilter<*>.keyPart(): String? {
    if (this is AnimeFilter.Header || this is AnimeFilter.Separator) return null
    val state = state
    val isDefault = when (state) {
        null -> true
        is Boolean -> !state
        is Int -> state == 0
        is String -> state.isEmpty()
        is Collection<*> -> state.isEmpty()
        else -> false
    }
    if (isDefault) return null
    return when (state) {
        is Collection<*> -> "$name=${state.joinToString("+") { it.stateString() }}"
        else -> "$name=${state.stateString()}"
    }
}

private fun Any?.stateString(): String = when (this) {
    null -> ""
    // A group's elements are usually filters themselves, so their own name and
    // state are the stable description rather than toString().
    is AnimeFilter<*> -> "$name:$state"
    else -> toString()
}
// <-- AM (A_COVERAGE_IS_OBSERVED_NOT_INFERRED)
