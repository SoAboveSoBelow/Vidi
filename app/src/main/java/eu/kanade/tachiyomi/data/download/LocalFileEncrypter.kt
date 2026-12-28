// AM (ENCRYPT_ONE) -->
package eu.kanade.tachiyomi.data.download

import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.data.vault.AgeFile
import eu.kanade.tachiyomi.data.vault.EncryptedDownload
import eu.kanade.tachiyomi.data.vault.Vault
import eu.kanade.tachiyomi.data.vault.VaultFiles
import eu.kanade.tachiyomi.util.storage.DiskUtil
import tachiyomi.domain.anime.model.Anime
import tachiyomi.domain.anime.repository.AnimeRepository
import tachiyomi.domain.episode.model.Episode
import tachiyomi.domain.episode.model.EpisodeUpdate
import tachiyomi.domain.episode.repository.EpisodeRepository
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.image.VideoFrameUrl
import tachiyomi.source.local.io.Format
import tachiyomi.source.local.io.LocalSourceFileSystem
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Encrypts and decrypts files of the local source where they are.
 *
 * They are the user's own, so what goes in comes out again, byte for byte: "Episode 1.mp4" is
 * inside "Episode 1.mp4.age". Its name is what an episode here is known by, so the episode is
 * given the new one, and keeps all else there is about it.
 */
@Inject
@SingleIn(AppScope::class)
class LocalFileEncrypter(
    private val fileSystem: LocalSourceFileSystem,
    private val vault: Vault,
    private val vaultFiles: VaultFiles,
    private val encrypter: DownloadEncrypter,
    private val animeRepository: AnimeRepository,
    private val episodeRepository: EpisodeRepository,
) {

    /** What episodes were called before, for those who have looked them up before that. */
    private val renamed = ConcurrentHashMap<String, String>()

    /** What the local episode that was at [url] when Vidi looked it up is at now. */
    fun currentUrlOf(url: String): String = renamed[url] ?: url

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
        if (isEncrypted(episode.url) == isToEncrypt) {
            // Cut short with only this left to do.
            val other = if (isToEncrypt) name.removeSuffix(SUFFIX) else name + SUFFIX
            dir.findFile(other)?.takeIf { isSame(file, it, isToEncrypt) }?.delete()
            return true
        }

        val newName = if (isToEncrypt) name + SUFFIX else decryptedNameOf(file, name) ?: return false
        val there = dir.findFile(newName)
        if (there != null) {
            // It only gets that name whole. But it can also be another file of the user's.
            if (!isSame(there, file, isToEncrypt)) return false
        } else {
            val space = DiskUtil.getAvailableStorageSpace(dir)
            if (space != -1L && space < file.length() + SPARE_SPACE) return false
            val made = if (isToEncrypt) encrypt(file, dir, onBytes) else decrypt(file, dir, onBytes)
            if (made == null) return false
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
        renamed -= newUrl
        renamed.replaceAll { _, url -> if (url == episode.url) newUrl else url }
        renamed[episode.url] = newUrl
        moveTo(episode, newUrl, new)
        file.delete()
        return true
    }

    /** Whether the one of the two that [isToEncrypt] has be encrypted holds the other. */
    private fun isSame(new: UniFile, old: UniFile, isToEncrypt: Boolean): Boolean =
        if (isToEncrypt) vaultFiles.holds(new, old) else vaultFiles.holds(old, new)

    private suspend fun encrypt(file: UniFile, dir: UniFile, onBytes: (Long) -> Unit): UniFile? {
        val encrypted = vault.newKeys()?.let(::EncryptedDownload) ?: return null
        return encrypter.encryptAsItIs(encrypted, file, dir, onBytes)
    }

    private suspend fun decrypt(file: UniFile, dir: UniFile, onBytes: (Long) -> Unit): UniFile? =
        encrypter.workOn(dir, VaultFiles.hiddenName()) { target ->
            vaultFiles.decrypt(file, VaultFiles.Part.Whole, target, onBytes)
            true
        }

    /** What it was called, or if that says nothing of what kind it is, by a look at it. */
    private fun decryptedNameOf(file: UniFile, name: String): String? {
        val inner = name.removeSuffix(SUFFIX)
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

    /** Every encrypted one, for giving them another password. */
    internal suspend fun findEncrypted(): List<EncryptedDownloadFinder.Found> =
        animeRepository.getAllBySourceId(LocalSource.ID).flatMap { anime ->
            val names = episodeRepository.getEpisodeByAnimeId(anime.id).map { it.url }.filter(::isEncrypted)
                .mapTo(HashSet()) { it.substringAfterLast('/') }
            if (names.isEmpty()) return@flatMap emptyList()
            val dir = fileSystem.getAnimeDirectory(anime.url) ?: return@flatMap emptyList()
            // One that came with a password of its own keeps that.
            val files = dir.listFiles().orEmpty().filter { file ->
                file.name in names && vaultFiles.headerOf(file)?.let(vault::isOthers) == false
            }
            files.map { file ->
                EncryptedDownloadFinder.Found(
                    sourceDir = dir,
                    dir = dir,
                    name = file.name.orEmpty().removeSuffix(SUFFIX),
                    file = file,
                    isLocal = true,
                )
            }
        }

    companion object {
        private const val SUFFIX = ".${AgeFile.EXTENSION}"

        /** Left free when a second copy is made: 200 MB. */
        private const val SPARE_SPACE = 200L * 1024 * 1024

        /** Whether the local episode at [url] is, which its name says. */
        fun isEncrypted(url: String): Boolean = url.endsWith(SUFFIX)

        /** Whether there is a video in it to encrypt, and not where to get one. */
        fun canChange(url: String): Boolean = isEncrypted(url) || Format.isVideo(url.substringAfterLast('.', ""))
    }
}
// <-- AM (ENCRYPT_ONE)
