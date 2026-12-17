// AM (KOMIKKU_BROWSE) -->
package tachiyomi.domain.source.repository

import kotlinx.coroutines.flow.Flow
import tachiyomi.domain.source.model.SavedSearch

interface SavedSearchRepository {

    suspend fun getById(savedSearchId: Long): SavedSearch?

    fun subscribeBySourceId(sourceId: Long): Flow<List<SavedSearch>>

    suspend fun getAll(): List<SavedSearch>

    fun subscribeAll(): Flow<List<SavedSearch>>

    /** Inserts [savedSearch], ignoring its id, and returns the id the row was given. */
    suspend fun insert(savedSearch: SavedSearch): Long

    suspend fun delete(savedSearchId: Long)
}
// <-- AM (KOMIKKU_BROWSE)
