// AM (ENCRYPTED_DATABASE) -->
package animiru.core.sqlite

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Opens Vidi's databases, which are encrypted: see [DatabaseKey]. One from before they were
 * is encrypted as it is first opened.
 *
 * With SQLite3 Multiple Ciphers, which is SQLite and does nothing else differently. All that
 * opens one of them is to come by way of this: two copies of SQLite in one process do not
 * know of each other's locks.
 */
class EncryptedSqliteDriver(context: Context) : SQLiteDriver {

    private val key = DatabaseKey(File(context.filesDir, KEY_FILE))
    private val lockFile = File(context.filesDir, "$KEY_FILE.lock")

    override fun open(fileName: String): SQLiteConnection {
        val file = File(fileName)
        val connection = NativeSqliteConnection(fileName, keyTo(file))
        try {
            // A wrong key only shows once something is read.
            connection.long("SELECT count(*) FROM sqlite_master")
            return connection
        } catch (e: Throwable) {
            connection.close()
            throw e
        }
    }

    /** Whether the database at [path] is, for one that is attached to a connection to another. */
    fun isEncrypted(path: String): Boolean = synchronized(looked) {
        if (path in looked) path !in plain else !isPlain(File(path))
    }

    /** Null if [file] is not encrypted, which is only so where it could not be. */
    private fun keyTo(file: File): ByteArray? = synchronized(looked) {
        // Another process of Vidi's can be at it as well.
        RandomAccessFile(lockFile, "rw").use { lock ->
            lock.channel.lock().use {
                val isFirst = looked.add(file.path)
                if (file.length() == 0L) {
                    plain -= file.path
                    return key.read() ?: key.make()
                }
                if (isFirst && isPlain(file)) {
                    tryToEncrypt(file)
                    if (isPlain(file)) plain += file.path
                }
                if (file.path in plain) return null
                // Making another would not open it, and hide what is wrong.
                key.read() ?: throw IOException("There is no key to ${file.name}")
            }
        }
    }

    /**
     * Not for a file there is a connection to: closing it here would have this process let go
     * of what SQLite has locked in it.
     */
    private fun isPlain(file: File): Boolean {
        if (!file.exists()) return false
        val start = ByteArray(PLAIN_START.size)
        val size = file.inputStream().use { it.read(start) }
        return size == start.size && start.contentEquals(PLAIN_START)
    }

    /** Vidi goes on with it as it is if this fails, for want of room most likely, and tries again next time. */
    private fun tryToEncrypt(file: File) {
        val part = File(file.path + PART_SUFFIX)
        try {
            encrypt(file, part)
            logcat(LogPriority.INFO) { "ENCRYPTED_DATABASE encrypted ${file.name}" }
        } catch (e: IOException) {
            logcat(LogPriority.ERROR, e) { "ENCRYPTED_DATABASE could not encrypt ${file.name}" }
        } catch (e: SQLiteException) {
            logcat(LogPriority.ERROR, e) { "ENCRYPTED_DATABASE could not encrypt ${file.name}" }
        } finally {
            deleteAllOf(part)
        }
    }

    /**
     * By way of [part], which takes the place of [file] in one step once it is whole and on
     * the disk. So at any moment there is one that opens.
     */
    private fun encrypt(file: File, part: File) {
        deleteAllOf(part)
        val key = key.read() ?: key.make()
        val before = NativeSqliteConnection(file.path, key = null).use { plain ->
            // Brings in what is in the write-ahead log, which would not belong to what comes
            // after. Not possible while there is another connection.
            val mode = plain.text("PRAGMA journal_mode = DELETE")
            if (mode != "delete") throw IOException("${file.name} is in use")
            plain.encryptInto(part.path, key)
            contentsOf(plain)
        }
        NativeSqliteConnection(part.path, key).use { encrypted ->
            val problem = encrypted.text("PRAGMA quick_check(1)")
            if (problem != "ok") throw IOException("The copy is not whole: $problem")
            if (contentsOf(encrypted) != before) throw IOException("The copy is not the same")
        }
        RandomAccessFile(part, "rw").use { it.fd.sync() }
        if (!part.renameTo(file)) throw IOException("The copy could not be put in place")
        syncFolderOf(file)
    }

    private data class Contents(val version: Long, val schemaSize: Long, val rows: Map<String, Long>)

    private fun contentsOf(connection: NativeSqliteConnection): Contents {
        val tables = ArrayList<String>()
        connection.prepare("SELECT name FROM sqlite_master WHERE type = 'table'").use {
            while (it.step()) tables += it.getText(0)
        }
        return Contents(
            version = connection.long("PRAGMA user_version"),
            schemaSize = connection.long("SELECT count(*) FROM sqlite_master"),
            rows = tables.associateWith { connection.long("SELECT count(*) FROM \"$it\"") },
        )
    }

    private fun deleteAllOf(file: File) {
        listOf("", "-journal", "-wal", "-shm").forEach { File(file.path + it).delete() }
    }

    private fun SQLiteConnection.long(sql: String): Long = prepare(sql).use {
        it.step()
        it.getLong(0)
    }

    private fun SQLiteConnection.text(sql: String): String = prepare(sql).use {
        it.step()
        it.getText(0)
    }

    private companion object {
        const val KEY_FILE = "library-key"
        const val PART_SUFFIX = ".encrypting"
        val PLAIN_START = "SQLite format 3\u0000".toByteArray()

        // Of all drivers, as the databases are the same ones.

        /** Paths there has been a look at what is there. Once is all there can be: see [isPlain]. */
        val looked = HashSet<String>()

        /** Those of them that are not encrypted. */
        val plain = HashSet<String>()
    }
}
// <-- AM (ENCRYPTED_DATABASE)
