// AM (TRASH) -->
package animiru.domain.trash.repository

import animiru.domain.trash.model.TrashHandle
import animiru.domain.trash.model.TrashRoot
import animiru.domain.trash.model.TrashedItem
import kotlinx.coroutines.flow.Flow

/**
 * The trash: content the user deleted that is still on the device
 * (see trashed_items.sq).
 */
interface TrashRepository {

    suspend fun getAll(): List<TrashedItem>

    fun getAllAsFlow(): Flow<List<TrashedItem>>

    fun countAsFlow(): Flow<Long>

    /**
     * The paths every row tags, grouped by root - what the download cache and
     * the local source gate on, without the display columns they never read.
     */
    // AM (DOWNLOAD_REGISTRY): one handle per row, since a download row is
    // matched by its episode key and a local one by its path.
    fun getHandlesAsFlow(): Flow<List<TrashHandle>>

    suspend fun getById(id: Long): TrashedItem?

    /** The row tagging [path] in [root], or null when nothing tags it. */
    suspend fun getByPath(root: TrashRoot, path: String): TrashedItem?

    // AM (DOWNLOAD_REGISTRY) -->
    /** The download row tagging the episode [episodeKey] of [sourceId], or null. */
    suspend fun getByEpisodeKey(sourceId: Long, episodeKey: Long): TrashedItem?

    /** Download rows written before rows carried an episode key. */
    suspend fun getUnkeyedDownloads(): List<TrashedItem>

    suspend fun setEpisodeKey(id: Long, episodeKey: Long)

    /** Moves the tag of an episode the source now addresses by another url. */
    suspend fun rekey(sourceId: Long, oldKey: Long, newKey: Long)
    // <-- AM (DOWNLOAD_REGISTRY)

    /** Rows deleted on or before [cutoff], which the retention sweep purges. */
    suspend fun getExpired(cutoff: Long): List<TrashedItem>

    /** The earliest deletion time still held, or null when the trash is empty. */
    suspend fun oldestDateTrashed(): Long?

    /** Adds [item]; an existing row for the same root and path is replaced. */
    suspend fun add(item: TrashedItem)

    suspend fun addAll(items: List<TrashedItem>)

    suspend fun remove(id: Long)

    suspend fun clear()
}
// <-- AM (TRASH)
