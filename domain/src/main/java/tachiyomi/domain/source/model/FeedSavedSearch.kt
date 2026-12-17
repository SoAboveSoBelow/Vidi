// AM (KOMIKKU_BROWSE) -->
package tachiyomi.domain.source.model

/**
 * A row of a feed. [global] rows belong to the Feed tab, the others to their source's feed.
 * [savedSearch] is the saved search the row shows; null is a source's own Latest (or Popular)
 * row, which only the Feed tab has.
 */
data class FeedSavedSearch(
    val id: Long,
    val source: Long,
    val savedSearch: Long?,
    val global: Boolean,
    val feedOrder: Long,
)
// <-- AM (KOMIKKU_BROWSE)
