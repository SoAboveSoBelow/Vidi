// AM (THUMBNAIL_ON_DEMAND) -->
package eu.kanade.tachiyomi.data.cache

import android.content.Context
import coil3.disk.DiskCache
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import logcat.LogPriority
import okio.Path.Companion.toOkioPath
import tachiyomi.core.common.cache.CacheFiles
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.storage.service.StoragePreferences
import java.io.File

/**
 * Thumbnails read out of local and downloaded videos, within the allowance set by
 * [StoragePreferences.videoFrameCacheMaxBytes].
 *
 * Apart from the image loader's own cache because a frame costs a read of the
 * video to get back, and browsing would keep evicting them.
 *
 * Coil fixes a cache's size when it opens it, so a changed allowance means opening
 * it again. Frames therefore go in and out as bytes, under one lock: nothing holds
 * a file of the cache that a reopening could take away.
 */
@Inject
@SingleIn(AppScope::class)
class VideoFrameCache(
    private val context: Context,
    private val storagePreferences: StoragePreferences,
    // AM (ENCRYPTED_CACHE)
    private val cacheFiles: CacheFiles,
) {
    private val directory: File get() = context.cacheDir.resolve(CACHE_DIR)

    private var cache: DiskCache? = null
    private var cacheMaxBytes: Long? = null
    private var isClosed = false

    // AM (DUMMY_PASSWORD)
    /** Lets go of the folder for good, for another of these to use. Nothing is found or kept from here on. */
    @Synchronized
    fun close() {
        isClosed = true
        cache?.shutdown()
        cache = null
    }

    init {
        // A lowered allowance frees the space now, not at the next write.
        storagePreferences.videoFrameCacheMaxBytes.changes()
            .onEach { applyAllowance() }
            .launchIn(CoroutineScope(SupervisorJob() + Dispatchers.IO))
    }

    @Synchronized
    fun read(key: String): ByteArray? = try {
        current()?.let { cache ->
            cache.openSnapshot(key)?.use { snapshot ->
                cache.fileSystem.read(snapshot.data) { readByteArray() }
            }
        }
    } catch (e: Exception) {
        logcat(LogPriority.WARN, e) { "Could not read a cached video frame" }
        null
    }

    @Synchronized
    fun write(key: String, frame: ByteArray) {
        try {
            val cache = current() ?: return
            val editor = cache.openEditor(key) ?: return
            try {
                cache.fileSystem.write(editor.data) { write(frame) }
                editor.commit()
            } catch (e: Exception) {
                editor.abort()
                throw e
            }
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Could not cache a video frame" }
        }
    }

    // AM (ENCRYPT_ONE)
    /** Of a video that is encrypted now. */
    @Synchronized
    fun remove(key: String) {
        try {
            current()?.remove(key)
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Could not remove a cached video frame" }
        }
    }

    // AM (ENCRYPTED_CACHE)
    @Synchronized
    fun clear() {
        try {
            current()?.clear()
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Could not clear the video frame cache" }
        }
    }

    @Synchronized
    private fun applyAllowance() {
        try {
            current()
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Could not resize the video frame cache" }
        }
    }

    /**
     * The cache at the allowance as it is set now, reopened if that has changed.
     * Null when the allowance is zero, with whatever was on disk removed.
     */
    private fun current(): DiskCache? {
        if (isClosed) return null
        val maxBytes = storagePreferences.videoFrameCacheMaxBytes.get()
        if (cacheMaxBytes == maxBytes) return cache

        cache?.shutdown()
        cache = null
        cacheMaxBytes = null
        if (maxBytes <= 0L) {
            directory.deleteRecursively()
            cacheMaxBytes = maxBytes
            return null
        }
        var opened = open(maxBytes)
        if (opened.size > maxBytes) {
            // Opening does not trim what is already there; closing does.
            opened.shutdown()
            opened = open(maxBytes)
        }
        cache = opened
        cacheMaxBytes = maxBytes
        return opened
    }

    private fun open(maxBytes: Long): DiskCache = DiskCache.Builder()
        // AM (ENCRYPTED_CACHE)
        .fileSystem(cacheFiles.disposableFileSystem)
        .directory(directory.toOkioPath())
        .maxSizeBytes(maxBytes)
        .build()

    companion object {
        private const val CACHE_DIR = "video_frames"
    }
}
// <-- AM (THUMBNAIL_ON_DEMAND)
