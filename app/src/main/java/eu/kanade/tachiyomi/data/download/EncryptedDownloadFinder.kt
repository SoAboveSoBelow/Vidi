// AM (ENCRYPTED_DOWNLOADS) -->
package eu.kanade.tachiyomi.data.download

import android.content.Context
import androidx.core.net.toUri
import animiru.domain.trash.service.TrashIndex
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.core.security.SecurityPreferences.HiddenName
import eu.kanade.tachiyomi.data.trash.TrashManager
import eu.kanade.tachiyomi.data.vault.AgeFile
import eu.kanade.tachiyomi.data.vault.EncryptedDownload
import eu.kanade.tachiyomi.data.vault.EpisodeDetails
import eu.kanade.tachiyomi.data.vault.Scrypt
import eu.kanade.tachiyomi.data.vault.Vault
import eu.kanade.tachiyomi.data.vault.VaultFiles
import eu.kanade.tachiyomi.ui.player.PlayerMediaHolder
import eu.kanade.tachiyomi.util.storage.DiskUtil
import eu.kanade.tachiyomi.util.system.toast
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import tachiyomi.core.common.decoy.Decoy
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.anime.model.Anime
import tachiyomi.domain.anime.repository.AnimeRepository
import tachiyomi.domain.episode.model.Episode
import tachiyomi.domain.episode.repository.EpisodeRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.i18n.animiru.AMMR
import tachiyomi.source.local.LocalSource
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Finds out what the encrypted downloads are that Vidi has no record of - after a
 * reinstall, or copied from another phone - and gets the key to each. Every file says
 * what it is once it is open, so the files and the password are all this needs.
 *
 * Opening one the first time takes most of a second, so it goes on in the background
 * while Vidi is open, what is on screen first, and picks up where it left off. The other
 * things that have to go through them are done here as well: locking them with a new
 * password, decrypting those the user no longer wants encrypted, and bringing the ones from
 * before a setting was changed in line with it.
 */
@Inject
@SingleIn(AppScope::class)
class EncryptedDownloadFinder(
    private val context: Context,
    private val storageManager: StorageManager,
    private val registry: DownloadRegistry,
    private val vault: Vault,
    private val vaultFiles: VaultFiles,
    private val preferences: SecurityPreferences,
    private val provider: DownloadProvider,
    private val sourceManager: SourceManager,
    private val trashIndex: TrashIndex,
    private val encrypter: DownloadEncrypter,
    private val animeRepository: AnimeRepository,
    private val episodeRepository: EpisodeRepository,
    // AM (ENCRYPT_ONE) -->
    private val choices: EncryptionChoices,
    private val localFiles: LocalFileEncrypter,
    // <-- AM (ENCRYPT_ONE)
) {

    /** An encrypted download, and the folders it is in. */
    internal class Found(
        val sourceDir: UniFile,
        val dir: UniFile,
        val name: String,
        val file: UniFile,
        // AM (ENCRYPT_ONE)
        /** A file of the local source, which is no download and only here for its password. */
        val isLocal: Boolean = false,
    ) {
        val sourceDirName: String = sourceDir.name.orEmpty()
        val folderName: String = dir.name.orEmpty()
        val folder: Pair<String, String> get() = sourceDirName.lowercase() to folderName
        val path: String get() = pathOf(sourceDirName, folderName, name)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val isStarted = AtomicBoolean()

    /** Those another password is needed for. */
    @Volatile
    private var lockedFiles: List<Found> = emptyList()

    /** The reasons there were to look for them when they were last found with no password there. */
    @Volatile
    private var lockedAt: Int? = null
    private val _lockedCount = MutableStateFlow(0)
    val lockedCount = _lockedCount.asStateFlow()

    private val _changesLeft = MutableStateFlow(0)

    /** How many downloads are still to be changed, by a new password or by [updateLibrary]. */
    val changesLeft = _changesLeft.asStateFlow()

    /** The source and url of the entry on screen. */
    @Volatile
    private var onScreen: Pair<Long, String>? = null

    /** What there has already been a look at because it was not recorded. */
    private val noticed = HashSet<String>()

    /** Once the record can be read: what is missing from it is what this looks for. */
    fun start() {
        if (!isStarted.compareAndSet(false, true)) {
            check()
            return
        }
        scope.launch(vault.asWorker()) {
            while (true) {
                if (wake.tryReceive().isFailure) {
                    // All there was to do is done, or cannot be for now.
                    stopInBackground()
                    wake.receive()
                }
                if (isHoldWanted.getAndSet(false)) vault.hold()
                try {
                    goThrough()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logcat(LogPriority.ERROR, e) { "ENCRYPTED_DOWNLOADS could not go through the downloads" }
                }
            }
        }
        vault.onResumed.onEach { check() }.launchIn(scope)
        // AM (ENCRYPT_ONE)
        choices.chosen.onEach { if (it.isNotEmpty()) check() }.launchIn(scope)
        choices.progress.map { it != null }.distinctUntilChanged().filter { it }
            .onEach { LibraryEncryptionJob.start(context) }.launchIn(scope)
        // The pass key can be wiped meanwhile, and that ends it.
        vault.isHeld.drop(1).filter { !it }.onEach { _isInBackground.value = false }.launchIn(scope)
        check()
    }

    private val isHoldWanted = AtomicBoolean()
    private val _isInBackground = MutableStateFlow(false)

    /** Whether what the user asked for goes on after they leave. See LibraryEncryptionJob. */
    val isInBackground = _isInBackground.asStateFlow()

    /** It goes on while Vidi is open, then. */
    fun stopInBackground() {
        // One that has been asked for since is still to begin.
        if (isHoldWanted.get()) return
        vault.release()
        _isInBackground.value = false
    }

    private fun begin(inBackground: Boolean) {
        if (inBackground) {
            isHoldWanted.set(true)
            _isInBackground.value = true
            LibraryEncryptionJob.start(context)
        }
        check()
    }

    private fun check() {
        wake.trySend(Unit)
    }

    /** [paths] are encrypted downloads that are not recorded. Each is only news once. */
    fun notice(paths: Collection<String>) {
        if (!synchronized(noticed) { noticed.addAll(paths) }) return
        preferences.encryptedDownloadsToFind.set(preferences.encryptedDownloadsToFind.get() + 1)
        check()
    }

    fun showing(sourceId: Long, animeUrl: String) {
        onScreen = sourceId to animeUrl
    }

    /** Has the user enter a password to [lockedCount] of them. */
    suspend fun unlock() {
        unlock(lockedFiles)
    }

    private suspend fun unlock(files: List<Found>): Boolean {
        // One from here and there, as trying them all could take minutes to say no.
        val sample = files.indices.step(maxOf(1, files.size / SAMPLE_SIZE)).take(SAMPLE_SIZE)
            .mapNotNull { vaultFiles.headerOf(files[it].file) }
            .filter { it.hasPassword }
        return sample.isNotEmpty() && vault.askForDownloads(sample)
    }

    /** Has every download follow the settings as they are, or decrypted if they are not to be encrypted. */
    suspend fun updateLibrary(inBackground: Boolean) {
        if (!vault.encryptsDownloads) {
            // Which asks about the background along with the password.
            vault.awaitUnencrypt(::begin)
        } else if (vault.awaitOpen()) {
            preferences.vaultIsUpdatingLibrary.set(true)
            begin(inBackground)
        }
    }

    private suspend fun goThrough() {
        // AM (DUMMY_PASSWORD): not even that there are any.
        if (Decoy.isActive(context)) return
        vaultFiles.finishRelocking()
        // AM (ENCRYPT_ONE): ahead of the rest, as the user is waiting for it.
        changeChosen()
        // Read before looking: whatever is asked for from here on is for the next time.
        val reasons = preferences.encryptedDownloadsToFind.get()
        val isFinding = reasons != preferences.encryptedDownloadsFound.get()
        val isPasswordNew = preferences.vaultIsPasswordNew.get()
        val toUpdate = preferences.vaultToUpdate.get()
        val toDecrypt = preferences.vaultToDecrypt.get()
        val isUnencrypting = preferences.vaultIsUnencrypting.get()
        val isUpdatingLibrary = preferences.vaultIsUpdatingLibrary.get()
        val isUpdating = isUpdatingLibrary || isPasswordNew || isUnencrypting || toUpdate.isNotEmpty() || toDecrypt.isNotEmpty()
        if (!isFinding && !isUpdating) return
        // Without a password there is nothing to do but ask, and that is done once.
        if (!vault.hasPassword && preferences.hasAskedForDownloads.get() && lockedAt == reasons) return
        if (vault.hasPassword && !vault.canWork) return

        val files = walk() ?: return
        // AM (ENCRYPT_ONE)
        val local = if (isPasswordNew || toUpdate.isNotEmpty()) localFiles.findEncrypted() else emptyList()
        if (files.isEmpty() && local.isEmpty()) {
            setLocked(emptyList())
            preferences.encryptedDownloadsFound.set(reasons)
            if (isPasswordNew) {
                preferences.vaultIsPasswordNew.set(false)
                vault.forgetOldPasswords()
            }
            if (isUnencrypting) preferences.vaultIsUnencrypting.set(false)
            if (isUpdatingLibrary) followSettings(files)
            return
        }
        if (!vault.hasPassword) {
            setLocked(files)
            lockedAt = reasons
            _changesLeft.value = 0
            if (!preferences.hasAskedForDownloads.get() && vault.canAsk) {
                preferences.hasAskedForDownloads.set(true)
                unlock()
            }
            return
        }
        if (isFinding) {
            if (!find(files)) return
            preferences.encryptedDownloadsFound.set(reasons)
        }
        if (isPasswordNew || isUnencrypting) {
            // Noted one by one, so that it can stop anywhere and go on another time.
            val all = files.mapNotNullTo(HashSet()) { vaultFiles.headerOf(it.file)?.let(vault::idOf) }
            if (isPasswordNew) {
                // AM (ENCRYPT_ONE)
                vault.noteToUpdate(all + local.mapNotNull { vaultFiles.headerOf(it.file)?.let(vault::idOf) })
                preferences.vaultIsPasswordNew.set(false)
            }
            if (isUnencrypting) {
                vault.noteToDecrypt(all)
                preferences.vaultIsUnencrypting.set(false)
            }
            check()
        } else {
            if (toUpdate.isNotEmpty() || toDecrypt.isNotEmpty()) update(files + local, toUpdate, toDecrypt)
            if (isUpdatingLibrary) followSettings(files)
        }
    }

    private fun setLocked(files: List<Found>) {
        lockedFiles = files
        _lockedCount.value = files.size
    }

    /** Null when the storage cannot be read, which says nothing about what is on it. */
    private fun walk(): List<Found>? {
        val root = storageManager.getDownloadsDirectory()?.takeIf { it.exists() } ?: return null
        return root.listFiles()?.filter { it.isDirectory }?.flatMap { source ->
            source.listFiles().orEmpty().filter { it.isDirectory }.flatMap { folder ->
                folder.listFiles().orEmpty().filter(VaultFiles::isEncrypted).map { file ->
                    Found(
                        sourceDir = source,
                        dir = folder,
                        name = file.name.orEmpty().removeSuffix(".${AgeFile.EXTENSION}"),
                        file = file,
                    )
                }
            }
        }
    }

    /** Whether it got to the end. If not, the vault closed, and it goes on when it opens. */
    private suspend fun find(files: List<Found>): Boolean {
        val recorded = HashSet<String>()
        val known = Folders()
        registry.snapshot.all().forEach {
            recorded += pathOf(it.sourceDirName, it.folderName, it.name)
            known.add(it.sourceDirName.lowercase() to it.folderName, it.sourceId, it.animeKey)
        }
        val left = LinkedHashSet(files)
        val locked = ArrayList<Found>()
        val scrypt = Scrypt()
        while (left.isNotEmpty()) {
            if (!vault.canWork) return false
            val shown = onScreen?.let { (sourceId, url) -> sourceId to DownloadRegistry.key(url) }
            val next = next(left, known, shown) { it.folder }
            left -= next
            val file = vaultFiles.headerOf(next.file) ?: continue
            if (!vault.canOpen(file)) {
                if (!vault.unlockWithKnown(file, scrypt)) {
                    // Closed since, rather than none of the passwords being the one.
                    if (!vault.canWork) return false
                    known.addLocked(next.folder)
                    if (file.hasPassword) locked += next
                    continue
                }
            }
            if (next.path !in recorded) record(next, known)
        }
        setLocked(locked)
        return true
    }

    private suspend fun record(found: Found, known: Folders) {
        // Set aside for the trash, which brings it back itself.
        if (found.name.endsWith(TrashManager.TRASHED_DIR_SUFFIX)) return
        val details = detailsOf(found) ?: return
        val animeKey = DownloadRegistry.key(details.animeUrl)
        known.add(found.folder, details.sourceId, animeKey)
        // One copy of an episode is recorded, and there is one already.
        if (registry.snapshot.locate(details.sourceId, details.episodeUrl) != null) return
        registry.apply(
            listOf(
                DownloadRegistry.Put(
                    sourceId = details.sourceId,
                    sourceDirName = found.sourceDirName,
                    folderName = found.folderName,
                    animeKey = animeKey,
                    episodeKey = DownloadRegistry.key(details.episodeUrl),
                    name = found.name,
                    quality = details.quality,
                    isEncrypted = true,
                ),
            ),
        )
    }

    private class Change(val found: Found, val id: String, val isToDecrypt: Boolean)

    private suspend fun update(files: List<Found>, toUpdate: Set<String>, toDecrypt: Set<String>) {
        var isAnyUnopened = false
        val changes = files.mapNotNull { found ->
            val file = vaultFiles.headerOf(found.file) ?: return@mapNotNull null
            val id = vault.idOf(file)
            if (vault.isUnopened(id)) isAnyUnopened = true
            // Not if the user has turned encryption on since.
            val isToDecrypt = id in toDecrypt && !vault.encryptsDownloads && !found.isLocal
            Change(found, id, isToDecrypt).takeIf { (isToDecrypt || id in toUpdate) && vault.canOpen(file) }
        }
        val (decrypting, locking) = changes.partition { it.isToDecrypt }
        val left = AtomicInteger(changes.size)
        _changesLeft.value = left.get()
        val failed = ConcurrentHashMap.newKeySet<String>()

        /** Whether it got to the end of them: something new for all of them starts this over. */
        suspend fun work(changes: ConcurrentLinkedQueue<Change>, change: suspend (Found) -> Boolean): Boolean {
            while (true) {
                if (isInterrupted()) return false
                val next = changes.poll() ?: return true
                try {
                    if (!change(next.found)) {
                        logcat(LogPriority.WARN) { "ENCRYPTED_DOWNLOADS ${next.found.name} stays as it is" }
                        if (!next.isToDecrypt) vault.keepOldPasswords()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (!vault.canWork) return false
                    // Another time, then. One that is to be decrypted most likely lacks the room.
                    logcat(LogPriority.ERROR, e) { "ENCRYPTED_DOWNLOADS could not change ${next.found.name}" }
                    if (!next.isToDecrypt) failed += next.id
                }
                if (next.id !in failed) {
                    vault.noteUpdated(setOf(next.id))
                    vault.noteDecrypted(setOf(next.id))
                }
                _changesLeft.value = left.decrementAndGet()
            }
        }

        // The time goes into the password, which each file has to be given apart, and not
        // into reading and writing. So as many at once as there are cores and memory for.
        val queue = ConcurrentLinkedQueue(locking)
        val workers = Scrypt.workersFor(minOf(MAX_WORKERS, Runtime.getRuntime().availableProcessors() / 2, locking.size))
        val isLocked = coroutineScope {
            List(workers) {
                async {
                    val scrypt = Scrypt()
                    work(queue) { vaultFiles.relock(it.file, scrypt) }
                }
            }.awaitAll().all { it }
        }
        if (!isLocked) return
        // One left as it is counts as well: turning encryption on calls the rest of them off.
        if (!work(ConcurrentLinkedQueue(decrypting)) { vault.encryptsDownloads || decrypt(it) }) return
        // Whatever is left is no download, or gone.
        vault.noteUpdated(toUpdate - failed)
        vault.noteDecrypted(toDecrypt)
        _changesLeft.value = failed.size
        // Only now is it certain that nothing on this phone is locked with the one before.
        if (failed.isEmpty() && !isAnyUnopened) vault.forgetOldPasswords()
    }

    private fun isInterrupted(): Boolean =
        preferences.vaultIsPasswordNew.get() || preferences.vaultIsUnencrypting.get() || !vault.canWork

    // --- A download that is locked -----------------------------------------------------

    /** The user has said not to, which goes for as long as Vidi runs. */
    @Volatile
    private var hasDeclined = false

    /**
     * Whether the episode turned out to be one of [lockedCount], after asking for the password
     * where it can be: without that a hidden one does not say what it is, and what the user
     * has downloaded would be streamed.
     */
    suspend fun awaitLockedCopy(source: AnimeSource, anime: Anime, episode: Episode): Boolean {
        val locked = lockedFiles
        if (locked.isEmpty() || hasDeclined || !vault.canAsk) return false
        if (registry.snapshot.locate(source.id, episode.url) != null) return false
        val sourceDirName = provider.getSourceDirName(source)
        // AM (CUSTOM_INFORMATION)
        val folderName = provider.getAnimeDirName(anime.ogTitle)
        val names = provider.getValidEpisodeDirNames(episode.name, episode.scanlator, episode.url)
        val possible = locked.filter {
            (VaultFiles.isHidden(it.sourceDirName) || it.sourceDirName.equals(sourceDirName, ignoreCase = true)) &&
                (VaultFiles.isHidden(it.folderName) || it.folderName == folderName) &&
                (VaultFiles.isHidden(it.name) || it.name in names)
        }
        if (possible.isEmpty()) return false
        if (!unlock(possible)) {
            hasDeclined = true
            return false
        }
        // They are gone through now, and this one is recorded if it is there.
        withTimeoutOrNull(FINDING_LASTS) {
            merge(registry.changes, preferences.encryptedDownloadsFound.changes()).first {
                registry.snapshot.locate(source.id, episode.url) != null ||
                    preferences.encryptedDownloadsFound.get() == preferences.encryptedDownloadsToFind.get()
            }
        }
        return registry.snapshot.locate(source.id, episode.url) != null
    }

    // --- Following the settings ---------------------------------------------------

    /**
     * Encrypts what is not, and hides and shows names as is set. What it comes to is worked
     * out from what is there each time, so it can stop anywhere and go on another time.
     */
    private suspend fun followSettings(files: List<Found>) {
        finishReplacing()
        // A source is named by its extension, which may not have loaded yet.
        withTimeoutOrNull(30.seconds) { sourceManager.isInitialized.first { it } }
        val hides = vault.hiddenDownloadNames
        if (preferences.overwritePasswords.get()) {
            val others = files.mapNotNull { vaultFiles.headerOf(it.file) }.filter(vault::isOthers)
            if (others.isNotEmpty()) vault.noteToUpdate(others.mapTo(HashSet(), vault::idOf))
        }

        val changing = registry.snapshot.all()
            .filterNot { follows(it, hides) || isTrashed(it) }
            .distinctBy { it.path }
            .groupBy { it.sourceId to it.animeKey }
        var left = changing.values.sumOf { it.size }
        var putOff = 0
        val entriesOf = HashMap<Long, Map<Long, Anime>>()
        for ((owner, locations) in changing) {
            val (sourceId, animeKey) = owner
            val anime = entriesOf.getOrPut(sourceId) {
                animeRepository.getAllBySourceId(sourceId).associateBy { DownloadRegistry.key(it.url) }
            }[animeKey]
            val episodes = anime?.let { episodeRepository.getEpisodeByAnimeId(it.id) }.orEmpty()
                .associateBy { DownloadRegistry.key(it.url) }
            for (location in locations) {
                // AM (ENCRYPT_ONE): there can be hours of these, and the user is waiting for that.
                changeChosen()
                _changesLeft.value = left
                if (!vault.encryptsDownloads) {
                    preferences.vaultIsUpdatingLibrary.set(false)
                    _changesLeft.value = 0
                    return check()
                }
                // Something new for all of them, which starts this over.
                if (preferences.vaultIsPasswordNew.get() || hides != vault.hiddenDownloadNames) return check()
                if (!vault.canWork) return
                // AM (ENCRYPT_ONE): what is not encrypted yet can be while it plays.
                if (location.isEncrypted && isInPlayer(location)) {
                    putOff++
                    continue
                }
                left--
                val isDone = try {
                    val episode = episodes[location.episodeKey]
                    when {
                        location.isEncrypted -> rename(location, hides)
                        anime != null && episode != null -> encrypt(location, anime, episode, hides)
                        else -> false
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logcat(LogPriority.ERROR, e) { "ENCRYPTED_DOWNLOADS could not change ${location.name}" }
                    false
                }
                if (!isDone) logcat(LogPriority.WARN) { "ENCRYPTED_DOWNLOADS ${location.name} stays as it is" }
            }
        }
        _changesLeft.value = putOff
        if (putOff == 0) {
            preferences.vaultIsUpdatingLibrary.set(false)
        } else {
            scope.launch {
                delay(PUT_OFF_FOR)
                check()
            }
        }
        if (preferences.vaultToUpdate.get().isNotEmpty()) check()
    }

    private fun follows(location: DownloadRegistry.Location, hides: Set<HiddenName>): Boolean =
        location.isEncrypted &&
            location.hidesSource == HiddenName.SOURCE in hides &&
            location.hidesEntry == HiddenName.ENTRY in hides &&
            VaultFiles.isHidden(location.name) == HiddenName.EPISODE in hides

    private fun isTrashed(location: DownloadRegistry.Location): Boolean =
        trashIndex.isDownloadKeyTrashed(location.sourceId, location.episodeKey) ||
            trashIndex.isDownloadTrashed(location.sourceDirName, location.folderName, location.name)

    /** The player has been given where the files of its queue are, and opens them when it gets to them. */
    private fun isInPlayer(location: DownloadRegistry.Location): Boolean = isInPlayer(location.episodeKey)

    private fun isInPlayer(episodeKey: Long): Boolean =
        PlayerMediaHolder.current?.viewModel?.stateData?.value?.currentPlaylist.orEmpty()
            // AM (ENCRYPT_ONE)
            .any { DownloadRegistry.key(localFiles.currentUrlOf(it.url)) == episodeKey }

    // AM (ENCRYPT_ONE) -->
    /** Goes through what the user has chosen, and what they choose meanwhile. */
    private suspend fun changeChosen() = try {
        changeAllChosen()
    } finally {
        choices.finished()
    }

    private suspend fun changeAllChosen() {
        while (vault.canWork) {
            val (episodeId, isToEncrypt) = choices.next() ?: return
            val episode = episodeRepository.getEpisodeById(episodeId)
            val isDone = try {
                if (episode == null) true else changeChosen(episode, isToEncrypt)
            } catch (e: CancellationException) {
                throw e
            } catch (e: EncryptionChoices.Stopped) {
                true
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "ENCRYPTED_DOWNLOADS could not change ${episode?.name}" }
                false
            }
            // The vault closed on it, and it is done when that opens again.
            if (!isDone && !vault.canWork) return
            choices.done(episodeId, isToEncrypt)
            if (!isDone) {
                val message = if (isToEncrypt) AMMR.strings.am_encrypt_failed else AMMR.strings.am_decrypt_failed
                withUIContext { context.toast(context.stringResource(message, episode?.name.orEmpty())) }
            }
        }
    }

    /** False if it stays as it is. */
    private suspend fun changeChosen(episode: Episode, isToEncrypt: Boolean): Boolean {
        val anime = animeRepository.getAnimeById(episode.animeId)
        if (anime.source == LocalSource.ID) {
            if (trashIndex.isLocalTrashed(episode.url) || trashIndex.isLocalTrashed(anime.url)) return false
            // Written, and then read back.
            val total = (localFiles.fileOf(episode.url)?.length() ?: 0L) * 2
            return choices.following(episode.id, isToEncrypt, total) { onBytes ->
                val isInPlayer = { isInPlayer(DownloadRegistry.key(episode.url)) }
                localFiles.change(anime, episode, isToEncrypt, isInPlayer, onBytes)
            }
        }
        // Deleted since.
        val location = registry.snapshot.locate(anime.source, episode.url) ?: return true
        if (location.isEncrypted == isToEncrypt) return true
        if (isTrashed(location)) return false
        // A source is named by its extension, which may not have loaded yet.
        withTimeoutOrNull(30.seconds) { sourceManager.isInitialized.first { it } }
        if (isToEncrypt) {
            finishReplacing()
            val size = provider.resolve(location)?.let(provider::videoFileOf)?.length() ?: 0L
            // Made an MKV with all in it, written and then read back.
            return choices.following(episode.id, isToEncrypt, size * 3) { onBytes ->
                encrypt(location, anime, episode, vault.hiddenDownloadNames, vault::newKeys, onBytes)
            }
        }
        val (sourceDir, dir) = provider.foldersOf(location) ?: return false
        val file = provider.resolve(location)?.takeIf(VaultFiles::isEncrypted) ?: return false
        val found = Found(sourceDir, dir, location.name, file)
        val copies = if (detailsOf(found)?.separateAudio == true) 2 else 1
        val total = file.length() * 2 * copies
        return choices.following(episode.id, isToEncrypt, total) { onBytes -> decrypt(found, onBytes) }
    }
    // <-- AM (ENCRYPT_ONE)

    /** False if it stays as it is. The one there is goes only once the other is whole and recorded. */
    private suspend fun encrypt(
        location: DownloadRegistry.Location,
        anime: Anime,
        episode: Episode,
        hides: Set<HiddenName>,
        // AM (ENCRYPT_ONE)
        takeKeys: suspend () -> Vault.ReadyKeys? = vault::takeKeys,
        onBytes: (Long) -> Unit = {},
    ): Boolean {
        val entry = provider.resolve(location)?.takeUnless(VaultFiles::isEncrypted) ?: return false
        val video = provider.videoFileOf(entry) ?: return false
        val files = if (entry.isDirectory) entry.listFiles().orEmpty().toList() else listOf(entry)
        val audio = files.firstOrNull { it.name.orEmpty().endsWith(Downloader.AUDIO_SUFFIX) }
        // Something of the user's own, which would be lost.
        val isAlone = files.all { it.uri == video.uri || it.uri == audio?.uri || it.name.orEmpty().startsWith(".") }
        if (!isAlone) return false

        val source = sourceManager.getOrStub(location.sourceId)
        val folder = provider.folderNamesOf(anime, source, hides)
        val dir = provider.getAnimeDir(folder.first, folder.second).getOrThrow()
        // Once on the way, once as it ends up, and the old one until then.
        val space = DiskUtil.getAvailableStorageSpace(dir)
        val size = video.length() + (audio?.length() ?: 0)
        if (space != -1L && space < size * 2 + SPARE_SPACE) return false

        val encrypted = takeKeys()?.let(::EncryptedDownload) ?: return false
        encrypter.begin(encrypted)
        var isDone = false
        try {
            encrypter.sweepLeftovers(dir)
            val tmpDir = dir.createDirectory(encrypted.name + Downloader.TMP_DIR_SUFFIX)
                ?: throw IOException("Could not create a folder")
            val file = encrypter.encrypt(
                encrypted = encrypted,
                video = DownloadEncrypter.Input(video, cipher = null),
                audio = audio?.let { DownloadEncrypter.Input(it, cipher = null) },
                details = EpisodeDetails(
                    sourceId = location.sourceId,
                    sourceName = source.name,
                    // AM (CUSTOM_INFORMATION)
                    animeTitle = anime.ogTitle,
                    animeUrl = anime.url,
                    episodeName = episode.name,
                    episodeNumber = episode.episodeNumber,
                    episodeUrl = episode.url,
                    scanlator = episode.scanlator,
                    quality = location.quality,
                    separateAudio = audio != null,
                ),
                animeDir = dir,
                tmpDir = tmpDir,
                isOnlyCopy = true,
                onBytes = onBytes,
            )
            // Deleted or trashed since.
            val owners = ownersOf(location)
            if (owners.isEmpty() || !entry.exists() || isTrashed(location)) return false

            val name = if (HiddenName.EPISODE in hides) {
                encrypted.name
            } else {
                provider.getEpisodeDirName(episode.name, episode.scanlator, episode.url)
            }
            dir.findFile("$name.${AgeFile.EXTENSION}")?.delete()
            if (!file.renameTo("$name.${AgeFile.EXTENSION}")) throw IOException("Could not name the encrypted file")
            tmpDir.delete()
            isDone = true
            val oldFolders = provider.foldersOf(location)
            preferences.vaultReplacing.set("${location.sourceId}|${location.episodeKey}|${entry.uri}")
            recordAt(owners, folder, name)
            // AM (ENCRYPT_ONE) -->
            // What plays it goes on with it, and what opens it again gets this one.
            val new = dir.findFile("$name.${AgeFile.EXTENSION}") ?: throw IOException("The file is gone")
            if (isInPlayer(location)) vaultFiles.keepForPlayback(new)
            vaultFiles.replaced(video, new, VaultFiles.Part.Video)
            audio?.let { vaultFiles.replaced(it, new, VaultFiles.Part.Audio) }
            // <-- AM (ENCRYPT_ONE)
            entry.delete()
            preferences.vaultReplacing.delete()
            vault.noteFinished(encrypted.ready)
            oldFolders?.let(::deleteEmpty)
        } finally {
            encrypter.end(encrypted, dir, isDone)
        }
        return true
    }

    /** Deletes what [encrypt] had already replaced when it was cut short. */
    private fun finishReplacing() {
        val note = preferences.vaultReplacing.get().split('|', limit = 3).takeIf { it.size == 3 } ?: return
        val (sourceId, episodeKey, uri) = note
        val recorded = registry.snapshot.locateKey(sourceId.toLong(), episodeKey.toLong())
        if (recorded?.isEncrypted == true && provider.resolve(recorded) != null) {
            UniFile.fromUri(context, uri.toUri())?.delete()
        }
        preferences.vaultReplacing.delete()
    }

    /** Puts an encrypted download where [hides] would have it. */
    private suspend fun rename(location: DownloadRegistry.Location, hides: Set<HiddenName>): Boolean {
        val file = provider.resolve(location)?.takeIf(VaultFiles::isEncrypted) ?: return false
        val oldFolders = provider.foldersOf(location) ?: return false
        val details = vaultFiles.detailsOf(file) ?: return false
        val folder = provider.folderNamesOf(details.toAnime(), sourceManager.getOrStub(details.sourceId), hides)
        val name = when {
            HiddenName.EPISODE !in hides ->
                provider.getEpisodeDirName(details.episodeName, details.scanlator, details.episodeUrl)
            VaultFiles.isHidden(location.name) -> location.name
            else -> VaultFiles.hiddenName()
        }
        val dir = provider.getAnimeDir(folder.first, folder.second).getOrThrow()
        val fileName = "$name.${AgeFile.EXTENSION}"
        val isMoving = dir.uri != oldFolders.second.uri
        if (isMoving || name != location.name) {
            if (dir.findFile(fileName) != null) return false
            // The name first: until it has moved it is found, and recorded, where it was.
            if (name != location.name && !file.renameTo(fileName)) throw IOException("Could not rename the file")
            if (isMoving) {
                val renamed = oldFolders.second.findFile(fileName) ?: throw IOException("The file is gone")
                if (!provider.move(renamed, oldFolders.second, dir)) throw IOException("Could not move the file")
            }
        }
        recordAt(ownersOf(location), folder, name)
        if (isMoving) deleteEmpty(oldFolders)
        return true
    }

    /** What is recorded at [location], which is more than one where two entries have the same episode. */
    private fun ownersOf(location: DownloadRegistry.Location): List<DownloadRegistry.Location> =
        registry.snapshot.all().filter { it.path == location.path }.toList()

    /** Records [owners] as the encrypted download [name] in [folder] from now on. */
    private suspend fun recordAt(
        owners: List<DownloadRegistry.Location>,
        folder: Pair<String, String>,
        name: String,
    ) {
        registry.apply(
            owners.map {
                DownloadRegistry.Put(
                    sourceId = it.sourceId,
                    sourceDirName = folder.first,
                    folderName = folder.second,
                    animeKey = it.animeKey,
                    episodeKey = it.episodeKey,
                    name = name,
                    quality = it.quality,
                    isEncrypted = true,
                )
            },
        )
        registry.flush()
    }

    private fun deleteEmpty(folders: Pair<UniFile, UniFile>) {
        val (sourceDir, dir) = folders
        if (provider.deleteIfEmpty(dir)) provider.deleteIfEmpty(sourceDir)
    }

    private fun EpisodeDetails.toAnime(): Anime =
        Anime.create().copy(source = sourceId, url = animeUrl, ogTitle = animeTitle)

    // --------------------------------------------------------------------------------

    private fun detailsOf(found: Found): EpisodeDetails? = try {
        vaultFiles.detailsOf(found.file)
    } catch (e: Exception) {
        logcat(LogPriority.WARN, e) { "ENCRYPTED_DOWNLOADS could not read what a file is" }
        null
    }

    /**
     * Makes [found] the download it would have been without encryption, where that would
     * have been. The encrypted one goes only once the other is whole and recorded, so that
     * wherever this is cut short there is one or the other. False if it stays as it is.
     */
    private suspend fun decrypt(found: Found, onBytes: (Long) -> Unit = {}): Boolean {
        if (found.name.endsWith(TrashManager.TRASHED_DIR_SUFFIX)) return false
        val details = detailsOf(found)
        val (folder, name) = if (details == null) {
            // Not made by Vidi, so what it is called is all there is to go by.
            if (listOf(found.sourceDirName, found.folderName, found.name).any(VaultFiles::isHidden)) return false
            (found.sourceDirName to found.folderName) to found.name
        } else {
            val episodeKey = DownloadRegistry.key(details.episodeUrl)
            // The user's download of it is another one, or in the trash.
            val recorded = registry.snapshot.locateKey(details.sourceId, episodeKey)
            if (recorded != null && pathOf(recorded.sourceDirName, recorded.folderName, recorded.name) != found.path) {
                return false
            }
            if (trashIndex.isDownloadKeyTrashed(details.sourceId, episodeKey)) return false
            // A source is named by its extension, which may not have loaded yet.
            withTimeoutOrNull(30.seconds) { sourceManager.isInitialized.first { it } }
            provider.folderNamesOf(details.toAnime(), sourceManager.getOrStub(details.sourceId)) to
                provider.getEpisodeDirName(details.episodeName, details.scanlator, details.episodeUrl)
        }

        val dir = provider.getAnimeDir(folder.first, folder.second).getOrThrow()
        // There already if this was cut short after: it only gets that name whole.
        val episodeDir = dir.findFile(name)?.takeIf { it.isDirectory }
            ?: writeDecrypted(found, details, dir, name, onBytes)
        if (episodeDir == null) return false
        if (details != null) {
            registry.apply(
                listOf(
                    DownloadRegistry.Put(
                        sourceId = details.sourceId,
                        sourceDirName = folder.first,
                        folderName = folder.second,
                        animeKey = DownloadRegistry.key(details.animeUrl),
                        episodeKey = DownloadRegistry.key(details.episodeUrl),
                        name = name,
                        quality = details.quality,
                        isEncrypted = false,
                    ),
                ),
            )
            registry.flush()
        }
        val video = provider.videoFileOf(episodeDir) ?: return false
        val audio = episodeDir.listFiles().orEmpty()
            .firstOrNull { it.name.orEmpty().endsWith(Downloader.AUDIO_SUFFIX) }
        vaultFiles.replaced(found.file, video, audio ?: video)
        found.file.delete()
        deleteEmpty(found.sourceDir to found.dir)
        return true
    }

    /** The folder an episode is in when it is not encrypted, or null if there is no room for it. */
    private fun writeDecrypted(
        found: Found,
        details: EpisodeDetails?,
        dir: UniFile,
        name: String,
        onBytes: (Long) -> Unit,
    ): UniFile? {
        val hasTwoFiles = details?.separateAudio == true
        val extension = if (details != null) "mkv" else vaultFiles.extensionOf(found.file) ?: return null
        val space = DiskUtil.getAvailableStorageSpace(dir)
        if (space != -1L && space < found.file.length() * (if (hasTwoFiles) 2 else 1) + SPARE_SPACE) return null

        val tmpName = name + Downloader.TMP_DIR_SUFFIX
        dir.findFile(tmpName)?.delete()
        val tmpDir = dir.createDirectory(tmpName) ?: throw IOException("Could not create a folder")
        try {
            val fileName = DiskUtil.buildValidFilename(details?.episodeName ?: found.name)
            fun write(part: VaultFiles.Part, suffix: String) {
                val file = tmpDir.createFile(fileName + suffix) ?: throw IOException("Could not create a file")
                vaultFiles.decrypt(found.file, part, file, onBytes)
            }
            if (hasTwoFiles) {
                write(VaultFiles.Part.Audio, Downloader.AUDIO_SUFFIX)
                write(VaultFiles.Part.Video, Downloader.VIDEO_SUFFIX)
            } else {
                write(VaultFiles.Part.Whole, ".$extension")
            }
            DiskUtil.createNoMediaFile(tmpDir, context)
            if (!tmpDir.renameTo(name)) throw IOException("Could not name the folder")
        } catch (e: Exception) {
            tmpDir.delete()
            throw e
        }
        return dir.findFile(name)
    }

    /** Whose downloads each folder has: its source by id, and its entry by the key to its url. */
    internal class Folders {
        private val sources = HashMap<String, Long>()
        private val entries = HashMap<Pair<String, String>, Pair<Long, Long>>()

        private val locked = HashSet<Pair<String, String>>()

        /** Something in it does not open, and the rest of it is likely no better. */
        fun addLocked(folder: Pair<String, String>) {
            locked += folder
        }

        fun isLocked(folder: Pair<String, String>): Boolean = folder in locked

        fun add(folder: Pair<String, String>, sourceId: Long, animeKey: Long) {
            sources[folder.first] = sourceId
            entries[folder] = sourceId to animeKey
        }

        fun sourceOf(folder: Pair<String, String>): Long? = sources[folder.first]

        fun entryOf(folder: Pair<String, String>): Pair<Long, Long>? = entries[folder]
    }

    companion object {
        private const val SAMPLE_SIZE = 8

        /** Each takes 64 MB, and slows what is on screen down. */
        private const val MAX_WORKERS = 4

        /** How long to keep the user waiting for a download that may not be there. */
        private val FINDING_LASTS = 20.seconds

        /** How long until another look at what is left because it was in the player. */
        private val PUT_OFF_FOR = 1.minutes

        /** Left free when a second copy is made: 200 MB. */
        private const val SPARE_SPACE = 200L * 1024 * 1024

        fun pathOf(sourceDirName: String, folderName: String, name: String): String =
            "${sourceDirName.lowercase()}/$folderName/$name"

        /**
         * Which of [left] to open next. What [shown] has on screen, if it is known where
         * that is. Otherwise whichever says the most: one file tells what source a folder
         * is for, or what entry, and those of the source on screen go first.
         */
        internal fun <T : Any> next(
            left: Collection<T>,
            known: Folders,
            shown: Pair<Long, Long>?,
            folderOf: (T) -> Pair<String, String>,
        ): T = left.minBy {
            val folder = folderOf(it)
            val sourceId = known.sourceOf(folder)
            val entry = known.entryOf(folder)
            when {
                shown != null && entry == shown -> 0
                known.isLocked(folder) -> 5
                shown != null && sourceId == shown.first && entry == null -> 1
                sourceId == null -> 2
                entry == null -> 3
                else -> 4
            }
        }
    }
}
// <-- AM (ENCRYPTED_DOWNLOADS)
