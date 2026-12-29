package eu.kanade.tachiyomi.data.coil

import androidx.core.net.toUri
import coil3.Extras
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.disk.DiskCache
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.getOrDefault
import coil3.request.Options
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.data.cache.BackgroundCache
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.coil.AnimeImageFetcher.Companion.USE_CUSTOM_COVER_KEY
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.data.vault.VaultFiles
import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.CancellationException
import logcat.LogPriority
import okhttp3.CacheControl
import okhttp3.Call
import okhttp3.Request
import okhttp3.Response
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import okio.Source
import okio.buffer
import okio.source
import tachiyomi.core.common.cache.CacheFiles
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.anime.model.Anime
import tachiyomi.domain.anime.model.AnimeCover
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.image.VideoFrameUrl
import java.io.File
import java.io.IOException

/**
 * A [Fetcher] that fetches cover image for [Anime] object.
 *
 * It uses [Anime.thumbnailUrl] if custom cover is not set by the user.
 * Disk caching for library items is handled by [CoverCache], otherwise
 * handled by Coil's [DiskCache].
 *
 * Available request parameter:
 * - [USE_CUSTOM_COVER_KEY]: Use custom cover if set by user, default is true
 */
class AnimeImageFetcher(
    private val url: String?,
    // AM (DOWNLOADS_HAVE_THEIR_PICTURES): not only of what is in the library.
    private val isKeptLazy: Lazy<Boolean>,
    private val options: Options,
    private val coverFileLazy: Lazy<File?>,
    private val customCoverFileLazy: Lazy<File>,
    private val diskCacheKeyLazy: Lazy<String>,
    private val sourceLazy: Lazy<AnimeHttpSource?>,
    private val callFactoryLazy: Lazy<Call.Factory>,
    private val imageLoader: ImageLoader,
    // AM (ENCRYPTED_CACHE)
    private val cacheFiles: CacheFiles,
    // AM (THUMBNAIL_ON_DEMAND)
    private val videoFrameFactory: VideoFrameFetcher.Factory,
    // AM (ENCRYPT_ONE)
    private val vaultFilesLazy: Lazy<VaultFiles>,
    // AM (DOWNLOADS_HAVE_THEIR_PICTURES)
    /** The url of a picture for where there is none, or it cannot be had. */
    private val otherUrlOf: suspend () -> String?,
) : Fetcher {

    private val diskCacheKey: String
        get() = diskCacheKeyLazy.value

    override suspend fun fetch(): FetchResult {
        // Use custom cover if exists
        val useCustomCover = options.extras.getOrDefault(USE_CUSTOM_COVER_KEY)
        if (useCustomCover) {
            val customCoverFile = customCoverFileLazy.value
            // AM (ENCRYPTED_CACHE): the url is what there is without a key to it.
            if (cacheFiles.isReadable(customCoverFile)) {
                return fileLoader(customCoverFile)
            }
        }

        // AM (DOWNLOADS_HAVE_THEIR_PICTURES) -->
        return try {
            fetchFromUrl()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            fetchOther() ?: throw e
        }
    }

    private suspend fun fetchOther(): FetchResult? = try {
        withIOContext { otherUrlOf() }?.let { other ->
            if (VideoFrameUrl.isFrameUrl(other)) {
                videoFrameFactory.create(other, options).fetch()
            } else {
                // Beside a local file, or in it.
                withIOContext { vaultFilesLazy.value.pictureAt(other.toUri()) }
                    ?.let(EncryptedPictureFetcher::resultOf)
                    ?: fileUriLoader(other)
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logcat(LogPriority.VERBOSE, e) { "No picture in what is downloaded either" }
        null
    }

    private suspend fun fetchFromUrl(): FetchResult {
        // <-- AM (DOWNLOADS_HAVE_THEIR_PICTURES)
        // diskCacheKey is thumbnail_url
        if (url == null) error("No cover specified")
        val type = getResourceType(url)
        // AM (ENCRYPT_ONE)
        if (type == Type.File || type == Type.URI) {
            withIOContext { vaultFilesLazy.value.pictureAt(url.toUri()) }
                ?.let { return EncryptedPictureFetcher.resultOf(it) }
        }
        return when (type) {
            Type.File -> fileLoader(File(url.substringAfter("file://")))
            Type.URI -> fileUriLoader(url)
            Type.URL -> httpLoader()
            // AM (THUMBNAIL_ON_DEMAND)
            Type.VideoFrame -> videoFrameFactory.create(url, options).fetch()
            null -> error("Invalid image")
        }
    }

    private fun fileLoader(file: File): FetchResult {
        return SourceFetchResult(
            source = ImageSource(
                file = file.toOkioPath(),
                // AM (ENCRYPTED_CACHE)
                fileSystem = cacheFiles.fileSystem,
                diskCacheKey = diskCacheKey,
            ),
            mimeType = "image/*",
            dataSource = DataSource.DISK,
        )
    }

    private fun fileUriLoader(uri: String): FetchResult {
        val source = UniFile.fromUri(options.context, uri.toUri())!!
            .openInputStream()
            .source()
            .buffer()
        return SourceFetchResult(
            source = ImageSource(source = source, fileSystem = FileSystem.SYSTEM),
            mimeType = "image/*",
            dataSource = DataSource.DISK,
        )
    }

    private suspend fun httpLoader(): FetchResult {
        // AM (DOWNLOADS_HAVE_THEIR_PICTURES): one that has been kept is there for whoever asks,
        // also where nothing says what it was kept for.
        val coverCacheFile = coverFileLazy.value
        // AM (ENCRYPTED_CACHE)
        if (
            coverCacheFile != null && options.diskCachePolicy.readEnabled &&
            withIOContext { cacheFiles.isReadable(coverCacheFile) }
        ) {
            return fileLoader(coverCacheFile)
        }
        // Only cache separately if it's a library item, or has downloads
        val libraryCoverCacheFile = if (isKeptLazy.value) {
            coverCacheFile ?: error("No cover specified")
        } else {
            null
        }

        var snapshot = readFromDiskCache()
        try {
            // Fetch from disk cache
            if (snapshot != null) {
                val snapshotCoverCache = moveSnapshotToCoverCache(snapshot, libraryCoverCacheFile)
                if (snapshotCoverCache != null) {
                    // Read from cover cache after added to library
                    return fileLoader(snapshotCoverCache)
                }

                // Read from snapshot
                return SourceFetchResult(
                    source = snapshot.toImageSource(),
                    mimeType = "image/*",
                    dataSource = DataSource.DISK,
                )
            }

            // Fetch from network
            val response = executeNetworkRequest()
            val responseBody = checkNotNull(response.body) { "Null response source" }
            try {
                // Read from cover cache after library anime cover updated
                val responseCoverCache = writeResponseToCoverCache(response, libraryCoverCacheFile)
                if (responseCoverCache != null) {
                    return fileLoader(responseCoverCache)
                }

                // Read from disk cache
                snapshot = writeToDiskCache(response)
                if (snapshot != null) {
                    return SourceFetchResult(
                        source = snapshot.toImageSource(),
                        mimeType = "image/*",
                        dataSource = DataSource.NETWORK,
                    )
                }

                // Read from response if cache is unused or unusable
                return SourceFetchResult(
                    source = ImageSource(source = responseBody.source(), fileSystem = FileSystem.SYSTEM),
                    mimeType = "image/*",
                    dataSource = if (response.cacheResponse != null) DataSource.DISK else DataSource.NETWORK,
                )
            } catch (e: Exception) {
                responseBody.close()
                throw e
            }
        } catch (e: Exception) {
            snapshot?.close()
            throw e
        }
    }

    private suspend fun executeNetworkRequest(): Response {
        val client = sourceLazy.value?.client ?: callFactoryLazy.value
        val response = client.newCall(newRequest()).await()
        if (!response.isSuccessful && response.code != HTTP_NOT_MODIFIED) {
            response.close()
            throw IOException(response.message)
        }
        return response
    }

    private fun newRequest(): Request {
        val request = Request.Builder().apply {
            url(url!!)

            val sourceHeaders = sourceLazy.value?.headers
            if (sourceHeaders != null) {
                headers(sourceHeaders)
            }
        }

        when {
            options.networkCachePolicy.readEnabled -> {
                // don't take up okhttp cache
                request.cacheControl(CACHE_CONTROL_NO_STORE)
            }
            else -> {
                // This causes the request to fail with a 504 Unsatisfiable Request.
                request.cacheControl(CACHE_CONTROL_NO_NETWORK_NO_CACHE)
            }
        }

        return request.build()
    }

    private fun moveSnapshotToCoverCache(snapshot: DiskCache.Snapshot, cacheFile: File?): File? {
        if (cacheFile == null) return null
        return try {
            imageLoader.diskCache?.run {
                fileSystem.source(snapshot.data).use { input ->
                    writeSourceToCoverCache(input, cacheFile)
                }
                remove(diskCacheKey)
            }
            cacheFile.takeIf { it.exists() }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to write snapshot data to cover cache ${cacheFile.name}" }
            null
        }
    }

    private fun writeResponseToCoverCache(response: Response, cacheFile: File?): File? {
        if (cacheFile == null || !options.diskCachePolicy.writeEnabled) return null
        return try {
            response.peekBody(Long.MAX_VALUE).source().use { input ->
                writeSourceToCoverCache(input, cacheFile)
            }
            cacheFile.takeIf { it.exists() }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to write response data to cover cache ${cacheFile.name}" }
            null
        }
    }

    private fun writeSourceToCoverCache(input: Source, cacheFile: File) {
        cacheFile.parentFile?.mkdirs()
        cacheFile.delete()
        try {
            // AM (ENCRYPTED_CACHE)
            cacheFiles.fileSystem.sink(cacheFile.toOkioPath()).buffer().use { output ->
                output.writeAll(input)
            }
        } catch (e: Exception) {
            cacheFile.delete()
            throw e
        }
    }

    private fun readFromDiskCache(): DiskCache.Snapshot? {
        return if (options.diskCachePolicy.readEnabled) {
            imageLoader.diskCache?.openSnapshot(diskCacheKey)
        } else {
            null
        }
    }

    private fun writeToDiskCache(
        response: Response,
    ): DiskCache.Snapshot? {
        val diskCache = imageLoader.diskCache
        val editor = diskCache?.openEditor(diskCacheKey) ?: return null
        try {
            diskCache.fileSystem.write(editor.data) {
                response.body.source().readAll(this)
            }
            return editor.commitAndOpenSnapshot()
        } catch (e: Exception) {
            try {
                editor.abort()
            } catch (ignored: Exception) {
            }
            throw e
        }
    }

    private fun DiskCache.Snapshot.toImageSource(): ImageSource {
        return ImageSource(
            file = data,
            // AM (ENCRYPTED_CACHE)
            fileSystem = cacheFiles.disposableFileSystem,
            diskCacheKey = diskCacheKey,
            closeable = this,
        )
    }

    private fun getResourceType(cover: String?): Type? {
        return when {
            cover.isNullOrEmpty() -> null
            cover.startsWith("http", true) || cover.startsWith("Custom-", true) -> Type.URL
            cover.startsWith("/") || cover.startsWith("file://") -> Type.File
            cover.startsWith("content") -> Type.URI
            // AM (THUMBNAIL_ON_DEMAND)
            VideoFrameUrl.isFrameUrl(cover) -> Type.VideoFrame
            else -> null
        }
    }

    private enum class Type {
        File,
        URI,
        URL,

        // AM (THUMBNAIL_ON_DEMAND)
        VideoFrame,
    }

    class AnimeFactory(
        private val callFactoryLazy: Lazy<Call.Factory>,
        private val coverCache: CoverCache,
        // AM (ENCRYPTED_CACHE)
        private val cacheFiles: CacheFiles,
        // AY -->
        private val backgroundCache: BackgroundCache,
        // <-- AY
        private val sourceManager: SourceManager,
        // AM (THUMBNAIL_ON_DEMAND)
        private val videoFrameFactory: VideoFrameFetcher.Factory,
        // AM (ENCRYPT_ONE)
        private val vaultFilesLazy: Lazy<VaultFiles>,
        // AM (DOWNLOADS_HAVE_THEIR_PICTURES)
        private val downloadProviderLazy: Lazy<DownloadProvider>,
        private val downloadedCoverLazy: Lazy<DownloadedCover>,
    ) : Fetcher.Factory<Anime> {

        override fun create(data: Anime, options: Options, imageLoader: ImageLoader): Fetcher {
            // AY -->
            val isBackground = options.useBackground
            val url = if (isBackground) data.backgroundUrl else data.thumbnailUrl

            val coverCacheLazy = if (isBackground) {
                lazy { backgroundCache.getBackgroundFile(url) }
            } else {
                lazy { coverCache.getCoverFile(url) }
            }

            val customCoverCacheLazy = if (isBackground) {
                lazy { backgroundCache.getCustomBackgroundFile(data.id) }
            } else {
                lazy { coverCache.getCustomCoverFile(data.id) }
            }
            // <-- AY

            return AnimeImageFetcher(
                url = url,
                isKeptLazy = lazy { data.favorite || downloadProviderLazy.value.hasDownloads(data) },
                options = options,
                coverFileLazy = coverCacheLazy,
                customCoverFileLazy = customCoverCacheLazy,
                diskCacheKeyLazy = lazy { imageLoader.components.key(data, options)!! },
                sourceLazy = lazy { sourceManager.get(data.source) as? AnimeHttpSource },
                callFactoryLazy = callFactoryLazy,
                imageLoader = imageLoader,
                // AM (ENCRYPTED_CACHE)
                cacheFiles = cacheFiles,
                // AM (THUMBNAIL_ON_DEMAND)
                videoFrameFactory = videoFrameFactory,
                // AM (ENCRYPT_ONE)
                vaultFilesLazy = vaultFilesLazy,
                // AM (DOWNLOADS_HAVE_THEIR_PICTURES)
                otherUrlOf = { if (isBackground) null else downloadedCoverLazy.value.frameUrlOf(data.id, url) },
            )
        }
    }

    class AnimeCoverFactory(
        private val callFactoryLazy: Lazy<Call.Factory>,
        private val coverCache: CoverCache,
        // AM (ENCRYPTED_CACHE)
        private val cacheFiles: CacheFiles,
        private val sourceManager: SourceManager,
        // AM (THUMBNAIL_ON_DEMAND)
        private val videoFrameFactory: VideoFrameFetcher.Factory,
        // AM (ENCRYPT_ONE)
        private val vaultFilesLazy: Lazy<VaultFiles>,
        // AM (DOWNLOADS_HAVE_THEIR_PICTURES)
        private val downloadedCoverLazy: Lazy<DownloadedCover>,
    ) : Fetcher.Factory<AnimeCover> {

        override fun create(data: AnimeCover, options: Options, imageLoader: ImageLoader): Fetcher {
            return AnimeImageFetcher(
                url = data.url,
                isKeptLazy = lazyOf(data.isAnimeFavorite),
                options = options,
                coverFileLazy = lazy { coverCache.getCoverFile(data.url) },
                customCoverFileLazy = lazy { coverCache.getCustomCoverFile(data.animeId) },
                diskCacheKeyLazy = lazy { imageLoader.components.key(data, options)!! },
                sourceLazy = lazy { sourceManager.get(data.sourceId) as? AnimeHttpSource },
                callFactoryLazy = callFactoryLazy,
                imageLoader = imageLoader,
                // AM (ENCRYPTED_CACHE)
                cacheFiles = cacheFiles,
                // AM (THUMBNAIL_ON_DEMAND)
                videoFrameFactory = videoFrameFactory,
                // AM (ENCRYPT_ONE)
                vaultFilesLazy = vaultFilesLazy,
                // AM (DOWNLOADS_HAVE_THEIR_PICTURES)
                otherUrlOf = { downloadedCoverLazy.value.frameUrlOf(data.animeId, data.url) },
            )
        }
    }

    companion object {
        val USE_CUSTOM_COVER_KEY = Extras.Key(true)

        private val CACHE_CONTROL_NO_STORE = CacheControl.Builder().noStore().build()
        private val CACHE_CONTROL_NO_NETWORK_NO_CACHE = CacheControl.Builder().noCache().onlyIfCached().build()

        private const val HTTP_NOT_MODIFIED = 304
    }
}
