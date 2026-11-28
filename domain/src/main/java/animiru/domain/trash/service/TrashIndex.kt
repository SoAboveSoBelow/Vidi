// AM (TRASH) -->
package animiru.domain.trash.service

import animiru.domain.trash.model.TrashRoot
import animiru.domain.trash.repository.TrashRepository
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach

/**
 * The trashed paths, in memory, readable without suspending.
 *
 * Exists because of where the answer is needed: the download cache asks it for
 * every directory it indexes, and the local source for every entry it lists.
 * Both are hot, synchronous loops, and neither can afford a database round trip
 * per item - so the set is held here and kept current by one subscription
 * rather than re-queried by its readers.
 *
 * Shaped for those two loops rather than stored as it comes out of the database:
 * the download rows are grouped, once per change, by the entry directory above
 * them, so indexing a folder is a map lookup rather than a scan of the whole
 * trash. The flat form cost the index walk one pass over every trashed path per
 * anime directory, which is fine while the trash holds a handful of rows and is
 * quadratic by the time it holds a month of them.
 *
 * The collections are replaced wholesale on each emission, never mutated, so a
 * reader iterating one is iterating a snapshot and does not need the lock a
 * mutable set would have required.
 *
 * Empty until the first emission arrives, which is a window of milliseconds at
 * process start and harmless: the download cache starts from its own persisted
 * index, which was already written without the trashed directories in it, and
 * only rebuilds from disk later - by which time this is populated.
 */
@Inject
@SingleIn(AppScope::class)
class TrashIndex(
    trashRepository: TrashRepository,
) {

    private val scope = CoroutineScope(Dispatchers.IO)

    /** Episode directories, keyed by the `<sourceDir>/<animeDir>` above them. */
    @Volatile
    private var downloadEpisodes: Map<String, Set<String>> = emptyMap()

    @Volatile
    private var local: Set<String> = emptySet()

    private val _changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Emits when the trash changes, for caches that have to rebuild. */
    val changes: Flow<Unit> = _changes.asSharedFlow()

    init {
        trashRepository.getHandlesAsFlow()
            .onEach { handles ->
                downloadEpisodes = handles[TrashRoot.Downloads].orEmpty()
                    .mapNotNull { path ->
                        val cut = path.lastIndexOf('/').takeIf { it > 0 } ?: return@mapNotNull null
                        val parent = path.substring(0, cut)
                        // A download path is always `<source>/<entry>/<episode>`.
                        if (!parent.contains('/')) return@mapNotNull null
                        parent to path.substring(cut + 1)
                    }
                    .groupBy({ it.first }, { it.second })
                    .mapValues { (_, dirs) -> dirs.toSet() }
                local = handles[TrashRoot.Local].orEmpty()
                _changes.tryEmit(Unit)
            }
            .launchIn(scope)
    }

    /** Whether anything is in the trash at all - the cheap early out. */
    fun isEmpty(): Boolean = downloadEpisodes.isEmpty() && local.isEmpty()

    /**
     * Whether one episode's download directory is in the trash.
     *
     * Every trashed download is a row of its own, including when a whole
     * entry's downloads went at once - an episode has to be restorable and
     * purgeable on its own from the entry screen, and a single row covering
     * the entry would make both of those act on everything under it.
     */
    fun isDownloadTrashed(sourceDirName: String, animeDirName: String, episodeDirName: String): Boolean {
        if (downloadEpisodes.isEmpty()) return false
        return episodeDirName in trashedEpisodeDirs(sourceDirName, animeDirName)
    }

    /** The trashed episode directories under `<sourceDir>/<animeDir>`, if any. */
    fun trashedEpisodeDirs(sourceDirName: String, animeDirName: String): Set<String> {
        if (downloadEpisodes.isEmpty()) return emptySet()
        return downloadEpisodes[entryPath(sourceDirName, animeDirName)].orEmpty()
    }

    /** Whether the local entry or file addressed by [url] is in the trash. */
    fun isLocalTrashed(url: String): Boolean {
        if (local.isEmpty()) return false
        return url in local
    }

    companion object {
        /** The one place a download path is spelled, so both sides agree. */
        fun entryPath(sourceDirName: String, animeDirName: String): String =
            "$sourceDirName/$animeDirName"

        fun downloadPath(sourceDirName: String, animeDirName: String, episodeDirName: String): String =
            "${entryPath(sourceDirName, animeDirName)}/$episodeDirName"
    }
}
// <-- AM (TRASH)
