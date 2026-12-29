// AM (TRASH) -->
package eu.kanade.tachiyomi.data.trash

import android.content.Context
import animiru.domain.download.model.DownloadKey
import animiru.domain.trash.model.TrashRoot
import animiru.domain.trash.model.TrashedItem
import animiru.domain.trash.repository.TrashRepository
import animiru.domain.trash.service.TrashIndex
import animiru.domain.trash.service.TrashPreferences
import animiru.domain.trash.service.TrashScope
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.util.storage.size
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.anime.model.Anime
import tachiyomi.domain.episode.model.Episode
import tachiyomi.domain.episode.repository.EpisodeRepository
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.source.local.image.VideoFrameUrl
import tachiyomi.source.local.io.LocalSourceFileSystem
import tachiyomi.source.local.isLocal
import kotlin.time.Clock

/**
 * Deletion that can be taken back.
 *
 * Everything that deletes content asks this first: [catches] says whether this
 * deletion is one the trash is set to keep, and if it is, the caller tags the
 * directory here instead of deleting it. Nothing moves - see trashed_items.sq
 * for why - so tagging is a database write and the files are left exactly where
 * the rest of the app will keep finding them, which is also what lets an
 * episode in the trash still be played.
 *
 * Both halves of each operation are here rather than at the call sites, because
 * the halves have to agree. Tagging touches no cache - the download index
 * tracks the filesystem, and its readers subtract what is tagged - so the only
 * thing to tell it about is content that actually left the disk: a purge, a
 * sweep, and a copy a replacement download took the name of.
 */
@Inject
@SingleIn(AppScope::class)
class TrashManager(
    private val context: Context,
    private val trashRepository: TrashRepository,
    private val trashPreferences: TrashPreferences,
    private val trashIndex: TrashIndex,
    private val provider: DownloadProvider,
    // The download index tracks the filesystem, so it is told when a copy
    // actually leaves it - tagging and untagging are not its business.
    private val downloadCache: DownloadCache,
    private val localFileSystem: LocalSourceFileSystem,
    private val storageManager: StorageManager,
    // AM (DOWNLOAD_REGISTRY)
    private val episodeRepository: EpisodeRepository,
) {

    // AM (DOWNLOAD_REGISTRY)
    init {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                keyOlderRows()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Trash: failed to key older rows" }
            }
        }
    }

    /**
     * Whether deleting [anime]'s content should put it in the trash rather than
     * remove it.
     *
     * Local content is the default scope on its own: a download can be fetched
     * again, local content cannot be anything but lost.
     */
    fun catches(anime: Anime): Boolean = when (trashPreferences.scope.get()) {
        TrashScope.All -> true
        TrashScope.Local -> anime.isLocal()
        TrashScope.None -> false
    }

    /**
     * Tags the download directories of [episodes].
     *
     * The directory is looked up per episode rather than in bulk, because the
     * row has to carry which episode its directory belongs to - restoring is
     * putting that episode back into the download cache, and a flat list of
     * directories cannot say which episode each one was.
     */
    suspend fun trashDownloads(episodes: List<Episode>, anime: Anime, source: AnimeSource) {
        val now = Clock.System.now().toEpochMilliseconds()

        val items = episodes.mapNotNull { episode ->
            val dir = provider.findEpisodeDir(
                episode.name,
                episode.scanlator,
                episode.url,
                anime.ogTitle,
                source,
            ) ?: return@mapNotNull null

            TrashedItem(
                id = 0,
                root = TrashRoot.Downloads,
                // AM (DOWNLOAD_REGISTRY): where the copy is recorded, spelled
                // as the download registry spells it - a tag spelled any other
                // way would hide nothing. A copy with no record is spelled by
                // the name it was found under, which for a bare video file is
                // its name without the extension.
                path = provider.downloadPathOf(
                    episode.name,
                    episode.scanlator,
                    episode.url,
                    // AM (CUSTOM_INFORMATION): the download folder is named
                    // after the source's own title, not a custom one.
                    anime.ogTitle,
                    source,
                    found = dir,
                ),
                // AM (DOWNLOAD_REGISTRY): what the row is matched by.
                episodeKey = DownloadKey.of(episode.url),
                sourceId = anime.source,
                animeId = anime.id,
                episodeId = episode.id,
                title = anime.title,
                subtitle = episode.name,
                // AM (DOWNLOADS_HAVE_THEIR_PICTURES)
                thumbnailUrl = provider.frameUrlOf(anime.source, episode.url)
                    ?: provider.videoFileOf(dir)?.let { VideoFrameUrl.ofFile(it.uri, it.lastModified()) }
                    ?: episode.previewUrl
                    ?: anime.thumbnailUrl,
                size = dir.size(),
                dateTrashed = now,
            )
        }

        if (items.isEmpty()) return
        trashRepository.addAll(items)
        scheduleSweep()
    }

    /**
     * Tags [anime]'s whole local entry - its directory is the entry.
     *
     * A granted folder resolves through the same url the database already holds,
     * so an entry the user pointed the app at is trashed like any other.
     */
    suspend fun trashLocalEntry(anime: Anime) {
        val dir = localFileSystem.getAnimeDirectory(anime.url) ?: return
        trashRepository.add(
            TrashedItem(
                id = 0,
                root = TrashRoot.Local,
                path = anime.url,
                sourceId = anime.source,
                animeId = anime.id,
                episodeId = null,
                title = anime.title,
                subtitle = null,
                thumbnailUrl = anime.thumbnailUrl,
                size = dir.size(),
                dateTrashed = Clock.System.now().toEpochMilliseconds(),
            ),
        )
        scheduleSweep()
    }

    /**
     * Tags individual video files of a local entry.
     *
     * An episode of a local entry IS a file in its directory, and its url is
     * that file's path - so the row is keyed the same way an entry's is, and
     * one filter in the local source hides both.
     */
    suspend fun trashLocalFiles(episodes: List<Episode>, anime: Anime) {
        val now = Clock.System.now().toEpochMilliseconds()
        val items = episodes.mapNotNull { episode ->
            val file = resolveLocal(episode.url) ?: return@mapNotNull null
            TrashedItem(
                id = 0,
                root = TrashRoot.Local,
                path = episode.url,
                sourceId = anime.source,
                animeId = anime.id,
                episodeId = episode.id,
                title = anime.title,
                subtitle = episode.name,
                thumbnailUrl = episode.previewUrl ?: anime.thumbnailUrl,
                size = file.size(),
                dateTrashed = now,
            )
        }

        if (items.isEmpty()) return
        trashRepository.addAll(items)
        scheduleSweep()
    }

    /**
     * Takes [item] out of the trash, leaving the files alone.
     *
     * Dropping the row is the whole restore: the content never moved, so the
     * row was the only thing hiding it. The download index still holds the
     * directory where it always was and stops subtracting it, and the local
     * source's next listing stops filtering the entry out.
     */
    suspend fun restore(item: TrashedItem): Boolean {
        val name = item.path.substringAfterLast('/')
        if (name.endsWith(TRASHED_DIR_SUFFIX)) {
            // A copy that was superseded by a re-download, and so is the one
            // thing in the trash not sitting under its own name. Putting it
            // back means taking that name again, which it can only do if the
            // replacement is gone - and throwing away a newer copy to make
            // room is not something "restore" should decide on its own.
            val liveName = name.removeSuffix(TRASHED_DIR_SUFFIX)
            val parent = downloadsPath(item.path.substringBeforeLast('/')) ?: return false
            if (provider.findEpisodeEntry(parent, listOf(liveName)) != null) return false
            val entry = provider.findEpisodeEntry(parent, listOf(name)) ?: return false
            if (!provider.renameEpisodeEntry(entry, liveName)) return false
            // The directory is back under a name the download registry has no
            // record of, so this is the one restore that has to record it.
            downloadCache.addDownloadHandle(
                path = "${item.path.substringBeforeLast('/')}/$liveName",
                sourceId = item.sourceId,
                animeId = item.animeId,
                episodeId = item.episodeId,
            )
        }
        trashRepository.remove(item.id)
        scheduleSweep()
        return true
    }

    /** Deletes [item]'s directory for real and drops its row. */
    suspend fun purge(item: TrashedItem) {
        val file = resolve(item)
        if (file != null && !file.delete()) {
            logcat(LogPriority.WARN) { "Trash: failed to delete ${item.path}" }
        }
        trashRepository.remove(item.id)
        dropFromDownloadIndex(item)
        scheduleSweep()
    }

    suspend fun purgeAll() {
        val items = trashRepository.getAll()
        items.forEach { item ->
            resolve(item)?.delete()
        }
        trashRepository.clear()
        items.forEach { dropFromDownloadIndex(it) }
        scheduleSweep()
    }

    /**
     * Deletes everything whose retention has run out.
     *
     * Returns how many rows went, so the caller can decide whether anything
     * needs refreshing. "Never" has no cutoff, so nothing expires under it and
     * nothing is swept.
     */
    suspend fun purgeExpired(): Int {
        val retention = trashPreferences.retention.get().duration ?: return 0
        val cutoff = Clock.System.now().toEpochMilliseconds() - retention.inWholeMilliseconds
        val expired = trashRepository.getExpired(cutoff)
        expired.forEach { item ->
            resolve(item)?.delete()
            trashRepository.remove(item.id)
            dropFromDownloadIndex(item)
        }
        scheduleSweep()
        return expired.size
    }

    // AM (STABLE_EPISODE_IDENTITY)
    /** An episode of [sourceId] the source now addresses by [newUrl] keeps its tag. */
    suspend fun rekeyEpisode(sourceId: Long, oldUrl: String, newUrl: String) {
        if (trashIndex.isEmpty()) return
        trashRepository.rekey(sourceId, DownloadKey.of(oldUrl), DownloadKey.of(newUrl))
    }

    // AM (DOWNLOAD_REGISTRY)
    /**
     * Keys the download rows written before rows carried an episode key, from
     * their episodes' urls - once, since a keyed row is never unkeyed again.
     *
     * A superseded copy is left unkeyed on purpose: it shares its episode's
     * identity with the live download that replaced it. So is a row whose
     * episode is gone, which has no url to key by; both stay matched by place.
     */
    private suspend fun keyOlderRows() {
        trashRepository.getUnkeyedDownloads().forEach { item ->
            if (item.path.endsWith(TRASHED_DIR_SUFFIX)) return@forEach
            val episode = item.episodeId?.let { episodeRepository.getEpisodeById(it) } ?: return@forEach
            trashRepository.setEpisodeKey(item.id, DownloadKey.of(episode.url))
        }
    }

    /**
     * Tells the download index a tagged copy is no longer on the filesystem.
     *
     * Only downloads: the local source lists its own directories and asks the
     * index nothing.
     */
    private suspend fun dropFromDownloadIndex(item: TrashedItem) {
        if (item.root != TrashRoot.Downloads) return
        // AM (DOWNLOAD_REGISTRY): a keyed row's copy by its identity, wherever
        // it was recorded; a row without a key by its place.
        val episodeKey = item.episodeKey
        if (episodeKey != null) {
            downloadCache.removeDownloadKey(item.sourceId, episodeKey)
        } else {
            downloadCache.removeDownloadHandle(item.path)
        }
    }

    /** When the oldest row expires, or null when nothing will. */
    suspend fun nextExpiryAt(): Long? {
        val retention = trashPreferences.retention.get().duration ?: return null
        val oldest = trashRepository.oldestDateTrashed() ?: return null
        return oldest + retention.inWholeMilliseconds
    }

    /**
     * Rebooks the retention sweep after a change to the trash.
     *
     * Called by every operation here rather than by their callers: a row
     * added or removed can change which row expires first, and a sweep
     * booked against the old answer would fire at the wrong time.
     */
    suspend fun scheduleSweep() = TrashCleanupJob.setupTask(context, nextExpiryAt())

    /** The file or directory [item] tags, or null if it is no longer there. */
    private fun resolve(item: TrashedItem): UniFile? = when (item.root) {
        // AM (DOWNLOAD_REGISTRY): a keyed row's copy wherever it is recorded -
        // which survives its folder being renamed - and its stored place only
        // when nothing is recorded.
        TrashRoot.Downloads -> item.episodeKey?.let { provider.findDownload(item.sourceId, it) }
            ?: downloadsEntry(item.path)
        TrashRoot.Local -> resolveLocal(item.path)
    }

    /**
     * The episode download a `<source>/<entry>/<episode>` path names.
     *
     * AM (EPISODE_FILE_DOWNLOADS): the last segment is the name the download
     * index knows the copy by, which for a bare video file is not its name on
     * disk - so it is resolved the way every other lookup of a download is,
     * rather than walked as one more directory.
     */
    private fun downloadsEntry(path: String): UniFile? {
        val parent = downloadsPath(path.substringBeforeLast('/', "")) ?: return null
        return provider.findEpisodeEntry(parent, listOf(path.substringAfterLast('/')))
    }

    /**
     * Walks [path] down from the downloads directory.
     *
     * Segment by segment rather than through a parent reference, because the
     * path is the only handle a row has: the directory it names may not exist
     * any more, and asking a file that is gone for its parent answers nothing.
     */
    private fun downloadsPath(path: String): UniFile? = path.split('/')
        .fold(storageManager.getDownloadsDirectory()) { dir, segment -> dir?.findFile(segment) }

    /**
     * A local path, which is either an entry directory or a file inside one.
     *
     * The split at the last separator is how the app already resolves a local
     * episode's url (see DownloadProvider.getEpisodeFileSize): everything
     * before it addresses a directory in whichever local root owns it, and
     * what remains is the name inside that directory. A path with no separator
     * is an entry directory at a root, which resolves directly.
     */
    private fun resolveLocal(path: String): UniFile? {
        val parent = path.substringBeforeLast('/', "")
        if (parent.isEmpty()) return localFileSystem.getAnimeDirectory(path)
        return localFileSystem.getAnimeDirectory(parent)?.findFile(path.substringAfterLast('/'))
            ?: localFileSystem.getAnimeDirectory(path)
    }

    /** Whether anything is in the trash, without a query. */
    fun isEmpty(): Boolean = trashIndex.isEmpty()

    /** Emits when the trash changes, for screens showing what is in it. */
    val changes: Flow<Unit> get() = trashIndex.changes

    /**
     * Whether [episode]'s copy is in the trash.
     *
     * Synchronous and index-backed, because this is asked once per episode per
     * redraw of an episode list. A local episode is addressed by its own url,
     * which is the file; one of its entry's files can be in the trash while the
     * entry is not, so both are asked.
     */
    fun isEpisodeTrashed(episode: Episode, anime: Anime, source: AnimeSource): Boolean {
        if (trashIndex.isEmpty()) return false
        return if (anime.isLocal()) {
            trashIndex.isLocalTrashed(anime.url) || trashIndex.isLocalTrashed(episode.url)
        } else {
            isDownloadTrashed(
                episode.name,
                episode.scanlator,
                episode.url,
                // AM (CUSTOM_INFORMATION)
                anime.ogTitle,
                source,
            )
        }
    }

    /**
     * [isEpisodeTrashed] for a screen that has the episode's names rather than
     * its rows - the updates list, which is built from a join and never loads
     * either entity. Downloads only, which is all that list can show.
     */
    fun isDownloadTrashed(
        episodeName: String,
        episodeScanlator: String?,
        episodeUrl: String,
        animeTitle: String,
        source: AnimeSource,
    ): Boolean {
        if (trashIndex.isEmpty()) return false
        // AM (DOWNLOAD_REGISTRY): by identity, and by where the copy is only
        // for the rows that have none.
        return trashIndex.isDownloadKeyTrashed(source.id, DownloadKey.of(episodeUrl)) ||
            trashIndex.isDownloadPathTrashed(
                provider.downloadPathOf(episodeName, episodeScanlator, episodeUrl, animeTitle, source),
            )
    }

    /** [trashRowFor] keyed the same way [isDownloadTrashed] is. */
    suspend fun downloadTrashRowFor(
        episodeName: String,
        episodeScanlator: String?,
        episodeUrl: String,
        animeTitle: String,
        source: AnimeSource,
    ): TrashedItem? = trashRepository.getByEpisodeKey(source.id, DownloadKey.of(episodeUrl))
        // AM (DOWNLOAD_REGISTRY)
        ?: trashRepository.getByPath(
            TrashRoot.Downloads,
            provider.downloadPathOf(episodeName, episodeScanlator, episodeUrl, animeTitle, source),
        )

    /**
     * The row tagging [episode]'s copy, for restoring or purging it from a
     * screen that is showing the episode rather than the trash.
     *
     * A local episode falls back to its entry's row: deleting a local entry
     * tags the directory, and from the episode's point of view that directory
     * is what its file is inside.
     */
    suspend fun trashRowFor(episode: Episode, anime: Anime, source: AnimeSource): TrashedItem? {
        return if (anime.isLocal()) {
            trashRepository.getByPath(TrashRoot.Local, episode.url)
                ?: trashRepository.getByPath(TrashRoot.Local, anime.url)
        } else {
            downloadTrashRowFor(
                episode.name,
                episode.scanlator,
                episode.url,
                // AM (CUSTOM_INFORMATION)
                anime.ogTitle,
                source,
            )
        }
    }

    /**
     * Gives up the copy a finished replacement download is about to replace.
     *
     * Called at the last possible moment - the new files are complete and the
     * next thing that happens is them taking this name - so an attempt that
     * failed, errored or was cancelled leaves the old copy exactly as it was.
     *
     * A copy already in the trash is deleted outright rather than trashed
     * again: the user threw it away once, and keeping two generations of it is
     * not what the trash is for.
     *
     * Otherwise it steps aside under [TRASHED_DIR_SUFFIX] - the one case where
     * trashing moves anything, and it has to. Everywhere else the trash is a
     * tag precisely because the files can stay where they are; here the
     * replacement needs this exact name, because the name is what the download
     * cache matches an episode on. It is a rename inside the directory the
     * folder is already in, not a move across the tree, so it costs nothing.
     */
    suspend fun supersede(path: String, existing: UniFile, anime: Anime, episode: Episode) {
        val asidePath = path + TRASHED_DIR_SUFFIX

        // A previous replacement's superseded copy. One trashed generation per
        // episode, so the older one goes now rather than accumulating.
        trashRepository.getByPath(TrashRoot.Downloads, asidePath)?.let { purge(it) }

        // AM (DOWNLOAD_REGISTRY): by identity first, as every other lookup of a
        // tagged download is.
        val trashed = trashRepository.getByEpisodeKey(anime.source, DownloadKey.of(episode.url))
            ?: trashRepository.getByPath(TrashRoot.Downloads, path)
        if (trashed != null) {
            purge(trashed)
            return
        }
        if (!catches(anime)) {
            existing.delete()
            downloadCache.removeDownloadHandle(path)
            return
        }

        val asideName = asidePath.substringAfterLast('/')
        // AM (EPISODE_FILE_DOWNLOADS): a bare video file keeps its extension,
        // or it would stop being a download and the restore could not find it.
        if (!provider.renameEpisodeEntry(existing, asideName)) {
            // Nowhere to put it, and the replacement cannot wait on a name the
            // old copy will not let go of.
            logcat(LogPriority.WARN) { "Trash: could not set aside $path, deleting instead" }
            existing.delete()
            downloadCache.removeDownloadHandle(path)
            return
        }
        // This name is now free, and the index says otherwise until the
        // replacement finishes and claims it.
        downloadCache.removeDownloadHandle(path)

        trashRepository.add(
            TrashedItem(
                id = 0,
                root = TrashRoot.Downloads,
                path = asidePath,
                sourceId = anime.source,
                animeId = anime.id,
                episodeId = episode.id,
                title = anime.title,
                subtitle = episode.name,
                // AM (DOWNLOADS_HAVE_THEIR_PICTURES): by its place, as it is recorded no more.
                thumbnailUrl = provider.videoFileOf(existing)
                    ?.let { VideoFrameUrl.ofFile(it.uri, it.lastModified()) }
                    ?: episode.previewUrl
                    ?: anime.thumbnailUrl,
                size = existing.size(),
                dateTrashed = Clock.System.now().toEpochMilliseconds(),
            ),
        )
        scheduleSweep()
    }

    /**
     * Whether a local entry's directory, or one file in it, is in the trash.
     *
     * Asked by whatever counts or measures local content, because the files are
     * still on disk - the index is the only thing that knows they are gone.
     */
    fun isLocalContentTrashed(path: String): Boolean = trashIndex.isLocalTrashed(path)

    companion object {
        /**
         * Marks a download that a re-download replaced. Appended to the episode
         * directory's name so the replacement can have the real one - see
         * [supersede].
         */
        const val TRASHED_DIR_SUFFIX = "_trashed"
    }
}
// <-- AM (TRASH)
