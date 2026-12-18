// AM (DOWNLOAD_REGISTRY) -->
package eu.kanade.tachiyomi.data.download

import animiru.domain.download.model.DownloadKey
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.encodeToByteArray
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoIntegerType
import kotlinx.serialization.protobuf.ProtoNumber
import kotlinx.serialization.protobuf.ProtoType
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.storage.service.StorageManager
import kotlin.time.Duration.Companion.seconds

/**
 * The record of what is downloaded, kept in the downloads folder beside what it
 * describes.
 *
 * A download used to be found by rebuilding its folder name from the entry's
 * title and the episode's name every time anything asked. Anything that changed
 * that rebuilt name - a retitled entry, a renamed episode, a renamed source, the
 * non-ASCII filename setting, two titles that sanitize alike - lost the
 * download or tangled it with another's. This keys each download by what the
 * source itself uses to identify things, and records where it actually is:
 *
 *  - a source by its id, which is derived from the extension and the same on
 *    every install;
 *  - an entry by its url within that source;
 *  - an episode by its url within that source. The same url in one source is the
 *    same video - a source is handed only the episode to fetch it, so nothing
 *    else can tell two such episodes apart - which is why an episode's identity
 *    does not also need its entry's.
 *
 * Urls are stored as [key] hashes, since equality is all that is ever asked of
 * them; the folder and file names are stored as they are on disk, so finding a
 * download never rebuilds a name.
 *
 * Living with the downloads rather than in the app's data is what lets the
 * record survive a reinstall or cleared data, follow the downloads to another
 * device, and be shared by every build that points at the same folder. That
 * last part is why every write merges into what is on disk (see [write])
 * rather than replacing it.
 *
 * Not the source of truth for whether the files exist - the filesystem is.
 * DownloadCache reconciles the two, and a folder this has no record of is
 * matched to its entry the way it always was, by name, and recorded from then on.
 */
@Inject
@SingleIn(AppScope::class)
class DownloadRegistry(
    private val storageManager: StorageManager,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    /** The downloads root this record belongs to - fixed at [load]. */
    private var root: UniFile? = null
    private var model = Model()

    /** Changes made here since the last write, replayed onto the file at the next one. */
    private val pending = ArrayList<Op>()
    private var forceWrite = false
    private var writeJob: Job? = null

    private val _changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Emits when what [snapshot] answers may have changed. */
    val changes: SharedFlow<Unit> = _changes.asSharedFlow()

    /**
     * What is recorded, readable without suspending - replaced wholesale on each
     * change, never mutated, so a reader holds a consistent copy.
     */
    @Volatile
    var snapshot: Snapshot = Snapshot.EMPTY
        private set

    /**
     * Loads the record for the current downloads root.
     *
     * Anything still waiting to be written goes to the root it was made under
     * first, so switching storage does not drop it. Returns false when the root
     * has no record yet - the first launch after this existed, or new storage.
     */
    suspend fun load(): Boolean {
        writeNow()
        return mutex.withLock {
            val newRoot = storageManager.getDownloadsDirectory()
            val file = newRoot?.let { read(it) }
            root = newRoot
            model = file?.toModel() ?: Model()
            pending.clear()
            forceWrite = false
            snapshot = model.toSnapshot()
            _changes.tryEmit(Unit)
            file != null
        }
    }

    /**
     * Applies [ops] now and writes them shortly after.
     *
     * [ensureFile] writes even when there is nothing to apply, so a reconcile
     * that found nothing still leaves a record behind - otherwise an empty one
     * would look like no record at all, and be rebuilt from scratch every launch.
     */
    internal suspend fun apply(ops: List<Op>, ensureFile: Boolean = false) {
        if (ops.isEmpty() && !ensureFile) return
        mutex.withLock {
            ops.forEach { it.applyTo(model) }
            pending += ops
            if (ensureFile) forceWrite = true
            if (ops.isNotEmpty()) snapshot = model.toSnapshot()
        }
        if (ops.isNotEmpty()) _changes.tryEmit(Unit)
        scheduleWrite()
    }

    /**
     * Writes anything pending before returning, for a change that has to be on
     * disk before something else is - a url re-keyed ahead of the database row
     * that will stop matching the old one.
     */
    suspend fun flush() = writeNow()

    private fun scheduleWrite() {
        writeJob?.cancel()
        writeJob = scope.launch {
            // Batched: a queue finishing ten episodes writes once, not ten times.
            delay(1.seconds)
            write()
        }
    }

    private suspend fun writeNow() {
        writeJob?.cancel()
        write()
    }

    /**
     * Merges the pending changes into the file as it is now, and adopts the
     * result.
     *
     * Read back before writing because another build pointed at this folder may
     * have written since this one loaded; writing this one's copy over it would
     * drop that build's downloads. What is left is the window between this read
     * and the rename below, and anything lost in it is found again by the next
     * reconcile. Not cancellable once started, so a half-finished write cannot
     * be what a later read finds.
     */
    private suspend fun write() = withContext(NonCancellable) {
        mutex.withLock {
            if (pending.isEmpty() && !forceWrite) return@withLock
            val root = root ?: return@withLock
            val merged = read(root)?.toModel()?.also { onDisk -> pending.forEach { it.applyTo(onDisk) } }
                ?: model
            try {
                writeFile(root, ProtoBuf.encodeToByteArray(merged.toFile()))
            } catch (e: Throwable) {
                // Kept pending: the next change tries again with all of it.
                logcat(LogPriority.ERROR, e) { "DownloadRegistry: failed to write" }
                return@withLock
            }
            pending.clear()
            forceWrite = false
            if (merged !== model) {
                model = merged
                snapshot = model.toSnapshot()
                _changes.tryEmit(Unit)
            }
        }
    }

    /**
     * The newest readable copy: the record, then a write that stopped before
     * taking its name. A backup left by an earlier version of this is read last
     * and cleared at the next write.
     */
    private fun read(root: UniFile): RegistryFile? {
        for (name in listOf(FILE_NAME, TMP_NAME, BAK_NAME)) {
            val file = root.findFile(name) ?: continue
            try {
                return file.openInputStream().use { ProtoBuf.decodeFromByteArray<RegistryFile>(it.readBytes()) }
            } catch (e: Throwable) {
                logcat(LogPriority.WARN, e) { "DownloadRegistry: unreadable $name" }
            }
        }
        return null
    }

    /**
     * Replaces the record without ever leaving no readable copy.
     *
     * The new bytes are written in full to a file of their own before the old
     * record is touched, so a write that fails leaves the old one as it was.
     * Only then does the old record go and the new one take its name - two
     * steps, because a document tree cannot rename over an existing file - and
     * a crash between them leaves the complete new copy under the temporary
     * name, which [read] falls back to. One file at rest, never two.
     */
    private fun writeFile(root: UniFile, bytes: ByteArray) {
        root.findFile(TMP_NAME)?.delete()
        val tmp = root.createFile(TMP_NAME) ?: error("could not create $TMP_NAME")
        tmp.openOutputStream().use { it.write(bytes) }
        root.findFile(FILE_NAME)?.delete()
        if (!tmp.renameTo(FILE_NAME)) {
            // Left under the temporary name, which read() falls back to.
            logcat(LogPriority.WARN) { "DownloadRegistry: could not rename $TMP_NAME" }
        }
        // A backup an earlier version of this kept beside the record.
        root.findFile(BAK_NAME)?.delete()
    }

    // --- Model --------------------------------------------------------------

    internal class Model {
        val sources = HashMap<Long, SourceNode>()
    }

    internal class SourceNode(var dirName: String) {
        val folders = HashMap<String, FolderNode>()
    }

    internal class FolderNode {
        /** Episode key to the item in this folder. */
        val items = HashMap<Long, Item>()
    }

    // AM (A_A_WHAT_QUALITY_IS_ON_DISK_IS_PART_OF_THE_RECORD)
    /**
     * [quality] is the rendition label the copy was fetched at, or empty where
     * nothing recorded one - a copy from before this existed, or one the
     * reconcile matched by name off a disk that says nothing about it.
     *
     * The record of what is downloaded is the place for it: the alternative was
     * reading the file back to guess a height, which answers a different
     * question (what the muxer wrote) and costs a probe per row to answer it.
     * Empty is a real answer here and means "not known", not "no quality".
     */
    internal data class Item(val name: String, val animeKey: Long, val quality: String = "")

    /** One change to the record. Applied the same way to this copy and to the file's. */
    internal sealed interface Op {
        fun applyTo(model: Model)
    }

    /** Records a download: [name] in [folderName] under [sourceDirName]. */
    internal data class Put(
        val sourceId: Long,
        val sourceDirName: String,
        val folderName: String,
        val animeKey: Long,
        val episodeKey: Long,
        val name: String,
        // AM (A_A_WHAT_QUALITY_IS_ON_DISK_IS_PART_OF_THE_RECORD): defaulted,
        // because the ops that record a copy found rather than fetched - the
        // reconcile and a restore out of the trash - have no label to give.
        val quality: String = "",
    ) : Op {
        override fun applyTo(model: Model) {
            val source = model.sources.getOrPut(sourceId) { SourceNode(sourceDirName) }
            // One copy per episode of an entry: a re-download into another
            // folder replaces the record of the old place rather than adding a
            // second, which the reconcile would otherwise have to untangle.
            source.folders.forEach { (folder, node) ->
                if (folder != folderName && node.items[episodeKey]?.animeKey == animeKey) {
                    node.items.remove(episodeKey)
                }
            }
            source.folders.getOrPut(folderName) { FolderNode() }.items[episodeKey] =
                Item(name, animeKey, quality)
            source.prune()
        }
    }

    /** Forgets an entry's episode, wherever it was recorded. */
    internal data class Remove(val sourceId: Long, val animeKey: Long, val episodeKey: Long) : Op {
        override fun applyTo(model: Model) {
            val source = model.sources[sourceId] ?: return
            source.folders.values.forEach { node ->
                if (node.items[episodeKey]?.animeKey == animeKey) node.items.remove(episodeKey)
            }
            model.pruneSource(sourceId)
        }
    }

    /** Forgets whatever is recorded at one place on disk. */
    internal data class RemoveAt(val sourceDirName: String, val folderName: String, val name: String) : Op {
        override fun applyTo(model: Model) {
            val (sourceId, source) = model.sources.entries
                .firstOrNull { it.value.dirName.equals(sourceDirName, ignoreCase = true) }
                ?.toPair() ?: return
            source.folders[folderName]?.items?.values?.removeAll { it.name == name }
            model.pruneSource(sourceId)
        }
    }

    /** Forgets a folder and everything recorded in it. */
    internal data class RemoveFolder(val sourceId: Long, val folderName: String) : Op {
        override fun applyTo(model: Model) {
            model.sources[sourceId]?.folders?.remove(folderName)
            model.pruneSource(sourceId)
        }
    }

    /** Forgets every episode recorded for an entry. */
    internal data class RemoveAnime(val sourceId: Long, val animeKey: Long) : Op {
        override fun applyTo(model: Model) {
            model.sources[sourceId]?.folders?.values?.forEach { node ->
                node.items.values.removeAll { it.animeKey == animeKey }
            }
            model.pruneSource(sourceId)
        }
    }

    /** Forgets everything recorded for a source. */
    internal data class RemoveSource(val sourceId: Long) : Op {
        override fun applyTo(model: Model) {
            model.sources.remove(sourceId)
        }
    }

    /**
     * An episode the source now addresses by another url. The copy stays where
     * it is; only what identifies it changes. A no-op once applied, so a sync
     * interrupted after this was written and before its database row was can
     * simply run again.
     */
    internal data class Rekey(val sourceId: Long, val animeKey: Long, val oldKey: Long, val newKey: Long) : Op {
        override fun applyTo(model: Model) {
            model.sources[sourceId]?.folders?.values?.forEach { node ->
                val item = node.items[oldKey]
                if (item != null && item.animeKey == animeKey) {
                    node.items.remove(oldKey)
                    node.items[newKey] = item
                }
            }
        }
    }

    // --- Snapshot -----------------------------------------------------------

    /** Where one download is, and whose it is. */
    data class Location(
        val sourceId: Long,
        val sourceDirName: String,
        val folderName: String,
        val name: String,
        val animeKey: Long,
        val episodeKey: Long,
        // AM (A_A_WHAT_QUALITY_IS_ON_DISK_IS_PART_OF_THE_RECORD)
        /** The rendition label this copy was fetched at, or empty if unrecorded. */
        val quality: String = "",
    ) {
        /** The `<source>/<folder>/<name>` spelling trash rows are keyed by. */
        val path: String get() = "$sourceDirName/$folderName/$name"
    }

    class Snapshot internal constructor(
        private val byEpisode: Map<Long, Map<Long, Location>>,
        private val byAnime: Map<Long, Map<Long, List<Location>>>,
        /** Source id to its directory name, for every recorded source. */
        val sourceDirNames: Map<Long, String>,
        /** Source id to folder name to how many entries have downloads in it. */
        private val folderOwners: Map<Long, Map<String, Int>>,
    ) {
        fun isEmpty(): Boolean = byEpisode.isEmpty()

        /** The download of the episode at [episodeUrl] in [sourceId], if one is recorded. */
        fun locate(sourceId: Long, episodeUrl: String): Location? = locateKey(sourceId, key(episodeUrl))

        /** [locate] by the stored key, for a caller that has only that - a trash row. */
        fun locateKey(sourceId: Long, episodeKey: Long): Location? = byEpisode[sourceId]?.get(episodeKey)

        /** Every recorded download of the entry at [animeUrl] in [sourceId]. */
        fun ofAnime(sourceId: Long, animeUrl: String): List<Location> =
            byAnime[sourceId]?.get(key(animeUrl)).orEmpty()

        /**
         * Every recorded download, including an episode two entries both have -
         * which [locate] answers with only one of.
         */
        fun all(): Sequence<Location> =
            byAnime.values.asSequence().flatMap { animes -> animes.values.asSequence().flatMap { it.asSequence() } }

        /**
         * The folder an entry's downloads are in - the one holding most of them,
         * should a rename have left them split - or null when it has none.
         */
        fun folderOf(sourceId: Long, animeUrl: String): Location? =
            ofAnime(sourceId, animeUrl).groupBy { it.folderName }.maxByOrNull { it.value.size }?.value?.first()

        /** Whether another entry also has downloads in [folderName]. */
        fun isShared(sourceId: Long, folderName: String): Boolean =
            (folderOwners[sourceId]?.get(folderName) ?: 0) > 1

        companion object {
            val EMPTY = Snapshot(emptyMap(), emptyMap(), emptyMap(), emptyMap())
        }
    }

    companion object {
        const val FILE_NAME = ".vidi-downloads"
        private const val TMP_NAME = "$FILE_NAME.tmp"
        /** Written by an earlier version of [writeFile]; only read and cleared now. */
        private const val BAK_NAME = "$FILE_NAME.bak"

        /** The stored form of a url - see [DownloadKey], which the trash rows share. */
        fun key(url: String): Long = DownloadKey.of(url)

        internal fun SourceNode.prune() {
            folders.values.removeAll { it.items.isEmpty() }
        }

        internal fun Model.pruneSource(sourceId: Long) {
            val source = sources[sourceId] ?: return
            source.prune()
            if (source.folders.isEmpty()) sources.remove(sourceId)
        }

        private fun Model.toSnapshot(): Snapshot {
            val byEpisode = HashMap<Long, HashMap<Long, Location>>()
            val byAnime = HashMap<Long, HashMap<Long, MutableList<Location>>>()
            val folderOwners = HashMap<Long, HashMap<String, Int>>()
            sources.forEach { (sourceId, source) ->
                val episodes = byEpisode.getOrPut(sourceId) { HashMap() }
                val animes = byAnime.getOrPut(sourceId) { HashMap() }
                val owners = folderOwners.getOrPut(sourceId) { HashMap() }
                source.folders.forEach { (folderName, node) ->
                    val animeKeys = HashSet<Long>()
                    node.items.forEach { (episodeKey, item) ->
                        val location = Location(
                            sourceId = sourceId,
                            sourceDirName = source.dirName,
                            folderName = folderName,
                            name = item.name,
                            animeKey = item.animeKey,
                            episodeKey = episodeKey,
                            // AM (A_A_WHAT_QUALITY_IS_ON_DISK_IS_PART_OF_THE_RECORD)
                            quality = item.quality,
                        )
                        // Two entries of one source with the same episode url
                        // hold the same video, so either copy answers for it.
                        episodes.putIfAbsent(episodeKey, location)
                        animes.getOrPut(item.animeKey) { ArrayList() } += location
                        animeKeys += item.animeKey
                    }
                    owners[folderName] = animeKeys.size
                }
            }
            return Snapshot(
                byEpisode = byEpisode,
                byAnime = byAnime,
                sourceDirNames = sources.mapValues { it.value.dirName },
                folderOwners = folderOwners,
            )
        }

        private fun RegistryFile.toModel(): Model {
            val model = Model()
            sources.forEach { source ->
                val node = SourceNode(source.dirName)
                source.folders.forEach { folder ->
                    val folderNode = FolderNode()
                    folder.items.forEach { item ->
                        val animeKey = folder.animeKeys.getOrNull(item.anime) ?: return@forEach
                        // AM (A_A_WHAT_QUALITY_IS_ON_DISK_IS_PART_OF_THE_RECORD)
                        folderNode.items[item.episodeKey] = Item(item.name, animeKey, item.quality)
                    }
                    if (folderNode.items.isNotEmpty()) node.folders[folder.dirName] = folderNode
                }
                if (node.folders.isNotEmpty()) model.sources[source.sourceId] = node
            }
            return model
        }

        private fun Model.toFile(): RegistryFile = RegistryFile(
            sources = sources.map { (sourceId, source) ->
                SourceRecord(
                    sourceId = sourceId,
                    dirName = source.dirName,
                    folders = source.folders.map { (folderName, node) ->
                        // An entry's key is stored once per folder and referred
                        // to by position, rather than repeated on every episode.
                        val animeKeys = node.items.values.map { it.animeKey }.distinct()
                        val index = animeKeys.withIndex().associate { it.value to it.index }
                        FolderRecord(
                            dirName = folderName,
                            animeKeys = animeKeys,
                            items = node.items.map { (episodeKey, item) ->
                                // AM (A_A_WHAT_QUALITY_IS_ON_DISK_IS_PART_OF_THE_RECORD)
                                ItemRecord(
                                    episodeKey,
                                    item.name,
                                    index.getValue(item.animeKey),
                                    item.quality,
                                )
                            },
                        )
                    },
                )
            },
        )
    }
}

// --- File format ------------------------------------------------------------
// Numbered explicitly: the file outlives any one version of the app, and an
// older build reading a newer one's record has to skip what it does not know
// rather than misread it.

@Serializable
internal class RegistryFile(
    @ProtoNumber(1) val version: Int = 1,
    @ProtoNumber(2) val sources: List<SourceRecord> = emptyList(),
)

@Serializable
internal class SourceRecord(
    @ProtoNumber(1) val sourceId: Long,
    @ProtoNumber(2) val dirName: String,
    @ProtoNumber(3) val folders: List<FolderRecord> = emptyList(),
)

@Serializable
internal class FolderRecord(
    @ProtoNumber(1) val dirName: String,
    @ProtoNumber(2) val animeKeys: List<Long> = emptyList(),
    @ProtoNumber(3) val items: List<ItemRecord> = emptyList(),
)

@Serializable
internal class ItemRecord(
    // Fixed width: a hash is as long as a varint can get, and a varint of one
    // costs ten bytes where this costs eight.
    @ProtoNumber(1) @ProtoType(ProtoIntegerType.FIXED) val episodeKey: Long,
    @ProtoNumber(2) val name: String,
    /** Position of this item's entry in its folder's animeKeys. */
    @ProtoNumber(3) val anime: Int = 0,
    // AM (A_A_WHAT_QUALITY_IS_ON_DISK_IS_PART_OF_THE_RECORD)
    /**
     * The rendition label this copy was fetched at, empty where unrecorded.
     *
     * A new number rather than a version bump, which is what the explicit
     * numbering above is for: a build that predates this skips the field and
     * reads the rest of the record exactly as it did, and this build reading an
     * older record gets the empty string, which already means "not known".
     */
    @ProtoNumber(4) val quality: String = "",
)
// <-- AM (DOWNLOAD_REGISTRY)
