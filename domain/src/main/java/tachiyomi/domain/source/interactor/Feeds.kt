// AM (KOMIKKU_BROWSE) -->
package tachiyomi.domain.source.interactor

import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import tachiyomi.domain.source.model.FeedSavedSearch
import tachiyomi.domain.source.model.SavedSearch
import tachiyomi.domain.source.repository.FeedSavedSearchRepository
import tachiyomi.domain.source.repository.SavedSearchRepository

/** Komikku's cap on rows in one feed. */
const val MAX_FEED_ITEMS = 20

@Inject
class GetSourceFeed(
    private val repository: FeedSavedSearchRepository,
) {
    fun subscribe(sourceId: Long): Flow<List<FeedSavedSearch>> = repository.subscribeBySource(sourceId)
}

/** The Feed tab's rows, each with the saved search it shows (null for a source's Latest row). */
@Inject
class GetGlobalFeed(
    private val feedRepository: FeedSavedSearchRepository,
    private val savedSearchRepository: SavedSearchRepository,
) {
    fun subscribe(): Flow<List<Pair<FeedSavedSearch, SavedSearch?>>> {
        return combine(
            feedRepository.subscribeGlobal(),
            savedSearchRepository.subscribeAll(),
        ) { feeds, savedSearches ->
            val byId = savedSearches.associateBy { it.id }
            feeds.map { it to it.savedSearch?.let(byId::get) }
        }
    }
}

@Inject
class AddToGlobalFeed(
    private val repository: FeedSavedSearchRepository,
) {
    /** Adds [savedSearchId] (null for the source's Latest) to the Feed tab, unless it is full. */
    suspend fun await(sourceId: Long, savedSearchId: Long?): AddToSourceFeed.Result {
        if (repository.countGlobal() >= MAX_FEED_ITEMS) return AddToSourceFeed.Result.TooMany
        repository.insert(sourceId = sourceId, savedSearch = savedSearchId, global = true)
        return AddToSourceFeed.Result.Success
    }

    /** Adds a custom row: [savedSearch] is stored as made for that row alone. */
    suspend fun awaitCustom(savedSearch: SavedSearch): AddToSourceFeed.Result {
        if (repository.countGlobal() >= MAX_FEED_ITEMS) return AddToSourceFeed.Result.TooMany
        repository.insertWithSavedSearch(savedSearch.copy(feedOnly = true), global = true)
        return AddToSourceFeed.Result.Success
    }

    suspend fun isFull(): Boolean = repository.countGlobal() >= MAX_FEED_ITEMS
}

@Inject
class AddToSourceFeed(
    private val repository: FeedSavedSearchRepository,
) {
    /** Adds [savedSearchId] to its source's feed, unless the feed is already full. */
    suspend fun await(sourceId: Long, savedSearchId: Long): Result {
        if (repository.countBySource(sourceId) >= MAX_FEED_ITEMS) return Result.TooMany
        repository.insert(sourceId = sourceId, savedSearch = savedSearchId, global = false)
        return Result.Success
    }

    sealed interface Result {
        data object Success : Result
        data object TooMany : Result
    }
}

@Inject
class DeleteFeed(
    private val repository: FeedSavedSearchRepository,
) {
    suspend fun await(feedId: Long) = repository.delete(feedId)
}

@Inject
class ReorderFeed(
    private val repository: FeedSavedSearchRepository,
) {
    suspend fun await(feedId: Long, newIndex: Int) = repository.move(feedId, newIndex)
}
// <-- AM (KOMIKKU_BROWSE)
