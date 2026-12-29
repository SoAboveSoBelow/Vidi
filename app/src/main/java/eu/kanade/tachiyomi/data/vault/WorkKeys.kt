// AM (KEYS_SET_ASIDE) -->
package eu.kanade.tachiyomi.data.vault

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * The keys to what is about to be encrypted, decrypted or renamed, so that it goes on once the
 * vault has closed. Those to anything else are not here, and nor is the password: a new file is
 * locked with it ahead of time.
 */
internal class WorkKeys {

    /** What some work takes: keys to [files] that are there, and to [newFiles] that are not yet. */
    class Needs(val files: List<AgeFile> = emptyList(), val newFiles: Int = 0)

    private class FileKey(val content: ByteArray, val details: ByteArray?) {
        fun wipe() {
            content.fill(0)
            details?.fill(0)
        }
    }

    private val files = ConcurrentHashMap<String, FileKey>()
    private val new = ConcurrentLinkedQueue<Vault.ReadyKeys>()

    private val _ready = MutableStateFlow(emptySet<String>())

    /** What there is all of the keys for, by names its owner gives it. */
    val ready = _ready.asStateFlow()

    fun markReady(work: Collection<String>) = _ready.update { it + work }

    /** The keys to [work] did not do. */
    fun markUnready(work: String) = _ready.update { it - work }

    /** Takes [content] and [details] over. */
    fun put(file: String, content: ByteArray, details: ByteArray?) {
        files.put(file, FileKey(content, details))?.wipe()
    }

    fun contains(file: String): Boolean = files.containsKey(file)

    fun contentOf(file: String): ByteArray? = files[file]?.content?.copyOf()

    fun detailsOf(file: String): ByteArray? = files[file]?.details?.copyOf()

    fun put(keys: Vault.ReadyKeys) {
        new += keys
    }

    fun take(): Vault.ReadyKeys? = new.poll()

    fun wipe() {
        _ready.value = emptySet()
        while (true) (new.poll() ?: break).keys.wipe()
        files.keys.toList().forEach { files.remove(it)?.wipe() }
    }
}
// <-- AM (KEYS_SET_ASIDE)
