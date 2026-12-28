package eu.kanade.tachiyomi.data.download

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import animiru.domain.download.model.PlannedDownloadOrigin
import animiru.domain.download.repository.PlannedDownloadRepository
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.data.download.model.LocalSourceTarget
// AM (TRASH)
import eu.kanade.tachiyomi.data.trash.TrashManager
import eu.kanade.tachiyomi.data.vault.Vault
import eu.kanade.tachiyomi.data.vault.VaultFiles
import eu.kanade.tachiyomi.util.storage.size
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.runBlocking
import logcat.LogPriority
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.storage.nameWithoutExtension
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.anime.interactor.GetAnime
import tachiyomi.domain.anime.model.Anime
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.episode.interactor.GetEpisode
// AM (TRASH)
import tachiyomi.domain.episode.interactor.GetEpisodesByAnimeId
import tachiyomi.domain.episode.model.Episode
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.animiru.AMMR
import tachiyomi.i18n.aniyomi.AYMR
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.io.Format
import tachiyomi.source.local.io.LocalSourceFileSystem
import tachiyomi.source.local.isLocal

/**
 * This class is used to manage episode downloads in the application. It must be instantiated once
 * and retrieved through dependency injection. You can use this class to queue new episodes or query
 * downloaded episodes.
 */
@Inject
@SingleIn(AppScope::class)
class DownloadManager(
    private val context: Context,
    // AM (EXTRA_LOCAL_FOLDERS) -->
    // Injected rather than constructed where it is used: LocalSourceFileSystem
    // now resolves urls across the configured directory and any granted folders,
    // so it needs its own dependencies and building one by hand would quietly
    // produce a copy that only knew about the configured one.
    private val localSourceFileSystem: LocalSourceFileSystem,
    // <-- AM (EXTRA_LOCAL_FOLDERS)
    private val provider: DownloadProvider,
    private val cache: DownloadCache,
    private val getCategories: GetCategories,
    private val getAnime: GetAnime,
    private val getEpisode: GetEpisode,
    // AM (TRASH)
    private val getEpisodesByAnimeId: GetEpisodesByAnimeId,
    private val sourceManager: SourceManager,
    private val downloadPreferences: DownloadPreferences,
    private val downloader: Downloader,
    private val pendingDeleter: DownloadPendingDeleter,
    // AM (PLANNED_DOWNLOADS) -->
    private val plannedDownloadRepository: PlannedDownloadRepository,
    // <-- AM (PLANNED_DOWNLOADS)
    // AM (TRASH)
    private val trashManager: TrashManager,
    // AM (ENCRYPTED_DOWNLOADS) -->
    private val vault: Vault,
    private val vaultFiles: VaultFiles,
    private val encryptedDownloadFinder: EncryptedDownloadFinder,
    private val registry: DownloadRegistry,
    // <-- AM (ENCRYPTED_DOWNLOADS)
    // AM (ENCRYPT_ONE)
    /** What is to be encrypted or decrypted, by the episode or by the entry. */
    val encryption: EncryptionChoices,
    private val localFiles: LocalFileEncrypter,
) {

    val isRunning: Boolean
        get() = downloader.isRunning

    val queueState
        get() = downloader.queueState

    // For use by DownloadService only
    fun downloaderStart() = downloader.start()
    fun downloaderStop(reason: String? = null) = downloader.stop(reason)

    val isDownloaderRunning
        get() = DownloadJob.isRunningFlow(context)

    /**
     * Tells the downloader to begin downloads.
     */
    fun startDownloads() {
        // AM (RETRY_WHILE_RUNNING): a running downloader still has its errored
        // downloads to requeue - see Downloader.start. Returning here was the
        // other half of a retry that did nothing while anything else ran.
        if (downloader.isRunning) {
            downloader.start()
            return
        }

        if (DownloadJob.isRunning(context)) {
            downloader.start()
        } else {
            DownloadJob.start(context)
        }
    }

    /**
     * Tells the downloader to pause downloads.
     */
    fun pauseDownloads() {
        downloader.stop()
    }

    /**
     * Empties the download queue.
     *
     * AM (PLANNED_DOWNLOADS): a plain cancel - nothing is held. Parking the queue
     * is [holdQueue], a separate action.
     */
    fun clearQueue() {
        downloader.clearQueue()
        downloader.stop()
    }

    // AM (PLANNED_DOWNLOADS) -->
    /**
     * Moves the whole queue to the hold list and stops: the work stops, the intent
     * to download stays. Captured before the queue is cleared.
     */
    fun holdQueue() {
        hold(downloader.queueState.value)
        clearQueue()
    }
    // <-- AM (PLANNED_DOWNLOADS)

    /**
     * Returns the download from queue if the episode is queued for download
     * else it will return null which means that the episode is not queued for download
     *
     * @param episodeId the episode to check.
     */
    fun getQueuedDownloadOrNull(episodeId: Long): Download? {
        return queueState.value.find { it.episode.id == episodeId }
    }

    // AM (WATCHED_GOES_NEXT) -->
    /**
     * Moves the queued download of [episodeId] to the front of its source's
     * line without disturbing what is running: directly behind the source's
     * download in progress, or ahead of its other queued ones when none is.
     * Taking the running one's place would cancel it, and a cancelled download
     * starts again from nothing.
     */
    fun putNextInLine(episodeId: Long) {
        val queue = queueState.value
        val download = queue.firstOrNull { it.episode.id == episodeId && it.localSourceTarget == null } ?: return
        if (download.status != Download.State.QUEUE) return
        val rest = queue - download
        val running = rest.firstOrNull { it.source == download.source && it.status == Download.State.DOWNLOADING }
        val index = if (running != null) {
            rest.indexOf(running) + 1
        } else {
            rest.indexOfFirst { it.source == download.source && it.status == Download.State.QUEUE }
                .takeIf { it >= 0 }
                ?: return
        }
        val reordered = rest.toMutableList().apply { add(index, download) }
        if (reordered != queue) reorderQueue(reordered)
    }
    // <-- AM (WATCHED_GOES_NEXT)

    // AM (QUEUE_ROW_ACTIONS) -->
    /**
     * Retries one errored download where it stands in the queue.
     *
     * A running downloader takes it up as it is requeued - see
     * Downloader.retry. A stopped one is started, which requeues everything
     * pending, as starting always has.
     */
    fun retryDownload(episodeId: Long) {
        val download = getQueuedDownloadOrNull(episodeId) ?: return
        if (!downloader.retry(listOf(download)) || !downloader.isRunning) startDownloads()
    }
    // <-- AM (QUEUE_ROW_ACTIONS)

    fun startDownloadNow(episodeId: Long) {
        val existingDownload = getQueuedDownloadOrNull(episodeId)
        // If not in queue try to start a new download
        val toAdd = existingDownload ?: runBlocking { downloadFromEpisodeId(episodeId) } ?: return
        queueState.value.toMutableList().apply {
            existingDownload?.let { remove(it) }
            add(0, toAdd)
            reorderQueue(this)
        }
        startDownloads()
    }

    private suspend fun downloadFromEpisodeId(episodeId: Long): Download? {
        val episode = getEpisode.await(episodeId) ?: return null
        val anime = getAnime.await(episode.animeId) ?: return null
        val source = sourceManager.get(anime.source) as? AnimeHttpSource ?: return null

        return Download(source, anime, episode)
    }

    /**
     * Reorders the download queue.
     *
     * @param downloads value to set the download queue to
     */
    fun reorderQueue(downloads: List<Download>) {
        downloader.updateQueue(downloads)
    }

    /**
     * Tells the downloader to enqueue the given list of episodes.
     *
     * @param anime the anime of the episodes.
     * @param episodes the list of episodes to enqueue.
     * @param autoStart whether to start the downloader after enqueing the episodes.
     * @param alt whether to use the alternative downloader.
     * @param video the video to download, if available.
     */
    fun downloadEpisodes(
        anime: Anime,
        episodes: List<Episode>,
        autoStart: Boolean = true,
        // AY -->
        alt: Boolean = false,
        video: Video? = null,
        // <-- AY
        // AM (LOCAL_SOURCE_DOWNLOAD) -->
        /** Set to save into the local source - see [LocalSourceTarget]. */
        localSourceTarget: LocalSourceTarget? = null,
        // <-- AM (LOCAL_SOURCE_DOWNLOAD)
        // AM (REDOWNLOAD)
        /** Set when this replaces a copy already here - see [Download.replaceExisting]. */
        replaceExisting: Boolean = false,
    ) {
        // AY -->
        val filteredEpisodes = getEpisodesToDownload(episodes)
        // AM (REDOWNLOAD)
        downloader.queueEpisodes(anime, filteredEpisodes, autoStart, alt, video, localSourceTarget, replaceExisting)
        // <-- AY
    }

    // AM (LOCAL_SOURCE_DOWNLOAD) -->
    /**
     * Enqueues [episodes] to be saved into the local source rather than owned by
     * the library entry they came from.
     *
     * The files land under `<extension>/<site>/`, so everything saved through
     * one extension collects in one local entry with a season per site - see
     * [LocalSourceTarget]. Nothing happens for a source with no
     * http identity (the local source itself, most obviously), which has
     * nothing to save from and nowhere to name.
     */
    fun downloadEpisodesToLocalSource(anime: Anime, episodes: List<Episode>, entryName: String? = null) {
        val source = sourceManager.get(anime.source) as? AnimeHttpSource ?: return
        downloadEpisodes(
            anime = anime,
            episodes = episodes,
            localSourceTarget = LocalSourceTarget(
                // AM (EXTERNAL_APP_LABEL): the app it was opened from, where
                // that is known, and the extension's own name otherwise.
                entryName = entryName?.let { LocalSourceTarget.entryNameFor(it) }
                    ?: LocalSourceTarget.entryNameFor(source),
                // AM (EXTERNAL_APP_LABEL): a source with no baseUrl of its own -
                // an externally opened stream - is named by the url of the entry
                // itself, which IS the address the video came from.
                seasonName = LocalSourceTarget.seasonNameFor(
                    source.baseUrl.ifBlank { anime.url },
                ),
            ),
        )
    }
    // <-- AM (LOCAL_SOURCE_DOWNLOAD)

    /**
     * Tells the downloader to enqueue the given list of downloads at the start of the queue.
     *
     * @param downloads the list of downloads to enqueue.
     */
    fun addDownloadsToStartOfQueue(downloads: List<Download>) {
        if (downloads.isEmpty()) return
        queueState.value.toMutableList().apply {
            addAll(0, downloads)
            reorderQueue(this)
        }
        if (!DownloadJob.isRunning(context)) startDownloads()
    }

    /**
     * Builds the video of a downloaded episode.
     *
     * @param source the source of the episode.
     * @param anime the anime of the episode.
     * @param episode the downloaded episode.
     * @return the video from the episode.
     */
    fun buildVideo(source: AnimeSource, anime: Anime, episode: Episode): Video {
        // AM (CUSTOM_INFORMATION) -->
        val episodeDir = provider.findEpisodeDir(episode.name, episode.scanlator, episode.url, anime.ogTitle, source)
        // <-- AM (CUSTOM_INFORMATION)
        // AY -->
        // AM (A_A_WHAT_QUALITY_IS_ON_DISK_IS_PART_OF_THE_RECORD): the pick that
        // used to be written out here, now DownloadProvider.videoFileOf, because
        // the download index reads these files too and the two must agree about
        // which file is the download.
        val file = episodeDir?.let { provider.videoFileOf(it) }
        // <-- AY

        if (file == null) {
            throw Exception(context.stringResource(AYMR.strings.video_list_empty_error))
        }

        // AM (ENCRYPTED_DOWNLOADS): the address it can be read at in the clear, which
        // for any other download is its own.
        val address = if (VaultFiles.isEncrypted(file)) {
            vaultFiles.addressOf(file, VaultFiles.Part.Video)
        } else {
            file.uri
        }

        // AY -->
        return Video(
            videoUrl = address.toString(),
            videoTitle = "download: $address",
            initialized = true,
        ).apply { status = Video.State.READY }
        // <-- AY
    }

    // AM (DOWNLOADED_CLIP_PLAYS_FROM_DISK) -->
    /**
     * The audio file of [episode]'s download where it was stored as two
     * streams (see Downloader's SEPARATE_AUDIO_DOWNLOAD), or null for a single
     * file. [buildVideo]'s sibling: one lookup for every player of a download,
     * so the session player and the feed cannot find different files.
     */
    fun buildSeparateAudio(source: AnimeSource, anime: Anime, episode: Episode): String? {
        // AM (CUSTOM_INFORMATION)
        val episodeDir = provider.findEpisodeDir(episode.name, episode.scanlator, episode.url, anime.ogTitle, source)
            ?: return null
        // AM (ENCRYPTED_DOWNLOADS): both streams are in the one file.
        val video = provider.videoFileOf(episodeDir) ?: return null
        if (VaultFiles.isEncrypted(video)) {
            return vaultFiles.takeIf { it.hasSeparateAudio(video) }
                ?.addressOf(video, VaultFiles.Part.Audio)
                ?.toString()
        }
        val name = video.name ?: return null
        if (!name.endsWith(Downloader.VIDEO_SUFFIX)) return null
        val audioName = name.removeSuffix(Downloader.VIDEO_SUFFIX) + Downloader.AUDIO_SUFFIX
        return episodeDir.findFile(audioName)?.takeIf { it.length() > 0L }?.uri?.toString()
    }
    // <-- AM (DOWNLOADED_CLIP_PLAYS_FROM_DISK)

    // AM (ENCRYPTED_DOWNLOADS) -->
    /**
     * Whether [episode]'s download can be opened, asking for the password if that is
     * all it needs and [mayAsk]. True for a download that is not encrypted.
     */
    suspend fun awaitReadable(source: AnimeSource, anime: Anime, episode: Episode, mayAsk: Boolean = true): Boolean {
        val file = provider
            // AM (CUSTOM_INFORMATION)
            .findEpisodeDir(episode.name, episode.scanlator, episode.url, anime.ogTitle, source)
            ?.let(provider::videoFileOf)
            ?.takeIf(VaultFiles::isEncrypted)
            ?: return true
        return awaitReadable(file.uri, episode.name, isDownload = true, mayAsk)
    }

    private suspend fun awaitReadable(file: Uri, name: String, isDownload: Boolean, mayAsk: Boolean): Boolean {
        if (vaultFiles.awaitReadable(file, name, isDownload, mayAsk)) return true
        if (mayAsk && vaultFiles.needsMoreThanPassword(file)) {
            withUIContext { context.toast(AMMR.strings.am_vault_not_a_password) }
        }
        return false
    }

    /** The address a file of the local source plays at, or null if it is encrypted and stays so. */
    suspend fun awaitLocalAddress(file: UniFile, mayAsk: Boolean): Uri? = when {
        !VaultFiles.isEncrypted(file) -> file.uri
        awaitReadable(file.uri, file.nameWithoutExtension.orEmpty(), isDownload = false, mayAsk) ->
            vaultFiles.addressOf(file, VaultFiles.Part.Whole)
        else -> null
    }

    // AM (OPEN_ENCRYPTED_FILE)
    /**
     * Whether [file], which came from outside of Vidi, can be opened, having asked for its
     * password if it takes one.
     */
    suspend fun awaitReadable(file: Uri, name: String): Boolean =
        awaitReadable(file, name, isDownload = false, mayAsk = true)

    // AM (OPEN_ENCRYPTED_FILE)
    /**
     * Waits until there is someone to ask for the password of [file], unless it can be opened
     * as it is: another app can hand it over with Vidi locked, or not yet on screen.
     */
    suspend fun awaitSomeoneFor(file: Uri) {
        if (!vaultFiles.awaitReadable(file, name = "", isDownload = false, mayAsk = false)) vault.awaitSomeone()
    }

    /** [anime] is what the user is looking at, so what is known of its downloads is wanted first. */
    fun showing(anime: Anime) = encryptedDownloadFinder.showing(anime.source, anime.url)

    /** See [EncryptedDownloadFinder.awaitLockedCopy]. */
    suspend fun awaitLockedCopy(source: AnimeSource, anime: Anime, episode: Episode): Boolean =
        encryptedDownloadFinder.awaitLockedCopy(source, anime, episode)

    /** Emits at once, and when what is recorded of the downloads changes. */
    val recordChanges: Flow<Unit> get() = registry.changes.onStart { emit(Unit) }

    /** Whether the download of an episode is encrypted, as recorded. */
    fun isEncrypted(sourceId: Long, episodeUrl: String): Boolean =
        if (sourceId == LocalSource.ID) {
            // AM (ENCRYPT_ONE)
            LocalFileEncrypter.isEncrypted(localFiles.currentUrlOf(episodeUrl))
        } else {
            registry.snapshot.locate(sourceId, episodeUrl)?.isEncrypted == true
        }

    /** Whether [video] is an encrypted file of this phone, which no other app can open. */
    fun isEncrypted(video: Video): Boolean =
        vaultFiles.fileAt(currentAddressOf(video.videoUrl.toUri())) != null

    // AM (ENCRYPT_ONE) -->
    /** Where to open what was at [address], which can have been encrypted since. */
    fun currentAddressOf(address: Uri): Uri = vaultFiles.currentAddressOf(address)

    /** What the local episode is at that was at [url]. */
    fun currentLocalUrlOf(url: String): String = localFiles.currentUrlOf(url)
    // <-- AM (ENCRYPT_ONE)

    /** Emits when the vault opens or closes. */
    val isVaultOpen: StateFlow<Boolean> get() = vault.isOpen

    /** Sets aside the keys to those of [episodes] - source and url - that are encrypted, to play behind the lock. */
    suspend fun keepForPlayback(episodes: List<Pair<Long, String>>) {
        // Nothing is opened without one, and the folders need not be listed.
        if (!vault.hasPassword) return
        val local = episodes.filter { (sourceId, _) -> sourceId == LocalSource.ID }
            .mapNotNull { (sourceId, url) -> url.takeIf { isEncrypted(sourceId, it) }?.let(::findLocalFile) }
        (provider.findEncryptedDownloads(episodes) + local).forEach { file ->
            currentCoroutineContext().ensureActive()
            vaultFiles.keepForPlayback(file)
        }
    }

    fun forgetPlayback() = vault.forgetPlayback()
    // <-- AM (ENCRYPTED_DOWNLOADS)

    /**
     * Returns true if the episode is downloaded.
     *
     * @param episodeName the name of the episode to query.
     * @param episodeScanlator scanlator of the episode to query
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
        skipCache: Boolean = false,
    ): Boolean {
        return cache.isEpisodeDownloaded(episodeName, episodeScanlator, episodeUrl, animeTitle, sourceId, skipCache)
    }

    // AM (A_A_WHAT_QUALITY_IS_ON_DISK_IS_PART_OF_THE_RECORD) -->
    /** See [DownloadCache.downloadedQuality]. */
    fun downloadedQuality(sourceId: Long, episodeUrl: String): String? =
        cache.downloadedQuality(sourceId, episodeUrl)

    /** See [DownloadCache.downloadedQualities]. */
    fun getDownloadedQualities(anime: Anime): Set<String> = cache.downloadedQualities(anime)

    /** See [DownloadCache.recordedQualities]. */
    fun getRecordedQualities(): Set<String> = cache.recordedQualities()
    // <-- AM (A_A_WHAT_QUALITY_IS_ON_DISK_IS_PART_OF_THE_RECORD)

    // AM (A_TRASHED_LOCAL_FILE_IS_NOT_DOWNLOADED) -->
    /** See [DownloadCache.isLocalEpisodeDownloaded]. */
    fun isLocalEpisodeDownloaded(episodeUrl: String): Boolean = cache.isLocalEpisodeDownloaded(episodeUrl)

    /** See [DownloadCache.isLocalAnimeDownloaded]. */
    fun isLocalAnimeDownloaded(animeUrl: String): Boolean = cache.isLocalAnimeDownloaded(animeUrl)
    // <-- AM (A_TRASHED_LOCAL_FILE_IS_NOT_DOWNLOADED)

    /**
     * Returns the amount of downloaded episodes.
     */
    fun getDownloadCount(): Int {
        return cache.getTotalDownloadCount()
    }

    /**
     * Returns the amount of downloaded/local episodes for an anime.
     *
     * @param anime the anime to check.
     */
    // AM (LOCAL_ENTRIES_HAVE_NO_DOWNLOADS) -->
    /**
     * Whether removing [anime] from the library leaves content worth offering
     * to delete.
     *
     * The exclusion of local entries that used to be here is gone. It was there
     * because accepting the offer deleted the entry's own content with no way
     * back, which made the offer a trap - for a local entry the files ARE the
     * entry, not downloads of it. With the trash in front of the deletion that
     * is no longer unrecoverable, so a local entry answers the same question
     * every other entry answers: is there content here to delete.
     *
     * AM (TRASH): what happens to it afterwards is the trash scope's business,
     * not this method's - a deletion the scope does not catch still deletes.
     */
    fun hasDeletableDownloads(anime: Anime): Boolean {
        return getDownloadCount(anime) > 0
    }
    // <-- AM (LOCAL_ENTRIES_HAVE_NO_DOWNLOADS)

    // AM (TRASH)
    /** Whether [episode]'s copy is in the trash - see [TrashManager.isEpisodeTrashed]. */
    fun isEpisodeTrashed(episode: Episode, anime: Anime, source: AnimeSource): Boolean =
        trashManager.isEpisodeTrashed(episode, anime, source)

    fun getDownloadCount(anime: Anime): Int {
        return if (anime.isLocal()) {
            // AM (STORAGE_SCREEN) -->
            // AM (TRASH): a trashed local entry has no content to offer, and a
            // trashed file of a live one is not part of its count. The files
            // are still on disk - that is what the trash IS - so this is the
            // only thing that can tell the difference.
            if (trashManager.isLocalContentTrashed(anime.url)) return 0
            localSourceFileSystem.getFilesInAnimeDirectory(anime.url)
                .count {
                    Format.isSupported(it) &&
                        !trashManager.isLocalContentTrashed("${anime.url}/${it.name}")
                }
            // <-- AM (STORAGE_SCREEN)
        } else {
            cache.getDownloadCount(anime)
        }
    }

    // AM (STORAGE_SCREEN) -->

    /**
     * Returns the size of downloaded episodes.
     */
    fun getDownloadSize(): Long {
        return cache.getTotalDownloadSize()
    }

    /**
     * Returns the size of downloaded episodes for an anime.
     *
     * @param anime the anime to check.
     */
    fun getDownloadSize(anime: Anime): Long {
        // AM (TRASH) -->
        // The local branch the storage screen used to keep for itself. One
        // answer to "how much space is this entry using", so the trash is
        // subtracted in one place rather than in each screen that asks.
        if (!anime.isLocal()) return cache.getDownloadSize(anime)
        if (trashManager.isLocalContentTrashed(anime.url)) return 0L
        val directory = localSourceFileSystem.getAnimeDirectory(anime.url) ?: return 0L
        val trashed = localSourceFileSystem.getFilesInAnimeDirectory(anime.url)
            .filter { trashManager.isLocalContentTrashed("${anime.url}/${it.name}") }
            .sumOf { it.size() }
        return (directory.size() - trashed).coerceAtLeast(0L)
        // <-- AM (TRASH)
    }
    // <-- AM (STORAGE_SCREEN)

    // AM (PLANNED_DOWNLOADS) -->
    /**
     * Takes [downloads] out of the queue - a plain cancel, nothing is kept.
     *
     * This used to hold them as well, which made every cancel in the app (the
     * queue's, an episode row's indicator, the player's, a feed card's) quietly
     * add to the hold list. Holding is [holdQueuedDownloads], asked for by name.
     */
    fun cancelQueuedDownloads(downloads: List<Download>) {
        removeFromDownloadQueue(downloads.map { it.episode })
    }

    /**
     * Takes [downloads] out of the queue and holds them: the rest of the queue
     * carries on, and the intent to download these stays on the hold list until
     * they are queued again or removed from it.
     *
     * Not [removeFromDownloadQueue] itself, which [deleteEpisodes] also calls -
     * deleting downloaded files must not create intent to download them again.
     */
    fun holdQueuedDownloads(downloads: List<Download>) {
        if (downloads.isEmpty()) return
        hold(downloads)
        removeFromDownloadQueue(downloads.map { it.episode })
    }

    private fun hold(downloads: List<Download>) {
        if (downloads.isEmpty()) return
        val held = downloads.map { it.anime.id to it.episode.id }
        launchIO {
            plannedDownloadRepository.addAll(held, PlannedDownloadOrigin.Held)
        }
    }
    // <-- AM (PLANNED_DOWNLOADS)

    /**
     * Deletes the directories of a list of downloaded episodes.
     *
     * @param episodes the list of episodes to delete.
     * @param anime the anime of the episodes.
     * @param source the source of the episodes.
     */
    fun deleteEpisodes(episodes: List<Episode>, anime: Anime, source: AnimeSource) {
        launchIO {
            val filteredEpisodes = getEpisodesToDelete(episodes, anime)
            if (filteredEpisodes.isEmpty()) {
                return@launchIO
            }

            removeFromDownloadQueue(filteredEpisodes)

            // AM (TRASH) -->
            // A local entry's episodes are files in its own directory, not
            // downloads of it, so they are deleted where they live. This branch
            // is new: it used to be unreachable, because a local entry was
            // never offered for deletion in the first place.
            if (anime.isLocal()) {
                if (trashManager.catches(anime)) {
                    trashManager.trashLocalFiles(filteredEpisodes, anime)
                } else {
                    filteredEpisodes.forEach { findLocalFile(it.url)?.delete() }
                }
                return@launchIO
            }

            // Tagged rather than deleted, and the cache is left alone: the
            // files have not moved, and what makes content gone as far as the
            // app is concerned is the tag, which the cache's readers subtract
            // themselves. Taking the directories out of the index here instead
            // would mean putting them back on every restore, which is a walk
            // of the whole downloads tree for a database write.
            if (trashManager.catches(anime)) {
                trashManager.trashDownloads(filteredEpisodes, anime, source)
                return@launchIO
            }
            // <-- AM (TRASH)

            // AM (ENCRYPTED_DOWNLOADS): found before the record of them goes.
            val folders = provider.recordedFoldersOf(anime, source)

            val (animeDir, episodeDirs) = provider.findEpisodeDirs(filteredEpisodes, anime, source)
            episodeDirs.forEach { it.delete() }
            cache.removeEpisodes(filteredEpisodes, anime)

            // AM (ENCRYPTED_DOWNLOADS) -->
            // Whichever of its folders this emptied, and nothing more: one being empty
            // says nothing about the entry's others.
            folders.forEach { folder ->
                if (provider.deleteIfEmpty(folder.dir)) {
                    cache.removeFolder(folder.sourceDirName, folder.name)
                    provider.deleteIfEmpty(folder.sourceDir)
                }
            }
            // One that nothing was recorded in.
            if (animeDir != null && folders.none { it.dir.uri == animeDir.uri } && provider.deleteIfEmpty(animeDir)) {
                provider.findSourceDir(source)?.let(provider::deleteIfEmpty)
            }
            // <-- AM (ENCRYPTED_DOWNLOADS)
        }
    }

    /**
     * Deletes the directory of a downloaded anime.
     *
     * @param anime the anime to delete.
     * @param source the source of the anime.
     * @param removeQueued whether to also remove queued downloads.
     */
    fun deleteAnime(anime: Anime, source: AnimeSource, removeQueued: Boolean = true) {
        launchIO {
            if (removeQueued) {
                downloader.removeFromQueue(anime)
            }

            // AM (TRASH) -->
            // For a local entry the directory IS the entry, so this is where
            // "delete a local entry" happens - the storage screen used to reach
            // past this class to do it itself.
            if (anime.isLocal()) {
                if (trashManager.catches(anime)) {
                    trashManager.trashLocalEntry(anime)
                } else {
                    localSourceFileSystem.getAnimeDirectory(anime.url)?.delete()
                }
                return@launchIO
            }

            if (trashManager.catches(anime)) {
                // A row per episode rather than one for the entry's directory.
                // The entry's own screen has to be able to restore or purge ONE
                // episode, and a single row covering everything under it would
                // make both of those act on all of it. trashDownloads resolves
                // each episode's directory, so episodes that were never
                // downloaded cost nothing here.
                // The cache is left alone here for the same reason it is in
                // [deleteEpisodes]: nothing moved, and the tag is what hides it.
                trashManager.trashDownloads(getEpisodesByAnimeId.await(anime.id), anime, source)
                return@launchIO
            }
            // <-- AM (TRASH)

            // AM (ENCRYPTED_DOWNLOADS) -->
            // Every folder it has: see recordedFoldersOf.
            provider.recordedFoldersOf(anime, source).forEach { folder ->
                if (cache.isFolderShared(anime, folder.sourceDirName, folder.name)) {
                    folder.downloads.forEach { provider.findEpisodeEntry(folder.dir, listOf(it.name))?.delete() }
                } else {
                    folder.dir.delete()
                }
                provider.deleteIfEmpty(folder.sourceDir)
            }
            // <-- AM (ENCRYPTED_DOWNLOADS)

            // AM (DOWNLOAD_REGISTRY): the entry's recorded folder - and when
            // another entry's downloads share it, only this entry's own
            // downloads in it, since the folder is not this entry's alone.
            val (sourceDirName, animeDirName) = provider.folderNamesOf(anime, source)
            if (cache.isFolderShared(anime, sourceDirName, animeDirName)) {
                provider.findEpisodeDirs(getEpisodesByAnimeId.await(anime.id), anime, source)
                    .second
                    .forEach { it.delete() }
            } else {
                provider.findAnimeDir(anime, source)?.delete()
            }
            cache.removeAnime(anime)

            // Delete source directory if empty
            val sourceDir = provider.findSourceDir(source)
            if (sourceDir?.listFiles()?.isEmpty() == true) {
                sourceDir.delete()
                cache.removeSource(source)
            }
        }
    }

    // AM (TRASH) -->
    /**
     * The file a local episode's url addresses.
     *
     * Split at the last separator, the way the app already resolves one (see
     * DownloadProvider.getEpisodeFileSize): what precedes it addresses the
     * entry directory in whichever local root owns it - a nested entry inside
     * an app folder included - and the rest is the file's name in it.
     */
    private fun findLocalFile(url: String): UniFile? {
        if (url.substringBeforeLast('/', "").isEmpty()) return null
        // AM (ENCRYPT_ONE)
        return localFiles.fileOf(url)
    }
    // <-- AM (TRASH)

    private fun removeFromDownloadQueue(episodes: List<Episode>) {
        val wasRunning = downloader.isRunning
        if (wasRunning) {
            downloader.pause()
        }

        downloader.removeFromQueue(episodes)

        if (wasRunning) {
            if (queueState.value.isEmpty()) {
                downloader.stop()
            } else if (queueState.value.isNotEmpty()) {
                downloader.start()
            }
        }
    }

    /**
     * Adds a list of episodes to be deleted later.
     *
     * @param episodes the list of episodes to delete.
     * @param anime the anime of the episodes.
     */
    suspend fun enqueueEpisodesToDelete(episodes: List<Episode>, anime: Anime) {
        pendingDeleter.addEpisodes(getEpisodesToDelete(episodes, anime), anime)
    }

    /**
     * Triggers the execution of the deletion of pending episodes.
     */
    fun deletePendingEpisodes() {
        val pendingEpisodes = pendingDeleter.getPendingEpisodes()
        for ((anime, episodes) in pendingEpisodes) {
            val source = sourceManager.get(anime.source) ?: continue
            deleteEpisodes(episodes, anime, source)
        }
    }

    /**
     * Renames source download folder
     *
     * @param oldSource the old source.
     * @param newSource the new source.
     */
    fun renameSource(oldSource: AnimeSource, newSource: AnimeSource) {
        val oldFolder = provider.findSourceDir(oldSource) ?: return
        val newName = provider.getSourceDirName(newSource)

        if (oldFolder.name == newName) return

        val capitalizationChanged = oldFolder.name.equals(newName, ignoreCase = true)
        if (capitalizationChanged) {
            val tempName = newName + Downloader.TMP_DIR_SUFFIX
            if (!oldFolder.renameTo(tempName)) {
                logcat(LogPriority.ERROR) { "Failed to rename source download folder: ${oldFolder.name}" }
                return
            }
        }

        if (!oldFolder.renameTo(newName)) {
            logcat(LogPriority.ERROR) { "Failed to rename source download folder: ${oldFolder.name}" }
            return
        }
        // AM (ENCRYPTED_DOWNLOADS)
        launchIO { cache.renameSource(newSource, newName) }
    }

    // AM (STABLE_EPISODE_IDENTITY)
    /** An episode of [anime] the source now addresses by [newUrl] - see [DownloadCache.rekeyEpisode]. */
    suspend fun rekeyEpisode(anime: Anime, oldUrl: String, newUrl: String) {
        cache.rekeyEpisode(anime, oldUrl, newUrl)
        trashManager.rekeyEpisode(anime.source, oldUrl, newUrl)
    }

    private suspend fun getEpisodesToDelete(episodes: List<Episode>, anime: Anime): List<Episode> {
        // Retrieve the categories that are set to exclude from being deleted on read
        val categoriesToExclude = downloadPreferences.removeExcludeCategories.get().map(String::toLong)

        val categoriesForAnime = getCategories.await(anime.id)
            .map { it.id }
            .ifEmpty { listOf(0) }
        val filteredCategoryAnime = if (categoriesForAnime.intersect(categoriesToExclude).isNotEmpty()) {
            episodes.filterNot { it.seen }
        } else {
            episodes
        }

        return if (!downloadPreferences.removeBookmarkedEpisodes.get()) {
            filteredCategoryAnime.filterNot { it.bookmark }
        } else {
            filteredCategoryAnime
        }
    }

    // AY -->
    private fun getEpisodesToDownload(episodes: List<Episode>): List<Episode> {
        return if (!downloadPreferences.downloadFillermarkedEpisodes.get()) {
            episodes.filterNot { it.fillermark }
        } else {
            episodes
        }
    }
    // <-- AY

    // AM (LOCAL_SOURCE_DOWNLOAD)
    /** Emits each completed save into the local source - see [Downloader.localSourceSaved]. */
    fun localSourceSaves(): Flow<LocalSourceTarget> = downloader.localSourceSaved

    fun statusFlow(): Flow<Download> = queueState
        .flatMapLatest { downloads ->
            downloads
                .map { download ->
                    download.statusFlow.drop(1).map { download }
                }
                .merge()
        }
        .onStart {
            emitAll(
                queueState.value.filter { download -> download.status == Download.State.DOWNLOADING }.asFlow(),
            )
        }

    fun progressFlow(): Flow<Download> = queueState
        .flatMapLatest { downloads ->
            downloads
                .map { download ->
                    download.progressFlow.drop(1).map { download }
                }
                .merge()
        }
        .onStart {
            emitAll(
                queueState.value.filter { download -> download.status == Download.State.DOWNLOADING }
                    .asFlow(),
            )
        }
}
