// AM (LOCAL_NAMES) -->
package eu.kanade.tachiyomi.data.download

import android.content.Context
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.data.vault.AgeFile
import eu.kanade.tachiyomi.data.vault.VaultFiles
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.source.local.io.LocalNames
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * What the files and folders of the local source are called whose names are hidden.
 *
 * Each folder has that in a file of its own, encrypted, so that it is still known after a
 * reinstall or on another phone. What has been read of it is kept in Vidi's own storage as
 * well, as the names are shown while the vault is closed. One is given to one file only, and
 * never again, so there is nothing here that can become wrong.
 */
@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class LocalNameStore(
    private val context: Context,
    private val vaultFiles: VaultFiles,
) : LocalNames {

    private val json = Json

    private val file get() = File(context.filesDir, FILE)
    private val moveFile get() = File(context.filesDir, MOVE_FILE)

    /** By what they are called on storage, without what an encrypted file ends in. */
    private val names: ConcurrentHashMap<String, String> by lazy {
        ConcurrentHashMap(read<Map<String, String>>(file).orEmpty())
    }

    override fun realNameOf(fileName: String): String {
        val hidden = fileName.removeSuffix(SUFFIX)
        if (!VaultFiles.isHidden(hidden)) return fileName
        val name = names[hidden] ?: return fileName
        return if (hidden.length == fileName.length) name else name + SUFFIX
    }

    override fun isHidden(fileName: String): Boolean = VaultFiles.isHidden(fileName.removeSuffix(SUFFIX))

    override fun learn(directory: UniFile, children: List<UniFile>) {
        val isAllKnown = (children + directory).none { child ->
            val hidden = child.name.orEmpty().removeSuffix(SUFFIX)
            VaultFiles.isHidden(hidden) && !names.containsKey(hidden)
        }
        if (isAllKnown) return
        try {
            directory.findFile(LocalNames.FILE_NAME)?.let(::namesIn)?.let(::note)
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "LOCAL_NAMES could not read the names in a folder" }
        }
    }

    /** What [file] says, one of [LocalNames.FILE_NAME], or null if there is no key to it now. */
    internal fun namesIn(file: UniFile): Map<String, String>? {
        val bytes = vaultFiles.readAll(file) ?: return null
        // They become names of files again.
        return json.decodeFromString<Map<String, String>>(bytes.decodeToString())
            .filter { (hidden, name) -> VaultFiles.isHidden(hidden) && name.isNotBlank() && '/' !in name }
    }

    internal fun bytesOf(names: Map<String, String>): ByteArray = json.encodeToString(names).encodeToByteArray()

    /** Keeps [new], hidden names and what they stand for. */
    @Synchronized
    internal fun note(new: Map<String, String>) {
        if (new.all { (hidden, name) -> names[hidden] == name }) return
        names += new
        write(file, names.toMap())
    }

    // --- Where things have gone ---------------------------------------------------

    /** Urls from before, for those who have looked them up before that. */
    private val moved = ConcurrentHashMap<String, String>()

    override fun currentUrlOf(url: String): String = moved[url] ?: url

    /** [urls] are what they were, and what they are now. */
    @Synchronized
    internal fun noteMoved(urls: Map<String, String>) {
        val changed = urls.filter { (old, new) -> old != new }
        if (changed.isEmpty()) return
        moved -= changed.values.toSet()
        moved.replaceAll { _, url -> changed[url] ?: url }
        moved += changed
    }

    /** Says that what is at [url] is about to be at [newUrl], in case that is cut short. */
    internal fun beginMove(url: String, newUrl: String) = write(moveFile, listOf(url, newUrl))

    internal fun endMove() {
        moveFile.delete()
    }

    /** One there was no [endMove] to. */
    internal fun unfinishedMove(): Pair<String, String>? =
        read<List<String>>(moveFile)?.takeIf { it.size == 2 }?.let { (url, newUrl) -> url to newUrl }

    private inline fun <reified T> read(file: File): T? = try {
        file.takeIf { it.exists() }?.let { json.decodeFromString<T>(it.readText()) }
    } catch (e: Exception) {
        logcat(LogPriority.ERROR, e) { "LOCAL_NAMES unreadable ${file.name}" }
        null
    }

    /** By way of another file, so that one cut short is never read as whole. */
    private inline fun <reified T> write(file: File, value: T) {
        val part = File(file.path + ".tmp")
        part.writeText(json.encodeToString(value))
        if (!part.renameTo(file)) throw IOException("could not replace ${file.name}")
    }

    private companion object {
        const val SUFFIX = ".${AgeFile.EXTENSION}"
        const val FILE = "local-names"
        const val MOVE_FILE = "local-move"
    }
}
// <-- AM (LOCAL_NAMES)
