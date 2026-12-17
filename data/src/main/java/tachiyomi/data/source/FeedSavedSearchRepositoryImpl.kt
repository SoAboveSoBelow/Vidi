// AM (KOMIKKU_BROWSE) -->
package tachiyomi.data.source

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.Flow
import tachiyomi.data.Database
import tachiyomi.data.awaitList
import tachiyomi.data.awaitOne
import tachiyomi.data.awaitOneOrNull
import tachiyomi.data.subscribeToList
import tachiyomi.domain.source.model.FeedSavedSearch
import tachiyomi.domain.source.model.SavedSearch
import tachiyomi.domain.source.repository.FeedSavedSearchRepository

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class FeedSavedSearchRepositoryImpl(
    private val database: Database,
) : FeedSavedSearchRepository {

    override fun subscribeBySource(sourceId: Long): Flow<List<FeedSavedSearch>> {
        return database.feed_saved_searchQueries.selectBySource(sourceId, ::mapFeed).subscribeToList()
    }

    override fun subscribeGlobal(): Flow<List<FeedSavedSearch>> {
        return database.feed_saved_searchQueries.selectGlobal(::mapFeed).subscribeToList()
    }

    override suspend fun getAll(): List<FeedSavedSearch> {
        return database.feed_saved_searchQueries.selectAll(::mapFeed).awaitList()
    }

    override suspend fun countBySource(sourceId: Long): Long {
        return database.feed_saved_searchQueries.countBySource(sourceId).awaitOne()
    }

    override suspend fun countGlobal(): Long {
        return database.feed_saved_searchQueries.countGlobal().awaitOne()
    }

    override suspend fun insert(sourceId: Long, savedSearch: Long?, global: Boolean) {
        database.transaction {
            database.feed_saved_searchQueries.insert(sourceId = sourceId, savedSearch = savedSearch, global = global)
        }
    }

    override suspend fun insertWithSavedSearch(savedSearch: SavedSearch, global: Boolean) {
        database.transaction {
            val savedSearchId = database.saved_searchQueries
                .insert(
                    source = savedSearch.source,
                    name = savedSearch.name,
                    query = savedSearch.query,
                    filtersJson = savedSearch.filtersJson,
                    feedOnly = savedSearch.feedOnly,
                )
                .awaitOne()
            database.feed_saved_searchQueries.insert(
                sourceId = savedSearch.source,
                savedSearch = savedSearchId,
                global = global,
            )
        }
    }

    // A feed-only search goes with its row (the row's foreign key cascades from it); the
    // row itself is deleted after, which is what removes a row showing any other search.
    override suspend fun delete(feedId: Long) {
        database.transaction {
            database.saved_searchQueries.deleteFeedOnlyOfFeed(feedId)
            database.feed_saved_searchQueries.deleteById(feedId)
        }
    }

    // The read and the renumbering are one transaction, so two moves cannot interleave and
    // number the feed from two different readings of it - which is what Komikku guards
    // against with an in-process mutex around separate statements.
    override suspend fun move(feedId: Long, newIndex: Int) {
        database.transaction {
            val feed = database.feed_saved_searchQueries.selectById(feedId, ::mapFeed).awaitOneOrNull()
                ?: return@transaction
            val feeds = if (feed.global) {
                database.feed_saved_searchQueries.selectGlobal(::mapFeed).awaitList()
            } else {
                database.feed_saved_searchQueries.selectBySource(feed.source, ::mapFeed).awaitList()
            }.toMutableList()

            val currentIndex = feeds.indexOfFirst { it.id == feedId }
            if (currentIndex == -1) return@transaction
            feeds.add(newIndex.coerceIn(0, feeds.lastIndex), feeds.removeAt(currentIndex))

            feeds.forEachIndexed { index, row ->
                if (row.feedOrder != index.toLong()) {
                    database.feed_saved_searchQueries.setOrder(feedOrder = index.toLong(), id = row.id)
                }
            }
        }
    }

    private fun mapFeed(
        id: Long,
        source: Long,
        savedSearch: Long?,
        global: Boolean,
        feedOrder: Long,
    ): FeedSavedSearch = FeedSavedSearch(
        id = id,
        source = source,
        savedSearch = savedSearch,
        global = global,
        feedOrder = feedOrder,
    )
}
// <-- AM (KOMIKKU_BROWSE)
