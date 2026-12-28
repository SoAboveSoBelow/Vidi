// AM (ENCRYPTED_CACHE) -->
package eu.kanade.tachiyomi.data.cache

import android.content.Context
import coil3.imageLoader
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.data.media.MediaCache
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.util.storage.cacheImageDir
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import logcat.LogPriority
import tachiyomi.core.common.cache.CacheFiles
import tachiyomi.core.common.decoy.Decoy
import tachiyomi.core.common.util.system.logcat
import java.io.File
import java.io.IOException

/**
 * Has what is already kept on this phone follow [SecurityPreferences.encryptDownloads]. New files
 * do so by themselves, see [CacheFiles].
 *
 * Covers are converted, as some were chosen by the user and are nowhere else. All else is
 * dropped if it is not encrypted and should be: it is there to be fetched again.
 */
@Inject
@SingleIn(AppScope::class)
class CacheEncryption(
    private val context: Context,
    private val cacheFiles: CacheFiles,
    private val securityPreferences: SecurityPreferences,
    private val coverCache: CoverCache,
    private val backgroundCache: BackgroundCache,
    private val videoFrameCache: VideoFrameCache,
    private val networkHelper: NetworkHelper,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun start() {
        if (cacheFiles.isOn) scope.launch { dropShared() }
        // The files are the same ones, and not the decoy's to decide on.
        if (Decoy.isActive(context)) return
        scope.launch {
            // One change after the other. One made meanwhile is seen next, and undoes what it has to.
            securityPreferences.encryptDownloads.changes().conflate().collect { isOn ->
                if (securityPreferences.isCacheEncrypted.get() != isOn) convertTo(isOn)
            }
        }
    }

    private fun convertTo(isOn: Boolean) {
        try {
            if (isOn) {
                // Without a key that lasts, covers stay as they are until the next start.
                if (!cacheFiles.canEncrypt()) return
                dropPlain()
            }
            val directories = coverCache.directories + backgroundCache.directories +
                File(context.cacheDir, EXTERNAL_ARTWORK_DIR)
            directories.forEach(cacheFiles::convertAllIn)
            securityPreferences.isCacheEncrypted.set(isOn)
        } catch (e: IOException) {
            logcat(LogPriority.WARN, e) { "ENCRYPTED_CACHE could not convert what there was" }
        }
    }

    private fun dropPlain() {
        context.imageLoader.diskCache?.clear()
        videoFrameCache.clear()
        networkHelper.client.cache?.evictAll()
        MediaCache.peek()?.dropPlain()
    }

    /** Pictures made for another app to open, which by now it has. */
    private fun dropShared() {
        context.cacheImageDir.deleteRecursively()
    }

    companion object {
        const val EXTERNAL_ARTWORK_DIR = "external_artwork"
    }
}
// <-- AM (ENCRYPTED_CACHE)
