// AY -->
package tachiyomi.source.local.io

import com.hippo.unifile.UniFile
import tachiyomi.core.common.storage.extension
import tachiyomi.core.common.storage.nameWithoutExtension

object Format {

    private val SUPPORTED_FORMATS_TYPES = listOf("avi", "flv", "mkv", "mov", "mp4", "webm", "wmv", "torrent", "age")

    // AM (ENCRYPT_ONE) -->
    private const val ENCRYPTED = "age"

    /** Whether [extension] is that of a video, rather than of what one can be inside of. */
    fun isVideo(extension: String): Boolean =
        extension.lowercase() in SUPPORTED_FORMATS_TYPES && extension.lowercase() !in setOf(ENCRYPTED, "torrent")

    /** What an episode is called by the name of its file: "Episode 1" for "Episode 1.mkv.age" too. */
    fun titleOf(file: UniFile): String {
        val title = file.nameWithoutExtension.orEmpty()
        if (!file.extension.equals(ENCRYPTED, ignoreCase = true)) return title
        return if (isVideo(title.substringAfterLast('.', ""))) title.substringBeforeLast('.') else title
    }
    // <-- AM (ENCRYPT_ONE)

    fun isSupported(file: UniFile): Boolean {
        return file.extension?.lowercase() in SUPPORTED_FORMATS_TYPES
    }
}
// <-- AY
