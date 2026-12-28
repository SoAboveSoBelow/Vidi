package eu.kanade.tachiyomi.data.backup.restore

import android.content.Context
import android.net.Uri
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import eu.kanade.tachiyomi.data.backup.BackupDecoder
import eu.kanade.tachiyomi.data.backup.BackupNotifier
import eu.kanade.tachiyomi.data.backup.models.BackupAnime
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupCustomButtons
import eu.kanade.tachiyomi.data.backup.models.BackupExtension
import eu.kanade.tachiyomi.data.backup.models.BackupFeed
import eu.kanade.tachiyomi.data.backup.models.BackupJsProject
import eu.kanade.tachiyomi.data.backup.models.BackupExtensionStore
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSavedSearch
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import eu.kanade.tachiyomi.data.backup.restore.restorers.AnimeRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.BackupEntryResolver
import eu.kanade.tachiyomi.data.backup.restore.restorers.CategoriesRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.CustomButtonRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.DownloadStateRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.EntryExtrasRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.ExtensionStoreRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.ExtensionsRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.FeedRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.JsProjectsRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.MergeRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.PreferenceRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.SavedSearchRestorer
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.vault.VaultBackups
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import logcat.LogPriority
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.createFileInCacheDir
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.Database
import tachiyomi.domain.anime.interactor.GetAnimeByUrlAndSourceId
import tachiyomi.domain.episode.interactor.GetEpisodesByAnimeId
import tachiyomi.i18n.MR
import tachiyomi.i18n.aniyomi.AYMR
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch

@OptIn(ExperimentalAtomicApi::class)
@AssistedInject
class BackupRestorer(
    @Assisted private val notifier: BackupNotifier,
    @Assisted private val isSync: Boolean,
    private val context: Context,

    private val database: Database,
    private val downloadCache: DownloadCache,
    private val categoriesRestorer: CategoriesRestorer,
    private val preferenceRestorer: PreferenceRestorer,
    private val extensionStoreRestorer: ExtensionStoreRestorer,
    private val animeRestorer: AnimeRestorer,
    private val backupDecoder: BackupDecoder,
    // AY -->
    private val customButtonRestorer: CustomButtonRestorer,
    private val extensionsRestorer: ExtensionsRestorer,
    // AM (JS_PROJECT_SOURCES) -->
    private val jsProjectsRestorer: JsProjectsRestorer,
    // AM (KOMIKKU_BROWSE)
    private val savedSearchRestorer: SavedSearchRestorer,
    private val feedRestorer: FeedRestorer,
    // <-- AM (JS_PROJECT_SOURCES)
    // <-- AY
    // AM -->
    private val mergeRestorer: MergeRestorer,
    private val entryExtrasRestorer: EntryExtrasRestorer,
    private val downloadStateRestorer: DownloadStateRestorer,
    private val getAnimeByUrlAndSourceId: GetAnimeByUrlAndSourceId,
    private val getEpisodesByAnimeId: GetEpisodesByAnimeId,
    // <-- AM
    // AM (ENCRYPTED_BACKUPS)
    private val vaultBackups: VaultBackups,
) {

    @AssistedFactory
    fun interface Factory {
        fun create(notifier: BackupNotifier, isSync: Boolean): BackupRestorer
    }

    private var restoreAmount = 0
    private val restoreProgress = AtomicInt(0)
    private val errors = CopyOnWriteArrayList<Pair<Date, String>>()

    /**
     * Mapping of source ID to source name from backup data
     */
    private var sourceMapping: Map<Long, String> = emptyMap()

    suspend fun restore(uri: Uri, options: RestoreOptions) {
        val startTime = System.currentTimeMillis()

        restoreFromFile(uri, options)

        // Invalidate download cache to ensure UI reflects any restored downloads
        if (options.libraryEntries) {
            try {
                downloadCache.invalidateCache()
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Failed to invalidate download cache after restore" }
            }
        }

        val time = System.currentTimeMillis() - startTime

        val logFile = writeErrorLog()

        notifier.showRestoreComplete(
            time,
            errors.size,
            logFile.parent,
            logFile.name,
            isSync,
        )
    }

    private suspend fun restoreFromFile(uri: Uri, options: RestoreOptions) {
        val backup = backupDecoder.decode(uri)
        // AM (ENCRYPTED_BACKUPS)
        vaultBackups.adopt(backup.backupPasswords)

        // Store source mapping for error messages
        val backupMaps = backup.backupSources
        sourceMapping = backupMaps.associate { it.sourceId to it.name }

        if (options.libraryEntries) {
            restoreAmount += backup.backupAnime.size
        }
        if (options.categories) {
            restoreAmount += 1
        }
        if (options.appSettings) {
            restoreAmount += 1
        }
        if (options.extensionStores) {
            restoreAmount += backup.backupExtensionStores.size
        }
        if (options.sourceSettings) {
            restoreAmount += 1
        }
        // AY -->
        if (options.customButtons) {
            restoreAmount += 1
        }
        if (options.extensions) {
            restoreAmount += 1
        }
        // <-- AY
        // AM (JS_PROJECTS_ARE_NOT_OPTIONAL) -->
        // Its own step when the extension step is not running, since that is the
        // step it used to be folded into - see restoreJsProjects.
        if (!options.extensions && backup.backupJsProjects.isNotEmpty()) {
            restoreAmount += 1
        }
        // <-- AM (JS_PROJECTS_ARE_NOT_OPTIONAL)
        // AM -->
        if (needsSecondPass(options)) {
            restoreAmount += 1
        }
        // <-- AM

        coroutineScope {
            if (options.categories) {
                restoreCategories(backup.backupCategories)
            }
            if (options.appSettings) {
                restoreAppPreferences(backup.backupPreferences, backup.backupCategories.takeIf { options.categories })
            }
            if (options.sourceSettings) {
                // AM (KOMIKKU_BROWSE)
                restoreSourcePreferences(
                    backup.backupSourcePreferences,
                    backup.backupSavedSearches,
                    backup.backupFeeds,
                )
            }
            if (options.libraryEntries) {
                restoreAnime(backup.backupAnime, if (options.categories) backup.backupCategories else emptyList())
            }
            if (options.extensionStores) {
                restoreExtensionStores(backup.backupExtensionStores)
            }
            // AY -->
            if (options.customButtons) {
                restoreCustomButtons(backup.backupCustomButton)
            }
            if (options.extensions) {
                restoreExtensions(backup.backupExtensions, backup.backupJsProjects)
            }
            // <-- AY
            // AM (JS_PROJECTS_ARE_NOT_OPTIONAL) -->
            // Restored whether or not the extension list is, to match what the
            // backup now always carries.
            else if (backup.backupJsProjects.isNotEmpty()) {
                restoreJsProjects(backup.backupJsProjects)
            }
            // <-- AM (JS_PROJECTS_ARE_NOT_OPTIONAL)

            // TODO: optionally trigger online library + tracker update
        }

        // AM -->
        // Second pass. Everything below is a reference from one restored row to
        // another - a merge child to its parent, an exclusion to an episode, a
        // reordered episode to the entry it was reordered in - and the ids on both
        // ends are assigned by the pass above. It therefore cannot run inside that
        // coroutineScope: the rows have to be settled first, and sequencing it here
        // is the only thing that guarantees they are.
        if (needsSecondPass(options)) {
            restoreEntryStructure(backup.backupAnime, options)
        }
        // <-- AM
    }

    // AM -->
    private fun needsSecondPass(options: RestoreOptions): Boolean = options.libraryEntries

    /**
     * Restores what hangs off an entry rather than being part of it: merge
     * membership and settings, seasons, custom episode order and names, pinned
     * tags, and which episodes were downloaded elsewhere.
     *
     * Entries the user chose not to restore, and references to episodes a source
     * no longer lists, resolve to nothing and are skipped - a backup naming
     * something absent is ordinary, not a failure.
     */
    private suspend fun restoreEntryStructure(
        backupAnimes: List<BackupAnime>,
        options: RestoreOptions,
    ) = coroutineScope {
        val resolver = BackupEntryResolver(getAnimeByUrlAndSourceId, getEpisodesByAnimeId)

        backupAnimes.forEach { backupAnime ->
            ensureActive()

            val anime = resolver.anime(backupAnime.source, backupAnime.url) ?: return@forEach

            try {
                entryExtrasRestorer.restore(anime, backupAnime, resolver)
                // AM (A_BACKUP_CARRIES_WHAT_A_MERGE_IS_MADE_OF) -->
                // A merge that came back holding less than it had is reported
                // where every other restore problem already is. Silence here is
                // how an entry built from a hundred sources could restore as
                // thirty and still look like a clean finish.
                val mergeResult = mergeRestorer.restore(anime, backupAnime, resolver)
                if (!mergeResult.complete) {
                    val sourceName = sourceMapping[backupAnime.source] ?: backupAnime.source.toString()
                    val detail = if (mergeResult.keptExisting) {
                        "kept this device's ${mergeResult.declared - mergeResult.resolved} " +
                            "unmatched sources instead of replacing them"
                    } else {
                        "${mergeResult.declared - mergeResult.resolved} of " +
                            "${mergeResult.declared} merged sources not found"
                    }
                    errors.add(Date() to "${backupAnime.title} [$sourceName]: $detail")
                }
                // <-- AM (A_BACKUP_CARRIES_WHAT_A_MERGE_IS_MADE_OF)
                downloadStateRestorer.restore(anime, backupAnime, resolver)
            } catch (e: Exception) {
                ensureActive()
                val sourceName = sourceMapping[backupAnime.source] ?: backupAnime.source.toString()
                errors.add(Date() to "${backupAnime.title} [$sourceName]: ${e.message}")
            }
        }

        val progress = restoreProgress.incrementAndFetch()
        notifier.showRestoreProgress(
            context.stringResource(MR.strings.label_library),
            progress,
            restoreAmount,
            isSync,
        )
    }
    // <-- AM

    private fun CoroutineScope.restoreCategories(backupCategories: List<BackupCategory>) = launch {
        ensureActive()
        categoriesRestorer(backupCategories)

        val progress = restoreProgress.incrementAndFetch()
        notifier.showRestoreProgress(
            context.stringResource(MR.strings.categories),
            progress,
            restoreAmount,
            isSync,
        )
    }

    private fun CoroutineScope.restoreAnime(
        backupAnimes: List<BackupAnime>,
        backupCategories: List<BackupCategory>,
    ) = launch {
        // AM (SEASON_PARENT_LINK): the backup's own row id for each entry mapped to
        // the one this device assigned. Seasons name their parent by the former, so
        // they can only be linked once every entry has been through the loop below.
        val restoredIdByBackupId = mutableMapOf<Long, Long>()

        animeRestorer.sortByNew(backupAnimes)
            .chunked(100)
            .forEach { chunk ->
                val restoredAsBatch = try {
                    database.transaction {
                        chunk.forEach {
                            ensureActive()
                            // AM (CUSTOM_INFORMATION) -->
                            val customInfo = it.getCustomAnimeInfo()
                            // <-- AM (CUSTOM_INFORMATION)
                            val restored = animeRestorer.restore(it, backupCategories, customInfo)
                            it.id?.let { backupId -> restoredIdByBackupId[backupId] = restored.id }
                        }
                    }
                    true
                } catch (e: Exception) {
                    ensureActive()
                    logcat(LogPriority.WARN, e) { "Batch restore failed, retrying entry by entry" }
                    false
                }

                if (restoredAsBatch) {
                    restoreProgress.addAndFetch(chunk.size)
                } else {
                    chunk.forEach {
                        ensureActive()

                        try {
                            // AM (CUSTOM_INFORMATION) -->
                            val customInfo = it.getCustomAnimeInfo()
                            // <-- AM (CUSTOM_INFORMATION)
                            val restored = animeRestorer.restore(it, backupCategories, customInfo)
                            it.id?.let { backupId -> restoredIdByBackupId[backupId] = restored.id }
                        } catch (e: Exception) {
                            ensureActive()
                            val sourceName = sourceMapping[it.source] ?: it.source.toString()
                            errors.add(Date() to "${it.title} [$sourceName]: ${e.message}")
                        }

                        restoreProgress.incrementAndFetch()
                    }
                }

                notifier.showRestoreProgress(chunk.last().title, restoreProgress.load(), restoreAmount, isSync)
            }

        // AM (SEASON_PARENT_LINK) -->
        linkSeasonsToParents(backupAnimes, restoredIdByBackupId)
        // <-- AM (SEASON_PARENT_LINK)
    }

    // AM (SEASON_PARENT_LINK) -->
    /**
     * Reattaches restored seasons to their restored parents.
     *
     * A backup names a season's parent by the row id it had on the device the
     * backup came from, which means nothing here - so the link is resolved through
     * the ids this restore assigned, after every entry exists.
     *
     * Two cases are deliberately left alone rather than guessed at. An entry with
     * no id in the backup predates the field and cannot be matched to anything; and
     * a parent that was not restored - because the user deselected it, or it failed
     * - leaves the season's existing parent untouched, since clearing it would
     * break an entry that was already correctly arranged on this device.
     */
    private suspend fun linkSeasonsToParents(
        backupAnimes: List<BackupAnime>,
        restoredIdByBackupId: Map<Long, Long>,
    ) {
        backupAnimes.forEach { backupAnime ->
            val backupParentId = backupAnime.parentId ?: return@forEach
            val backupId = backupAnime.id ?: return@forEach
            val animeId = restoredIdByBackupId[backupId] ?: return@forEach
            val parentId = restoredIdByBackupId[backupParentId] ?: return@forEach

            try {
                animeRestorer.linkToParent(animeId = animeId, parentId = parentId)
            } catch (e: Exception) {
                val sourceName = sourceMapping[backupAnime.source] ?: backupAnime.source.toString()
                errors.add(Date() to "${backupAnime.title} [$sourceName]: ${e.message}")
            }
        }
    }
    // <-- AM (SEASON_PARENT_LINK)

    private fun CoroutineScope.restoreAppPreferences(
        preferences: List<BackupPreference>,
        categories: List<BackupCategory>?,
    ) = launch {
        ensureActive()
        preferenceRestorer.restoreApp(
            preferences,
            categories,
        )

        val progress = restoreProgress.incrementAndFetch()
        notifier.showRestoreProgress(
            context.stringResource(MR.strings.app_settings),
            progress,
            restoreAmount,
            isSync,
        )
    }

    private fun CoroutineScope.restoreSourcePreferences(
        preferences: List<BackupSourcePreferences>,
        // AM (KOMIKKU_BROWSE)
        savedSearches: List<BackupSavedSearch>,
        feeds: List<BackupFeed>,
    ) = launch {
        ensureActive()
        preferenceRestorer.restoreSource(preferences)
        // AM (KOMIKKU_BROWSE): part of the source settings step, so it takes no step of its own.
        // Saved searches first: feed rows point at them.
        savedSearchRestorer(savedSearches)
        feedRestorer(feeds)

        val progress = restoreProgress.incrementAndFetch()
        notifier.showRestoreProgress(
            context.stringResource(MR.strings.source_settings),
            progress,
            restoreAmount,
            isSync,
        )
    }

    private fun CoroutineScope.restoreExtensionStores(
        backupExtensionStores: List<BackupExtensionStore>,
    ) = launch {
        backupExtensionStores
            .chunked(100)
            .forEach { chunk ->
                database.transaction {
                    chunk.forEach {
                        ensureActive()

                        try {
                            extensionStoreRestorer(it)
                        } catch (e: Exception) {
                            errors.add(Date() to "Error Adding Repo: ${it.name} : ${e.message}")
                        }

                        restoreProgress.incrementAndFetch()
                    }
                }

                notifier.showRestoreProgress(
                    context.stringResource(MR.strings.extensionStores),
                    restoreProgress.load(),
                    restoreAmount,
                    isSync,
                )
            }
    }

    // AY -->
    private fun CoroutineScope.restoreCustomButtons(customButtons: List<BackupCustomButtons>) = launch {
        ensureActive()
        customButtonRestorer(customButtons)

        val progress = restoreProgress.incrementAndFetch()
        notifier.showRestoreProgress(
            context.stringResource(AYMR.strings.custom_button_settings),
            progress,
            restoreAmount,
            isSync,
        )
    }

    // AM (JS_PROJECTS_ARE_NOT_OPTIONAL) -->
    /**
     * Projects alone, for a restore that is not restoring the extension list.
     *
     * The same body as the tail of [restoreExtensions], progress tick included,
     * so the two paths are interchangeable from the notification's point of view.
     */
    private fun CoroutineScope.restoreJsProjects(
        jsProjects: List<BackupJsProject>,
    ) = launch {
        ensureActive()
        jsProjectsRestorer.restoreJsProjects(jsProjects)

        val progress = restoreProgress.incrementAndFetch()
        notifier.showRestoreProgress(
            context.stringResource(MR.strings.source_settings),
            progress,
            restoreAmount,
            isSync,
        )
    }
    // <-- AM (JS_PROJECTS_ARE_NOT_OPTIONAL)

    private fun CoroutineScope.restoreExtensions(
        extensions: List<BackupExtension>,
        // AM (JS_PROJECT_SOURCES) -->
        jsProjects: List<BackupJsProject>,
        // <-- AM (JS_PROJECT_SOURCES)
    ) = launch {
        ensureActive()
        extensionsRestorer.restoreExtensions(extensions)
        // AM (JS_PROJECT_SOURCES) -->
        // Folded into this step on purpose: a separate launch would need its own
        // entry in restoreAmount, and the progress total is computed elsewhere.
        jsProjectsRestorer.restoreJsProjects(jsProjects)
        // <-- AM (JS_PROJECT_SOURCES)

        val progress = restoreProgress.incrementAndFetch()
        notifier.showRestoreProgress(
            context.stringResource(MR.strings.source_settings),
            progress,
            restoreAmount,
            isSync,
        )
    }
    // <-- AY

    private fun writeErrorLog(): File {
        try {
            if (errors.isNotEmpty()) {
                val file = context.createFileInCacheDir("animiru_restore_error.txt")
                val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault())

                file.bufferedWriter().use { out ->
                    errors.forEach { (date, message) ->
                        out.write("[${sdf.format(date)}] $message\n")
                    }
                }
                return file
            }
        } catch (_: Exception) {
            // Empty
        }
        return File("")
    }
}
