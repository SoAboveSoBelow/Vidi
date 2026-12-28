// AM (ENCRYPTED_CACHE) -->
package tachiyomi.core.common.cache

import android.content.Context
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import logcat.LogPriority
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.Path
import okio.Path.Companion.toOkioPath
import okio.Sink
import okio.Source
import okio.buffer
import okio.cipherSink
import okio.cipherSource
import okio.sink
import tachiyomi.core.common.decoy.Decoy
import tachiyomi.core.common.util.system.logcat
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Reads and writes the files Vidi keeps for itself, encrypted if the user wants them to be.
 *
 * Whether a file is encrypted shows from the file and never from the setting. So those from
 * before it was changed go on working, and only new ones go by it.
 */
@Inject
@SingleIn(AppScope::class)
class CacheFiles(
    private val context: Context,
    private val preferences: SecurityPreferences,
) {
    // One for both Vidis: the covers they show are the same files. See Decoy.
    private val keys by lazy { CacheKeys(File(context.noBackupFilesDir, KEYS_FILE)) }

    /**
     * As for downloads. By the real setting in the decoy too, as it shares these files and
     * does not say that there is anything encrypted.
     */
    val isOn: Boolean
        get() = Decoy.realPreferences(context).getBoolean(preferences.encryptDownloads.key(), false)

    /** Whether the phone can keep a key, which is made if there is none. */
    fun canEncrypt(): Boolean = keys.lasting != null

    /** For a new file that can be made again, or null if it is not to be encrypted. */
    fun newCipher(): FileCipher? = if (isOn) FileCipher.new(keys.current) else null

    /** What [file] is encrypted with, or null if it is not. Throws if there is no key to it. */
    fun cipherOf(file: File): FileCipher? {
        val header = headerOf(file) ?: return null
        return FileCipher.of(header, keys.all) ?: throw UnreadableException(file.path)
    }

    fun isEncrypted(file: File): Boolean = headerOf(file) != null

    /** Whether there is a [file], with a key to it if it takes one. */
    fun isReadable(file: File): Boolean = try {
        file.exists() && headerOf(file)?.let { FileCipher.of(it, keys.all) != null } != false
    } catch (e: IOException) {
        logcat(LogPriority.WARN, e) { "ENCRYPTED_CACHE could not look at a file" }
        false
    }

    private fun headerOf(file: File): ByteArray? = file.inputStream().use { input ->
        val start = ByteArray(FileCipher.HEADER_SIZE)
        var size = 0
        while (size < start.size) {
            val read = input.read(start, size, start.size - size)
            if (read < 0) break
            size += read
        }
        start.copyOf(size).takeIf(FileCipher::isHeader)
    }

    class UnreadableException(path: String) : IOException("There is no key to $path")

    // --- Files that are not to be lost ------------------------------------------

    fun inputStream(file: File): InputStream = fileSystem.source(file.toOkioPath()).buffer().inputStream()

    /** Not encrypted if the key would not last, as the file is to. */
    fun outputStream(file: File): OutputStream {
        val key = if (isOn) keys.lasting else null
        val sink = file.sink()
        return (if (key != null) sink.encrypted(FileCipher.new(key)) else sink).buffer().outputStream()
    }

    /**
     * Makes [file] encrypted or not, as [isOn] says. By way of another file, so that there is
     * a whole one at any moment.
     */
    fun convert(file: File) {
        if (!file.isFile || isEncrypted(file) == isOn || !isReadable(file)) return
        val before = file.lastModified() to file.length()
        val part = File(file.path + PART_SUFFIX)
        try {
            inputStream(file).use { input -> outputStream(part).use { input.copyTo(it) } }
            // Unless there is another by now, which has gone by the setting itself.
            if ((file.lastModified() to file.length()) == before) part.renameTo(file)
        } finally {
            part.delete()
        }
    }

    /** All files right in [directory], which are not to be lost by it. */
    fun convertAllIn(directory: File) {
        directory.listFiles().orEmpty().forEach { file ->
            try {
                if (file.name.endsWith(PART_SUFFIX)) file.delete() else convert(file)
            } catch (e: IOException) {
                logcat(LogPriority.WARN, e) { "ENCRYPTED_CACHE could not convert a file" }
            }
        }
    }

    // --- File systems -------------------------------------------------------------

    /** For anything that takes one, in place of the phone's own. */
    val fileSystem: FileSystem = CacheFileSystem(isDisposable = false)

    /** For a cache that keeps its own directory: a file there is no key to is as good as gone. */
    val disposableFileSystem: FileSystem = CacheFileSystem(isDisposable = true)

    private inner class CacheFileSystem(private val isDisposable: Boolean) : ForwardingFileSystem(SYSTEM) {

        override fun source(file: Path): Source {
            val source = delegate.source(file).buffer()
            try {
                if (!source.request(FileCipher.HEADER_SIZE.toLong())) return source
                val header = source.peek().readByteArray(FileCipher.HEADER_SIZE.toLong())
                if (!FileCipher.isHeader(header)) return source
                val cipher = FileCipher.of(header, keys.all) ?: throw UnreadableException(file.toString())
                source.skip(FileCipher.HEADER_SIZE.toLong())
                return source.cipherSource(cipher.at(0))
            } catch (e: Throwable) {
                source.close()
                if (e is UnreadableException && isDisposable) {
                    delegate.delete(file)
                    throw FileNotFoundException(e.message)
                }
                throw e
            }
        }

        override fun sink(file: Path, mustCreate: Boolean): Sink {
            // Added to at its end as it goes, and it names its files by their hashes only.
            val cipher = if (file.name.startsWith(JOURNAL)) null else newCipher()
            val sink = delegate.sink(file, mustCreate)
            return if (cipher != null) sink.encrypted(cipher) else sink
        }
    }

    private fun Sink.encrypted(cipher: FileCipher): Sink = try {
        val sink = buffer()
        sink.write(cipher.header).emit()
        sink.cipherSink(cipher.at(0))
    } catch (e: Throwable) {
        close()
        throw e
    }

    private companion object {
        const val KEYS_FILE = "cache_keys"
        const val PART_SUFFIX = ".part"
        const val JOURNAL = "journal"
        val SYSTEM = FileSystem.SYSTEM
    }
}
// <-- AM (ENCRYPTED_CACHE)
