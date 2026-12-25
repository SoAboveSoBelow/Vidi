// AM (ENCRYPTED_DOWNLOADS) -->
package eu.kanade.tachiyomi.data.vault

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import javax.crypto.Mac
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import java.security.GeneralSecurityException
import java.security.Key
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.ProviderException
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Date
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource

/**
 * Keeps the master key on this phone in a form only this phone can open, so that the
 * password is asked for once per phone and not once per visit.
 *
 * The keys it uses are made in the phone's own key store and cannot be taken out of
 * it. Moved anywhere else, what this returns is noise.
 */
@Inject
@SingleIn(AppScope::class)
class DeviceSeal(private val context: Context) {

    enum class Kind(internal val prefix: String) {
        /** Opens only just after the user has unlocked with their fingerprint or PIN. */
        Unlock("u:"),

        /** The same, with its key in the phone's separate security chip. */
        UnlockInChip("c:"),

        /** Opens whenever Vidi asks, for when it has no app lock to wait for. */
        Phone("p:"),

        /** For keeping in memory and nowhere else. */
        Memory("m:"),

        /**
         * Opens whenever Vidi asks, for making backups. Outlives [forget], as the password
         * being wiped is no reason to stop making them or to stop encrypting them.
         */
        Backup("b:"),
    }

    private fun seal(kind: Kind, secret: ByteArray, until: Date?): String {
        val sealed = when (kind) {
            Kind.Unlock -> sealForUnlock(secret, until)
            Kind.UnlockInChip -> sealInChip(secret, until)
            Kind.Phone -> encrypt(newKey(PHONE_KEY) { validUntil(until) }, secret)
            Kind.Memory -> encrypt(keyStore().getKey(MEMORY_KEY, null) ?: newKey(MEMORY_KEY), secret)
            Kind.Backup -> encrypt(keyStore().getKey(BACKUP_KEY, null) ?: newKey(BACKUP_KEY), secret)
        }
        return kind.prefix + Base64.encodeToString(sealed, Base64.NO_WRAP)
    }

    /**
     * Null if the phone's key store fails, which costs a password prompt and not a file.
     * Past [until] the phone will not open it again, whether or not Vidi is there to ask.
     */
    fun trySeal(kind: Kind, key: MasterKey, until: Date? = null): String? = try {
        key.use { seal(kind, it, until) }
    } catch (e: GeneralSecurityException) {
        logcat(LogPriority.WARN, e) { "ENCRYPTED_DOWNLOADS could not make a $kind seal" }
        null
    } catch (e: ProviderException) {
        logcat(LogPriority.WARN, e) { "ENCRYPTED_DOWNLOADS could not make a $kind seal" }
        null
    }

    fun kindOf(sealed: String): Kind? = Kind.entries.firstOrNull { sealed.startsWith(it.prefix) }

    /** What was sealed, or null where this phone will not open it, now or ever. */
    fun open(sealed: String): ByteArray? {
        val kind = kindOf(sealed) ?: return null
        return try {
            val bytes = Base64.decode(sealed.removePrefix(kind.prefix), Base64.NO_WRAP)
            when (kind) {
                Kind.Unlock -> openAfterUnlock(bytes)
                Kind.UnlockInChip -> decrypt(CHIP_KEY, bytes)
                Kind.Phone -> decrypt(PHONE_KEY, bytes)
                Kind.Memory -> decrypt(MEMORY_KEY, bytes)
                Kind.Backup -> decrypt(BACKUP_KEY, bytes)
            }
        } catch (e: GeneralSecurityException) {
            unopened(kind, e)
        } catch (e: ProviderException) {
            unopened(kind, e)
        } catch (e: IllegalArgumentException) {
            unopened(kind, e)
        }
    }

    /** Nothing sealed before this opens again, copies of it included. But for [Kind.Backup]. */
    fun forget() {
        try {
            keyStore().run {
                deleteEntry(UNLOCK_KEY)
                deleteEntry(CHIP_KEY)
                deleteEntry(PHONE_KEY)
                deleteEntry(MEMORY_KEY)
            }
        } catch (e: GeneralSecurityException) {
            logcat(LogPriority.WARN, e) { "ENCRYPTED_DOWNLOADS could not delete the phone's keys" }
        } catch (e: ProviderException) {
            logcat(LogPriority.WARN, e) { "ENCRYPTED_DOWNLOADS could not delete the phone's keys" }
        }
    }

    private fun unopened(kind: Kind, e: Exception): ByteArray? {
        logcat(LogPriority.WARN, e) { "ENCRYPTED_DOWNLOADS $kind seal did not open" }
        return null
    }

    // A key pair, so that sealing needs no fingerprint and only opening does. New each
    // time: one from before the screen lock was changed is of no use any more.
    private fun sealForUnlock(secret: ByteArray, until: Date?): ByteArray {
        val spec = KeyGenParameterSpec.Builder(UNLOCK_KEY, KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(2048)
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
            .afterUnlock()
            .validUntil(until)
            .build()
        val pair = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, STORE)
            .apply { initialize(spec) }
            .generateKeyPair()
        // Outside the key store, which would ask for the fingerprint here as well.
        val publicKey = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(pair.public.encoded))
        return Cipher.getInstance(OAEP).apply { init(Cipher.ENCRYPT_MODE, publicKey, oaep) }.doFinal(secret)
    }

    private fun openAfterUnlock(sealed: ByteArray): ByteArray? {
        val key = keyStore().getKey(UNLOCK_KEY, null) ?: return null
        return Cipher.getInstance(OAEP).apply { init(Cipher.DECRYPT_MODE, key, oaep) }.doFinal(sealed)
    }

    val hasChip: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)

    /**
     * Only works in the moment after an unlock, sealing as well as opening: a key pair
     * would not need that, and takes the chip many seconds to make. What it costs is
     * known to be worth having only once it has opened again.
     */
    private fun sealInChip(secret: ByteArray, until: Date?): ByteArray {
        val key = newKey(CHIP_KEY) {
            afterUnlock().validUntil(until).apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) setIsStrongBoxBacked(true)
            }
        }
        val sealed = encrypt(key, secret)
        val opened = decrypt(CHIP_KEY, sealed)
        val isSame = opened.contentEquals(secret)
        opened?.fill(0)
        if (!isSame) throw GeneralSecurityException("The security chip did not give back what it was given")
        return sealed
    }

    private fun newKey(
        alias: String,
        options: KeyGenParameterSpec.Builder.() -> KeyGenParameterSpec.Builder = { this },
    ): Key {
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .options()
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE).apply { init(spec) }.generateKey()
    }

    private fun KeyGenParameterSpec.Builder.afterUnlock() = setUserAuthenticationRequired(true).apply {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            setUserAuthenticationParameters(
                UNLOCK_VALID_SECONDS,
                KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL,
            )
        } else {
            @Suppress("DEPRECATION")
            setUserAuthenticationValidityDurationSeconds(UNLOCK_VALID_SECONDS)
        }
    }

    private fun KeyGenParameterSpec.Builder.validUntil(until: Date?) =
        apply { if (until != null) setKeyValidityForConsumptionEnd(until) }

    private fun encrypt(key: Key, secret: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(GCM).apply { init(Cipher.ENCRYPT_MODE, key) }
        return cipher.iv + cipher.doFinal(secret)
    }

    private fun decrypt(alias: String, sealed: ByteArray): ByteArray? {
        val key = keyStore().getKey(alias, null) ?: return null
        val cipher = Cipher.getInstance(GCM)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed, 0, IV_SIZE))
        return cipher.doFinal(sealed, IV_SIZE, sealed.size - IV_SIZE)
    }

    // --- App password -----------------------------------------------------------

    /**
     * [secret] made into something only this phone can make of it, the same every time. Null
     * if its key store fails.
     */
    fun bind(secret: ByteArray): ByteArray? = try {
        val key = keyStore().getKey(APP_PASSWORD_KEY, null) ?: KeyGenerator
            .getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, STORE)
            .apply { init(KeyGenParameterSpec.Builder(APP_PASSWORD_KEY, KeyProperties.PURPOSE_SIGN).build()) }
            .generateKey()
        Mac.getInstance("HmacSHA256").apply { init(key) }.doFinal(secret)
    } catch (e: GeneralSecurityException) {
        logcat(LogPriority.WARN, e) { "APP_PASSWORD the key store failed" }
        null
    } catch (e: ProviderException) {
        logcat(LogPriority.WARN, e) { "APP_PASSWORD the key store failed" }
        null
    }

    // --- Fingerprints ---------------------------------------------------------

    /** Notes the fingerprints there are now, for [haveFingerprintsChanged]. */
    fun noteFingerprints() {
        try {
            keyStore().deleteEntry(FINGERPRINT_KEY)
            newKey(FINGERPRINT_KEY) {
                setUserAuthenticationRequired(true).setInvalidatedByBiometricEnrollment(true)
            }
        } catch (e: GeneralSecurityException) {
            // With none on the phone there can be no such key, which says as much.
            logcat(LogPriority.INFO) { "ENCRYPTED_DOWNLOADS no fingerprints to note: ${e.message}" }
        } catch (e: ProviderException) {
            logcat(LogPriority.INFO) { "ENCRYPTED_DOWNLOADS no fingerprints to note: ${e.message}" }
        }
    }

    /**
     * Whether one has been added since [noteFingerprints]. The key made then is good for
     * nothing else: Android ends it when that happens.
     */
    fun haveFingerprintsChanged(): Boolean = try {
        val key = keyStore().getKey(FINGERPRINT_KEY, null)
        if (key == null) {
            // There were none. If there can be a key now, there is one.
            noteFingerprints()
            keyStore().containsAlias(FINGERPRINT_KEY)
        } else {
            Cipher.getInstance(GCM).init(Cipher.ENCRYPT_MODE, key)
            false
        }
    } catch (_: KeyPermanentlyInvalidatedException) {
        true
    } catch (e: GeneralSecurityException) {
        logcat(LogPriority.WARN, e) { "ENCRYPTED_DOWNLOADS could not check the fingerprints" }
        false
    } catch (e: ProviderException) {
        logcat(LogPriority.WARN, e) { "ENCRYPTED_DOWNLOADS could not check the fingerprints" }
        false
    }

    private fun keyStore() = KeyStore.getInstance(STORE).apply { load(null) }

    private companion object {
        const val STORE = "AndroidKeyStore"
        const val UNLOCK_KEY = "vidi_vault_unlock"
        const val CHIP_KEY = "vidi_vault_chip"
        const val PHONE_KEY = "vidi_vault_phone"
        const val MEMORY_KEY = "vidi_vault_memory"
        const val BACKUP_KEY = "vidi_vault_backup"
        const val APP_PASSWORD_KEY = "vidi_app_password"
        const val FINGERPRINT_KEY = "vidi_vault_fingerprints"
        const val OAEP = "RSA/ECB/OAEPPadding"
        const val GCM = "AES/GCM/NoPadding"
        const val IV_SIZE = 12

        /** Read straight after the unlock it is waiting for, so this only has to cover that. */
        const val UNLOCK_VALID_SECONDS = 30

        // The key store does the inner hash as SHA-1 whatever the outer one is, and
        // both ends have to say the same.
        val oaep = OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT)
    }
}
// <-- AM (ENCRYPTED_DOWNLOADS)
