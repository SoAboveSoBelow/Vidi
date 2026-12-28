package tachiyomi.data.history

import androidx.paging.PagingSource
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import logcat.LogPriority
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.Database
import tachiyomi.data.QueryPagingSource
import tachiyomi.data.awaitList
import tachiyomi.data.awaitOneOrNull
import tachiyomi.domain.history.model.History
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.domain.history.model.ViewedAnimeIds
import tachiyomi.domain.history.repository.HistoryRepository

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class HistoryRepositoryImpl(
    private val database: Database,
) : HistoryRepository {

    // AM (A_HISTORY_IS_READ_A_PAGE_AT_A_TIME) -->
    override fun getHistoryPagingSource(
        query: String,
        playerOnly: Boolean,
        // AM (A_A_GLANCE_IS_NOT_A_VIEWING)
        minSecondsSeen: Int,
        // AM (A_HISTORY_FILTERS_ON_WHAT_IT_KNOWS)
        watchedOnly: Boolean,
    ): PagingSource<Long, HistoryWithRelations> {
        // The local QueryPagingSource, not the one in
        // app.cash.sqldelight:androidx-paging3-extensions: that factory takes a
        // Transacter and executes synchronously, which this module's
        // generateAsync queries are not. The local one awaits them.
        return QueryPagingSource { limit, offset ->
            // AM (A_HISTORY_PAGE_COSTS_A_PAGE): see there for why these are two.
            if (query.isEmpty()) {
                database.historyViewQueries.historyPaged(
                    playerOnly = if (playerOnly) 1L else 0L,
                    minSecondsSeen = minSecondsSeen.toLong(),
                    watchedOnly = if (watchedOnly) 1L else 0L,
                    limit = limit,
                    offset = offset,
                    mapper = HistoryMapper::mapHistoryWithRelations,
                )
            } else {
                database.historyViewQueries.historySearch(
                    query = query,
                    playerOnly = if (playerOnly) 1L else 0L,
                    minSecondsSeen = minSecondsSeen.toLong(),
                    watchedOnly = if (watchedOnly) 1L else 0L,
                    limit = limit,
                    offset = offset,
                    mapper = HistoryMapper::mapHistoryWithRelations,
                )
            }
        }
    }
    // <-- AM (A_HISTORY_IS_READ_A_PAGE_AT_A_TIME)

    override suspend fun getLastHistory(): HistoryWithRelations? {
        return database.historyViewQueries.getLatestHistory(HistoryMapper::mapHistoryWithRelations)
            .awaitOneOrNull()
    }

    override suspend fun getHistoryByAnimeId(animeId: Long): List<History> {
        return database.historyQueries.getHistoryByAnimeId(animeId, HistoryMapper::mapHistory).awaitList()
    }

    // AM (BROWSE_HIDE_VIEWED) -->
    override suspend fun getViewedAnimeIdsBySource(sourceId: Long): ViewedAnimeIds {
        // AM (A_VIEWED_SET_IS_NOT_A_HASHSET): the query is unchanged - still the
        // DISTINCT read history.sq documents - and the list it returns is turned
        // into membership here rather than into a set of boxed ids.
        return ViewedAnimeIds.of(
            database.historyQueries.getViewedAnimeIdsBySource(sourceId).awaitList(),
        )
    }
    // <-- AM (BROWSE_HIDE_VIEWED)

    override suspend fun resetHistory(historyId: Long) {
        try {
            withIOContext {
                database.historyQueries.resetHistoryById(historyId)
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, throwable = e)
        }
    }

    override suspend fun resetHistoryByAnimeId(animeId: Long) {
        try {
            withIOContext {
                database.historyQueries.resetHistoryByAnimeId(animeId)
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, throwable = e)
        }
    }

    override suspend fun deleteAllHistory(): Boolean {
        return try {
            withIOContext {
                database.historyQueries.removeAllHistory()
            }
            true
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, throwable = e)
            false
        }
    }

    override suspend fun upsertHistory(historyUpdate: HistoryUpdate) {
        try {
            withIOContext {
                database.historyQueries.upsert(
                    historyUpdate.episodeId,
                    historyUpdate.seenAt,
                    // AM (HISTORY_ORIGIN)
                    historyUpdate.origin.value,
                )
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, throwable = e)
        }
    }
}
