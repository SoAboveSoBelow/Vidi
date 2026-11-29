// AM (TRASH) -->
package animiru.data.trash

import animiru.domain.trash.model.TrashHandle
import animiru.domain.trash.model.TrashRoot
import animiru.domain.trash.model.TrashedItem
import animiru.domain.trash.repository.TrashRepository
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.Flow
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.data.Database
import tachiyomi.data.awaitList
import tachiyomi.data.awaitOneOrNull
import tachiyomi.data.subscribeToList
import tachiyomi.data.subscribeToOne

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class TrashRepositoryImpl(
    private val database: Database,
) : TrashRepository {

    override suspend fun getAll(): List<TrashedItem> {
        return database.trashed_itemsQueries.getAll(::mapItem).awaitList()
    }

    override fun getAllAsFlow(): Flow<List<TrashedItem>> {
        return database.trashed_itemsQueries.getAll(::mapItem).subscribeToList()
    }

    override fun countAsFlow(): Flow<Long> {
        return database.trashed_itemsQueries.countAsFlow().subscribeToOne()
    }

    override fun getHandlesAsFlow(): Flow<List<TrashHandle>> {
        return database.trashed_itemsQueries
            .getHandles { root, path, sourceId, episodeKey ->
                TrashHandle(TrashRoot.fromOrdinal(root), path, sourceId, episodeKey)
            }
            .subscribeToList()
    }

    override suspend fun getById(id: Long): TrashedItem? {
        return database.trashed_itemsQueries.getById(id, ::mapItem).awaitOneOrNull()
    }

    override suspend fun getByPath(root: TrashRoot, path: String): TrashedItem? {
        return database.trashed_itemsQueries
            .getByPath(root.ordinal.toLong(), path, ::mapItem)
            .awaitOneOrNull()
    }

    // AM (DOWNLOAD_REGISTRY) -->
    override suspend fun getByEpisodeKey(sourceId: Long, episodeKey: Long): TrashedItem? {
        return database.trashed_itemsQueries.getByEpisodeKey(sourceId, episodeKey, ::mapItem).awaitOneOrNull()
    }

    override suspend fun getUnkeyedDownloads(): List<TrashedItem> {
        return database.trashed_itemsQueries.getUnkeyedDownloads(::mapItem).awaitList()
    }

    override suspend fun setEpisodeKey(id: Long, episodeKey: Long) {
        withIOContext { database.trashed_itemsQueries.setEpisodeKey(episodeKey = episodeKey, id = id) }
    }

    override suspend fun rekey(sourceId: Long, oldKey: Long, newKey: Long) {
        withIOContext {
            database.trashed_itemsQueries.rekey(newKey = newKey, sourceId = sourceId, oldKey = oldKey)
        }
    }
    // <-- AM (DOWNLOAD_REGISTRY)

    override suspend fun getExpired(cutoff: Long): List<TrashedItem> {
        return database.trashed_itemsQueries.getExpired(cutoff, ::mapItem).awaitList()
    }

    override suspend fun oldestDateTrashed(): Long? {
        return database.trashed_itemsQueries.oldest().awaitOneOrNull()
    }

    override suspend fun add(item: TrashedItem) = addAll(listOf(item))

    override suspend fun addAll(items: List<TrashedItem>) {
        if (items.isEmpty()) return
        // AM (A_QUERY_RUNS_WHERE_THE_DATABASE_LIVES): the whole transaction on
        // one IO thread rather than each statement on the caller's.
        withIOContext {
            database.transaction {
                items.forEach { item ->
                    database.trashed_itemsQueries.upsert(
                        root = item.root.ordinal.toLong(),
                        path = item.path,
                        sourceId = item.sourceId,
                        animeId = item.animeId,
                        episodeId = item.episodeId,
                        title = item.title,
                        subtitle = item.subtitle,
                        thumbnailUrl = item.thumbnailUrl,
                        size = item.size,
                        dateTrashed = item.dateTrashed,
                        // AM (DOWNLOAD_REGISTRY)
                        episodeKey = item.episodeKey,
                    )
                }
            }
        }
    }

    override suspend fun remove(id: Long) {
        withIOContext { database.trashed_itemsQueries.deleteById(id) }
    }

    override suspend fun clear() {
        withIOContext { database.trashed_itemsQueries.deleteAll() }
    }

    @Suppress("LongParameterList")
    private fun mapItem(
        id: Long,
        root: Long,
        path: String,
        sourceId: Long,
        animeId: Long,
        episodeId: Long?,
        title: String,
        subtitle: String?,
        thumbnailUrl: String?,
        size: Long,
        dateTrashed: Long,
        // AM (DOWNLOAD_REGISTRY)
        episodeKey: Long?,
    ): TrashedItem = TrashedItem(
        id = id,
        root = TrashRoot.fromOrdinal(root),
        path = path,
        sourceId = sourceId,
        animeId = animeId,
        episodeId = episodeId,
        title = title,
        subtitle = subtitle,
        thumbnailUrl = thumbnailUrl,
        size = size,
        dateTrashed = dateTrashed,
        episodeKey = episodeKey,
    )
}
// <-- AM (TRASH)
