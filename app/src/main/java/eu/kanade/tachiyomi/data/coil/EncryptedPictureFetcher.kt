// AM (ENCRYPT_ONE) -->
package eu.kanade.tachiyomi.data.coil

import androidx.core.net.toUri
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import eu.kanade.tachiyomi.data.vault.VaultFiles
import okio.Buffer
import okio.FileSystem
import tachiyomi.core.common.util.lang.withIOContext

/** Loads a picture kept next to a local video that is encrypted, and so is as well. */
class EncryptedPictureFetcher(private val read: () -> ByteArray?) : Fetcher {

    override suspend fun fetch(): FetchResult? = withIOContext { read() }?.let(::resultOf)

    /** For how an episode row asks for one. Those of entries are asked for by AnimeImageFetcher. */
    class Factory(private val vaultFilesLazy: Lazy<VaultFiles>) : Fetcher.Factory<coil3.Uri> {
        override fun create(data: coil3.Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
            if (data.scheme != "content" && data.scheme != "file") return null
            // Null from there leaves it to the next one.
            return EncryptedPictureFetcher { vaultFilesLazy.value.pictureAt(data.toString().toUri()) }
        }
    }

    companion object {
        fun resultOf(picture: ByteArray): FetchResult = SourceFetchResult(
            source = ImageSource(source = Buffer().write(picture), fileSystem = FileSystem.SYSTEM),
            mimeType = "image/*",
            dataSource = DataSource.DISK,
        )
    }
}
// <-- AM (ENCRYPT_ONE)
