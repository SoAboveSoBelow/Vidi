package eu.kanade.tachiyomi.data.download

import android.content.Context
// AM (TRASH)
import animiru.domain.trash.service.TrashIndex
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.data.download.DownloadRegistry.Companion.key
import eu.kanade.tachiyomi.data.download.DownloadRegistry.Location
// AM (A_A_A_QUALITY_IS_A_RUNG_NOT_A_PIXEL_COUNT)
import eu.kanade.tachiyomi.data.media.RenditionTimeline
import eu.kanade.tachiyomi.data.vault.VaultFiles
import eu.kanade.tachiyomi.util.storage.size
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import tachiyomi.core.common.decoy.Decoy
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.launchNonCancellable
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.anime.model.Anime
import tachiyomi.domain.anime.repository.AnimeRepository
import tachiyomi.domain.episode.model.Episode
import tachiyomi.domain.episode.repository.EpisodeRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.storage.service.StorageManager
import java.io.File
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

/**
 * What is downloaded, answered without touching the filesystem.
 *
 * AM (DOWNLOAD_REGISTRY): answered from [DownloadRegistry], which records each
 * download by its source's own identifiers and where it actually is. This class
 * used to be a copy of the downloads folder's names, matched against names
 * rebuilt from titles on every question; now it asks the registry by source id
 * and episode url, and its only remaining job with the filesystem is the
 * reconcile - catching what changed on disk behind the app's back, and recording
 * folders the registry does not know yet.
 */
@Inject
@SingleIn(AppScope::class)
class DownloadCache(
    private val context: Context,
    private val provider: DownloadProvider,
    private val sourceManager: SourceManager,
    private val storageManager: StorageManager,
    // AM (TRASH)
    private val trashIndex: TrashIndex,
    // AM (DOWNLOAD_REGISTRY) -->
    private val registry: DownloadRegistry,
    private val animeRepository: AnimeRepository,
    private val episodeRepository: EpisodeRepository,
    // <-- AM (DOWNLOAD_REGISTRY)
    // AM (ENCRYPTED_DOWNLOADS)
    private val encryptedDownloadFinder: EncryptedDownloadFinder,
) {

    private val scope = CoroutineScope(Dispatchers.IO)

    private val _changes: Channel<Unit> = Channel(Channel.UNLIMITED)
    val changes = _changes.receiveAsFlow()
        .onStart { emit(Unit) }
        .shareIn(scope, SharingStarted.Lazily, 1)

    /**
     * How often the reconcile runs on its own. It exists for changes made outside
     * the app - a folder deleted in a file manager - which nothing announces.
     */
    private val renewInterval = 1.hours.inWholeMilliseconds

    /** When the last reconcile, or the load that made one unnecessary, finished. */
    @Volatile
    private var lastRenew = 0L

    /**
     * Downloads on disk that matched no entry when last tried - orphans of an
     * entry that is gone, or of a url the source has since changed. Remembered
     * so the hourly reconcile does not query every entry of their source again
     * for nothing; forgotten when a re-index is asked for or the storage moves,
     * either of which can change the answer. Only the reconcile touches it, and
     * only one reconcile runs at a time.
     */
    private val unadoptable = HashSet<String>()

    /** Whether the registry has been read; nothing reconciles against an unread one. */
    @Volatile
    private var loaded = false
    private var renewalJob: Job? = null

    private val _isInitializing = MutableStateFlow(false)
    val isInitializing = _isInitializing
        .debounce(1.seconds) // Don't notify if it finishes quickly enough
        .stateIn(scope, SharingStarted.WhileSubscribed(), false)

    init {
        // AM (DOWNLOAD_REGISTRY): the index this class used to persist in the
        // app's cache folder, replaced by the registry kept with the downloads.
        File(context.cacheDir, "dl_index_cache_v3").delete()

        renewalJob = scope.launchIO { load(reconcile = false) }

        storageManager.changes
            .onEach { reload() }
            .launchIn(scope)

        // AM (TRASH): a trash change moves no files - tagging is a database
        // write - so nothing recorded becomes wrong. What the trash covers is
        // subtracted by the readers instead (see [isTrashed]), and this only
        // tells the screens showing download state to redraw.
        trashIndex.changes
            .onEach { notifyObservers() }
            .launchIn(scope)

        registry.changes
            .onEach { notifyObservers() }
            .launchIn(scope)
    }

    /**
     * Returns true if the episode is downloaded.
     *
     * AM (DOWNLOAD_REGISTRY): looked up by [sourceId] and [episodeUrl] alone. The
     * names are kept for [skipCache], which asks the filesystem and, for a copy
     * with no record, can only find it by name.
     *
     * @param episodeName the name of the episode to query.
     * @param episodeScanlator scanlator of the episode to query
     * @param episodeUrl the url of the chapter to query
     * @param animeTitle the title of the anime to query.
     * @param sourceId the id of the source of the episode.
     * @param skipCache whether to skip the directory cache and check in the filesystem.
     */
    fun isEpisodeDownloaded(
        episodeName: String,
        episodeScanlator: String?,
        episodeUrl: String,
        animeTitle: String,
        sourceId: Long,
        skipCache: Boolean,
    ): Boolean {
        if (skipCache) {
            val source = sourceManager.getOrStub(sourceId)
            // AM (A_DOWNLOAD_IS_A_FILE_THAT_OPENS) -->
            // The video file, not the directory. The directory outlives its
            // video - deleted from a file manager, or left behind by a delete
            // that did not finish - and the directory alone made the episode
            // "downloaded": every player then went to the disk, opened nothing,
            // and never asked the source, so an episode whose download had gone
            // could not be played at all. Existence is asked of the file itself,
            // since a listing can still name a file that is no longer there.
            val entry = provider.findEpisodeDir(episodeName, episodeScanlator, episodeUrl, animeTitle, source)
                ?: return false
            val video = provider.videoFileOf(entry) ?: return false
            return video.exists() && video.length() > 0L
            // <-- AM (A_DOWNLOAD_IS_A_FILE_THAT_OPENS)
        }

        renewCache()

        val location = registry.snapshot.locate(sourceId, episodeUrl) ?: return false
        // AM (TRASH): the files are still on the device, which is what is
        // recorded - but a tagged copy is deleted as far as the rest of the app
        // is concerned, so the answer is no.
        return !isTrashed(location)
    }

    // AM (A_A_WHAT_QUALITY_IS_ON_DISK_IS_PART_OF_THE_RECORD)
    /**
     * The rendition label the copy of [episodeUrl] was fetched at, or null when
     * there is no copy or nothing recorded a label for it.
     *
     * A trashed copy answers too: it is the quality the restore would bring
     * back, and the sheet that offers a replacement opens on those as well.
     */
    fun downloadedQuality(sourceId: Long, episodeUrl: String): String? {
        renewCache()
        return registry.snapshot.locate(sourceId, episodeUrl)?.quality?.takeIf { it.isNotEmpty() }
    }

    /**
     * The qualities [anime]'s downloads are recorded at, for the library's
     * quality filter.
     *
     * The same walk [getDownloadCount] makes, reading the label instead of
     * counting - an entry has one per downloaded episode, so what comes back is
     * the set of qualities it holds rather than a quality. Unlabelled copies
     * contribute nothing, so an entry whose downloads all predate the label and
     * have not been reindexed answers with an empty set, not with a wrong one.
     */
    fun downloadedQualities(anime: Anime): Set<String> {
        renewCache()
        return registry.snapshot.ofAnime(anime.source, anime.url)
            .asSequence()
            .distinctBy { it.episodeKey }
            // AM (TRASH): a tagged copy is not downloaded, so its quality is not
            // one of this entry's.
            .filterNot { isTrashed(it) }
            .mapNotNullTo(HashSet()) { it.quality.takeIf { quality -> quality.isNotEmpty() } }
    }

    /**
     * Every quality recorded across all downloads, for the filter's own menu.
     *
     * Read from the index rather than assembled from a fixed list of heights:
     * the menu should offer what is actually on the device, and a source can
     * label a rendition anything it likes.
     */
    fun recordedQualities(): Set<String> {
        renewCache()
        return registry.snapshot.all()
            .filterNot { isTrashed(it) }
            .mapNotNullTo(HashSet()) { it.quality.takeIf { quality -> quality.isNotEmpty() } }
    }

    /**
     * Returns the amount of downloaded episodes.
     */
    fun getTotalDownloadCount(): Int {
        renewCache()
        // AM (TRASH)
        return registry.snapshot.all().count { !isTrashed(it) }
    }

    /**
     * Returns the amount of downloaded episodes for an anime.
     *
     * @param anime the anime to check.
     */
    fun getDownloadCount(anime: Anime): Int {
        renewCache()
        // AM (DOWNLOAD_REGISTRY): this entry's own downloads - another entry
        // whose title names the same folder no longer counts toward it.
        return registry.snapshot.ofAnime(anime.source, anime.url)
            .distinctBy { it.episodeKey }
            // AM (TRASH)
            .count { !isTrashed(it) }
    }

    // AM (STORAGE_SCREEN) -->

    /**
     * Returns the total size of downloaded episodes.
     */
    fun getTotalDownloadSize(): Long {
        renewCache()

        val root = storageManager.getDownloadsDirectory() ?: return 0L
        // AM (DUMMY_PASSWORD): a source's folder can have hidden downloads in it as well.
        if (Decoy.isActive(context)) {
            return registry.snapshot.all().distinctBy { it.path }.groupBy { it.sourceDirName to it.folderName }
                .entries
                .sumOf { (dirs, locations) ->
                    val folder = root.findFile(dirs.first)?.findFile(dirs.second) ?: return@sumOf 0L
                    locations.sumOf { provider.findEpisodeEntry(folder, listOf(it.name))?.size() ?: 0L }
                }
        }
        // AM (ENCRYPTED_DOWNLOADS): the folders downloads are in, which are not only the
        // sources' own.
        val sourceDirNames = registry.snapshot.all().mapTo(HashSet()) { it.sourceDirName.lowercase() }
        return root.listFiles().orEmpty()
            .filter { dir -> dir.isDirectory && dir.name?.lowercase()?.let { it in sourceDirNames } == true }
            .sumOf { it.size() }
    }

    /**
     * Returns the total size of downloaded episodes for an anime.
     *
     * AM (DOWNLOAD_REGISTRY): the entry's folder as a whole, as before - unless
     * another entry shares it, in which case only this entry's own downloads.
     *
     * @param anime the anime to check.
     */
    fun getDownloadSize(anime: Anime): Long {
        renewCache()

        val snapshot = registry.snapshot
        val root = storageManager.getDownloadsDirectory() ?: return 0L
        return snapshot.ofAnime(anime.source, anime.url)
            .groupBy { it.sourceDirName to it.folderName }
            .entries
            .sumOf { (dirs, locations) ->
                val folder = root.findFile(dirs.first)?.findFile(dirs.second) ?: return@sumOf 0L
                if (!snapshot.isShared(anime.source, dirs.first, dirs.second, anime.url)) {
                    folder.size()
                } else {
                    locations.sumOf { provider.findEpisodeEntry(folder, listOf(it.name))?.size() ?: 0L }
                }
            }
    }
    // <-- AM (STORAGE_SCREEN)

    // AM (TRASH) -->

    /**
     * Whether a recorded download is tagged.
     *
     * The trash is applied here rather than left out of the record, because
     * tagging moves nothing: a record with the tagged copies taken out of it
     * would need them put back on every restore. Asked once per episode per
     * redraw, so it costs a map lookup, and nothing at all while the trash is
     * empty.
     */
    // AM (A_TRASHED_LOCAL_FILE_IS_NOT_DOWNLOADED) -->
    /**
     * Whether a local entry's episode counts as present on the device, for the
     * downloaded filters.
     *
     * A local entry IS its files: there is no download of one to record, so
     * [isEpisodeDownloaded] answers no for the one case that is certainly yes -
     * which is why every downloaded filter in the app led with `isLocal` and
     * returned true without asking anything further. The trash makes that
     * shortcut wrong. A trashed file is deleted as far as the rest of the app
     * is concerned, and yet it kept passing the downloaded filters and kept
     * failing the not-downloaded one.
     *
     * Deliberately separate from [isEpisodeDownloaded] rather than folded into
     * it: that one means "has a download in the download folders", which for a
     * local episode is no and must stay no. EpisodeLoader.isDownload,
     * ExternalIntents, the backup creator, the planned-download reconciler and
     * the migrator all ask it that way, and answering yes there would send a
     * local file off to be read out of a download directory it was never in,
     * or have it backed up and restored as a download to re-fetch.
     *
     * Both the file and the entry are asked. A trashed entry takes everything
     * under it (LocalSource.getEpisodeList returns nothing for one), and its
     * episode rows outlive the trashing until the next library refresh, so
     * asking only about the file would let those rows through. The entry is
     * read off the episode url rather than passed in, because LocalSource
     * composes episode urls as `<entry url>/<file name>` and that is the same
     * string the trash row for the entry holds.
     */
    fun isLocalEpisodeDownloaded(episodeUrl: String): Boolean {
        if (trashIndex.isEmpty()) return true
        if (trashIndex.isLocalTrashed(episodeUrl)) return false
        val entryUrl = episodeUrl.substringBeforeLast('/', "")
        return entryUrl.isEmpty() || !trashIndex.isLocalTrashed(entryUrl)
    }

    /**
     * [isLocalEpisodeDownloaded] for a local entry as a whole, for the filters
     * that weigh an entry rather than one episode.
     *
     * Entry-level only: an entry with some of its files trashed still has
     * files, so it is still downloaded, and the alternative - listing every
     * episode of every entry - is not something a library filter can afford.
     */
    fun isLocalAnimeDownloaded(animeUrl: String): Boolean {
        if (trashIndex.isEmpty()) return true
        return !trashIndex.isLocalTrashed(animeUrl)
    }
    // <-- AM (A_TRASHED_LOCAL_FILE_IS_NOT_DOWNLOADED)

    private fun isTrashed(location: Location): Boolean {
        if (trashIndex.isEmpty()) return false
        // AM (DOWNLOAD_REGISTRY): by identity, and by place only for the rows
        // that have none.
        return trashIndex.isDownloadKeyTrashed(location.sourceId, location.episodeKey) ||
            trashIndex.isDownloadTrashed(location.sourceDirName, location.folderName, location.name)
    }

    /**
     * Forgets the recorded download of the episode [episodeKey] of [sourceId] -
     * a keyed trash row's copy, purged, which is found by its identity.
     */
    suspend fun removeDownloadKey(sourceId: Long, episodeKey: Long) {
        val location = registry.snapshot.locateKey(sourceId, episodeKey) ?: return
        registry.apply(listOf(DownloadRegistry.RemoveAt(location.sourceDirName, location.folderName, location.name)))
    }

    /**
     * Forgets whatever is recorded at `<source>/<folder>/<name>`.
     *
     * For a copy that actually left the disk while it was in the trash - a
     * purge, or one a replacement download took the name of. Trashing itself
     * never calls this: nothing moved, and the readers already treat a tagged
     * copy as gone.
     */
    suspend fun removeDownloadHandle(path: String) {
        val (sourceDirName, folderName, name) = splitDownloadHandle(path) ?: return
        registry.apply(listOf(DownloadRegistry.RemoveAt(sourceDirName, folderName, name)))
    }

    /**
     * Records the copy at `<source>/<folder>/<name>` as the download of
     * [episodeId] - a restore that had to rename a superseded copy back, the
     * one case where something leaves the trash under a name it had no record
     * under.
     *
     * An entry or episode that no longer has a row cannot be recorded by its
     * identifiers, so that case falls back to a reconcile, which records what it
     * can match by name. It is rare enough that a walk is the right price.
     */
    suspend fun addDownloadHandle(path: String, sourceId: Long, animeId: Long, episodeId: Long?) {
        val (sourceDirName, folderName, name) = splitDownloadHandle(path) ?: return
        val episode = episodeId?.let { episodeRepository.getEpisodeById(it) }
        val anime = try {
            animeRepository.getAnimeById(animeId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        if (episode == null || anime == null) {
            invalidateCache()
            return
        }
        registry.apply(
            listOf(
                DownloadRegistry.Put(
                    sourceId = sourceId,
                    sourceDirName = sourceDirName,
                    folderName = folderName,
                    animeKey = key(anime.url),
                    episodeKey = key(episode.url),
                    name = name,
                    // AM (ENCRYPTED_DOWNLOADS)
                    isEncrypted = provider.isEncryptedAt(sourceDirName, folderName, name),
                ),
            ),
        )
    }

    /** `<source>/<folder>/<name>` split, or null for any other shape. */
    private fun splitDownloadHandle(path: String): Triple<String, String, String>? {
        val parts = path.split('/')
        if (parts.size != 3 || parts.any { it.isEmpty() }) return null
        return Triple(parts[0], parts[1], parts[2])
    }
    // <-- AM (TRASH)

    // AM (DOWNLOAD_REGISTRY) -->

    /**
     * Records a download that has just finished: [name] in [folderName] under
     * [sourceDirName], as the copy of [episode] of [anime].
     */
    suspend fun recordDownload(
        anime: Anime,
        episode: Episode,
        sourceDirName: String,
        folderName: String,
        name: String,
        // AM (A_A_WHAT_QUALITY_IS_ON_DISK_IS_PART_OF_THE_RECORD)
        /** The rendition label it was fetched at; empty where there was none. */
        quality: String = "",
        // AM (ENCRYPTED_DOWNLOADS)
        isEncrypted: Boolean,
    ) {
        registry.apply(
            listOf(
                DownloadRegistry.Put(
                    sourceId = anime.source,
                    sourceDirName = sourceDirName,
                    folderName = folderName,
                    animeKey = key(anime.url),
                    episodeKey = key(episode.url),
                    name = name,
                    // AM (A_A_WHAT_QUALITY_IS_ON_DISK_IS_PART_OF_THE_RECORD)
                    quality = quality,
                    isEncrypted = isEncrypted,
                ),
            ),
        )
    }

    /**
     * An episode of [anime] the source now addresses by [newUrl] instead of
     * [oldUrl]. Written to disk before returning, so it is never behind the
     * database row it has to keep matching - see [DownloadRegistry.Rekey].
     */
    suspend fun rekeyEpisode(anime: Anime, oldUrl: String, newUrl: String) {
        if (registry.snapshot.locate(anime.source, oldUrl) == null) return
        registry.apply(listOf(DownloadRegistry.Rekey(anime.source, key(anime.url), key(oldUrl), key(newUrl))))
        registry.flush()
    }

    /** Whether an entry other than [anime] has downloads in this folder. */
    fun isFolderShared(anime: Anime, sourceDirName: String, folderName: String): Boolean =
        registry.snapshot.isShared(anime.source, sourceDirName, folderName, anime.url)
    // <-- AM (DOWNLOAD_REGISTRY)

    /**
     * Removes an episode that has been deleted from this cache.
     *
     * @param episode the episode to remove.
     * @param anime the anime of the episode.
     */
    suspend fun removeEpisode(episode: Episode, anime: Anime) {
        removeEpisodes(listOf(episode), anime)
    }

    /**
     * Removes a list of episodes that have been deleted from this cache.
     *
     * @param episodes the list of episode to remove.
     * @param anime the anime of the episode.
     */
    suspend fun removeEpisodes(episodes: List<Episode>, anime: Anime) {
        val animeKey = key(anime.url)
        registry.apply(episodes.map { DownloadRegistry.Remove(anime.source, animeKey, key(it.url)) })
    }

    /**
     * Removes an anime that has been deleted from this cache.
     *
     * @param anime the anime to remove.
     */
    suspend fun removeAnime(anime: Anime) {
        registry.apply(listOf(DownloadRegistry.RemoveAnime(anime.source, key(anime.url))))
    }

    suspend fun removeSource(source: AnimeSource) {
        registry.apply(listOf(DownloadRegistry.RemoveSource(source.id)))
    }

    // AM (ENCRYPTED_DOWNLOADS) -->
    /** A folder that was found empty and is gone. */
    suspend fun removeFolder(sourceDirName: String, folderName: String) {
        registry.apply(listOf(DownloadRegistry.RemoveFolder(sourceDirName, folderName)))
    }

    /** [source]'s own folder has been renamed to [dirName]. */
    suspend fun renameSource(source: AnimeSource, dirName: String) {
        registry.apply(listOf(DownloadRegistry.RenameSource(source.id, dirName)))
    }
    // <-- AM (ENCRYPTED_DOWNLOADS)

    /**
     * Reconciles now, with the indexing banner up.
     *
     * AM (DOWNLOAD_REGISTRY): nothing recorded is discarded first. The record is
     * the only thing that knows which entry each folder belongs to; checking it
     * against the disk is what this asks for, not starting over without it.
     */
    fun invalidateCache() {
        synchronized(this) {
            renewalJob?.cancel()
            renewalJob = scope.launchIO {
                unadoptable.clear()
                if (loaded) reconcile(showProgress = true) else load(reconcile = true)
            }
        }
    }

    /** The downloads folder moved: read its record, and reconcile it straight away. */
    private fun reload() {
        synchronized(this) {
            loaded = false
            renewalJob?.cancel()
            renewalJob = scope.launchIO {
                unadoptable.clear()
                load(reconcile = true)
            }
        }
    }

    /**
     * Reads the record for the current downloads folder.
     *
     * A folder with no record yet is reconciled at once, banner up, since until
     * that finishes nothing in it reads as downloaded - the first launch after
     * the registry existed is the case that takes a while. A folder that has one
     * is trusted until the next scheduled reconcile, which is what makes startup
     * a single read.
     */
    private suspend fun load(reconcile: Boolean) {
        val found = registry.load()
        loaded = true
        // AM (ENCRYPTED_DOWNLOADS)
        encryptedDownloadFinder.start()
        if (found && !reconcile && registry.saysEncrypted) {
            lastRenew = System.currentTimeMillis()
            notifyObservers()
        } else {
            reconcile(showProgress = true)
        }
    }

    /** Starts a reconcile in the background when the last one is old enough. */
    private fun renewCache() {
        if (!loaded) return
        // Avoid renewing cache if in the process nor too often
        if (lastRenew + renewInterval >= System.currentTimeMillis()) return
        synchronized(this) {
            if (renewalJob?.isActive == true) return
            renewalJob = scope.launchIO { reconcile(showProgress = false) }
        }
    }

    // AM (DOWNLOAD_REGISTRY) -->

    /** One source folder as the reconcile found it. */
    private class WalkedSource(
        val name: String,
        /** Entry folder name to the download names in it; a null value is a folder that could not be listed. */
        val folders: Map<String, Set<String>?>?,
        // AM (ENCRYPTED_DOWNLOADS): the paths of those in it that are.
        val encrypted: Set<String>,
    )

    /**
     * Checks the record against the disk and records what it is missing.
     *
     * Two directions: recorded downloads that are no longer there are forgotten,
     * and folders with no record are matched to their entries by name - the way
     * every download was found before the registry - and recorded from then on.
     *
     * Only what the disk positively shows is acted on. Storage that is missing,
     * or a downloads folder that lists as empty while downloads are recorded in
     * it, says the storage is not readable right now - an unmounted card or a
     * revoked grant - and not that everything on it was deleted; so is a folder
     * that cannot be listed. Those change nothing.
     */
    private suspend fun reconcile(showProgress: Boolean) {
        if (showProgress) _isInitializing.value = true
        try {
            val root = storageManager.getDownloadsDirectory()
            if (root == null || !root.exists()) return

            // Try to wait until extensions and sources have loaded
            withTimeoutOrNull(30.seconds) { sourceManager.isInitialized.first { it } }

            val walked = walk(root) ?: return
            val snapshot = registry.snapshot
            if (walked.isEmpty() && !snapshot.isEmpty()) return

            val ops = ArrayList<DownloadRegistry.Op>()
            forgetMissing(snapshot, walked, ops)
            adoptUnrecorded(snapshot, walked, ops)
            // AM (A_A_WHAT_QUALITY_IS_ON_DISK_IS_PART_OF_THE_RECORD)
            labelQualities(root, snapshot, ops)
            // AM (ENCRYPTED_DOWNLOADS)
            noteWhichAreEncrypted(snapshot, walked, ops)
            registry.apply(ops, ensureFile = true)
            // AM (ENCRYPTED_DOWNLOADS): what this cannot tell by its name, or could, but
            // has no key to yet.
            noticeEncrypted(snapshot, walked)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) { "DownloadCache: failed to reconcile" }
        } finally {
            lastRenew = System.currentTimeMillis()
            if (showProgress) _isInitializing.value = false
            notifyObservers()
        }
    }

    // AM (ENCRYPTED_DOWNLOADS) -->
    /** Corrects what is recorded where the disk shows otherwise: by another build, or a file put there. */
    private fun noteWhichAreEncrypted(
        snapshot: DownloadRegistry.Snapshot,
        walked: Map<String, WalkedSource>,
        ops: MutableList<DownloadRegistry.Op>,
    ) {
        snapshot.all().forEach {
            val source = walked[it.sourceDirName.lowercase()] ?: return@forEach
            if (it.name !in source.folders?.get(it.folderName).orEmpty()) return@forEach
            val path = EncryptedDownloadFinder.pathOf(it.sourceDirName, it.folderName, it.name)
            val isEncrypted = path in source.encrypted
            if (isEncrypted == it.isEncrypted) return@forEach
            ops += DownloadRegistry.Put(
                sourceId = it.sourceId,
                sourceDirName = it.sourceDirName,
                folderName = it.folderName,
                animeKey = it.animeKey,
                episodeKey = it.episodeKey,
                name = it.name,
                quality = it.quality,
                isEncrypted = isEncrypted,
            )
        }
        if (!registry.saysEncrypted) ops += DownloadRegistry.SaysEncrypted
    }

    private fun noticeEncrypted(snapshot: DownloadRegistry.Snapshot, walked: Map<String, WalkedSource>) {
        val encrypted = walked.values.flatMapTo(HashSet()) { it.encrypted }
        if (encrypted.isEmpty()) return
        snapshot.all().forEach {
            encrypted -= EncryptedDownloadFinder.pathOf(it.sourceDirName, it.folderName, it.name)
        }
        encryptedDownloadFinder.notice(encrypted)
    }
    // <-- AM (ENCRYPTED_DOWNLOADS)

    /** The downloads folder's source folders and what is in them, or null when it cannot be listed. */
    private suspend fun walk(root: UniFile): Map<String, WalkedSource>? {
        val sourceDirs = root.listFiles() ?: return null
        return coroutineScope {
            sourceDirs
                .filter { it.isDirectory && !it.name.isNullOrBlank() }
                .map { dir ->
                    async {
                        val encrypted = HashSet<String>()
                        val folders = dir.listFiles()
                            ?.filter { it.isDirectory && !it.name.isNullOrBlank() }
                            ?.associate { folder ->
                                // AM (EPISODE_FILE_DOWNLOADS): a folder of videos,
                                // or a bare video file - spelled by the provider,
                                // so the lookups that act on a download find
                                // exactly what this counts as one.
                                folder.name!! to folder.listFiles()?.mapNotNullTo(HashSet()) { file ->
                                    provider.episodeIndexName(file)?.also { name ->
                                        // AM (ENCRYPTED_DOWNLOADS)
                                        if (VaultFiles.isEncrypted(file)) {
                                            encrypted +=
                                                EncryptedDownloadFinder.pathOf(dir.name!!, folder.name!!, name)
                                        }
                                    }
                                }
                            }
                        dir.name!!.lowercase() to WalkedSource(dir.name!!, folders, encrypted)
                    }
                }
                .awaitAll()
                .toMap()
        }
    }

    // AM (A_A_WHAT_QUALITY_IS_ON_DISK_IS_PART_OF_THE_RECORD) -->
    /**
     * Fills in the quality of every download that has no label recorded, by
     * reading the file.
     *
     * Reindexing is the right moment for this and the only one there is. A
     * download fetched since the label was kept carries the source's own, and
     * everything else - every copy from before it existed, and everything the
     * index adopts off the disk, which matches names and never opens a file -
     * has nothing.
     *
     * AM (A_A_A_QUALITY_IS_A_RUNG_NOT_A_PIXEL_COUNT): a row whose label is not a
     * rung is treated as unlabelled and probed again, so a reindex corrects what
     * an earlier one got wrong rather than leaving it forever. Without that test
     * the first labels ever written - pixel heights off cropped frames, "804p"
     * for a file everyone calls 1080p - would outlive every later fix, since
     * nothing else rewrites a row that already has something in it. A second
     * reindex still costs nothing once the labels are rungs: those are skipped.
     *
     * Covers [adoptUnrecorded]'s own ops as well as what is already recorded,
     * so a download adopted and a download labelled are the same pass rather
     * than two places that probe.
     *
     * A row whose file cannot be resolved is left alone and never written -
     * which is what keeps this from resurrecting a path [forgetMissing] has
     * just removed, since the file it would be probing is the file that is
     * gone.
     *
     * The cost is one container header read per unlabelled download, once.
     * MediaMetadataRetriever reads dimensions out of that header without
     * decoding a frame, and the pass runs inside the reconcile the user asked
     * for, which already shows its own progress.
     */
    private fun labelQualities(
        root: UniFile,
        snapshot: DownloadRegistry.Snapshot,
        ops: MutableList<DownloadRegistry.Op>,
    ) {
        val sourceDirs = HashMap<String, UniFile?>()
        val folderDirs = HashMap<String, UniFile?>()

        fun folderOf(sourceDirName: String, folderName: String): UniFile? =
            folderDirs.getOrPut("$sourceDirName/$folderName") {
                sourceDirs.getOrPut(sourceDirName) { root.findFile(sourceDirName) }
                    ?.findFile(folderName)
            }

        fun probe(sourceDirName: String, folderName: String, name: String): String? {
            val entry = folderOf(sourceDirName, folderName)?.findFile(name) ?: return null
            val video = provider.videoFileOf(entry) ?: return null
            return DownloadQualityProbe.label(context, video)
        }

        // The adopted ones first, in place: an adopted download is recorded by
        // this same run, so labelling it afterwards would mean a second Put for
        // a row that has not been written yet.
        for (index in ops.indices) {
            val put = ops[index] as? DownloadRegistry.Put ?: continue
            if (RenditionTimeline.isQualityLabel(put.quality)) continue
            val quality = probe(put.sourceDirName, put.folderName, put.name) ?: continue
            ops[index] = put.copy(quality = quality)
        }

        snapshot.all().forEach { location ->
            // AM (ENCRYPTED_DOWNLOADS): nothing to read a quality out of.
            if (location.isEncrypted) return@forEach
            if (RenditionTimeline.isQualityLabel(location.quality)) return@forEach
            val quality = probe(location.sourceDirName, location.folderName, location.name)
                ?: return@forEach
            ops += DownloadRegistry.Put(
                sourceId = location.sourceId,
                sourceDirName = location.sourceDirName,
                folderName = location.folderName,
                animeKey = location.animeKey,
                episodeKey = location.episodeKey,
                name = location.name,
                quality = quality,
                // AM (ENCRYPTED_DOWNLOADS)
                isEncrypted = false,
            )
        }
    }
    // <-- AM (A_A_WHAT_QUALITY_IS_ON_DISK_IS_PART_OF_THE_RECORD)

    /** Forgets recorded downloads the disk positively shows are gone. */
    private fun forgetMissing(
        snapshot: DownloadRegistry.Snapshot,
        walked: Map<String, WalkedSource>,
        ops: MutableList<DownloadRegistry.Op>,
    ) {
        snapshot.all().forEach { location ->
            val gone = when (val source = walked[location.sourceDirName.lowercase()]) {
                null -> true
                else -> {
                    val folders = source.folders ?: return@forEach
                    if (!folders.containsKey(location.folderName)) {
                        true
                    } else {
                        val names = folders[location.folderName] ?: return@forEach
                        location.name !in names
                    }
                }
            }
            if (gone) ops += DownloadRegistry.RemoveAt(location.sourceDirName, location.folderName, location.name)
        }
    }

    /**
     * Records the downloads on disk that the registry has no record of, by
     * matching them to their entries the way they used to be found: an entry
     * folder by its title, an episode by its names.
     *
     * Every entry of the source is a candidate, not only the library's, since
     * downloads can outlive an entry's place in it - and more than one entry can
     * claim a folder, each taking the episodes whose names are its own.
     */
    private suspend fun adoptUnrecorded(
        snapshot: DownloadRegistry.Snapshot,
        walked: Map<String, WalkedSource>,
        ops: MutableList<DownloadRegistry.Op>,
    ) {
        val recorded = snapshot.all().mapTo(HashSet()) {
            "${it.sourceDirName.lowercase()}/${it.folderName}/${it.name}"
        }

        // A source folder belongs to the source it is recorded for, and failing
        // that to the installed source whose name it carries.
        val sourceIds = HashMap<String, Long>()
        (sourceManager.getAll() + sourceManager.getStubSources()).forEach {
            sourceIds[provider.getSourceDirName(it).lowercase()] = it.id
        }
        snapshot.sourceDirNames.forEach { (id, name) -> sourceIds[name.lowercase()] = id }

        for ((lowerName, source) in walked) {
            val folders = source.folders ?: continue
            val sourceId = sourceIds[lowerName] ?: continue
            val unrecorded = folders.mapNotNull { (folder, names) ->
                names?.filterTo(HashSet()) { name ->
                    val path = "$lowerName/$folder/$name"
                    path !in recorded && path !in unadoptable
                }
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { folder to it }
            }
            if (unrecorded.isEmpty()) continue

            val candidatesByFolder = HashMap<String, MutableList<Anime>>()
            animeRepository.getAllBySourceId(sourceId).forEach { anime ->
                // AM (CUSTOM_INFORMATION): folders are named after the source's
                // own title, never a custom one.
                provider.adoptableAnimeDirNames(anime.ogTitle).forEach { folder ->
                    candidatesByFolder.getOrPut(folder) { ArrayList() } += anime
                }
            }

            for ((folder, names) in unrecorded) {
                for (anime in candidatesByFolder[folder].orEmpty()) {
                    if (names.isEmpty()) break
                    val animeKey = key(anime.url)
                    for (episode in episodeRepository.getEpisodeByAnimeId(anime.id)) {
                        val name = provider.getValidEpisodeDirNames(episode.name, episode.scanlator, episode.url)
                            .firstOrNull { it in names }
                            ?: continue
                        names -= name
                        ops += DownloadRegistry.Put(
                            sourceId = sourceId,
                            sourceDirName = source.name,
                            folderName = folder,
                            animeKey = animeKey,
                            episodeKey = key(episode.url),
                            name = name,
                            // AM (ENCRYPTED_DOWNLOADS)
                            isEncrypted =
                            EncryptedDownloadFinder.pathOf(source.name, folder, name) in source.encrypted,
                        )
                    }
                }
                names.forEach { unadoptable += "$lowerName/$folder/$it" }
            }
        }
    }
    // <-- AM (DOWNLOAD_REGISTRY)

    /** Tells the screens showing download state to redraw. */
    private fun notifyObservers() {
        scope.launchNonCancellable {
            _changes.send(Unit)
        }
    }
}
