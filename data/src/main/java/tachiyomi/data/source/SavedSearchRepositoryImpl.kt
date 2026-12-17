// AM (KOMIKKU_BROWSE) -->
package tachiyomi.data.source

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.Flow
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.data.Database
import tachiyomi.data.awaitList
import tachiyomi.data.awaitOne
import tachiyomi.data.awaitOneOrNull
import tachiyomi.data.subscribeToList
import tachiyomi.domain.source.model.SavedSearch
import tachiyomi.domain.source.repository.SavedSearchRepository

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class SavedSearchRepositoryImpl(
    private val database: Database,
) : SavedSearchRepository {

    override suspend fun getById(savedSearchId: Long): SavedSearch? {
        return database.saved_searchQueries.selectById(savedSearchId, ::mapSavedSearch).awaitOneOrNull()
    }

    override fun subscribeBySourceId(sourceId: Long): Flow<List<SavedSearch>> {
        return database.saved_searchQueries.selectBySource(sourceId, ::mapSavedSearch).subscribeToList()
    }

    override suspend fun getAll(): List<SavedSearch> {
        return database.saved_searchQueries.selectAll(::mapSavedSearch).awaitList()
    }

    override fun subscribeAll(): Flow<List<SavedSearch>> {
        return database.saved_searchQueries.selectAll(::mapSavedSearch).subscribeToList()
    }

    override suspend fun insert(savedSearch: SavedSearch): Long {
        // In a transaction: an INSERT ... RETURNING is a query to SQLDelight, and the driver runs
        // queries outside a transaction on a reader connection. Inside one it is the writer's.
        return database.transactionWithResult {
            database.saved_searchQueries
                .insert(
                    source = savedSearch.source,
                    name = savedSearch.name,
                    query = savedSearch.query,
                    filtersJson = savedSearch.filtersJson,
                    feedOnly = savedSearch.feedOnly,
                )
                .awaitOne()
        }
    }

    override suspend fun delete(savedSearchId: Long) {
        withIOContext {
            database.saved_searchQueries.deleteById(savedSearchId)
        }
    }

    private fun mapSavedSearch(
        id: Long,
        source: Long,
        name: String,
        query: String?,
        filtersJson: String?,
        feedOnly: Boolean,
    ): SavedSearch = SavedSearch(
        id = id,
        source = source,
        name = name,
        query = query,
        filtersJson = filtersJson,
        feedOnly = feedOnly,
    )
}
// <-- AM (KOMIKKU_BROWSE)
