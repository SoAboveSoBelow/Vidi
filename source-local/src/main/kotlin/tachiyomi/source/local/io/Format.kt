// AY -->
package tachiyomi.source.local.io

import com.hippo.unifile.UniFile
import tachiyomi.core.common.storage.extension
import tachiyomi.core.common.util.system.ImageUtil

object Format {

    private val SUPPORTED_FORMATS_TYPES = listOf("avi", "flv", "mkv", "mov", "mp4", "webm", "wmv", "torrent", "age")

    // AM (ENCRYPT_ONE) -->
    private const val ENCRYPTED = "age"

    /** Whether [extension] is that of a video, rather than of what one can be inside of. */
    fun isVideo(extension: String): Boolean =
        extension.lowercase() in SUPPORTED_FORMATS_TYPES && extension.lowercase() !in setOf(ENCRYPTED, "torrent")

    /** What an episode is called by the name of its file: "Episode 1" for "Episode 1.mkv.age" too. */
    fun titleOf(file: UniFile): String = titleOf(file.name.orEmpty())

    fun titleOf(fileName: String): String {
        val title = fileName.substringBeforeLast('.')
        if (!isEncrypted(fileName)) return title
        return if (isVideo(title.substringAfterLast('.', ""))) title.substringBeforeLast('.') else title
    }

    private fun isEncrypted(fileName: String): Boolean =
        fileName.substringAfterLast('.', "").equals(ENCRYPTED, ignoreCase = true)

    private val PICTURE_TYPES = setOf("avif", "gif", "heic", "heif", "jpeg", "jpg", "jxl", "png", "webp")

    /** Whether [fileName] is that of a picture, which has to say so to be told from a video once encrypted. */
    fun isPictureName(fileName: String): Boolean = fileName.substringAfterLast('.', "").lowercase() in PICTURE_TYPES

    /** Whether [fileName] is that of a picture that is encrypted: "cover.jpg.age". */
    fun isEncryptedPicture(fileName: String): Boolean =
        isEncrypted(fileName) && isPictureName(fileName.substringBeforeLast('.'))

    /** Whether [file] is a picture, encrypted or not. */
    fun isPicture(file: UniFile): Boolean =
        isEncryptedPicture(file.name.orEmpty()) || ImageUtil.isImage(file.name) { file.openInputStream() }

    /** What a picture is called: "cover" for "cover.jpg" and for "cover.jpg.age". */
    fun pictureTitleOf(file: UniFile): String {
        val name = file.name.orEmpty()
        return (if (isEncryptedPicture(name)) name.substringBeforeLast('.') else name).substringBeforeLast('.')
    }
    // <-- AM (ENCRYPT_ONE)

    fun isSupported(file: UniFile): Boolean {
        // AM (ENCRYPT_ONE)
        if (isEncryptedPicture(file.name.orEmpty()) || file.name == LocalNames.FILE_NAME) return false
        return file.extension?.lowercase() in SUPPORTED_FORMATS_TYPES
    }
}
// <-- AY
