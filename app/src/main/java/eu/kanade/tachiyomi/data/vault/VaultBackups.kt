// AM (ENCRYPTED_BACKUPS) -->
package eu.kanade.tachiyomi.data.vault

import android.content.Context
import android.net.Uri
import android.util.Base64
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.animiru.AMMR
import java.io.File
import java.io.FileInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.channels.Channels
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** A backup cannot be made or read before the user has entered a password. */
class BackupPasswordException(message: String) : IOException(message)

/**
 * Backups in the age format, locked with the same password as downloads. Inside is the
 * backup as it would have been, so any program that opens the format gets one that any
 * app reads.
 *
 * They are made on a schedule, with Vidi closed and nobody to ask. So what goes before a
 * backup is made while the vault is open and kept for all of them, with their key sealed
 * on this phone. That key is of no use for anything else: what is in a backup is in Vidi's
 * own storage already, and the downloads have others.
 */
@Inject
@SingleIn(AppScope::class)
class VaultBackups(
    private val context: Context,
    private val vault: Vault,
    private val device: DeviceSeal,
    private val preferences: SecurityPreferences,
) {

    /** For a backup to be written with. [passwords] go in it: see [passwordsFor]. */
    class BackupKey internal constructor(
        private val header: ByteArray,
        private val fileKey: ByteArray,
        val passwords: String,
    ) {
        /** Encrypts what is written on its way to [output]. */
        fun encrypting(output: OutputStream): OutputStream {
            // A new one each time, which is what makes each backup's encryption its own.
            val position = KeyPosition.fromByteArray(ByteArray(KeyPosition.SIZE).also(SecureRandom()::nextBytes))
            return AgeFile.writing(output, header, fileKey, position)
        }
    }

    private class Opened(val fileKey: ByteArray, val password: ByteArray)

    /** Backups the user has entered the password to, until they have been restored. */
    private val opened = ConcurrentHashMap<String, Opened>()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val making = Mutex()
    private val isStarted = AtomicBoolean()

    val isOn: Boolean get() = preferences.encryptBackups.get()

    /** Follows the password from here on, so that backups are always locked with the current one. */
    fun start() {
        if (!isStarted.compareAndSet(false, true)) return
        merge(
            vault.isOpen,
            preferences.encryptBackups.changes(),
            preferences.vaultLock.changes(),
            preferences.vaultOtherPasswords.changes(),
        )
            .onEach { if (!vault.hasPassword) forgetKey() else if (isOn) keepKey() }
            .launchIn(scope)
    }

    /** The password was wiped, or there never was one. */
    private suspend fun forgetKey() = making.withLock {
        // Unless another has been chosen since.
        if (vault.hasPassword) return@withLock
        preferences.vaultBackupFor.delete()
        preferences.vaultBackupKey.delete()
        preferences.vaultBackupHeader.delete()
        preferences.vaultBackupPasswords.delete()
    }

    /** Before the setting is turned on. False if the user did not enter a password. */
    suspend fun awaitReady(): Boolean = vault.awaitSetUp() && (isCurrent() || vault.awaitOpen() && keepKey())

    /** Null until there is one, which takes the vault having been open. */
    fun key(): BackupKey? {
        val header = preferences.vaultBackupHeader.get().takeIf { it.isNotEmpty() } ?: return null
        val fileKey = ownFileKey() ?: return null
        return BackupKey(Base64.decode(header, Base64.NO_WRAP), fileKey, preferences.vaultBackupPasswords.get())
    }

    private fun ownFileKey(): ByteArray? {
        val sealed = preferences.vaultBackupKey.get().takeIf { it.isNotEmpty() } ?: return null
        val root = MasterKey(device.open(sealed) ?: return null)
        return fileKeyOf(root).also { root.wipe() }
    }

    private fun fileKeyOf(root: MasterKey): ByteArray =
        root.use { derive(it, ByteArray(0), "vidi backup", AgeFile.FILE_KEY_SIZE) }

    /** What the key kept is for: the passwords there are, without saying anything about them. */
    private fun stamp(): String {
        val of = preferences.vaultLock.get() + preferences.vaultOtherPasswords.get().sorted().joinToString()
        val digest = MessageDigest.getInstance("SHA-256").digest(of.toByteArray())
        return Base64.encodeToString(digest, Base64.NO_WRAP)
    }

    private fun isCurrent(): Boolean = preferences.vaultBackupFor.get() == stamp()

    private suspend fun keepKey(): Boolean = withContext(Dispatchers.Default) {
        making.withLock {
            // Before the password is read: if it changes in between, this is out of date again.
            val stamp = stamp()
            if (preferences.vaultBackupFor.get() == stamp) return@withLock true
            vault.usePasswords { password, others ->
                val root = MasterKey.generate()
                try {
                    val sealed = device.trySeal(DeviceSeal.Kind.Backup, root) ?: return@usePasswords false
                    val fileKey = fileKeyOf(root)
                    val header = AgeFile.headerOf(fileKey, password, Scrypt())
                    fileKey.fill(0)
                    val passwords = passwordsFor(password, others)
                    preferences.vaultBackupFor.delete()
                    preferences.vaultBackupKey.set(sealed)
                    preferences.vaultBackupHeader.set(Base64.encodeToString(header, Base64.NO_WRAP))
                    preferences.vaultBackupPasswords.set(passwords)
                    preferences.vaultBackupFor.set(stamp)
                    true
                } finally {
                    root.wipe()
                }
            } == true
        }
    }

    /**
     * The [others] a backup brings along, for the files they open. Locked with [password]
     * once more, as this waits on the phone for a backup to be made.
     */
    private fun passwordsFor(password: ByteArray, others: List<ByteArray>): String {
        val key = MasterKey.generate()
        val lock = PasswordLock.create(key, password).toByteArray()
        val list = others.joinToString("\n") { Base64.encodeToString(it, Base64.NO_WRAP) }.toByteArray()
        val sealed = key.use { seal(it, list) }
        key.wipe()
        list.fill(0)
        return Base64.encodeToString(lock, Base64.NO_WRAP) + "." + Base64.encodeToString(sealed, Base64.NO_WRAP)
    }

    /** What [passwordsFor] was given, or null where [password] is not the one. */
    private fun passwordsIn(passwords: String, password: ByteArray): List<ByteArray>? {
        val (lock, sealed) = passwords.split('.').map { Base64.decode(it, Base64.NO_WRAP) }
        val key = PasswordLock.fromByteArray(lock).open(password) ?: return null
        val list = key.use { unseal(it, sealed) } ?: return null
        key.wipe()
        return String(list).lines().filter { it.isNotEmpty() }.map { Base64.decode(it, Base64.NO_WRAP) }
    }

    // --- Reading ----------------------------------------------------------------

    /** Whether the backup at [uri] can be read, having asked for its password if it has one. */
    suspend fun awaitReadable(uri: Uri): Boolean = withContext(Dispatchers.IO) {
        val input = context.contentResolver.openInputStream(uri) ?: return@withContext false
        val copy = input.buffered().use { if (isEncrypted(it)) copyOf(it) else null } ?: return@withContext true
        val file = try {
            FileInputStream(copy).channel.use(AgeFile::read)
        } finally {
            copy.delete()
        }
        if (fileKeyFor(file) != null) return@withContext true
        if (!file.hasPassword) return@withContext false
        val scrypt = Scrypt()
        val isKnown = vault.usePasswords { password, others ->
            (listOf(password) + others).any { unlock(file, it, scrypt) }
        }
        isKnown == true || vault.askForBackup { entered ->
            withContext(Dispatchers.Default) {
                val password = entered.toByteArray()
                unlock(file, password, scrypt).also { password.fill(0) }
            }
        }
    }

    private fun unlock(file: AgeFile, password: ByteArray, scrypt: Scrypt): Boolean {
        val fileKey = file.unlock(password, scrypt) ?: return false
        opened[idOf(file)] = Opened(fileKey, password.copyOf())
        return true
    }

    private fun idOf(file: AgeFile): String = Base64.encodeToString(file.position.toByteArray(), Base64.NO_WRAP)

    private fun fileKeyFor(file: AgeFile): ByteArray? =
        opened[idOf(file)]?.fileKey?.copyOf() ?: ownFileKey()?.takeIf(file::isKey)

    /** What is in [input], decrypted if it is encrypted. Takes [awaitReadable] if made elsewhere. */
    fun open(input: InputStream): InputStream {
        val buffered = input.buffered()
        if (!isEncrypted(buffered)) return buffered
        // To where it can be read from anywhere in it, which not every place it can come from allows.
        val copy = copyOf(buffered)
        val channel = FileInputStream(copy).channel
        return try {
            val file = AgeFile.read(channel)
            val fileKey = fileKeyFor(file)
                ?: throw BackupPasswordException(context.stringResource(AMMR.strings.am_backup_locked))
            object : FilterInputStream(Channels.newInputStream(file.open(channel, fileKey))) {
                override fun close() {
                    super.close()
                    copy.delete()
                }
            }
        } catch (e: Throwable) {
            channel.close()
            copy.delete()
            throw e
        }
    }

    private fun isEncrypted(input: InputStream): Boolean {
        val intro = AgeFile.INTRO.toByteArray()
        input.mark(intro.size)
        val beginning = ByteArray(intro.size)
        var size = 0
        while (size < beginning.size) {
            val count = input.read(beginning, size, beginning.size - size)
            if (count < 0) break
            size += count
        }
        input.reset()
        return beginning.contentEquals(intro)
    }

    /** Still encrypted. */
    private fun copyOf(input: InputStream): File {
        val copy = File.createTempFile("backup", null, context.cacheDir)
        try {
            copy.outputStream().use(input::copyTo)
        } catch (e: IOException) {
            copy.delete()
            throw e
        }
        return copy
    }

    /**
     * Takes over the passwords of a backup that is being restored: the one it is locked
     * with, which the user has just entered, and those it brings along. Nothing for one
     * from this phone, which has them.
     */
    suspend fun adopt(passwords: String) {
        if (passwords.isEmpty()) return
        withContext(Dispatchers.Default) {
            for ((id, backup) in opened.toMap()) {
                val others = passwordsIn(passwords, backup.password) ?: continue
                vault.adopt(backup.password, others)
                opened.remove(id)
                (others + backup.password + backup.fileKey).forEach { it.fill(0) }
                return@withContext
            }
        }
    }
}
// <-- AM (ENCRYPTED_BACKUPS)
