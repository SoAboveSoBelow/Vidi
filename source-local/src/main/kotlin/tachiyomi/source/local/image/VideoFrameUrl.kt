// AM (THUMBNAIL_ON_DEMAND) -->
package tachiyomi.source.local.image

import android.net.Uri
import android.util.Base64

/**
 * An image url that means "a frame of this video".
 *
 * An episode's thumbnail is carried through the app as a url string - its row,
 * the database, the playback notification, the trash. Giving a video that has
 * no thumbnail of its own a url of this kind lets all of them ask for one the
 * way they already ask for any other, and the frame is only read out of the
 * video when something actually draws it (see VideoFrameFetcher).
 *
 * The payload is base64 rather than percent-encoded, so it holds no character a
 * url parser would interpret and reads back exactly as it was written.
 */
object VideoFrameUrl {

    const val SCHEME = "videoframe"

    private const val FILE_PREFIX = "$SCHEME://file/"
    private const val DOWNLOAD_PREFIX = "$SCHEME://download/"
    private const val SEPARATOR = '|'
    private const val BASE64_FLAGS = Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING

    sealed interface Target {
        /** A video at a known place. */
        data class File(val uri: Uri) : Target

        /** A downloaded episode, looked up when the frame is wanted. */
        data class Download(val sourceId: Long, val episodeKey: Long) : Target
    }

    /** [lastModified] is part of the url so that a replaced video gets a new frame. */
    fun ofFile(uri: Uri, lastModified: Long): String =
        FILE_PREFIX + encode("$lastModified$SEPARATOR$uri")

    /**
     * By identity rather than by location: finding a download's file lists
     * folders, which a list of episodes must not do for every row it builds.
     */
    fun ofDownload(sourceId: Long, episodeKey: Long): String =
        DOWNLOAD_PREFIX + encode("$sourceId$SEPARATOR$episodeKey")

    fun isFrameUrl(url: String): Boolean = url.startsWith("$SCHEME://")

    fun parse(url: String): Target? {
        if (url.startsWith(FILE_PREFIX)) {
            val (_, uri) = decode(url.removePrefix(FILE_PREFIX)) ?: return null
            return Target.File(Uri.parse(uri))
        }
        if (url.startsWith(DOWNLOAD_PREFIX)) {
            val (source, episode) = decode(url.removePrefix(DOWNLOAD_PREFIX)) ?: return null
            return Target.Download(
                sourceId = source.toLongOrNull() ?: return null,
                episodeKey = episode.toLongOrNull() ?: return null,
            )
        }
        return null
    }

    private fun encode(payload: String): String = Base64.encodeToString(payload.toByteArray(), BASE64_FLAGS)

    private fun decode(encoded: String): Pair<String, String>? {
        val payload = try {
            String(Base64.decode(encoded, BASE64_FLAGS))
        } catch (_: IllegalArgumentException) {
            return null
        }
        val separator = payload.indexOf(SEPARATOR)
        if (separator < 0) return null
        return payload.substring(0, separator) to payload.substring(separator + 1)
    }
}
// <-- AM (THUMBNAIL_ON_DEMAND)
