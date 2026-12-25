// AM (ENCRYPTED_CACHE) -->
package tachiyomi.core.common.cache

import java.security.MessageDigest
import java.security.SecureRandom
import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Encrypts one cached file, from any position in it: AES-256 in counter mode, so what is
 * encrypted is as long as what it was, but for the [header].
 *
 * It does not notice a file that has been tampered with. That is worth its price for a
 * download, but not for what can be fetched again.
 */
class FileCipher private constructor(private val key: ByteArray, val header: ByteArray) {

    /** For the bytes of the file from [position] on, not counting the header. The same both ways. */
    fun at(position: Long): Cipher {
        val counter = ByteBuffer.allocate(BLOCK_SIZE)
            .put(header, HEADER_SIZE - NONCE_SIZE, NONCE_SIZE)
            .putInt((position / BLOCK_SIZE).toInt())
        return Cipher.getInstance("AES/CTR/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(counter.array()))
            val skipped = (position % BLOCK_SIZE).toInt()
            if (skipped > 0) update(ByteArray(skipped))
        }
    }

    /** [length] bytes of [from], which are at [position] in the file, into [into]. They can be the same. */
    fun transform(position: Long, from: ByteArray, length: Int, into: ByteArray) {
        if (length > 0) at(position).doFinal(from, 0, length, into, 0)
    }

    companion object {
        const val KEY_SIZE = 32

        private const val BLOCK_SIZE = 16
        private const val NONCE_SIZE = 12
        private const val KEY_ID_SIZE = 4
        private val MAGIC = "VIDICCH1".toByteArray()

        val HEADER_SIZE = MAGIC.size + KEY_ID_SIZE + NONCE_SIZE

        /** For a new file. */
        fun new(key: ByteArray): FileCipher {
            val nonce = ByteArray(NONCE_SIZE).also(SecureRandom()::nextBytes)
            return FileCipher(key, MAGIC + idOf(key) + nonce)
        }

        /** Whether a file that begins with [start] is an encrypted one. */
        fun isHeader(start: ByteArray): Boolean =
            start.size >= HEADER_SIZE && start.copyOf(MAGIC.size).contentEquals(MAGIC)

        /** For the file that begins with [header], or null if none of [keys] is its. */
        fun of(header: ByteArray, keys: List<ByteArray>): FileCipher? {
            val id = header.copyOfRange(MAGIC.size, MAGIC.size + KEY_ID_SIZE)
            return keys.firstOrNull { idOf(it).contentEquals(id) }?.let { FileCipher(it, header.copyOf(HEADER_SIZE)) }
        }

        private fun idOf(key: ByteArray): ByteArray =
            MessageDigest.getInstance("SHA-256").digest("vidi cache key".toByteArray() + key).copyOf(KEY_ID_SIZE)
    }
}
// <-- AM (ENCRYPTED_CACHE)
