// AM (KOMIKKU_BROWSE) -->
package tachiyomi.domain.source.repository

import kotlinx.coroutines.flow.Flow
import tachiyomi.domain.source.model.FeedSavedSearch
import tachiyomi.domain.source.model.SavedSearch

interface FeedSavedSearchRepository {

    fun subscribeBySource(sourceId: Long): Flow<List<FeedSavedSearch>>

    fun subscribeGlobal(): Flow<List<FeedSavedSearch>>

    suspend fun getAll(): List<FeedSavedSearch>

    suspend fun countBySource(sourceId: Long): Long

    suspend fun countGlobal(): Long

    /** Adds a row at the end of its feed. */
    suspend fun insert(sourceId: Long, savedSearch: Long?, global: Boolean)

    /** Adds [savedSearch] and a row showing it at the end of its feed, in one transaction. */
    suspend fun insertWithSavedSearch(savedSearch: SavedSearch, global: Boolean)

    /** Deletes the row, and its saved search when that was made for the row alone. */
    suspend fun delete(feedId: Long)

    /**
     * Moves [feedId] to [newIndex] within its own feed (the Feed tab's, or its source's) and
     * renumbers that feed, all in one transaction.
     */
    suspend fun move(feedId: Long, newIndex: Int)
}
// <-- AM (KOMIKKU_BROWSE)
