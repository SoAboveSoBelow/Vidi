// AM (KOMIKKU_BROWSE) -->
package tachiyomi.domain.source.model

/**
 * A source search the user named and kept.
 *
 * [filtersJson] is the filter sheet's state as [SavedSearchFilters] encodes it, kept as text
 * so it is restored against the source's filter list as it is when the search is opened,
 * not as it was when it was saved.
 *
 * A [feedOnly] search was made for one custom Feed tab row: it is not listed with the source's
 * saved searches, and goes when that row is deleted.
 */
data class SavedSearch(
    val id: Long,
    val source: Long,
    val name: String,
    val query: String?,
    val filtersJson: String?,
    val feedOnly: Boolean = false,
)
// <-- AM (KOMIKKU_BROWSE)
