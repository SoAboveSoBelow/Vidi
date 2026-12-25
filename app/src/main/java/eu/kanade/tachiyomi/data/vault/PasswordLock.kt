// AM (ENCRYPTED_DOWNLOADS) -->
package eu.kanade.tachiyomi.data.vault

import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** The master key, encrypted with a password. How this phone tells whether one is right. */
class PasswordLock private constructor(private val bytes: ByteArray) {

    /** The master key, or null where [password] is not this lock's. */
    fun open(password: ByteArray): MasterKey? {
        val fields = ByteBuffer.wrap(bytes)
        val logN = fields.getInt()
        val salt = ByteArray(SALT_SIZE).also(fields::get)
        val sealed = ByteArray(fields.remaining()).also(fields::get)
        val passwordKey = Scrypt().derive(password, salt, logN)
        return try {
            unseal(passwordKey, sealed)?.let(::MasterKey)
        } finally {
            passwordKey.fill(0)
        }
    }

    fun toByteArray(): ByteArray = bytes.copyOf()

    companion object {
        private const val SALT_SIZE = 16

        fun create(
            master: MasterKey,
            password: ByteArray,
            logN: Int = Scrypt.DEFAULT_LOG_N,
            random: SecureRandom = SecureRandom(),
        ): PasswordLock {
            val salt = ByteArray(SALT_SIZE).also(random::nextBytes)
            val passwordKey = Scrypt().derive(password, salt, logN)
            val sealed = try {
                master.use { seal(passwordKey, it, random) }
            } finally {
                passwordKey.fill(0)
            }
            return PasswordLock(ByteBuffer.allocate(4).putInt(logN).array() + salt + sealed)
        }

        fun fromByteArray(bytes: ByteArray): PasswordLock = PasswordLock(bytes.copyOf())
    }
}

private const val NONCE_SIZE = 12

/** [secret] encrypted with [key], for keeping on this phone. */
internal fun seal(key: ByteArray, secret: ByteArray, random: SecureRandom = SecureRandom()): ByteArray {
    val nonce = ByteArray(NONCE_SIZE).also(random::nextBytes)
    return nonce + gcm(Cipher.ENCRYPT_MODE, key, nonce).doFinal(secret)
}

/** What [seal] was given, or null where [key] is not the one it was sealed with. */
internal fun unseal(key: ByteArray, sealed: ByteArray): ByteArray? = try {
    gcm(Cipher.DECRYPT_MODE, key, sealed.copyOf(NONCE_SIZE)).doFinal(sealed, NONCE_SIZE, sealed.size - NONCE_SIZE)
} catch (_: AEADBadTagException) {
    null
}

private fun gcm(mode: Int, key: ByteArray, nonce: ByteArray): Cipher =
    Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
    }
// <-- AM (ENCRYPTED_DOWNLOADS)
