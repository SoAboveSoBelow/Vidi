// AM (KOMIKKU_BROWSE) -->
package tachiyomi.domain.source.interactor

import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import tachiyomi.domain.source.model.SavedSearch
import tachiyomi.domain.source.repository.SavedSearchRepository

@Inject
class GetSavedSearches(
    private val repository: SavedSearchRepository,
) {
    /** A source's saved searches, in name order, which is the order Komikku lists them in. */
    fun subscribe(sourceId: Long): Flow<List<SavedSearch>> {
        return repository.subscribeBySourceId(sourceId)
            .map { searches -> searches.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }) }
    }

    suspend fun await(savedSearchId: Long): SavedSearch? = repository.getById(savedSearchId)
}

@Inject
class InsertSavedSearch(
    private val repository: SavedSearchRepository,
) {
    suspend fun await(savedSearch: SavedSearch): Long = repository.insert(savedSearch)
}

@Inject
class DeleteSavedSearch(
    private val repository: SavedSearchRepository,
) {
    suspend fun await(savedSearchId: Long) = repository.delete(savedSearchId)
}
// <-- AM (KOMIKKU_BROWSE)
