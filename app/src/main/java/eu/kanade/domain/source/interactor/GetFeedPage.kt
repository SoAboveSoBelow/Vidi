// AM (KOMIKKU_BROWSE) -->
package eu.kanade.domain.source.interactor

import dev.zacsweers.metro.Inject
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.animesource.AnimeSource
import mihon.domain.anime.model.toDomainAnime
import tachiyomi.domain.anime.interactor.NetworkToLocalAnime
import tachiyomi.domain.anime.model.Anime
import tachiyomi.domain.source.model.SavedSearch
import tachiyomi.domain.source.model.SavedSearchFilters

/**
 * One feed row's content: page 1 of a source's Latest, Popular or a saved search, as entries in
 * the database. Shared by the source feed and the Feed tab, which load their rows the same way.
 */
@Inject
class GetFeedPage(
    private val networkToLocalAnime: NetworkToLocalAnime,
    private val sourcePreferences: SourcePreferences,
) {
    suspend fun await(source: AnimeSource, query: FeedQuery): List<Anime> {
        val page = when (query) {
            FeedQuery.Latest -> source.getLatestUpdates(1)
            FeedQuery.Popular -> source.getPopularAnime(1)
            is FeedQuery.Saved -> {
                val filters = source.getFilterList()
                query.savedSearch.filtersJson?.let { SavedSearchFilters.applyTo(filters, it) }
                source.getSearchAnime(1, query.savedSearch.query.orEmpty(), filters)
            }
        }
        val hideInLibrary = sourcePreferences.hideInLibraryFeedItems.get()
        return page.animes
            .map { it.toDomainAnime(source.id) }
            .distinctBy { it.url }
            .let { networkToLocalAnime(it) }
            // Komikku's "Hide entries already in library", for feed rows.
            .filter { !hideInLibrary || !it.favorite }
    }

    sealed interface FeedQuery {
        data object Latest : FeedQuery
        data object Popular : FeedQuery
        data class Saved(val savedSearch: SavedSearch) : FeedQuery
    }
}
// <-- AM (KOMIKKU_BROWSE)
