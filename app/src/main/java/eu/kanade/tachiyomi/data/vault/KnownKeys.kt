// AM (ENCRYPTED_DOWNLOADS) -->
package eu.kanade.tachiyomi.data.vault

import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.Base64

/**
 * The keys to files this phone did not make: from before a reinstall, or from somewhere
 * else. Working one out takes the password and most of a second, so each is done once.
 *
 * Every key is encrypted with one that comes from the master key. They are found by the
 * position in the file, which for a file made elsewhere is just a number no other has.
 */
internal class KnownKeys(private val file: File) {

    private val sealed: HashMap<String, ByteArray> by lazy {
        val bytes = if (file.exists()) file.readBytes() else ByteArray(0)
        val records = HashMap<String, ByteArray>()
        // One cut short as it was added is the last, and is left out.
        for (at in 0..bytes.size - RECORD_SIZE step RECORD_SIZE) {
            records[nameOf(bytes.copyOfRange(at, at + KeyPosition.SIZE))] =
                bytes.copyOfRange(at + KeyPosition.SIZE, at + RECORD_SIZE)
        }
        records
    }

    @Synchronized
    fun contains(position: KeyPosition): Boolean = nameOf(position.toByteArray()) in sealed

    /** The caller's to erase. Null where there is none, or [key] is not what it was kept with. */
    @Synchronized
    fun get(position: KeyPosition, key: ByteArray): ByteArray? =
        sealed[nameOf(position.toByteArray())]?.let { unseal(key, it) }

    @Synchronized
    fun put(position: KeyPosition, fileKey: ByteArray, key: ByteArray) {
        val record = seal(key, fileKey)
        sealed[nameOf(position.toByteArray())] = record
        // Added to what is there, less whatever was cut short, so nothing is ever rewritten.
        FileOutputStream(file, true).channel.use { channel ->
            channel.truncate(channel.size() / RECORD_SIZE * RECORD_SIZE)
            channel.write(ByteBuffer.wrap(position.toByteArray() + record))
        }
    }

    @Synchronized
    fun clear() {
        sealed.clear()
        file.delete()
    }

    private fun nameOf(position: ByteArray) = Base64.getEncoder().encodeToString(position)

    private companion object {
        /** Its position, and its key as [seal] leaves it. */
        const val RECORD_SIZE = KeyPosition.SIZE + 12 + AgeFile.FILE_KEY_SIZE + 16
    }
}
// <-- AM (ENCRYPTED_DOWNLOADS)
