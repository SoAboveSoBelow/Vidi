// AM (ENCRYPTED_DATABASE) -->
package animiru.core.sqlite

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * What the library is encrypted with, in [file].
 *
 * Next to what it opens, and that is on purpose. It is so that a database is of no use to
 * what gathers those of any app there is. It is not in the phone's key store, and does not
 * come from anything about the phone, as then it could be gone while the library is not:
 * this goes wherever Vidi's files go. Nor has it to do with the pass key, as the library is
 * needed with no one there to enter that.
 */
internal class DatabaseKey(private val file: File) {

    /** Null where there is none yet. */
    fun read(): ByteArray? {
        if (!file.exists()) return null
        val seed = file.readBytes()
        if (seed.size != SIZE) throw IOException("${file.name} is damaged")
        return keyFrom(seed)
    }

    /** On the disk by the time this returns, as what it is for may be right after. */
    fun make(): ByteArray {
        val seed = ByteArray(SIZE).also(SecureRandom()::nextBytes)
        val part = File(file.path + ".part")
        FileOutputStream(part).use {
            it.write(seed)
            it.fd.sync()
        }
        if (!part.renameTo(file)) throw IOException("Could not keep a key to the library")
        syncFolderOf(file)
        return keyFrom(seed)
    }

    /** Not the file as it is, so that it takes knowing of Vidi to know what to do with it. */
    private fun keyFrom(seed: ByteArray): ByteArray =
        Mac.getInstance(HMAC).apply { init(SecretKeySpec(seed, HMAC)) }.doFinal(PURPOSE.toByteArray())

    private companion object {
        const val SIZE = 32
        const val HMAC = "HmacSHA256"
        const val PURPOSE = "vidi database"
    }
}

/** Until then a file that was renamed can be back under its old name after a crash. */
internal fun syncFolderOf(file: File) {
    val folder = Os.open(file.parent, OsConstants.O_RDONLY, 0)
    try {
        Os.fsync(folder)
    } catch (_: ErrnoException) {
        // Not every file system does it for a folder. Those that do not need no telling.
    } finally {
        Os.close(folder)
    }
}
// <-- AM (ENCRYPTED_DATABASE)
