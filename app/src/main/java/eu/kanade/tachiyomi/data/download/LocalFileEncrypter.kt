// AM (ENCRYPT_ONE) -->
package eu.kanade.tachiyomi.data.download

import android.net.Uri
import animiru.domain.trash.service.TrashIndex
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.core.security.SecurityPreferences.HiddenName
import eu.kanade.tachiyomi.data.cache.VideoFrameCache
import eu.kanade.tachiyomi.data.vault.AgeFile
import eu.kanade.tachiyomi.data.vault.EncryptedDownload
import eu.kanade.tachiyomi.data.vault.Vault
import eu.kanade.tachiyomi.data.vault.VaultFiles
import eu.kanade.tachiyomi.data.vault.WorkKeys
import eu.kanade.tachiyomi.util.storage.DiskUtil
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.anime.model.Anime
import tachiyomi.domain.anime.model.AnimeUpdate
import tachiyomi.domain.anime.repository.AnimeRepository
import tachiyomi.domain.episode.model.Episode
import tachiyomi.domain.episode.model.EpisodeUpdate
import tachiyomi.domain.episode.repository.EpisodeRepository
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.image.LocalPictures
import tachiyomi.source.local.image.VideoFrameUrl
import tachiyomi.source.local.io.Format
import tachiyomi.source.local.io.LocalNames
import tachiyomi.source.local.io.LocalSourceFileSystem
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Encrypts and decrypts files of the local source where they are.
 *
 * They are the user's own, so what goes in comes out again, byte for byte: "Episode 1.mp4" is
 * inside "Episode 1.mp4.age". Its name is what an episode here is known by, so the episode is
 * given the new one, and keeps all else there is about it.
 *
 * Names are hidden as those of downloads are. That of a folder is once all videos in it are
 * encrypted: with others in it, it would only be lost to the user.
 */
@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class LocalFileEncrypter(
    private val fileSystem: LocalSourceFileSystem,
    private val vault: Vault,
    private val vaultFiles: VaultFiles,
    private val encrypter: DownloadEncrypter,
    private val animeRepository: AnimeRepository,
    private val episodeRepository: EpisodeRepository,
    private val videoFrameCache: VideoFrameCache,
    // AM (LOCAL_NAMES)
    private val names: LocalNameStore,
    private val trashIndex: TrashIndex,
) : LocalPictures {

    /** What the local episode that was at [url] when Vidi looked it up is at now. */
    fun currentUrlOf(url: String): String = names.currentUrlOf(url)

    /** The file of the local episode at [url]. */
    fun fileOf(url: String): UniFile? {
        val current = currentUrlOf(url)
        return fileSystem.getAnimeDirectory(current.substringBeforeLast('/', ""))
            ?.findFile(current.substringAfterLast('/'))
    }

    /**
     * Makes [episode]'s file what it is asked to be. The one there was goes only once the
     * other is whole and the episode has its name, so that wherever this is cut short, doing
     * it again carries on. False if it stays as it is.
     *
     * It can be played all the while: what has it open keeps it, and what opens it again gets
     * the other one. With [isInPlayer] that has to go on once Vidi has locked.
     */
    internal suspend fun change(
        anime: Anime,
        episode: Episode,
        isToEncrypt: Boolean,
        isInPlayer: () -> Boolean,
        onBytes: (Long) -> Unit,
    ): Boolean {
        val dir = fileSystem.getAnimeDirectory(anime.url) ?: return false
        val name = episode.url.substringAfterLast('/')
        val file = dir.findFile(name) ?: return false
        // AM (LOCAL_NAMES)
        names.learn(dir, listOf(file))
        if (isEncrypted(episode.url) == isToEncrypt) {
            // Cut short with only this left to do.
            val other = if (isToEncrypt) dir.findFile(plain(names.realNameOf(name))) else encryptedOf(dir, name)
            other?.takeIf { isSame(file, it, isToEncrypt) }?.delete()
            changePictures(anime)
            followFolders(anime.url)
            return true
        }

        val finished = if (isToEncrypt) encryptedOf(dir, name) else null
        val newName = when {
            finished != null -> finished.name ?: return false
            !isToEncrypt -> decryptedNameOf(file, episode) ?: return false
            HiddenName.EPISODE in vault.hiddenDownloadNames -> VaultFiles.hiddenName() + SUFFIX
            else -> name + SUFFIX
        }
        val there = finished ?: dir.findFile(newName)
        if (there != null) {
            // It only gets that name whole. But it can also be another file of the user's.
            if (!isSame(there, file, isToEncrypt)) return false
        } else {
            val space = DiskUtil.getAvailableStorageSpace(dir)
            if (space != -1L && space < file.length() + SPARE_SPACE) return false
            val made = if (isToEncrypt) encrypt(file, dir, onBytes) else decrypt(file, dir, onBytes)
            if (made == null) return false
            // AM (LOCAL_NAMES)
            if (names.isHidden(newName) && isToEncrypt && !keepNames(dir, mapOf(plain(newName) to name))) {
                made.delete()
                return false
            }
            if (!made.renameTo(newName)) {
                made.delete()
                throw IOException("Could not name the file")
            }
        }
        val new = dir.findFile(newName) ?: throw IOException("The file is gone")
        val newUrl = episode.url.substringBeforeLast('/') + "/" + newName
        if (isToEncrypt) {
            if (isInPlayer()) vaultFiles.keepForPlayback(new)
            vaultFiles.replaced(file, new, VaultFiles.Part.Whole)
        } else {
            vaultFiles.replaced(file, new, new)
        }
        names.noteMoved(mapOf(episode.url to newUrl))
        moveTo(episode, newUrl, new)
        file.delete()
        if (isToEncrypt) episode.previewUrl?.takeIf(VideoFrameUrl::isFrameUrl)?.let(videoFrameCache::remove)
        changePictures(anime)
        // AM (LOCAL_NAMES)
        followFolders(anime.url)
        return true
    }

    // AM (KEYS_SET_ASIDE) -->
    /** The keys [change] takes for [episode], beside [needsOfFolder]. */
    internal fun needsOf(anime: Anime, episode: Episode, isToEncrypt: Boolean): WorkKeys.Needs {
        val dir = fileSystem.getAnimeDirectory(anime.url) ?: return WorkKeys.Needs()
        if (!isToEncrypt) {
            val file = dir.findFile(episode.url.substringAfterLast('/'))
            return WorkKeys.Needs(files = listOfNotNull(file?.let(vaultFiles::headerOf)))
        }
        val titles = thumbnailTitlesOf(episode)
        val thumbnails = placesIn(dir).sumOf { (_, files) ->
            files.count { !VaultFiles.isEncrypted(it) && Format.pictureTitleOf(it).lowercase() in titles }
        }
        val names = if (HiddenName.EPISODE in vault.hiddenDownloadNames) 1 else 0
        return WorkKeys.Needs(newFiles = 1 + names + thumbnails)
    }

    /** The keys [followNames] takes for the episodes of [anime], beside [needsOfFolder]. */
    internal suspend fun needsOfNames(anime: Anime): WorkKeys.Needs {
        val isAnyToHide = HiddenName.EPISODE in vault.hiddenDownloadNames &&
            episodeRepository.getEpisodeByAnimeId(anime.id)
                .any { isEncrypted(it.url) && !names.isHidden(it.url.substringAfterLast('/')) }
        return WorkKeys.Needs(newFiles = if (isAnyToHide) 1 else 0)
    }

    /**
     * The keys it takes to have the folder at [url] follow what is in it: to its pictures, and
     * to what it and those it is in say of names. [isToEncrypt] for its videos about to be.
     */
    internal fun needsOfFolder(url: String, isToEncrypt: Boolean): WorkKeys.Needs {
        val dir = fileSystem.getAnimeDirectory(url) ?: return WorkKeys.Needs()
        val files = ArrayList<UniFile>()
        var newFiles = 0
        val places = placesIn(dir)
        places.flatMapTo(files) { (_, there) -> there.filter { VaultFiles.isEncrypted(it) && Format.isPicture(it) } }
        if (isToEncrypt) {
            newFiles += listOf("cover", "background").count { title ->
                findPicture(places.first().second, title)?.let(VaultFiles::isEncrypted) == false
            }
        }
        var current: String? = url
        while (current != null && !fileSystem.isGrantedFolder(current)) {
            val folder = fileSystem.findWithParent(current)?.second ?: break
            folder.findFile(LocalNames.FILE_NAME)?.let(files::add)
            val part = if (current == url) HiddenName.ENTRY else HiddenName.SOURCE
            val isToHide = part in vault.hiddenDownloadNames && !names.isHidden(folder.name.orEmpty()) &&
                (isToEncrypt || isAllEncrypted(fileSystem.list(folder).orEmpty()))
            if (isToHide) newFiles++
            current = folderOf(current)
        }
        return WorkKeys.Needs(files.mapNotNull(vaultFiles::headerOf), newFiles)
    }

    /** Folders that are yet to be called what they should be, as there was no key for that. */
    private val foldersLeft: MutableSet<String> = ConcurrentHashMap.newKeySet()

    internal suspend fun finishFolders() {
        foldersLeft.toList().forEach { url ->
            foldersLeft -= url
            followFolders(currentUrlOf(url))
        }
    }
    // <-- AM (KEYS_SET_ASIDE)

    // AM (LOCAL_NAMES)
    /** The one that [name] has been encrypted as, by its name or by the one that is hidden. */
    private fun encryptedOf(dir: UniFile, name: String): UniFile? {
        dir.findFile(name + SUFFIX)?.let { return it }
        val files = dir.listFiles().orEmpty().filter { VaultFiles.isEncrypted(it) && names.isHidden(it.name.orEmpty()) }
        names.learn(dir, files)
        return files.firstOrNull { names.realNameOf(it.name.orEmpty()) == name + SUFFIX }
    }

    /** Whether the one of the two that [isToEncrypt] has be encrypted holds the other. */
    private fun isSame(new: UniFile, old: UniFile, isToEncrypt: Boolean): Boolean =
        if (isToEncrypt) vaultFiles.holds(new, old) else vaultFiles.holds(old, new)

    private suspend fun encrypt(file: UniFile, dir: UniFile, onBytes: (Long) -> Unit): UniFile? {
        val encrypted = vault.newKeys()?.let(::EncryptedDownload) ?: return null
        return encrypter.encryptAsItIs(encrypted, file, dir, onBytes)?.also { vault.noteFinished(encrypted.ready) }
    }

    private suspend fun decrypt(file: UniFile, dir: UniFile, onBytes: (Long) -> Unit): UniFile? =
        encrypter.workOn(dir, VaultFiles.hiddenName()) { target ->
            vaultFiles.decrypt(file, VaultFiles.Part.Whole, target, onBytes)
            true
        }

    /** What it was called, or if that says nothing of what kind it is, by a look at it. */
    private fun decryptedNameOf(file: UniFile, episode: Episode): String? {
        // AM (LOCAL_NAMES): or if nothing says what it was, as Vidi shows it.
        val inner = plain(names.realNameOf(file.name.orEmpty())).takeUnless(names::isHidden)
            ?: DiskUtil.buildValidFilename(episode.name)
        if (Format.isVideo(inner.substringAfterLast('.', ""))) return inner
        return vaultFiles.extensionOf(file)?.let { "$inner.$it" }
    }

    private suspend fun moveTo(episode: Episode, url: String, file: UniFile) {
        // The folder has been looked through while both were there.
        episodeRepository.getEpisodeByUrlAndAnimeId(url, episode.animeId)
            ?.takeIf { it.id != episode.id }
            ?.let { episodeRepository.removeEpisodesWithIds(listOf(it.id)) }
        episodeRepository.update(
            EpisodeUpdate(
                id = episode.id,
                url = url,
                // Not if it is a picture of the user's.
                previewUrl = VideoFrameUrl.ofFile(file.uri, file.lastModified())
                    .takeIf { episode.previewUrl?.let(VideoFrameUrl::isFrameUrl) != false },
            ),
        )
    }

    // --- Pictures ----------------------------------------------------------------

    /**
     * Has the pictures in [anime]'s folder follow its videos: a thumbnail its episode, and
     * the cover and background, which can be a frame of any of them, whether any is encrypted.
     */
    private suspend fun changePictures(anime: Anime): Boolean = try {
        val dir = fileSystem.getAnimeDirectory(anime.url)
        dir != null && changePictures(anime, dir)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Tried again the next time Vidi starts.
        logcat(LogPriority.ERROR, e) { "ENCRYPTED_DOWNLOADS could not change the pictures of ${anime.title}" }
        false
    }

    private suspend fun changePictures(anime: Anime, dir: UniFile): Boolean {
        var isAnyChanged = false
        val files = fileSystem.filesIn(dir)
        val isToEncrypt = files.any(::isEncryptedVideo)
        val now = System.currentTimeMillis()
        findPicture(files, "cover")?.let { changePicture(dir, it, isToEncrypt) }?.let {
            isAnyChanged = true
            val url = it.uri.toString()
            animeRepository.update(AnimeUpdate(id = anime.id, thumbnailUrl = url, coverLastModified = now))
        }
        findPicture(files, "background")?.let { changePicture(dir, it, isToEncrypt) }?.let {
            isAnyChanged = true
            val url = it.uri.toString()
            animeRepository.update(AnimeUpdate(id = anime.id, backgroundUrl = url, backgroundLastModified = now))
        }

        // Of two with one title, the one that is encrypted decides.
        val episodes = episodeRepository.getEpisodeByAnimeId(anime.id).sortedBy { isEncrypted(it.url) }
            .flatMap { episode ->
                thumbnailTitlesOf(episode).map { it to episode }
            }
            .toMap()
        for ((place, pictures) in placesIn(dir, files)) {
            for (picture in pictures) {
                // AM (LOCAL_NAMES): it has the name of its video, hidden or not.
                val pictureTitle = Format.pictureTitleOf(picture)
                if (!pictureTitle.endsWith(THUMBNAIL_SUFFIX, ignoreCase = true)) continue
                val hidden = pictureTitle.removeSuffix(THUMBNAIL_SUFFIX).takeIf(names::isHidden)
                val title = if (hidden == null) {
                    pictureTitle
                } else {
                    Format.titleOf(names.realNameOf(hidden)) + THUMBNAIL_SUFFIX
                }
                val episode = episodes[pictureTitle.lowercase()] ?: episodes[title.lowercase()] ?: continue
                val videoTitle = Format.titleOf(episode.url.substringAfterLast('/'))
                val newTitle = if (names.isHidden(videoTitle)) videoTitle + THUMBNAIL_SUFFIX else title
                val changed = changePicture(place, picture, isEncrypted(episode.url), newTitle) ?: continue
                isAnyChanged = true
                episodeRepository.update(EpisodeUpdate(id = episode.id, previewUrl = changed.uri.toString()))
            }
        }
        return isAnyChanged
    }

    /** What a thumbnail of [episode] can be called. */
    private fun thumbnailTitlesOf(episode: Episode): List<String> {
        val name = episode.url.substringAfterLast('/')
        // AM (LOCAL_NAMES)
        return listOf(episode.name, Format.titleOf(name), Format.titleOf(names.realNameOf(name)))
            .map { "$it$THUMBNAIL_SUFFIX".lowercase() }
    }

    /** Where the pictures of what is in [dir] are, that first, with what there is. */
    private fun placesIn(
        dir: UniFile,
        files: List<UniFile> = fileSystem.filesIn(dir),
    ): List<Pair<UniFile, List<UniFile>>> {
        val thumbnailDir = dir.findFile(THUMBNAIL_DIR)?.takeIf { it.isDirectory }
        return listOfNotNull(dir to files, thumbnailDir?.let { it to it.listFiles().orEmpty().toList() })
    }

    private fun findPicture(files: List<UniFile>, title: String): UniFile? =
        files.firstOrNull { Format.pictureTitleOf(it).equals(title, ignoreCase = true) && Format.isPicture(it) }

    private fun isEncryptedVideo(file: UniFile): Boolean =
        VaultFiles.isEncrypted(file) && Format.isSupported(file)

    /** The one there is instead of [file], or null if that stays as it is. */
    private suspend fun changePicture(
        dir: UniFile,
        file: UniFile,
        isToEncrypt: Boolean,
        title: String = Format.pictureTitleOf(file),
    ): UniFile? {
        // AM (LOCAL_NAMES) -->
        val plainName = plain(file.name ?: return null)
        val name = if (title == Format.pictureTitleOf(file)) {
            plainName
        } else {
            "$title.${plainName.substringAfterLast('.')}"
        }
        if (VaultFiles.isEncrypted(file) == isToEncrypt) {
            if (name == plainName) return null
            val newName = if (isToEncrypt) name + SUFFIX else name
            val old = file.uri
            if (dir.findFile(newName) != null || !file.renameTo(newName)) return null
            return dir.findFile(newName)?.also { vaultFiles.moved(mapOf(old to it.uri)) }
        }
        // <-- AM (LOCAL_NAMES)
        val new = if (isToEncrypt) {
            // Without a name that says so, it would be taken for a video.
            if (!Format.isPictureName(name)) return null
            writeEncrypted(dir, name, file.openInputStream().use { it.readBytes() })
                .also { if (it == null) isAnyPictureLeft.set(true) }
                ?.also { vaultFiles.replaced(file, it, VaultFiles.Part.Whole) }
        } else {
            if (!vaultFiles.canOpen(file)) {
                // AM (KEYS_SET_ASIDE)
                if (!vault.isOpen.value) isAnyPictureLeft.set(true)
                return null
            }
            writeDecrypted(dir, name, file)?.also { vaultFiles.replaced(file, it, it) }
        } ?: return null
        file.delete()
        return new
    }

    /** Null without a key. */
    private suspend fun writeEncrypted(dir: UniFile, name: String, picture: ByteArray): UniFile? =
        writeEncrypted(dir, name) { target, encrypted -> vaultFiles.encryptPicture(target, encrypted, picture) }

    private suspend fun writeEncrypted(
        dir: UniFile,
        name: String,
        write: (UniFile, EncryptedDownload) -> Unit,
    ): UniFile? {
        val encrypted = vault.newKeys()?.let(::EncryptedDownload) ?: return null
        try {
            val made = encrypter.workOn(dir, encrypted.name) { target ->
                write(target, encrypted)
                true
            } ?: return null
            // One from before this, or the one this is to replace.
            dir.findFile(name + SUFFIX)?.delete()
            if (!made.renameTo(name + SUFFIX)) {
                made.delete()
                throw IOException("Could not name the picture")
            }
            vault.noteFinished(encrypted.ready)
        } finally {
            encrypted.keys.wipe()
        }
        return dir.findFile(name + SUFFIX)
    }

    private suspend fun writeDecrypted(dir: UniFile, name: String, file: UniFile): UniFile? {
        // Left by one cut short, or another picture of the user's.
        dir.findFile(name)?.let { there -> return there.takeIf { vaultFiles.holds(file, it) } }
        val made = decrypt(file, dir, onBytes = {}) ?: return null
        if (!made.renameTo(name)) {
            made.delete()
            throw IOException("Could not name the picture")
        }
        return dir.findFile(name)
    }

    override fun write(
        directory: UniFile,
        name: String,
        existing: UniFile?,
        episodeUrl: String?,
        picture: InputStream,
    ): UniFile {
        val isToEncrypt = if (episodeUrl != null) {
            isEncrypted(currentUrlOf(episodeUrl))
        } else {
            directory.listFiles().orEmpty().any(::isEncryptedVideo)
        }
        val plainName = existing?.name?.removeSuffix(SUFFIX) ?: name
        val bytes = picture.readBytes()
        val encrypted = if (isToEncrypt && Format.isPictureName(plainName)) {
            runBlocking { writeEncrypted(directory, plainName, bytes) }
        } else {
            null
        }
        if (encrypted != null) {
            existing?.takeUnless(VaultFiles::isEncrypted)?.delete()
            return encrypted
        }
        // Until there is a key to be had.
        if (isToEncrypt) isAnyPictureLeft.set(true)
        val target = existing?.takeUnless(VaultFiles::isEncrypted)
            ?: directory.createFile(plainName)
            ?: throw IOException("Could not create the picture")
        target.openOutputStream().use { it.write(bytes) }
        existing?.takeIf(VaultFiles::isEncrypted)?.delete()
        return target
    }

    /** Whether one could not be encrypted, as the vault was closed. */
    internal val isAnyPictureLeft = AtomicBoolean()

    /** For those from before pictures were changed along, or where that was cut short. */
    internal suspend fun changeAllPictures() {
        var isAnyChanged = false
        animeRepository.getAllBySourceId(LocalSource.ID).forEach { anime ->
            if (episodeRepository.getEpisodeByAnimeId(anime.id).any { isEncrypted(it.url) }) {
                isAnyChanged = changePictures(anime) || isAnyChanged
            }
        }
        // Their frames can still be there, under names that nothing says any more.
        if (isAnyChanged) videoFrameCache.clear()
    }

    /**
     * Every encrypted file in the folders of the local source, for giving them another password.
     * By looking, as Vidi need not have looked into all of them, or can have been told to forget
     * what was there.
     */
    internal fun findEncrypted(): List<EncryptedDownloadFinder.Found> {
        val roots = fileSystem.getRoots()
        val found = ArrayList<EncryptedDownloadFinder.Found>()
        var isAllRead = null !in roots
        fun lookInto(dir: UniFile) {
            // AM (ONE_QUERY_FOR_A_FOLDER)
            val children = fileSystem.list(dir)
            if (children == null) {
                isAllRead = false
                return
            }
            for (child in children) {
                val file = child.file
                val name = file.name.orEmpty()
                when {
                    child.isDirectory -> if (!name.startsWith('.') || name == THUMBNAIL_DIR) lookInto(file)
                    VaultFiles.isEncrypted(file) ->
                        found += EncryptedDownloadFinder.Found(
                            sourceDir = dir,
                            dir = dir,
                            name = plain(name),
                            file = file,
                            isLocal = true,
                        )
                }
            }
        }
        roots.filterNotNull().forEach(::lookInto)
        // What cannot be looked into now can still need the password there was before.
        if (!isAllRead) vault.keepOldPasswords()
        return found
            .mapNotNull { file -> vaultFiles.headerOf(file.file)?.let { file to it } }
            // One that came with a password of its own keeps that, unless the user wants theirs on all.
            .filter { (_, header) -> vault.overwritesOthers || !vault.isOthers(header) }
            // A folder the user has granted can be one of the others, or in it.
            .distinctBy { (file, header) -> Triple(vault.idOf(header), file.name, file.file.lastModified()) }
            .map { (file, _) -> file }
    }

    // --- Names ----------------------------------------------------------------------
    // AM (LOCAL_NAMES) -->

    /** The url of the folder that what is at [url] is in, or null for the user's own. */
    private fun folderOf(url: String): String? = url.substringBeforeLast('/', "").ifEmpty { null }

    /**
     * Has [dir] say what [new], hidden names, stand for. That comes before anything is given
     * one. False if it cannot, and then nothing is to be.
     */
    private suspend fun keepNames(dir: UniFile, new: Map<String, String>): Boolean {
        val there = dir.findFile(LocalNames.FILE_NAME)
        val old = if (there == null) emptyMap() else names.namesIn(there) ?: return false
        val inUse = dir.listFiles().orEmpty().mapTo(HashSet()) { plain(it.name.orEmpty()) } + dir.name.orEmpty()
        val bytes = names.bytesOf(old.filterKeys { it in inUse } + new)
        writeEncrypted(dir, plain(LocalNames.FILE_NAME)) { target, encrypted ->
            vaultFiles.encryptBytes(target, encrypted, bytes)
        } ?: return false
        names.note(new)
        return true
    }

    /**
     * Has the names of all encrypted ones be hidden or not, as is set. What it comes to is
     * worked out each time, so it can stop anywhere: false if it did, as [mayGoOn] did not let
     * it do the next of [ids].
     */
    internal suspend fun followNames(ids: List<Long>, mayGoOn: suspend (Long) -> Boolean): Boolean {
        for (id in ids) {
            if (!mayGoOn(id)) return false
            val anime = animeRepository.getAnimeById(id)
            try {
                followNames(anime)
                followFolders(anime.url)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "LOCAL_NAMES could not rename what is in ${anime.title}" }
            }
        }
        return true
    }

    /** The entries [followNames] goes through: folders after those that are in them. */
    internal suspend fun entriesToName(): List<Long> = animeRepository.getAllBySourceId(LocalSource.ID)
        .sortedByDescending { anime -> anime.url.count { it == '/' } }
        .map { it.id }

    private suspend fun followNames(anime: Anime) {
        if (trashIndex.isLocalTrashed(anime.url)) return
        val isToHide = HiddenName.EPISODE in vault.hiddenDownloadNames
        val changing = episodeRepository.getEpisodeByAnimeId(anime.id).filter { episode ->
            isEncrypted(episode.url) && !trashIndex.isLocalTrashed(episode.url) &&
                names.isHidden(episode.url.substringAfterLast('/')) != isToHide
        }
        if (changing.isEmpty()) return
        val dir = fileSystem.getAnimeDirectory(anime.url) ?: return
        val files = dir.listFiles().orEmpty().associateBy { it.name.orEmpty() }
        names.learn(dir, files.values.toList())
        val newNames = changing.map { it.url.substringAfterLast('/') }.filter { it in files }
            .associateWith { if (isToHide) VaultFiles.hiddenName() + SUFFIX else names.realNameOf(it) }
            // Not what is not known.
            .filterValues { names.isHidden(it) == isToHide }
        if (isToHide) {
            if (newNames.isEmpty()) return
            if (!keepNames(dir, newNames.entries.associate { plain(it.value) to plain(it.key) })) return
        }
        newNames.forEach { (name, newName) -> move("${anime.url}/$name", newName) }
        changePictures(anime)
        forgetNames(dir)
    }

    /** Has the folder at [url], and those that is in, be called what they are to be. */
    private suspend fun followFolders(url: String) {
        var current: String? = url
        try {
            while (current != null && !fileSystem.isGrantedFolder(current)) current = folderOf(followFolder(current))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // It stays as it is. What is in it is done.
            logcat(LogPriority.ERROR, e) { "LOCAL_NAMES could not rename a folder" }
        }
    }

    /** What it is at after that. */
    private suspend fun followFolder(url: String): String {
        val (_, dir) = fileSystem.findWithParent(url)?.takeIf { (_, dir) -> dir.isDirectory } ?: return url
        val name = dir.name ?: return url
        val children = fileSystem.list(dir).orEmpty()
        val part = if (animeRepository.getAnimeByUrlAndSourceId(url, LocalSource.ID) != null) {
            HiddenName.ENTRY
        } else {
            // Only there to hold entries, as that of a source is.
            HiddenName.SOURCE
        }
        val isToHide = part in vault.hiddenDownloadNames && isAllEncrypted(children)
        if (isToHide == names.isHidden(name)) {
            forgetNames(dir)
            return url
        }
        // What is in the trash is known by where it is, and a download by where it goes.
        val isBusy = children.any { it.file.name.orEmpty().endsWith(Downloader.TMP_DIR_SUFFIX) }
        if (isBusy || isAnyTrashed(url)) return url
        names.learn(dir)
        val newName = if (isToHide) VaultFiles.hiddenName() else names.realNameOf(name)
        if (names.isHidden(newName) != isToHide) return url
        if (isToHide && !keepNames(dir, mapOf(newName to name))) {
            // AM (KEYS_SET_ASIDE)
            if (!vault.isOpen.value) foldersLeft += url
            return url
        }
        val newUrl = move(url, newName) ?: return url
        fileSystem.findWithParent(newUrl)?.let { (_, now) -> forgetNames(now) }
        return newUrl
    }

    /** Whether there are videos in a folder of [children], and none that can be played without a key. */
    private fun isAllEncrypted(children: List<LocalSourceFileSystem.Listed>): Boolean {
        val shown = children.filterNot { it.file.name.orEmpty().startsWith('.') }
        val (folders, files) = shown.partition { it.isDirectory }
        val videos = files.map { it.file }.filter(Format::isSupported)
        return (videos.isNotEmpty() || folders.isNotEmpty()) &&
            videos.all(VaultFiles::isEncrypted) && folders.all { names.isHidden(it.file.name.orEmpty()) }
    }

    private suspend fun isAnyTrashed(url: String): Boolean = animesAt(url).any { anime ->
        trashIndex.isLocalTrashed(anime.url) ||
            episodeRepository.getEpisodeByAnimeId(anime.id)
                .any { isAt(it.url, url) && trashIndex.isLocalTrashed(it.url) }
    }

    /** Does away with what [dir] says of hidden names once there are none. */
    private fun forgetNames(dir: UniFile) {
        if (names.isHidden(dir.name.orEmpty())) return
        val files = dir.listFiles().orEmpty()
        if (files.none { names.isHidden(it.name.orEmpty()) }) {
            files.firstOrNull { it.name == LocalNames.FILE_NAME }?.delete()
        }
    }

    // --- Moving -----------------------------------------------------------------------

    private fun isAt(url: String, place: String): Boolean = url == place || url.startsWith("$place/")

    /** The entries at [url] or in it, or that what is there is an episode of. */
    private suspend fun animesAt(url: String): List<Anime> =
        animeRepository.getAllBySourceId(LocalSource.ID).filter { isAt(it.url, url) || it.url == folderOf(url) }

    /** Calls the file or folder at [url] [newName], and gives where it is then, or null if it stays. */
    private suspend fun move(url: String, newName: String): String? {
        finishMove()
        val (parent, file) = fileSystem.findWithParent(url) ?: return null
        if (parent.findFile(newName) != null) return null
        val newUrl = listOfNotNull(folderOf(url), newName).joinToString("/")
        val before = filesIn(file).mapValues { (_, there) -> there.uri }
        names.beginMove(url, newUrl)
        // Not every storage says so when it is done.
        val isDone = file.renameTo(newName)
        val now = parent.findFile(newName)
        if (now == null) {
            names.endMove()
            if (isDone) throw IOException("It is not there under its new name")
            return null
        }
        finishMove(url, newUrl, before, filesIn(now))
        return newUrl
    }

    /** Has what is known of a file follow it, where that was cut short. */
    internal suspend fun finishMove() {
        val (url, newUrl) = names.unfinishedMove() ?: return
        val now = fileSystem.findWithParent(newUrl)?.second ?: return names.endMove()
        finishMove(url, newUrl, emptyMap(), filesIn(now))
    }

    private suspend fun finishMove(url: String, newUrl: String, before: Map<String, Uri>, now: Map<String, UniFile>) {
        val places = before.mapNotNull { (path, old) -> now[path]?.let { old to it.uri } }.toMap()
        vaultFiles.moved(places)
        val byAddress = places.entries.associate { (old, new) -> old.toString() to new.toString() }
        fun newUrlOf(old: String) = newUrl + old.removePrefix(url)
        for (anime in animesAt(url)) {
            // The entry last, as it is how they are found if this is cut short again.
            val episodes = episodeRepository.getEpisodeByAnimeId(anime.id).filter { isAt(it.url, url) }
            names.noteMoved(episodes.associate { it.url to newUrlOf(it.url) })
            episodeRepository.updateAll(
                episodes.map { episode ->
                    val preview = episode.previewUrl
                    val file = now[episode.url.removePrefix(url)]
                    EpisodeUpdate(
                        id = episode.id,
                        url = newUrlOf(episode.url),
                        previewUrl = when {
                            preview == null -> null
                            !VideoFrameUrl.isFrameUrl(preview) -> byAddress[preview]
                            else -> file?.let { VideoFrameUrl.ofFile(it.uri, it.lastModified()) }
                        },
                    )
                },
            )
            if (!isAt(anime.url, url)) continue
            names.noteMoved(mapOf(anime.url to newUrlOf(anime.url)))
            val place = anime.url.removePrefix(url)
            fun pictureOf(address: String?, title: String): String? = when {
                address == null -> null
                before.isNotEmpty() -> byAddress[address]
                // Cut short, so nothing says any more where that was.
                else -> findPicture(now.filterKeys { it.substringBeforeLast('/') == place }.values.toList(), title)
                    ?.uri?.toString()
            }
            animeRepository.update(
                AnimeUpdate(
                    id = anime.id,
                    url = newUrlOf(anime.url),
                    thumbnailUrl = pictureOf(anime.thumbnailUrl, "cover"),
                    backgroundUrl = pictureOf(anime.backgroundUrl, "background"),
                ),
            )
        }
        names.endMove()
    }

    /** [file], and all that is in it if it is a folder, by where in it that is. */
    private fun filesIn(
        file: UniFile,
        path: String = "",
        isDirectory: Boolean = file.isDirectory,
    ): Map<String, UniFile> {
        val all = HashMap<String, UniFile>()
        all[path] = file
        if (isDirectory) {
            fileSystem.list(file).orEmpty()
                .forEach { all += filesIn(it.file, "$path/${it.file.name}", it.isDirectory) }
        }
        return all
    }
    // <-- AM (LOCAL_NAMES)

    companion object {
        private const val SUFFIX = ".${AgeFile.EXTENSION}"

        // As LocalEpisodeThumbnailManager has them.
        private const val THUMBNAIL_DIR = ".thumbnails"
        private const val THUMBNAIL_SUFFIX = "-thumbnail"

        /** Left free when a second copy is made: 200 MB. */
        private const val SPARE_SPACE = 200L * 1024 * 1024

        /** [fileName] without what an encrypted one ends in. */
        fun plain(fileName: String): String = fileName.removeSuffix(SUFFIX)

        /** Whether the local episode at [url] is, which its name says. */
        fun isEncrypted(url: String): Boolean = url.endsWith(SUFFIX)

        /** What the local episode at [url] is at once it has been encrypted, or decrypted if it is. */
        fun counterpartOf(url: String): String = if (isEncrypted(url)) url.removeSuffix(SUFFIX) else url + SUFFIX

        /** Whether there is a video in it to encrypt, and not where to get one. */
        fun canChange(url: String): Boolean = isEncrypted(url) || Format.isVideo(url.substringAfterLast('.', ""))
    }
}
// <-- AM (ENCRYPT_ONE)
