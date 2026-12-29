// AY -->
package tachiyomi.source.local.image

import android.content.Context
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.util.storage.DiskUtil
import tachiyomi.source.local.io.Format
import tachiyomi.source.local.io.LocalSourceFileSystem
import java.io.InputStream

private const val DEFAULT_BACKGROUND_NAME = "background.jpg"

@Inject
@SingleIn(AppScope::class)
class LocalBackgroundManager(
    private val context: Context,
    private val fileSystem: LocalSourceFileSystem,
    // AM (ENCRYPT_ONE)
    private val pictures: LocalPictures,
) {

    fun find(animeUrl: String): UniFile? {
        return fileSystem.getFilesInAnimeDirectory(animeUrl)
            // Get all file whose names start with 'background'
            // AM (ONE_QUERY_FOR_A_FOLDER): by name first, see LocalCoverManager.find.
            .filter { Format.pictureTitleOf(it).equals("background", ignoreCase = true) && !it.isDirectory }
            // Get the first actual image
            .firstOrNull(Format::isPicture)
    }

    fun update(anime: SAnime, inputStream: InputStream): UniFile? {
        val directory = fileSystem.getAnimeDirectory(anime.url)
        if (directory == null) {
            inputStream.close()
            return null
        }

        // AM (ENCRYPT_ONE)
        val targetFile = inputStream.use {
            pictures.write(directory, DEFAULT_BACKGROUND_NAME, find(anime.url), null, it)
        }

        DiskUtil.createNoMediaFile(directory, context)

        anime.background_url = targetFile.uri.toString()
        return targetFile
    }
}
// <-- AY
