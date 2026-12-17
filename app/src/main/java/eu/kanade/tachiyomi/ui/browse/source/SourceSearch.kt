// AM (KOMIKKU_BROWSE) -->
package eu.kanade.tachiyomi.ui.browse.source

import eu.kanade.tachiyomi.extension.model.Extension
import tachiyomi.domain.source.model.Source

/**
 * Komikku's source search, shared by every source list that has the floating search box: the
 * query is comma-separated terms, and a source matches when any term is found in its name or
 * its extension's name, or equals its id.
 */
fun sourceSearchMatches(
    query: String?,
    source: Source,
    extension: Extension.Installed?,
): Boolean {
    val terms = query.orEmpty().split(",").map { it.trim() }.filter { it.isNotEmpty() }
    if (terms.isEmpty()) return true
    return terms.any { term ->
        source.name.contains(term, ignoreCase = true) ||
            extension?.name?.contains(term, ignoreCase = true) == true ||
            source.id == term.toLongOrNull()
    }
}
// <-- AM (KOMIKKU_BROWSE)
