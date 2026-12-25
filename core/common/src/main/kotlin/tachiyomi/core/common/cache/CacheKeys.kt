// AM (ENCRYPTED_CACHE) -->
package tachiyomi.core.common.cache

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The key to what Vidi keeps on this phone, in [file] in a form only this phone can open.
 *
 * It has nothing to do with the password: covers are shown and episodes streamed by what
 * has no one there to enter it, and none of this is ever moved to another phone.
 */
class CacheKeys(private val file: File) {

    private var opened: List<ByteArray>? = null
    private var unsaved: ByteArray? = null

    /** Every key there is, the one for new files last. Those that would not open may do so yet. */
    @get:Synchronized
    val all: List<ByteArray>
        get() = (opened ?: read().also { opened = it }) + listOfNotNull(unsaved)

    /** The key for new files that are to be there tomorrow, or null if the phone cannot keep one. */
    @get:Synchronized
    val lasting: ByteArray?
        get() {
            if (opened == null) opened = read()
            opened?.lastOrNull()?.let { return it }
            return make().takeIf { save(it) }?.also { opened = listOf(it) }
        }

    /** The key for new files that can be made again. At worst it is gone along with this process. */
    @get:Synchronized
    val current: ByteArray get() = lasting ?: unsaved ?: make().also { unsaved = it }

    private fun make() = ByteArray(FileCipher.KEY_SIZE).also(SecureRandom()::nextBytes)

    private fun read(): List<ByteArray> = try {
        if (file.exists()) file.readLines().mapNotNull(::open) else emptyList()
    } catch (e: IOException) {
        logcat(LogPriority.WARN, e) { "ENCRYPTED_CACHE could not read the keys" }
        emptyList()
    }

    /** After any that are there: one that did not open now can have files that depend on it. */
    private fun save(key: ByteArray): Boolean = try {
        val cipher = Cipher.getInstance(GCM).apply { init(Cipher.ENCRYPT_MODE, storeKey() ?: newStoreKey()) }
        val sealed = Base64.encodeToString(cipher.iv + cipher.doFinal(key), Base64.NO_WRAP)
        val part = File(file.path + ".part")
        part.writeText((if (file.exists()) file.readLines() else emptyList()).plus(sealed).joinToString("\n"))
        part.renameTo(file) && open(sealed).contentEquals(key)
    } catch (e: IOException) {
        logcat(LogPriority.WARN, e) { "ENCRYPTED_CACHE could not keep a key" }
        false
    } catch (e: GeneralSecurityException) {
        logcat(LogPriority.WARN, e) { "ENCRYPTED_CACHE could not keep a key" }
        false
    } catch (e: ProviderException) {
        logcat(LogPriority.WARN, e) { "ENCRYPTED_CACHE could not keep a key" }
        false
    }

    private fun open(line: String): ByteArray? = try {
        val sealed = Base64.decode(line, Base64.NO_WRAP)
        storeKey()?.let { key ->
            Cipher.getInstance(GCM)
                .apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed, 0, IV_SIZE)) }
                .doFinal(sealed, IV_SIZE, sealed.size - IV_SIZE)
        }
    } catch (e: GeneralSecurityException) {
        unopened(e)
    } catch (e: ProviderException) {
        unopened(e)
    } catch (e: IllegalArgumentException) {
        unopened(e)
    }

    private fun unopened(e: Exception): ByteArray? {
        logcat(LogPriority.WARN, e) { "ENCRYPTED_CACHE a key did not open" }
        return null
    }

    private fun storeKey(): SecretKey? =
        KeyStore.getInstance(STORE).apply { load(null) }.getKey(ALIAS, null) as SecretKey?

    private fun newStoreKey(): SecretKey {
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE).apply { init(spec) }.generateKey()
    }

    private companion object {
        const val STORE = "AndroidKeyStore"
        const val ALIAS = "vidi_cache"
        const val GCM = "AES/GCM/NoPadding"
        const val IV_SIZE = 12
    }
}
// <-- AM (ENCRYPTED_CACHE)
