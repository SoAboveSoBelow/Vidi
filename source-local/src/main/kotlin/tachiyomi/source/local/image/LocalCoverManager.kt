package tachiyomi.source.local.image

import android.content.Context
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.util.storage.DiskUtil
import tachiyomi.core.common.util.system.logcat
import tachiyomi.source.local.io.Format
import tachiyomi.source.local.io.LocalSourceFileSystem
import java.io.InputStream

private const val DEFAULT_COVER_NAME = "cover.jpg"

@Inject
@SingleIn(AppScope::class)
class LocalCoverManager(
    private val context: Context,
    private val fileSystem: LocalSourceFileSystem,
    // AM (ENCRYPT_ONE)
    private val pictures: LocalPictures,
) {

    fun find(animeUrl: String): UniFile? {
        return find(fileSystem.getFilesInAnimeDirectory(animeUrl))
    }

    // AM (LOCAL_SOURCE_SINGLE_LISTING)

    /** [find] over an already-listed [files] - see LocalSourceFileSystem.visibleChildren. */
    fun find(files: List<UniFile>): UniFile? {
        // AM (LOCAL_SOURCE_PERF_TRACE) -->
        val t0 = System.nanoTime()
        // <-- AM
        val result = files
            // Get all file whose names start with "cover".
            // AM (ONE_QUERY_FOR_A_FOLDER): by name first. isDirectory is a query for each
            // file just as isFile is (measured ~5.6 ms on SAF): only the name is listed.
            .filter { Format.pictureTitleOf(it).equals("cover", ignoreCase = true) && !it.isDirectory }
            // Get the first actual image
            .firstOrNull(Format::isPicture)
        // AM (LOCAL_SOURCE_PERF_TRACE) -->
        logcat {
            "[perf] coverManager.find over ${files.size} files: " +
                "${(System.nanoTime() - t0) / 1_000_000} ms"
        }
        // <-- AM
        return result
    }

    fun update(
        anime: SAnime,
        inputStream: InputStream,
    ): UniFile? {
        val directory = fileSystem.getAnimeDirectory(anime.url)
        if (directory == null) {
            inputStream.close()
            return null
        }

        // AM (ENCRYPT_ONE)
        val targetFile = inputStream.use { pictures.write(directory, DEFAULT_COVER_NAME, find(anime.url), null, it) }

        DiskUtil.createNoMediaFile(directory, context)

        anime.thumbnail_url = targetFile.uri.toString()
        return targetFile
    }
}
