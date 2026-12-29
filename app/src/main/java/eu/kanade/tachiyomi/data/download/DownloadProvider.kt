package eu.kanade.tachiyomi.data.download

import android.content.Context
import android.provider.DocumentsContract
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.core.security.SecurityPreferences.HiddenName
import eu.kanade.tachiyomi.data.download.model.LocalSourceTarget
import eu.kanade.tachiyomi.data.vault.AgeFile
import eu.kanade.tachiyomi.data.vault.VaultFiles
import eu.kanade.tachiyomi.util.lang.Hash.md5
import eu.kanade.tachiyomi.util.storage.DiskUtil
import eu.kanade.tachiyomi.util.storage.size
import logcat.LogPriority
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.storage.displayablePath
import tachiyomi.core.common.storage.extension
import tachiyomi.core.common.storage.nameWithoutExtension
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.anime.model.Anime
import tachiyomi.domain.episode.model.Episode
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.i18n.MR
import tachiyomi.source.local.image.VideoFrameUrl
import tachiyomi.source.local.io.Format
import tachiyomi.source.local.io.LocalSourceFileSystem
import tachiyomi.source.local.isLocal
import java.io.IOException

/**
 * This class is used to provide the directories where the downloads should be saved.
 * It uses the following path scheme: /<root downloads dir>/<source name>/<anime>/<episode>
 *
 * @param context the application context.
 */
@Inject
@SingleIn(AppScope::class)
class DownloadProvider(
    private val context: Context,
    private val storageManager: StorageManager,
    private val libraryPreferences: LibraryPreferences,
    // AM (FILE_SIZE) -->
    private val localFileSystem: LocalSourceFileSystem,
    // <-- AM (FILE_SIZE)
    // AM (DOWNLOAD_REGISTRY): where each download actually is, asked before any
    // name is rebuilt from titles.
    private val registry: DownloadRegistry,
) {

    private val downloadsDir: UniFile?
        get() = storageManager.getDownloadsDirectory()

    // AM (DOWNLOAD_REGISTRY) -->
    /**
     * The source and entry folder names [anime]'s downloads live under: the
     * recorded ones when it has downloads, otherwise the ones its title gives.
     * Where new downloads go, so a retitled entry, or one downloaded under
     * another filename setting, keeps filling the folder it already has rather
     * than starting a second one under whatever its title gives now.
     *
     * AM (ENCRYPTED_DOWNLOADS): those that [hides] asks for say nothing instead, and are
     * kept once given.
     */
    fun folderNamesOf(
        anime: Anime,
        source: AnimeSource,
        hides: Set<HiddenName> = emptySet(),
    ): Pair<String, String> {
        val snapshot = registry.snapshot
        val hidesSource = HiddenName.SOURCE in hides
        val hidesEntry = HiddenName.ENTRY in hides
        snapshot.folderOf(source.id, anime.url, hidesSource, hidesEntry)
            ?.let { return it.sourceDirName to it.folderName }
        val sourceDirName = if (hidesSource) {
            snapshot.hiddenSourceDirName(source.id) ?: hiddenNameFor("${source.id}")
        } else {
            snapshot.sourceDirNames[source.id] ?: getSourceDirName(source)
        }
        val animeDirName = if (hidesEntry) {
            hiddenNameFor("${source.id}/${anime.url}")
        } else {
            // AM (CUSTOM_INFORMATION)
            getAnimeDirName(anime.ogTitle)
        }
        return sourceDirName to animeDirName
    }

    // AM (ENCRYPTED_DOWNLOADS) -->
    private fun hiddenNameFor(folder: String): String =
        synchronized(namesGiven) { namesGiven.getOrPut(folder) { VaultFiles.hiddenName() } }

    /**
     * Names given to folders nothing is recorded in yet, so that two episodes of one
     * entry downloading at once end up together.
     */
    private val namesGiven = HashMap<String, String>()

    /**
     * The encrypted downloads among [episodes], each its source and url, whether or not
     * their names are hidden. Asks the record which are downloaded before it touches the
     * disk, and lists a folder once.
     */
    fun findEncryptedDownloads(episodes: List<Pair<Long, String>>): List<UniFile> {
        return episodes
            .mapNotNull { (sourceId, url) -> registry.snapshot.locate(sourceId, url) }
            .groupBy { it.sourceDirName to it.folderName }
            .flatMap { (folder, locations) ->
                val byName = downloadsDir?.findFile(folder.first)?.findFile(folder.second)
                    ?.listFiles().orEmpty()
                    .associateBy { it.name }
                locations.mapNotNull { episodeEntryIn(byName, it.name)?.takeIf(VaultFiles::isEncrypted) }
            }
    }

    /** Whether what is at `<sourceDirName>/<folderName>/<name>` is encrypted. */
    fun isEncryptedAt(sourceDirName: String, folderName: String, name: String): Boolean =
        downloadsDir?.findFile(sourceDirName)?.findFile(folderName)
            ?.let { findEpisodeEntry(it, listOf(name)) }
            ?.let(VaultFiles::isEncrypted) == true

    /** A folder an entry has [downloads] recorded in, and the one that is in. */
    class RecordedFolder(
        val sourceDir: UniFile,
        val dir: UniFile,
        val downloads: List<DownloadRegistry.Location>,
    ) {
        val sourceDirName: String get() = downloads.first().sourceDirName
        val name: String get() = downloads.first().folderName
    }

    /** Every folder [anime] has downloads in: one for each way its names have been hidden or not. */
    fun recordedFoldersOf(anime: Anime, source: AnimeSource): List<RecordedFolder> =
        registry.snapshot.ofAnime(source.id, anime.url)
            .groupBy { it.sourceDirName to it.folderName }
            .mapNotNull { (names, locations) ->
                val sourceDir = downloadsDir?.findFile(names.first) ?: return@mapNotNull null
                val dir = sourceDir.findFile(names.second) ?: return@mapNotNull null
                RecordedFolder(sourceDir, dir, locations)
            }

    /**
     * Moves [file] from [from] into [to].
     *
     * The provider's own move first, which is metadata-only and so costs
     * nothing for a file that may be gigabytes; copy-then-delete for the
     * providers that do not support it, which is slow but is the difference
     * between a download that lands and one that does not.
     */
    fun move(file: UniFile, from: UniFile, to: UniFile): Boolean {
        val moved = runCatching {
            if (!DocumentsContract.isDocumentUri(context, file.uri)) return@runCatching null
            DocumentsContract.moveDocument(context.contentResolver, file.uri, from.uri, to.uri)
        }.getOrNull()
        if (moved != null) return true

        val name = file.name ?: return false
        val target = to.createFile(name) ?: return false
        return runCatching {
            file.openInputStream().use { input -> target.openOutputStream().use(input::copyTo) }
            file.delete()
            true
        }.getOrElse { e ->
            logcat(LogPriority.ERROR, e) { "Could not move a download" }
            target.delete()
            false
        }
    }
    /** Deletes [dir] if nothing is left in it, and whether it did. */
    fun deleteIfEmpty(dir: UniFile): Boolean = dir.listFiles()?.isEmpty() == true && dir.delete()
    // <-- AM (ENCRYPTED_DOWNLOADS)

    /**
     * The `<source>/<folder>/<name>` path of an episode's download, as trash rows
     * spell it: the recorded one, or for an unrecorded copy the one its names
     * give - [found] being the copy itself when the caller already has it, so
     * a legacy spelling or a bare video file is named as it is on disk.
     */
    fun downloadPathOf(
        episodeName: String,
        episodeScanlator: String?,
        episodeUrl: String,
        animeTitle: String,
        source: AnimeSource,
        found: UniFile? = null,
    ): String {
        registry.snapshot.locate(source.id, episodeUrl)?.let { return it.path }
        val name = found?.let { episodeIndexName(it) }
            ?: getEpisodeDirName(episodeName, episodeScanlator, episodeUrl)
        val sourceDirName = registry.snapshot.sourceDirNames[source.id] ?: getSourceDirName(source)
        return "$sourceDirName/${getAnimeDirName(animeTitle)}/$name"
    }

    // AM (DOWNLOADS_HAVE_THEIR_PICTURES) -->
    /** Whether anything of [anime] is recorded as downloaded. */
    fun hasDownloads(anime: Anime): Boolean = registry.snapshot.ofAnime(anime.source, anime.url).isNotEmpty()

    /** The url of a frame of the download of the episode at [episodeUrl], if there is one. */
    fun frameUrlOf(sourceId: Long, episodeUrl: String): String? =
        registry.snapshot.locate(sourceId, episodeUrl)
            ?.let { VideoFrameUrl.ofDownload(sourceId, DownloadRegistry.key(episodeUrl)) }
    // <-- AM (DOWNLOADS_HAVE_THEIR_PICTURES)

    /** The recorded download of the episode [episodeKey] of [sourceId], if it is on disk. */
    fun findDownload(sourceId: Long, episodeKey: Long): UniFile? =
        registry.snapshot.locateKey(sourceId, episodeKey)?.let { resolve(it) }

    // AM (OPEN_ENCRYPTED_FILE)
    /** What is recorded of the download at [segments], its path from the downloads folder on. */
    fun recordOf(segments: List<String>): DownloadRegistry.Location? {
        val (sourceDirName, folderName, entryName) = segments.takeIf { it.size >= 3 } ?: return null
        return registry.snapshot.all().firstOrNull {
            it.folderName == folderName && it.sourceDirName.equals(sourceDirName, ignoreCase = true) &&
                (it.name == entryName || it.name == entryName.substringBeforeLast('.'))
        }
    }

    /** The download a [location] records, if it is still on disk. */
    fun resolve(location: DownloadRegistry.Location): UniFile? {
        val folder = downloadsDir?.findFile(location.sourceDirName)?.findFile(location.folderName) ?: return null
        return findEpisodeEntry(folder, listOf(location.name))
    }

    // AM (ENCRYPTED_DOWNLOADS)
    /** The folder of the source and that of the entry that [location] is in. */
    fun foldersOf(location: DownloadRegistry.Location): Pair<UniFile, UniFile>? {
        val sourceDir = downloadsDir?.findFile(location.sourceDirName) ?: return null
        return sourceDir.findFile(location.folderName)?.let { sourceDir to it }
    }

    /** The folder [anime]'s downloads are in, recorded or by title. */
    fun findAnimeDir(anime: Anime, source: AnimeSource): UniFile? {
        val (sourceDirName, animeDirName) = folderNamesOf(anime, source)
        return downloadsDir?.findFile(sourceDirName)?.findFile(animeDirName)
    }
    // <-- AM (DOWNLOAD_REGISTRY)

    /**
     * Returns the download directory for an anime, creating whichever of the
     * source and entry folders is missing. For internal use only.
     *
     * AM (DOWNLOAD_REGISTRY): by folder names rather than by title - see
     * [folderNamesOf] for which ones.
     */
    internal fun getAnimeDir(sourceDirName: String, animeDirName: String): Result<UniFile> {
        val downloadsDir = downloadsDir
        if (downloadsDir == null) {
            logcat(LogPriority.ERROR) { "Failed to create download directory" }
            return Result.failure(
                IOException(context.stringResource(MR.strings.storage_failed_to_create_download_directory)),
            )
        }

        val sourceDir = downloadsDir.createDirectory(sourceDirName)
        if (sourceDir == null) {
            val displayablePath = downloadsDir.displayablePath + "/$sourceDirName"
            logcat(LogPriority.ERROR) { "Failed to create source download directory: $displayablePath" }
            return Result.failure(
                IOException(context.stringResource(MR.strings.storage_failed_to_create_directory, displayablePath)),
            )
        }

        val animeDir = sourceDir.createDirectory(animeDirName)
        if (animeDir == null) {
            val displayablePath = sourceDir.displayablePath + "/$animeDirName"
            logcat(LogPriority.ERROR) { "Failed to create anime download directory: $displayablePath" }
            return Result.failure(
                IOException(context.stringResource(MR.strings.storage_failed_to_create_directory, displayablePath)),
            )
        }

        return Result.success(animeDir)
    }

    // AM (LOCAL_SOURCE_DOWNLOAD) -->
    /**
     * Returns the local source entry directory a local source download lands in,
     * creating it when this is the first video saved from that origin.
     *
     * The configured local source directory rather than a granted folder: a
     * granted folder IS one entry (see LocalSourceFileSystem.EntryDirectory), so
     * there is no "put a new entry in it", while the configured directory is
     * exactly a place entries live.
     *
     * The two levels are the entry and a season inside it - see
     * [LocalSourceTarget], which says why a saved video has both.
     */
    internal fun getLocalSourceDir(target: LocalSourceTarget): Result<UniFile> {
        val baseDir = localFileSystem.getBaseDirectory()
        if (baseDir == null) {
            logcat(LogPriority.ERROR) { "Failed to resolve local source directory" }
            return Result.failure(
                IOException(
                    context.stringResource(
                        MR.strings.storage_failed_to_create_directory,
                        context.stringResource(MR.strings.local_source),
                    ),
                ),
            )
        }

        return baseDir
            .createChildDirectory(DiskUtil.buildValidFilename(target.entryName))
            .mapCatching { entryDir ->
                entryDir.createChildDirectory(DiskUtil.buildValidFilename(target.seasonName)).getOrThrow()
            }
    }

    /**
     * Creates (or opens) the directory [name] inside this one, as a [Result]
     * carrying the same failure every other directory step here reports.
     */
    private fun UniFile.createChildDirectory(name: String): Result<UniFile> {
        // AM (LOCAL_NAMES)
        val child = localFileSystem.findDirectory(this, name) ?: createDirectory(name)
        if (child == null) {
            val displayablePath = displayablePath + "/$name"
            logcat(LogPriority.ERROR) { "Failed to create local source directory: $displayablePath" }
            return Result.failure(
                IOException(context.stringResource(MR.strings.storage_failed_to_create_directory, displayablePath)),
            )
        }
        return Result.success(child)
    }

    /**
     * Returns the video already saved into [target] under [fileName], if any.
     *
     * Matched on the name without its extension, because what lands there is
     * whatever container the download produced and the caller asking "do I
     * already have this episode" does not know which that will be.
     */
    fun findLocalSourceFile(target: LocalSourceTarget, fileName: String): UniFile? {
        val seasonDir = localFileSystem.getBaseDirectory()
            // AM (LOCAL_NAMES)
            ?.let { localFileSystem.findDirectory(it, DiskUtil.buildValidFilename(target.entryName)) }
            ?.let { localFileSystem.findDirectory(it, DiskUtil.buildValidFilename(target.seasonName)) }
            ?: return null
        val wanted = DiskUtil.buildValidFilename(fileName)
        return seasonDir.listFiles()?.firstOrNull { file ->
            // AM (LOCAL_NAMES): encrypted since, or not.
            file.isFile && Format.titleOf(localFileSystem.names.realNameOf(file.name.orEmpty())) == wanted
        }
    }
    // <-- AM (LOCAL_SOURCE_DOWNLOAD)

    /**
     * Returns the download directory for a source if it exists.
     *
     * @param source the source to query.
     */
    fun findSourceDir(source: AnimeSource): UniFile? {
        // AM (DOWNLOAD_REGISTRY): the recorded name, which survives the source
        // renaming itself.
        return downloadsDir?.findFile(registry.snapshot.sourceDirNames[source.id] ?: getSourceDirName(source))
    }

    /**
     * Returns the download directory for an anime if it exists.
     *
     * @param animeTitle the title of the anime to query.
     * @param source the source of the anime.
     */
    fun findAnimeDir(animeTitle: String, source: AnimeSource): UniFile? {
        val sourceDir = findSourceDir(source)
        return sourceDir?.findFile(getAnimeDirName(animeTitle))
    }

    /**
     * Returns the download directory for an episode if it exists.
     *
     * @param episodeName the name of the episode to query.
     * @param episodeScanlator scanlator of the episode to query
     * @param episodeUrl url of the episode to query.
     * @param animeTitle the title of the anime to query.
     * @param source the source of the episode.
     */
    fun findEpisodeDir(
        episodeName: String,
        episodeScanlator: String?,
        episodeUrl: String,
        animeTitle: String,
        source: AnimeSource,
    ): UniFile? {
        // AM (DOWNLOAD_REGISTRY): where it was recorded, and only for a copy
        // with no record - or whose recorded place is gone - by its names.
        registry.snapshot.locate(source.id, episodeUrl)?.let { location ->
            resolve(location)?.let { return it }
        }
        val animeDir = findAnimeDir(animeTitle, source) ?: return null
        return findEpisodeEntry(animeDir, getValidEpisodeDirNames(episodeName, episodeScanlator, episodeUrl))
    }

    /**
     * Returns a list of downloaded directories for the episodes that exist.
     *
     * @param episodes the episodes to query.
     * @param anime the anime of the episode.
     * @param source the source of the episode.
     */
    fun findEpisodeDirs(episodes: List<Episode>, anime: Anime, source: AnimeSource): Pair<UniFile?, List<UniFile>> {
        // AM (DOWNLOAD_REGISTRY): the entry's recorded folder, falling back to
        // the one its title gives. Not the only one it can have downloads in:
        // AM (ENCRYPTED_DOWNLOADS), so having neither is not having none.
        val recordedDir = findAnimeDir(anime, source)
        // AM (CUSTOM_INFORMATION)
        val animeDir = recordedDir ?: findAnimeDir(anime.ogTitle, source)
        val folders = HashMap<Pair<String, String>, UniFile?>()
        folders[folderNamesOf(anime, source)] = recordedDir
        fun folderOf(location: DownloadRegistry.Location): UniFile? {
            val names = location.sourceDirName to location.folderName
            if (names !in folders) folders[names] = downloadsDir?.findFile(names.first)?.findFile(names.second)
            return folders[names]
        }
        // AM (EPISODE_FILE_DOWNLOADS): each folder is listed once for the whole
        // batch rather than once per name per episode.
        val listings = HashMap<String, Map<String?, UniFile>>()
        fun listing(dir: UniFile): Map<String?, UniFile> =
            listings.getOrPut(dir.uri.toString()) { dir.listFiles().orEmpty().associateBy { it.name } }

        return animeDir to episodes.mapNotNull { episode ->
            // AM (DOWNLOAD_REGISTRY): recorded copies first, in whichever folder
            // they were recorded in.
            val recorded = registry.snapshot.locate(source.id, episode.url)?.let { location ->
                folderOf(location)?.let { episodeEntryIn(listing(it), location.name) }
            }
            recorded ?: animeDir?.let { dir ->
                getValidEpisodeDirNames(episode.name, episode.scanlator, episode.url)
                    .firstNotNullOfOrNull { episodeEntryIn(listing(dir), it) }
            }
        }
    }

    // AM (EPISODE_FILE_DOWNLOADS) -->

    /**
     * The download of an episode under [animeDir], found by any of [names].
     *
     * A download is normally a directory named after the episode, but the
     * download index has always also counted a bare video file whose name
     * without its extension is the episode's - an older layout, or a file put
     * there by hand. Every lookup goes through here so that whatever the index
     * calls downloaded can also be played, deleted, trashed and restored; a
     * lookup that only matched directories found nothing for those, while the
     * index went on reporting them as present.
     *
     * Listed once rather than probed name by name: on a document tree a probe
     * is itself a listing, and each name has up to three spellings to try.
     * Matched on names alone, so the listing costs no per-file type query.
     */
    fun findEpisodeEntry(animeDir: UniFile, names: List<String>): UniFile? {
        val byName = animeDir.listFiles().orEmpty().associateBy { it.name }
        return names.firstNotNullOfOrNull { episodeEntryIn(byName, it) }
    }

    /**
     * The entry for [name] in a listing: the directory of that name, which is
     * what a download made by this app is, and otherwise a video file of it.
     */
    private fun episodeEntryIn(byName: Map<String?, UniFile>, name: String): UniFile? =
        byName[name] ?: EPISODE_FILE_EXTENSIONS.firstNotNullOfOrNull { byName["$name.$it"] }

    /**
     * The name the download index knows [file] by, or null when it is not an
     * episode download at all.
     *
     * The one definition both the index walk and the trash's paths use, so a
     * tagged copy and the index entry it hides are always spelled the same.
     */
    fun episodeIndexName(file: UniFile): String? {
        val name = file.name?.takeIf { it.isNotBlank() } ?: return null
        return when {
            // Ignore incomplete downloads
            name.endsWith(Downloader.TMP_DIR_SUFFIX) -> null
            file.isDirectory -> name
            file.extension?.let { it in EPISODE_FILE_EXTENSIONS } == true -> file.nameWithoutExtension
            else -> null
        }
    }

    // AM (A_A_WHAT_QUALITY_IS_ON_DISK_IS_PART_OF_THE_RECORD) -->
    /**
     * The video inside an episode download, or the download itself where it is
     * a bare file.
     *
     * The pick DownloadManager.buildVideo made inline, moved here because the
     * index now reads these files too - to probe what quality they are - and
     * the two must agree about which file IS the download. A second copy of
     * this would be a second answer to that.
     *
     * AM (SEPARATE_AUDIO_DOWNLOAD): by name before by type. An entry stored as
     * separate streams has its video written as the download's scratch file and
     * renamed, and a SAF provider fixes a document's type when it is CREATED -
     * so that file can keep application/octet-stream through the rename and
     * never match a test for "video" in its type at all.
     */
    fun videoFileOf(entry: UniFile): UniFile? {
        // AM (EPISODE_FILE_DOWNLOADS): a download that is a bare video file is
        // its own video - the lookup returns it as readily as a directory.
        if (!entry.isDirectory) return entry
        val files = entry.listFiles().orEmpty()
        return files.firstOrNull { it.name.orEmpty().endsWith(Downloader.VIDEO_SUFFIX) }
            ?: files.firstOrNull { "video" in it.type.orEmpty() }
    }
    // <-- AM (A_A_WHAT_QUALITY_IS_ON_DISK_IS_PART_OF_THE_RECORD)

    /**
     * Renames an episode download to [indexName], keeping a bare file's
     * extension - without it the file would stop being a download at all.
     */
    fun renameEpisodeEntry(entry: UniFile, indexName: String): Boolean {
        val extension = entry.extension?.takeIf { !entry.isDirectory && it in EPISODE_FILE_EXTENSIONS }
        return entry.renameTo(if (extension != null) "$indexName.$extension" else indexName)
    }

    companion object {
        /** The video files the download index counts as an episode on their own. */
        val EPISODE_FILE_EXTENSIONS = setOf(
            "mp4",
            "mkv",
            // AM (ENCRYPTED_DOWNLOADS)
            AgeFile.EXTENSION,
        )
    }
    // <-- AM (EPISODE_FILE_DOWNLOADS)

    /**
     * Returns the download directory name for a source.
     *
     * @param source the source to query.
     */
    fun getSourceDirName(source: AnimeSource): String {
        return DiskUtil.buildValidFilename(
            source.toString(),
            disallowNonAscii = libraryPreferences.disallowNonAsciiFilenames.get(),
        )
    }

    /**
     * Returns the download directory name for an anime.
     *
     * @param animeTitle the title of the anime to query.
     */
    fun getAnimeDirName(animeTitle: String): String {
        return DiskUtil.buildValidFilename(
            animeTitle,
            disallowNonAscii = libraryPreferences.disallowNonAsciiFilenames.get(),
        )
    }

    /**
     * Returns the episode directory name for an episode.
     *
     * @param episodeName the name of the episode to query.
     * @param episodeScanlator scanlator of the episode to query.
     * @param episodeUrl url of the episode to query.
     */
    fun getEpisodeDirName(
        episodeName: String,
        episodeScanlator: String?,
        episodeUrl: String,
        disallowNonAsciiFilenames: Boolean = libraryPreferences.disallowNonAsciiFilenames.get(),
    ): String {
        var dirName = sanitizeEpisodeName(episodeName)
        if (!episodeScanlator.isNullOrBlank()) {
            dirName = episodeScanlator + "_" + dirName
        }
        // Subtract 7 bytes for hash and underscore, 4 bytes for .mkv
        dirName = DiskUtil.buildValidFilename(dirName, DiskUtil.MAX_FILE_NAME_BYTES - 11, disallowNonAsciiFilenames)
        dirName += "_" + md5(episodeUrl).take(6)
        return dirName
    }

    /**
     * Returns list of names that might have been previously used as
     * the directory name for an episode.
     * Add to this list if naming pattern ever changes.
     *
     * @param episodeName the name of the episode to query.
     * @param episodeScanlator scanlator of the episode to query.
     * @param episodeUrl url of the episode to query.
     */
    private fun getLegacyEpisodeDirNames(
        episodeName: String,
        episodeScanlator: String?,
        episodeUrl: String,
    ): List<String> {
        // AY -->
        val oldEpisodeName = DiskUtil.buildValidFilename(
            when {
                episodeScanlator != null -> "${episodeScanlator}_$episodeName"
                else -> episodeName
            },
        )
        // <-- AY

        val sanitizedEpisodeName = sanitizeEpisodeName(episodeName)
        val episodeNameV1 = DiskUtil.buildValidFilename(
            when {
                !episodeScanlator.isNullOrBlank() -> "${episodeScanlator}_$sanitizedEpisodeName"
                else -> sanitizedEpisodeName
            },
        )

        // Get the filename that would be generated if the user were
        // using the other value for the disallow non-ASCII
        // filenames setting. This ensures that episodes downloaded
        // before the user changed the setting can still be found.
        val otherEpisodeDirName =
            getEpisodeDirName(
                episodeName,
                episodeScanlator,
                episodeUrl,
                !libraryPreferences.disallowNonAsciiFilenames.get(),
            )

        return buildList(3) {
            // Episode name without hash (unable to handle duplicate
            // episode names)
            // AY -->
            add(oldEpisodeName)
            // <-- AY
            add(episodeNameV1)
            add(otherEpisodeDirName)
        }
    }

    /**
     * Return the new name for the episode (in case it's empty or blank)
     *
     * @param episodeName the name of the episode
     */
    private fun sanitizeEpisodeName(episodeName: String): String {
        return episodeName.ifBlank {
            "Episode"
        }
    }

    /**
     * Returns valid downloaded episode directory names.
     *
     * @param episodeName the name of the episode to query.
     * @param episodeScanlator scanlator of the episode to query.
     * @param episodeUrl url of the episode to query.
     */
    fun getValidEpisodeDirNames(episodeName: String, episodeScanlator: String?, episodeUrl: String): List<String> {
        val episodeDirName = getEpisodeDirName(episodeName, episodeScanlator, episodeUrl)
        val legacyEpisodeDirNames = getLegacyEpisodeDirNames(episodeName, episodeScanlator, episodeUrl)

        return buildList {
            add(episodeDirName)
            addAll(legacyEpisodeDirNames)
        }
    }

    // AM (DOWNLOAD_REGISTRY) -->
    /**
     * Every name an entry's folder could have been given, for matching a folder
     * the download registry has no record of: both settings of the non-ASCII
     * filename option, since a folder made before it was last changed was named
     * under the other one. Episodes need no equivalent - their legacy names
     * already cover both settings.
     */
    fun adoptableAnimeDirNames(animeTitle: String): Set<String> =
        setOf(false, true).mapTo(HashSet()) { DiskUtil.buildValidFilename(animeTitle, disallowNonAscii = it) }
    // <-- AM (DOWNLOAD_REGISTRY)

    // AM (FILE_SIZE) -->

    /**
     * Returns an episode file size in bytes.
     * Returns null if the episode is not found in expected location
     *
     * @param episodeName the name of the episode to query.
     * @param episodeScanlator scanlator of the episode to query
     * @param animeTitle the title of the anime
     * @param animeSource the source of the anime
     */
    fun getEpisodeFileSize(
        episodeName: String,
        episodeUrl: String?,
        episodeScanlator: String?,
        animeTitle: String,
        animeSource: AnimeSource?,
    ): Long? {
        if (animeSource == null) return null
        return if (animeSource.isLocal()) {
            // AM (LOCAL_NESTED_ENTRY_URLS): split at the last separator, so an
            // entry inside an app folder resolves - see EpisodeLoader.
            val url = episodeUrl ?: return null
            // AM (EXTRA_LOCAL_FOLDERS)
            localFileSystem.getAnimeDirectory(url.substringBeforeLast('/'))
                ?.findFile(url.substringAfterLast('/'))
                ?.size()
        } else {
            val episodeUrl = episodeUrl ?: return null
            findEpisodeDir(episodeName, episodeScanlator, episodeUrl, animeTitle, animeSource)?.size()
        }
    }
    // <-- AM (FILE_SIZE)
}
