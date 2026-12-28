// AM (ENCRYPTED_DOWNLOADS) -->
package eu.kanade.tachiyomi.data.vault

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.NonWritableChannelException
import java.nio.channels.SeekableByteChannel
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * A file encrypted with a password in the age format, age-encryption.org/v1, so that
 * any program that knows it opens what Vidi made.
 *
 * ```
 * header: the file's own key, encrypted with the password
 * nonce | the contents in pieces of 64 KiB, each checked as it is read
 * ```
 *
 * The nonce is where Vidi keeps the file's [KeyPosition]. The format wants it never to
 * repeat, which a position does not, and it lets this phone work out the file's key
 * without the password.
 */
class AgeFile private constructor(
    val position: KeyPosition,
    private val header: ByteArray,
    private val lock: Lock?,
) {
    private val start = (header.size + KeyPosition.SIZE).toLong()

    /** How the file's key is encrypted with a password. */
    private class Lock(val salt: ByteArray, val logN: Int, val sealed: ByteArray)

    /** False for one made to be opened with a key file or by its receiver, which no password does. */
    val hasPassword: Boolean get() = lock != null

    val headerSize: Int get() = header.size

    /**
     * The file's own key, or null where [password] is not the one. As slow as making a
     * header is.
     */
    fun unlock(password: ByteArray, scrypt: Scrypt): ByteArray? {
        val lock = lock ?: return null
        if (lock.logN !in 1..Scrypt.MAX_LOG_N) throw IOException("Asks for 2^${lock.logN} KiB of memory")
        val passwordKey = scrypt.derive(password, SALT_LABEL.toByteArray() + lock.salt, lock.logN)
        val fileKey = try {
            val cipher = Cipher.getInstance(CIPHER)
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(passwordKey, "ChaCha20"), IvParameterSpec(ByteArray(12)))
            cipher.doFinal(lock.sealed)
        } catch (_: AEADBadTagException) {
            return null
        } finally {
            passwordKey.fill(0)
        }
        if (!isKey(fileKey)) {
            fileKey.fill(0)
            throw IOException("The beginning of the file has been changed")
        }
        return fileKey
    }

    /** Whether [fileKey] is the file's own. Quick, and says nothing about the contents. */
    fun isKey(fileKey: ByteArray): Boolean {
        val macStart = header.lastIndexOf(' '.code.toByte())
        val mac = base64(macOf(fileKey, header.copyOf(macStart))).toByteArray()
        return MessageDigest.isEqual(mac, header.copyOfRange(macStart + 1, header.size - 1))
    }

    /**
     * The contents in the clear, readable from anywhere in them. Closing it closes [file].
     *
     * With [onDamage] a piece that is not what was written reads as nothing but zeros, and it
     * is told of. Otherwise, reading one throws.
     */
    fun open(
        file: SeekableByteChannel,
        fileKey: ByteArray,
        onDamage: (() -> Unit)? = null,
    ): SeekableByteChannel = Contents(file, start, contentKey(fileKey, position), onDamage)

    private class Contents(
        private val file: SeekableByteChannel,
        private val start: Long,
        key: ByteArray,
        private val onDamage: (() -> Unit)?,
    ) : SeekableByteChannel {
        private val key = SecretKeySpec(key, "ChaCha20").also { key.fill(0) }
        private val cipher = Cipher.getInstance(CIPHER)
        private val last: Long
        private val size: Long

        private val sealed = ByteBuffer.allocate(PIECE + TAG)
        private val piece = ByteArray(PIECE)
        private var pieceNumber = -1L
        private var pieceSize = 0
        private var at = 0L

        init {
            val length = file.size() - start
            if (length < TAG) throw IOException("The file is cut short")
            last = (length - 1) / (PIECE + TAG)
            size = length - (last + 1) * TAG
            // It alone says that it is the last, so opening it shows nothing is missing.
            load(last)
        }

        private fun load(number: Long) {
            if (number == pieceNumber) return
            pieceNumber = -1
            sealed.clear()
            file.position(start + number * (PIECE + TAG))
            while (sealed.hasRemaining()) if (file.read(sealed) < 0) break
            pieceSize = try {
                cipher.init(Cipher.DECRYPT_MODE, key, nonceOf(number, number == last))
                cipher.doFinal(sealed.array(), 0, sealed.position(), piece)
            } catch (e: GeneralSecurityException) {
                // The last is what shows that this is the key, and that the end is there.
                if (onDamage == null || number == last || sealed.position() <= TAG) {
                    throw IOException("Not this file's key, or the file has been changed", e)
                }
                onDamage()
                piece.fill(0)
                sealed.position() - TAG
            }
            pieceNumber = number
        }

        override fun read(target: ByteBuffer): Int {
            if (at >= size) return -1
            load(at / PIECE)
            val from = (at % PIECE).toInt()
            val count = minOf(target.remaining(), pieceSize - from)
            target.put(piece, from, count)
            at += count
            return count
        }

        override fun position(): Long = at

        override fun position(newPosition: Long): SeekableByteChannel = apply { at = newPosition }

        override fun size(): Long = size

        override fun isOpen(): Boolean = file.isOpen

        override fun close() {
            piece.fill(0)
            pieceNumber = -1
            file.close()
        }

        override fun write(source: ByteBuffer): Int = throw NonWritableChannelException()

        override fun truncate(size: Long): SeekableByteChannel = throw NonWritableChannelException()
    }

    private class Encrypting(
        private val output: OutputStream,
        header: ByteArray,
        fileKey: ByteArray,
        position: KeyPosition,
    ) : OutputStream() {
        private val key = contentKey(fileKey, position).let { key ->
            SecretKeySpec(key, "ChaCha20").also { key.fill(0) }
        }
        private val cipher = Cipher.getInstance(CIPHER)
        private val piece = ByteArray(PIECE)
        private var size = 0
        private var number = 0L
        private var isFinished = false

        init {
            output.write(header)
            output.write(position.toByteArray())
        }

        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            var done = 0
            while (done < len) {
                // Only once there is more: the last has to be marked as it is written.
                if (size == PIECE) writePiece(isLast = false)
                val count = minOf(len - done, PIECE - size)
                b.copyInto(piece, size, off + done, off + done + count)
                size += count
                done += count
            }
        }

        private fun writePiece(isLast: Boolean) {
            cipher.init(Cipher.ENCRYPT_MODE, key, nonceOf(number++, isLast))
            output.write(cipher.doFinal(piece, 0, size))
            size = 0
        }

        fun finish() {
            if (isFinished) return
            isFinished = true
            writePiece(isLast = true)
            piece.fill(0)
            output.flush()
        }

        override fun close() = output.use { finish() }
    }

    companion object {
        const val EXTENSION = "age"
        const val FILE_KEY_SIZE = 16

        /** Of what [headerOf] gives, whatever the password. */
        const val HEADER_SIZE = 150

        internal const val INTRO = "age-encryption.org/v1"
        private const val SALT_LABEL = "age-encryption.org/v1/scrypt"
        private const val PIECE = 64 * 1024
        private const val TAG = 16
        private const val MAX_HEADER = 4096

        /** By the name Android gives it. */
        private const val CIPHER = "ChaCha20/Poly1305/NoPadding"

        /**
         * What goes before the contents: [fileKey] encrypted with [password]. The slow
         * part of making a file, and it needs nothing of the file but its key, so it can
         * be done long before there is one.
         */
        fun headerOf(
            fileKey: ByteArray,
            password: ByteArray,
            scrypt: Scrypt,
            logN: Int = Scrypt.DEFAULT_LOG_N,
            random: SecureRandom = SecureRandom(),
        ): ByteArray {
            require(fileKey.size == FILE_KEY_SIZE)
            val salt = ByteArray(16).also(random::nextBytes)
            val passwordKey = scrypt.derive(password, SALT_LABEL.toByteArray() + salt, logN)
            // One use of a key that no other file has, which is why its nonce can be zeros.
            val cipher = Cipher.getInstance(CIPHER)
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(passwordKey, "ChaCha20"), IvParameterSpec(ByteArray(12)))
            val locked = cipher.doFinal(fileKey)
            passwordKey.fill(0)

            val header = "$INTRO\n-> scrypt ${base64(salt)} $logN\n${base64(locked)}\n---"
            return "$header ${base64(macOf(fileKey, header.toByteArray()))}\n".toByteArray()
        }

        /** Shows that [header] is as whoever had [fileKey] wrote it. */
        private fun macOf(fileKey: ByteArray, header: ByteArray): ByteArray {
            val macKey = derive(fileKey, ByteArray(0), "header")
            return Mac.getInstance("HmacSHA256")
                .apply { init(SecretKeySpec(macKey, "HmacSHA256")) }
                .doFinal(header)
                .also { macKey.fill(0) }
        }

        /** Writes [header] and then everything [contents] has, encrypted, and leaves [output] open. */
        fun write(
            output: OutputStream,
            header: ByteArray,
            fileKey: ByteArray,
            position: KeyPosition,
            contents: InputStream,
        ) {
            val encrypted = Encrypting(output, header, fileKey, position)
            contents.copyTo(encrypted, PIECE)
            encrypted.finish()
        }

        /** The same for contents that are written rather than read. Closing it closes [output]. */
        fun writing(
            output: OutputStream,
            header: ByteArray,
            fileKey: ByteArray,
            position: KeyPosition,
        ): OutputStream = Encrypting(output, header, fileKey, position)

        // AM (OPEN_ENCRYPTED_FILE)
        /** Whether [file] starts like one. */
        fun isOne(file: SeekableByteChannel): Boolean {
            val start = ByteBuffer.allocate(INTRO.length)
            file.position(0)
            while (start.hasRemaining()) if (file.read(start) < 0) return false
            return String(start.array(), Charsets.ISO_8859_1) == INTRO
        }

        fun read(file: SeekableByteChannel): AgeFile {
            val beginning = ByteBuffer.allocate(minOf(MAX_HEADER.toLong(), file.size()).toInt())
            file.position(0)
            while (beginning.hasRemaining()) if (file.read(beginning) < 0) break
            val text = String(beginning.array(), 0, beginning.position(), Charsets.ISO_8859_1)
            val end = text.indexOf("\n--- ").let { if (it < 0) it else text.indexOf('\n', it + 1) }
            if (!text.startsWith("$INTRO\n") || end < 0) throw IOException("Not an age file")
            val nonce = end + 1
            if (beginning.position() < nonce + KeyPosition.SIZE) throw IOException("The file is cut short")
            val position = KeyPosition.fromByteArray(beginning.array().copyOfRange(nonce, nonce + KeyPosition.SIZE))
            return AgeFile(position, beginning.array().copyOf(nonce), lockIn(text.substring(0, end)))
        }

        /** The password's part of [header], or null where it has none. */
        private fun lockIn(header: String): Lock? {
            val lines = header.lines()
            // A password is only ever the one way in.
            if (lines.count { it.startsWith("-> ") } != 1) return null
            val fields = lines[1].split(' ')
            if (fields.size != 4 || fields[1] != "scrypt") return null
            val logN = fields[3].toIntOrNull() ?: return null
            return try {
                val sealed = Base64.getDecoder().decode(lines[2])
                if (sealed.size != FILE_KEY_SIZE + TAG) return null
                Lock(Base64.getDecoder().decode(fields[2]), logN, sealed)
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        private fun contentKey(fileKey: ByteArray, position: KeyPosition) =
            derive(fileKey, position.toByteArray(), "payload")

        private fun nonceOf(number: Long, isLast: Boolean) = IvParameterSpec(
            ByteBuffer.allocate(12).putInt(0).putLong(number shl 8 or (if (isLast) 1 else 0)).array(),
        )

        private fun base64(bytes: ByteArray) = Base64.getEncoder().withoutPadding().encodeToString(bytes)
    }
}
// <-- AM (ENCRYPTED_DOWNLOADS)
