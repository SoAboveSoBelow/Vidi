// AM (TRASH) -->
package eu.kanade.tachiyomi.data.trash

import android.content.Context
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
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.util.storage.size
import kotlinx.coroutines.flow.Flow
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.anime.model.Anime
import tachiyomi.domain.episode.model.Episode
import tachiyomi.domain.storage.service.StorageManager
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
 * the halves have to agree: a tagged download must also leave the download
 * cache, and a restored one must come back into it, or the trash and the entry
 * screen would disagree about what exists.
 */
@Inject
@SingleIn(AppScope::class)
class TrashManager(
    private val context: Context,
    private val trashRepository: TrashRepository,
    private val trashPreferences: TrashPreferences,
    private val trashIndex: TrashIndex,
    private val provider: DownloadProvider,
    private val localFileSystem: LocalSourceFileSystem,
    private val storageManager: StorageManager,
) {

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
        val sourceDirName = provider.getSourceDirName(source)
        // AM (CUSTOM_INFORMATION): the download folder is named after the
        // source's own title, not a custom one.
        val animeDirName = provider.getAnimeDirName(anime.ogTitle)
        val now = Clock.System.now().toEpochMilliseconds()

        val items = episodes.mapNotNull { episode ->
            val dir = provider.findEpisodeDir(
                episode.name,
                episode.scanlator,
                episode.url,
                anime.ogTitle,
                source,
            ) ?: return@mapNotNull null
            val dirName = dir.name ?: return@mapNotNull null

            TrashedItem(
                id = 0,
                root = TrashRoot.Downloads,
                path = TrashIndex.downloadPath(sourceDirName, animeDirName, dirName),
                sourceId = anime.source,
                animeId = anime.id,
                episodeId = episode.id,
                title = anime.title,
                subtitle = episode.name,
                thumbnailUrl = episode.previewUrl ?: anime.thumbnailUrl,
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
     * row was the only thing hiding it. The download cache rebuilds itself off
     * the index's change notification and finds the directory where it always
     * was, and the local source's next listing stops filtering the entry out.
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
            if (parent.findFile(liveName) != null) return false
            if (downloadsPath(item.path)?.renameTo(liveName) != true) return false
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
        scheduleSweep()
    }

    suspend fun purgeAll() {
        trashRepository.getAll().forEach { item ->
            resolve(item)?.delete()
        }
        trashRepository.clear()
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
        }
        scheduleSweep()
        return expired.size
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
        TrashRoot.Downloads -> downloadsPath(item.path)
        TrashRoot.Local -> resolveLocal(item.path)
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
            trashIndex.isDownloadTrashed(
                provider.getSourceDirName(source),
                // AM (CUSTOM_INFORMATION)
                provider.getAnimeDirName(anime.ogTitle),
                provider.getEpisodeDirName(episode.name, episode.scanlator, episode.url),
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
        return trashIndex.isDownloadTrashed(
            provider.getSourceDirName(source),
            provider.getAnimeDirName(animeTitle),
            provider.getEpisodeDirName(episodeName, episodeScanlator, episodeUrl),
        )
    }

    /** [trashRowFor] keyed the same way [isDownloadTrashed] is. */
    suspend fun downloadTrashRowFor(
        episodeName: String,
        episodeScanlator: String?,
        episodeUrl: String,
        animeTitle: String,
        source: AnimeSource,
    ): TrashedItem? = trashRepository.getByPath(
        TrashRoot.Downloads,
        TrashIndex.downloadPath(
            provider.getSourceDirName(source),
            provider.getAnimeDirName(animeTitle),
            provider.getEpisodeDirName(episodeName, episodeScanlator, episodeUrl),
        ),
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
            trashRepository.getByPath(
                TrashRoot.Downloads,
                TrashIndex.downloadPath(
                    provider.getSourceDirName(source),
                    // AM (CUSTOM_INFORMATION)
                    provider.getAnimeDirName(anime.ogTitle),
                    provider.getEpisodeDirName(episode.name, episode.scanlator, episode.url),
                ),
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

        val trashed = trashRepository.getByPath(TrashRoot.Downloads, path)
        if (trashed != null) {
            purge(trashed)
            return
        }
        if (!catches(anime)) {
            existing.delete()
            return
        }

        val asideName = asidePath.substringAfterLast('/')
        if (!existing.renameTo(asideName)) {
            // Nowhere to put it, and the replacement cannot wait on a name the
            // old copy will not let go of.
            logcat(LogPriority.WARN) { "Trash: could not set aside $path, deleting instead" }
            existing.delete()
            return
        }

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
                thumbnailUrl = episode.previewUrl ?: anime.thumbnailUrl,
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
