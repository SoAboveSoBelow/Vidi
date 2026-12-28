// AY -->
package tachiyomi.source.local.image

import android.content.Context
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.util.storage.DiskUtil
import tachiyomi.core.common.storage.nameWithoutExtension
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.source.local.io.LocalSourceFileSystem
import java.io.InputStream

private const val DEFAULT_THUMBNAIL_NAME = "thumbnail.jpg"
private const val DEFAULT_THUMBNAIL_SUFFIX = "thumbnail"

// AM (THUMBNAILS_SUBFOLDER) -->
private const val THUMBNAILS_DIR_NAME = ".thumbnails"
// <-- AM (THUMBNAILS_SUBFOLDER)

@Inject
@SingleIn(AppScope::class)
class LocalEpisodeThumbnailManager(
    private val context: Context,
    private val fileSystem: LocalSourceFileSystem,
) {

    // AM (THUMBNAILS_SUBFOLDER) -->
    /**
     * The ".thumbnails" subfolder inside the anime's directory, if there is one. Only
     * [update] makes it, for a thumbnail the user chose: the generated ones are in the
     * app's cache, so looking for one is no reason for a folder.
     */
    private fun findThumbnailsDirectory(animeDir: UniFile): UniFile? =
        animeDir.findFile(THUMBNAILS_DIR_NAME)?.takeIf { it.isDirectory }

    private fun findIn(directory: UniFile?, fileName: String): UniFile? {
        return directory?.listFiles().orEmpty()
            // Get all file whose names contain the episode name and the word 'thumbnail'
            .filter { !it.isDirectory && it.nameWithoutExtension.equals(fileName, ignoreCase = true) }
            // Get the first actual image
            .firstOrNull { ImageUtil.isImage(it.name) { it.openInputStream() } }
    }
    // <-- AM (THUMBNAILS_SUBFOLDER)

    fun find(animeUrl: String, fileName: String): UniFile? {
        val animeDir = fileSystem.getAnimeDirectory(animeUrl) ?: return null
        // AM (THUMBNAILS_SUBFOLDER) -->
        // One in the anime's root was put there by the user, and wins.
        return findIn(animeDir, fileName) ?: findIn(findThumbnailsDirectory(animeDir), fileName)
        // <-- AM (THUMBNAILS_SUBFOLDER)
    }

    // AM (PARTIAL_EPISODE_SYNC) -->

    /**
     * Batched version of a per-episode "manually-supplied thumbnail" lookup, for scanning
     * an entire episode list at once. Looking up each episode individually means listing
     * a directory fresh per lookup - fine for one episode but an O(n) directory listing
     * for each of n episodes adds up fast on a big folder. This lists the root folder and
     * .thumbnails exactly once, puts root overrides first the same way [find] does, and
     * returns a lookup keyed by lowercased "{episode name}-thumbnail" so callers can do an
     * O(1) map lookup per episode instead.
     */
    fun findExistingBatch(animeUrl: String): Map<String, UniFile> {
        val animeDir = fileSystem.getAnimeDirectory(animeUrl) ?: return emptyMap()
        val thumbnailsDir = findThumbnailsDirectory(animeDir)

        val result = mutableMapOf<String, UniFile>()

        fun keyOf(file: UniFile) = file.nameWithoutExtension.orEmpty().lowercase()
        fun isThumbnailFile(file: UniFile): Boolean {
            // AM (LOCAL_SOURCE_NO_ISFILE_STAT): !isDirectory instead of isFile
            // - see LocalCoverManager.find.
            return !file.isDirectory &&
                keyOf(file).endsWith("-$DEFAULT_THUMBNAIL_SUFFIX") &&
                ImageUtil.isImage(file.name) { file.openInputStream() }
        }

        // Only files matching the "{episode name}-thumbnail" pattern qualify, so this
        // doesn't sweep up unrelated images like cover.jpg or background.jpg.
        animeDir.listFiles().orEmpty()
            .filter(::isThumbnailFile)
            .forEach { file -> result[keyOf(file)] = file }

        val inFolder = thumbnailsDir?.listFiles()
        inFolder.orEmpty()
            .filter(::isThumbnailFile)
            .forEach { file ->
                result.getOrPut(keyOf(file)) { file }
            }
        // Left by a version that made one whether or not there was anything to put in it.
        if (inFolder != null && inFolder.all { it.name == DiskUtil.NOMEDIA_FILE }) thumbnailsDir.delete()

        return result
    }

    /** The lookup key [findExistingBatch] uses for a manually-provided thumbnail of [episodeName]. */
    fun batchKeyFor(episodeName: String): String {
        return "$episodeName-$DEFAULT_THUMBNAIL_SUFFIX".lowercase()
    }
    // <-- AM (PARTIAL_EPISODE_SYNC)

    fun update(anime: SAnime, episode: SEpisode, inputStream: InputStream): UniFile? {
        val animeDir = fileSystem.getAnimeDirectory(anime.url)
        if (animeDir == null) {
            inputStream.close()
            return null
        }

        // AM (LOCAL_THUMBNAIL_LOOKUP) -->
        // find() compares against the name with the extension stripped, so the
        // lookup key must be passed without one - otherwise it can never match
        // and a new file gets created every time instead of overwriting.
        // AM (THUMBNAILS_SUBFOLDER): over the one there is, wherever that is.
        val targetFile = find(anime.url, "${episode.name}-$DEFAULT_THUMBNAIL_SUFFIX") ?: run {
            val directory = animeDir.createDirectory(THUMBNAILS_DIR_NAME)
            val file = directory?.createFile("${episode.name}-$DEFAULT_THUMBNAIL_NAME")
            if (file == null) {
                inputStream.close()
                return null
            }
            DiskUtil.createNoMediaFile(directory, context)
            file
        }
        // <-- AM (LOCAL_THUMBNAIL_LOOKUP)

        inputStream.use { input ->
            targetFile.openOutputStream().use { output ->
                input.copyTo(output)
            }
        }

        episode.preview_url = targetFile.uri.toString()
        return targetFile
    }
}

// <-- AY
