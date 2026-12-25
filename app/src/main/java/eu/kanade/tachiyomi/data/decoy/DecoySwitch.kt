// AM (DUMMY_PASSWORD) -->
package eu.kanade.tachiyomi.data.decoy

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import animiru.feature.cast.CastProxyServerService
import aniyomi.domain.merge.model.MERGED_SOURCE_ID
import aniyomi.source.js.JsProjectEntry
import aniyomi.source.js.JsProjectRepository
import aniyomi.ui.browse.scroller.ScrollerSession
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.track.service.DelayedTrackingUpdateJob
import eu.kanade.domain.track.store.DelayedTrackingStore
import eu.kanade.tachiyomi.App
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.data.backup.create.BackupCreateJob
import eu.kanade.tachiyomi.data.connection.discord.DiscordRPCService
import eu.kanade.tachiyomi.data.connection.syncmiru.SyncDataJob
import eu.kanade.tachiyomi.data.download.DownloadPendingDeleter
import eu.kanade.tachiyomi.data.download.DownloadRegistry
import eu.kanade.tachiyomi.data.download.DownloadStore
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.data.player.service.HttpServerService
import eu.kanade.tachiyomi.data.queue.QueueFillJob
import eu.kanade.tachiyomi.data.torrent.service.TorrentServerService
import eu.kanade.tachiyomi.data.trash.TrashManager
import eu.kanade.tachiyomi.data.vault.AppPassword
import eu.kanade.tachiyomi.data.vault.Vault
import eu.kanade.tachiyomi.data.vault.VaultFiles
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.source.ExternalStreamSource
import eu.kanade.tachiyomi.ui.base.delegate.SecureActivityDelegate
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.player.PlayerBackgroundPlaybackService
import eu.kanade.tachiyomi.ui.player.PlayerMediaHolder
import eu.kanade.tachiyomi.util.system.notificationManager
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import mihon.app.di.AppBindings
import mihon.app.di.appGraph
import tachiyomi.core.common.decoy.Decoy
import tachiyomi.core.common.decoy.Decoy.putHidden
import tachiyomi.core.common.preference.AndroidPreferenceStore
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.storage.nameWithoutExtension
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.backup.service.BackupPreferences
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.domain.storage.service.StoragePreferences
import tachiyomi.source.local.LocalSource
import java.io.File
import kotlin.time.Duration.Companion.seconds

/**
 * Goes from Vidi to the one the dummy password opens, and back. See [Decoy].
 *
 * That one is made anew each time, from what there is then. What is changed in it is not
 * brought back, other than the dummy password itself.
 *
 * Vidi goes on in the same process, but with new instances of everything that has settings
 * or a library behind it, and on a new screen: see App.startOver.
 */
@Inject
@SingleIn(AppScope::class)
class DecoySwitch(
    private val context: Context,
    private val vault: Lazy<Vault>,
    private val registry: DownloadRegistry,
    private val extensionManager: ExtensionManager,
    private val jsProjectRepository: JsProjectRepository,
    private val trashManager: Lazy<TrashManager>,
    private val securityPreferences: SecurityPreferences,
    private val sourcePreferences: SourcePreferences,
    private val backupPreferences: BackupPreferences,
    private val storagePreferences: StoragePreferences,
    private val storageManager: StorageManager,
) {

    // Not the screen's: once begun, leaving Vidi does not stop it half way.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val crossing = Mutex()
    private var clearing: Job? = null

    /** What takes longest, done while the password is still being typed. */
    private class Prepared(
        val shownSources: Set<Long>,
        val downloads: Map<Pair<Long, Long>, Boolean>,
        val made: DecoyDatabase.Made,
        /** Sees whether the library has changed since. */
        val watch: SQLiteConnection,
        val version: Long,
    )

    @Volatile
    private var preparing: Deferred<Prepared?>? = null

    /** The lock is on screen, and the dummy password may be what opens it. To be followed by [relax]. */
    fun prepare() {
        if (Decoy.isActive(context) || !securityPreferences.appPasswordOther.isSet() || preparing != null) return
        preparing = scope.async {
            try {
                clearing?.join()
                val start = SystemClock.elapsedRealtime()
                val shownSources = findSources().shown
                val downloads = findDownloads()
                val watch = BundledSQLiteDriver().open(context.getDatabasePath(AppBindings.DATABASE_NAME).path)
                try {
                    val version = watch.dataVersion()
                    val made = makeDatabase(shownSources, downloads) { isActive }
                    logcat { "DUMMY_PASSWORD prepared in ${SystemClock.elapsedRealtime() - start} ms" }
                    Prepared(shownSources, downloads, made, watch, version)
                } catch (e: Throwable) {
                    watch.close()
                    throw e
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.WARN, e) { "DUMMY_PASSWORD could not prepare" }
                null
            }
        }
    }

    /** The lock is gone, by the real password or for now. */
    fun relax() {
        // It is what is being crossed with.
        if (crossing.isLocked) return
        val prepared = preparing ?: return
        preparing = null
        prepared.cancel()
        clearing = scope.launch {
            prepared.join()
            @OptIn(ExperimentalCoroutinesApi::class)
            if (!prepared.isCancelled) prepared.getCompleted()?.watch?.close()
            clearDecoy()
        }
    }

    /** Changes with every change made to the file over another connection. */
    private fun SQLiteConnection.dataVersion(): Long = prepare("PRAGMA data_version").use {
        it.step()
        it.getLong(0)
    }

    /** Opens the other Vidi, unlocked as [unlocked] says, and does not return to this one. */
    suspend fun cross(unlocked: AppPassword.Outcome.Right): Nothing {
        if (crossing.tryLock()) scope.launch { if (Decoy.isActive(context)) leave(unlocked) else enter(unlocked) }
        awaitCancellation()
    }

    private suspend fun enter(unlocked: AppPassword.Outcome.Right) {
        val start = SystemClock.elapsedRealtime()
        val prepared = try {
            preparing?.await()
        } catch (e: CancellationException) {
            // Let go of in the same moment. This itself is not something that gets cancelled.
            null
        }
        clearing?.join()
        clearDecoySettings()
        val store = Decoy.decoyPreferences(context)
        val sources = findSources()
        val downloads = findDownloads()
        val isUpToDate = prepared != null && prepared.shownSources == sources.shown &&
            prepared.downloads == downloads && prepared.watch.dataVersion() == prepared.version
        prepared?.watch?.close()
        val forgetting = scope.launch { vault.value.forgetOnDevice() }
        val made = try {
            if (isUpToDate) prepared.made else makeDatabase(sources.shown, downloads)
        } catch (e: Exception) {
            // An empty library, then. Anything but the real one.
            logcat(LogPriority.ERROR, e) { "Could not copy the library" }
            context.deleteDatabase(Decoy.decoyNameOf(AppBindings.DATABASE_NAME))
            DecoyDatabase.Made(downloads.keys, emptySet())
        }
        store.edit()
            .copyOf(Decoy.realPreferences(context).all, sources.hidden, made.hiddenLocalEntries)
            .putHidden(
                Decoy.Hidden(
                    sources = sources.hidden,
                    extensions = sources.hiddenExtensions,
                    safeExtensions = sources.safeExtensions,
                    downloads = made.hiddenDownloads.mapTo(HashSet()) { (sourceId, animeKey) ->
                        Decoy.downloadsOf(sourceId, animeKey)
                    },
                    localEntries = made.hiddenLocalEntries,
                ),
            )
            .commit()

        val there = SecurityPreferences(AndroidPreferenceStore(store))
        // To itself, the dummy password is the app password, and the real one the other.
        there.appPasswordLock.set(securityPreferences.appPasswordOther.get())
        there.appPasswordIsPin.set(securityPreferences.appPasswordOtherIsPin.get())
        there.appPasswordOther.set(securityPreferences.appPasswordLock.get())
        there.appPasswordOtherIsPin.set(securityPreferences.appPasswordIsPin.get())
        there.appPasswordOtherVault.set(securityPreferences.vaultLock.get())
        forgetting.join()
        finish(unlocked, store, toDecoy = true)
        logcat { "DUMMY_PASSWORD crossed in ${SystemClock.elapsedRealtime() - start} ms, prepared: $isUpToDate" }
    }

    private suspend fun leave(unlocked: AppPassword.Outcome.Right) {
        val store = Decoy.realPreferences(context)
        val there = SecurityPreferences(AndroidPreferenceStore(store))
        if (securityPreferences.appPasswordLock.isSet()) {
            there.appPasswordOther.set(securityPreferences.appPasswordLock.get())
            there.appPasswordOtherIsPin.set(securityPreferences.appPasswordIsPin.get())
        }
        finish(unlocked, store, toDecoy = false)
    }

    private suspend fun finish(unlocked: AppPassword.Outcome.Right, store: SharedPreferences, toDecoy: Boolean) {
        registry.flush()
        // Whether or not anything changes in it: this waits for the changes above.
        store.edit().commit()
        // Whatever is still to run was meant for this one. The other sets up its own.
        runCatching { context.workManager.cancelAllWork().result.get() }
        withUIContext {
            stopPlaying()
            Decoy.setActive(context, toDecoy)
            (context as App).startOver()
            SecureActivityDelegate.unlock(AppPassword.Outcome.Right(unlocked.key))
            openAnew()
        }
        context.notificationManager.cancelAll()
        context.appGraph.decoySwitch.onCrossed()
    }

    /** Ends what goes on without a screen, as it has been given what is of this Vidi. */
    private fun stopPlaying() {
        PlayerMediaHolder.clearPlaybackRequest()
        PlayerMediaHolder.current?.release()
        ScrollerSession.forget()
        SecureActivityDelegate.dropUnlockRequest()
        listOf(
            PlayerBackgroundPlaybackService::class,
            DiscordRPCService::class,
            HttpServerService::class,
            TorrentServerService::class,
            CastProxyServerService::class,
        ).forEach { context.stopService(Intent(context, it.java)) }
    }

    /** Shows a new screen in place of every one there is, whose contents are of this Vidi. */
    private fun openAnew() {
        val tasks = context.getSystemService(ActivityManager::class.java).appTasks
        val isOnScreen = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        if (!isOnScreen) {
            // The user has left, and is not to be shown it by coming back.
            tasks.forEach { it.finishAndRemoveTask() }
            return
        }
        // A player in picture-in-picture can have one of its own.
        tasks.drop(1).forEach { it.finishAndRemoveTask() }
        context.startActivity(
            Intent(context, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION,
            ),
        )
    }

    /** As Vidi starts, whichever of the two it opens as. */
    fun onProcessStart() {
        if (!Decoy.isActive(context)) clearing = scope.launch { clearDecoy() }
    }

    /** This is of the Vidi that has just been opened by the other. */
    private fun onCrossed() {
        onProcessStart()
        scope.launch {
            LibraryUpdateJob.setupTask(context)
            BackupCreateJob.setupTask(context)
            SyncDataJob.setupTask(context)
            DelayedTrackingUpdateJob.setupTask(context)
            QueueFillJob.start(context)
            trashManager.value.scheduleSweep()
        }
    }

    // --- What is shown --------------------------------------------------------

    private class Sources(
        val shown: Set<Long>,
        val hidden: Set<Long>,
        val hiddenExtensions: Set<String>,
        val safeExtensions: Set<String>,
    )

    /**
     * Only what is known not to be 18+ is shown. Of a source whose extension is gone, or
     * does not load, there is no telling.
     */
    private suspend fun findSources(): Sources {
        val answers = securityPreferences.adultSourceOverrideMap()
        val shown = hashSetOf(LocalSource.ID, MERGED_SOURCE_ID, ExternalStreamSource.ID)
        val hidden = HashSet<Long>()
        val hiddenExtensions = HashSet<String>()
        val safeExtensions = HashSet<String>()

        val extensions = withTimeoutOrNull(LOADING_LASTS) { extensionManager.installedExtensionsFlow.first() }
        extensions.orEmpty().forEach { extension ->
            val ids = extension.sources.map { it.id }
            // An extension is seen as one, so if any of it is hidden then all of it is.
            if (ids.any { answers[it] ?: extension.isNsfw }) {
                hidden += ids
                hiddenExtensions += extension.pkgName
            } else {
                shown += ids
                if (extension.isNsfw) safeExtensions += extension.pkgName
            }
        }
        jsProjectRepository.entries.value.filterIsInstance<JsProjectEntry.Readable>().forEach {
            // JsProjectRepository goes by the flag as well, so an answer cannot clear it.
            val isAdult = it.project.manifest.nsfw || answers[it.project.id] == true
            (if (isAdult) hidden else shown) += it.project.id
        }
        answers.forEach { (id, isAdult) -> if (isAdult) hidden += id }
        return Sources(shown - hidden, hidden, hiddenExtensions, safeExtensions)
    }

    /** Entries with downloads, and whether any of those is encrypted. */
    private suspend fun findDownloads(): Map<Pair<Long, Long>, Boolean> {
        if (registry.snapshot.isEmpty()) registry.load()
        val recorded = registry.snapshot.all().toList()
        val encrypted = encryptedAmong(recorded)
        return recorded
            .groupBy({ it.sourceId to it.animeKey }, { it in encrypted })
            .mapValues { (_, isEncrypted) -> isEncrypted.any { it } }
    }

    /**
     * As recorded, or if that does not say yet, by a look at the files. Each folder is listed
     * once, and one that cannot be is taken to be.
     */
    private suspend fun encryptedAmong(
        downloads: List<DownloadRegistry.Location>,
    ): Set<DownloadRegistry.Location> = coroutineScope {
        val (hidden, others) = downloads.partition { it.isEncrypted }
        // Listing every folder takes long, and is only for a record from before it said.
        if (registry.saysEncrypted || !securityPreferences.vaultLock.isSet()) return@coroutineScope hidden.toSet()
        val sourceDirs = storageManager.getDownloadsDirectory()?.listFiles().orEmpty()
            .associateBy { it.name.orEmpty().lowercase() }
        val found = others.groupBy { it.sourceDirName.lowercase() }.map { (sourceDirName, inSource) ->
            async {
                val folders = sourceDirs[sourceDirName]?.listFiles().orEmpty().associateBy { it.name }
                inSource.groupBy { it.folderName }.map { (folderName, inFolder) ->
                    async {
                        val folder = folders[folderName] ?: return@async emptyList()
                        val names = folder.listFiles()?.filter(VaultFiles::isEncrypted)
                            ?.mapTo(HashSet()) { it.nameWithoutExtension }
                        inFolder.filter { names == null || it.name in names }
                    }
                }.awaitAll().flatten()
            }
        }
        (hidden + found.awaitAll().flatten()).toSet()
    }

    private fun makeDatabase(
        shownSources: Set<Long>,
        downloads: Map<Pair<Long, Long>, Boolean>,
        isWanted: () -> Boolean = { true },
    ): DecoyDatabase.Made {
        context.deleteDatabase(Decoy.decoyNameOf(AppBindings.DATABASE_NAME))
        val target = context.getDatabasePath(Decoy.decoyNameOf(AppBindings.DATABASE_NAME))
        // With the driver Vidi's own connections use: two of them on a file at once would
        // not know of each other's locks.
        return BundledSQLiteDriver().open(target.path).use {
            DecoyDatabase(it, shownSources, downloads, DownloadRegistry::key, isWanted)
                .fillFrom(context.getDatabasePath(AppBindings.DATABASE_NAME).path)
        }
    }

    // --- Settings ---------------------------------------------------------------

    /** The settings as they are, other than what is about what is hidden, or goes out from here. */
    private fun SharedPreferences.Editor.copyOf(
        all: Map<String, *>,
        hiddenSources: Set<Long>,
        hiddenLocalEntries: Set<String>,
    ): SharedPreferences.Editor {
        val leftOut = securityPreferences.ofEncryption.mapTo(HashSet()) { it.key() }
        all.forEach { (key, value) ->
            if (key !in leftOut && !isOfSync(key)) put(key, value)
        }

        val hiddenIds = hiddenSources.mapTo(HashSet()) { it.toString() }
        putStringSet(sourcePreferences.pinnedSources, sourcePreferences.pinnedSources.get() - hiddenIds)
        if (sourcePreferences.lastUsedSource.get() in hiddenSources) remove(sourcePreferences.lastUsedSource.key())
        putStringSet(
            securityPreferences.adultSourceOverrides,
            securityPreferences.adultSourceOverrides.get().filterTo(HashSet()) { it.endsWith(":0") },
        )
        val filed = sourcePreferences.sourcesTabSourcesInCategories.get()
        val filedShown = filed.filterNotTo(HashSet()) { it.substringBefore('|') in hiddenIds }
        // The name of one can say what is in it.
        val emptied = filed.mapTo(HashSet()) { it.substringAfter('|') } -
            filedShown.mapTo(HashSet()) { it.substringAfter('|') }
        putStringSet(sourcePreferences.sourcesTabSourcesInCategories, filedShown)
        putStringSet(sourcePreferences.sourcesTabCategories, sourcePreferences.sourcesTabCategories.get() - emptied)
        putBoolean(sourcePreferences.showNsfwSource.key(), false)
        // Automatic ones take the place of the oldest, which would be real ones.
        putInt(backupPreferences.backupInterval.key(), 0)
        putStringSet(
            storagePreferences.extraLocalFolders,
            storagePreferences.extraLocalFolders.get().filterNotTo(HashSet()) { Uri.encode(it) in hiddenLocalEntries },
        )
        return this
    }

    private fun SharedPreferences.Editor.putStringSet(preference: Preference<Set<String>>, value: Set<String>) {
        putStringSet(preference.key(), value)
    }

    @Suppress("UNCHECKED_CAST")
    private fun SharedPreferences.Editor.put(key: String, value: Any?) {
        when (value) {
            is Boolean -> putBoolean(key, value)
            is Int -> putInt(key, value)
            is Long -> putLong(key, value)
            is Float -> putFloat(key, value)
            is String -> putString(key, value)
            is Set<*> -> putStringSet(key, value as Set<String>)
        }
    }

    /** Syncing would have the decoy replace what is on the server, or bring what is there here. */
    private fun isOfSync(key: String): Boolean =
        key.startsWith("sync_") || "connection_sync_" in key || "connection_google_drive_" in key

    // ----------------------------------------------------------------------------

    private fun clearDecoy() {
        context.deleteDatabase(Decoy.decoyNameOf(AppBindings.DATABASE_NAME))
        clearDecoySettings()
    }

    private fun clearDecoySettings() {
        for (name in listOf(DownloadStore.STORE, DownloadPendingDeleter.STORE, DelayedTrackingStore.STORE)) {
            context.deleteSharedPreferences(Decoy.decoyNameOf(name))
        }
        context.deleteSharedPreferences(Decoy.decoyPreferencesName(context))
        File(context.filesDir, Decoy.decoyNameOf(Vault.KNOWN_KEYS_FILE)).delete()
    }

    private companion object {
        val LOADING_LASTS = 20.seconds
    }
}
// <-- AM (DUMMY_PASSWORD)
