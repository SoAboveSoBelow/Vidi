// AM (ENCRYPTED_DOWNLOADS) -->
package eu.kanade.tachiyomi.data.vault

import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Encrypts a file that is written out of order and never outlives the process: a
 * download still being put together, and the media cache.
 *
 * The key exists only here, so what a crash leaves behind is unreadable to anyone,
 * Vidi included. It hides bytes and does not detect changed ones, and writing twice to
 * one place shows how the two differ - fair for scratch, and the reason nothing kept
 * is written this way. One per file.
 */
class ScratchCipher(random: SecureRandom = SecureRandom()) {

    private val key = SecretKeySpec(ByteArray(32).also(random::nextBytes), "AES")

    /** Encrypts or decrypts, which are the same here, the [length] bytes that belong at [offset] of the file. */
    fun apply(offset: Long, bytes: ByteArray, start: Int = 0, length: Int = bytes.size - start) {
        if (length == 0) return
        val counter = ByteBuffer.allocate(BLOCK).putLong(0).putLong(offset / BLOCK).array()
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, IvParameterSpec(counter))
        cipher.update(ByteArray((offset % BLOCK).toInt()))
        cipher.doFinal(bytes, start, length, bytes, start)
    }

    private companion object {
        const val BLOCK = 16
    }
}
// <-- AM (ENCRYPTED_DOWNLOADS)
