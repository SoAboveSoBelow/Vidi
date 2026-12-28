// AM (THUMBNAIL_ON_DEMAND) -->
package eu.kanade.tachiyomi.data.coil

import android.content.Context
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.data.cache.VideoFrameCache
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.data.vault.AgeFile
import eu.kanade.tachiyomi.data.vault.VaultFiles
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okio.Buffer
import okio.FileSystem
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.source.local.image.VideoFrameUrl
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Loads a [VideoFrameUrl]: the frame halfway through a video, scaled down and
 * kept on disk.
 *
 * Reading a frame is what used to be done for a local entry's whole folder, in
 * order, after every refresh. As a fetcher it runs for the rows on screen and
 * nothing else: the image loader asks when a row is drawn, and cancels when the
 * row leaves before its turn comes - which for one still waiting on
 * [extractions] means it never starts.
 */
class VideoFrameFetcher(
    private val url: String,
    private val options: Options,
    private val frameCache: VideoFrameCache,
    private val downloadProvider: DownloadProvider,
    // AM (ENCRYPTED_DOWNLOADS)
    private val vaultFiles: VaultFiles,
) : Fetcher {

    private val context: Context get() = options.context

    override suspend fun fetch(): FetchResult {
        // AM (ENCRYPTED_DOWNLOADS): carries its own picture, which is not to be left
        // in a cache anyone could read.
        encryptedDownload()?.let { file ->
            val thumbnail = withIOContext { vaultFiles.thumbnailOf(file) ?: frameInside(file) }
                ?: throw IOException("The vault is closed, or $url has no picture")
            return toFetchResult(thumbnail)
        }
        readCache()?.let { return it }
        return extractions.withPermit {
            // Another request for the same frame may have written it while this
            // one waited.
            readCache() ?: writeCache(extractFrame())
        }
    }

    // AM (ENCRYPTED_DOWNLOADS)
    private suspend fun encryptedDownload(): UniFile? {
        val target = VideoFrameUrl.parse(url)
        return withIOContext {
            when (target) {
                is VideoFrameUrl.Target.Download -> downloadProvider.findDownload(target.sourceId, target.episodeKey)
                // By its address, which is quicker to look at than the file is.
                is VideoFrameUrl.Target.File ->
                    target.uri.takeIf { it.lastPathSegment.orEmpty().endsWith(".${AgeFile.EXTENSION}") }
                        ?.let { UniFile.fromUri(context, it) }
                null -> null
            }?.takeIf(VaultFiles::isEncrypted)
        }
    }

    // AM (ENCRYPT_ONE)
    /** For one that is a video as it was, with no picture put in it. Kept encrypted, as those are. */
    private suspend fun frameInside(file: UniFile): ByteArray? {
        if (url in unreadable || !vaultFiles.canOpen(file)) return null
        return extractions.withPermit {
            val frame = VideoFrameReader(context).read(vaultFiles.addressOf(file, VaultFiles.Part.Whole))
            if (frame == null) unreadable += url else vaultFiles.keepThumbnail(file, frame)
            frame
        }
    }

    private suspend fun extractFrame(): ByteArray {
        if (url in unreadable) throw IOException("No frame can be read for $url")
        val video = when (val target = VideoFrameUrl.parse(url)) {
            is VideoFrameUrl.Target.File -> target.uri
            is VideoFrameUrl.Target.Download ->
                downloadProvider.findDownload(target.sourceId, target.episodeKey)
                    ?.let(downloadProvider::videoFileOf)
                    ?.uri
            null -> null
        } ?: throw IOException("No video behind $url")

        currentCoroutineContext().ensureActive()
        val frame = VideoFrameReader(context).read(video)
        if (frame == null) {
            // Both readers failed on the file itself, and would again every time
            // the row came back on screen. For this process only, so a codec or
            // permission that arrives later is not locked out.
            unreadable += url
            throw IOException("No frame can be read for $url")
        }
        return frame
    }

    private fun readCache(): FetchResult? {
        if (!options.diskCachePolicy.readEnabled) return null
        return frameCache.read(url)?.let(::toFetchResult)
    }

    private fun writeCache(frame: ByteArray): FetchResult {
        if (options.diskCachePolicy.writeEnabled) frameCache.write(url, frame)
        return toFetchResult(frame)
    }

    private fun toFetchResult(frame: ByteArray): FetchResult = SourceFetchResult(
        source = ImageSource(source = Buffer().write(frame), fileSystem = FileSystem.SYSTEM),
        mimeType = MIME_TYPE,
        dataSource = DataSource.DISK,
    )

    /**
     * Makes the fetcher for a frame url however it arrives: as the plain string
     * an episode row passes, which Coil turns into its own Uri, or as the url of
     * an entry's cover, which AnimeImageFetcher hands on through [create].
     */
    class Factory(
        private val frameCacheLazy: Lazy<VideoFrameCache>,
        private val downloadProviderLazy: Lazy<DownloadProvider>,
        // AM (ENCRYPTED_DOWNLOADS)
        private val vaultFilesLazy: Lazy<VaultFiles>,
    ) : Fetcher.Factory<coil3.Uri> {

        override fun create(data: coil3.Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
            if (data.scheme != VideoFrameUrl.SCHEME) return null
            return create(data.toString(), options)
        }

        fun create(url: String, options: Options): VideoFrameFetcher =
            VideoFrameFetcher(url, options, frameCacheLazy.value, downloadProviderLazy.value, vaultFilesLazy.value)
    }

    companion object {
        /**
         * Frames read at once. Each holds a video decoder, which the player also
         * needs, and more of them only makes the first rows arrive later.
         */
        private val extractions = Semaphore(2)

        private val unreadable: MutableSet<String> = ConcurrentHashMap.newKeySet()

        private const val MIME_TYPE = "image/jpeg"
    }
}
// <-- AM (THUMBNAIL_ON_DEMAND)
