package eu.kanade.tachiyomi.data.backup.create

import android.content.Context
import android.net.Uri
// AM (A_BACKUP_CARRIES_WHAT_A_MERGE_IS_MADE_OF)
import aniyomi.domain.merge.repository.MergeChildRepository
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.backup.BackupFileValidator
import eu.kanade.tachiyomi.data.backup.create.creators.AnimeBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.CategoriesBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.CustomButtonBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.ExtensionStoresBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.ExtensionsBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.FeedBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.JsProjectsBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.PreferenceBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.SavedSearchBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.SourcesBackupCreator
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupAnime
import eu.kanade.tachiyomi.data.backup.models.BackupAnimeChunk
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupCustomButtons
import eu.kanade.tachiyomi.data.backup.models.BackupExtension
import eu.kanade.tachiyomi.data.backup.models.BackupFeed
import eu.kanade.tachiyomi.data.backup.models.BackupJsProject
import eu.kanade.tachiyomi.data.backup.models.BackupExtensionStore
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSavedSearch
import eu.kanade.tachiyomi.data.backup.models.BackupSource
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import eu.kanade.tachiyomi.data.vault.AgeFile
import eu.kanade.tachiyomi.data.vault.BackupPasswordException
import eu.kanade.tachiyomi.data.vault.VaultBackups
import kotlinx.serialization.protobuf.ProtoBuf
import logcat.LogPriority
import okio.buffer
import okio.gzip
import okio.sink
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.anime.interactor.GetFavorites
import tachiyomi.domain.anime.model.Anime
import tachiyomi.domain.anime.repository.AnimeRepository
import tachiyomi.domain.backup.service.BackupPreferences
import tachiyomi.i18n.MR
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.time.Clock
import tachiyomi.i18n.animiru.AMMR

@AssistedInject
class BackupCreator(
    @Assisted private val isAutoBackup: Boolean,
    private val context: Context,
    private val parser: ProtoBuf,
    private val getFavorites: GetFavorites,
    private val backupPreferences: BackupPreferences,
    private val animeRepository: AnimeRepository,
    // AM (A_BACKUP_CARRIES_WHAT_A_MERGE_IS_MADE_OF)
    private val mergeChildRepository: MergeChildRepository,
    private val categoriesBackupCreator: CategoriesBackupCreator,
    private val animeBackupCreator: AnimeBackupCreator,
    private val preferenceBackupCreator: PreferenceBackupCreator,
    private val extensionStoresBackupCreator: ExtensionStoresBackupCreator,
    private val sourcesBackupCreator: SourcesBackupCreator,
    private val backupFileValidator: BackupFileValidator,
    // AY -->
    private val customButtonBackupCreator: CustomButtonBackupCreator,
    private val extensionsBackupCreator: ExtensionsBackupCreator,
    // AM (JS_PROJECT_SOURCES) -->
    private val jsProjectsBackupCreator: JsProjectsBackupCreator,
    // <-- AM (JS_PROJECT_SOURCES)
    // <-- AY
    // AM (KOMIKKU_BROWSE)
    private val savedSearchBackupCreator: SavedSearchBackupCreator,
    // AM (KOMIKKU_BROWSE)
    private val feedBackupCreator: FeedBackupCreator,
    // AM (ENCRYPTED_BACKUPS)
    private val vaultBackups: VaultBackups,
) {
    @AssistedFactory
    fun interface Factory {
        fun create(isAutoBackup: Boolean): BackupCreator
    }

    suspend fun backup(uri: Uri, options: BackupOptions): String {
        var file: UniFile? = null
        try {
            // AM (ENCRYPTED_BACKUPS): never one that is not in its place, nor the oldest
            // deleted for nothing.
            val key = if (vaultBackups.isOn) {
                vaultBackups.key()
                    ?: throw BackupPasswordException(context.stringResource(AMMR.strings.am_backup_needs_password))
            } else {
                null
            }

            file = if (isAutoBackup) {
                // Get dir of file and create
                val dir = UniFile.fromUri(context, uri)

                // Delete older backups
                dir?.listFiles { _, filename -> FILENAME_REGEX.matches(filename) }
                    .orEmpty()
                    .sortedByDescending { it.name }
                    .drop(MAX_AUTO_BACKUPS - 1)
                    .forEach { it.delete() }

                // Create new file to place backup
                dir?.createFile(getFilename(isEncrypted = key != null))
            } else {
                UniFile.fromUri(context, uri)
            }

            if (file == null || !file.isFile) {
                throw IllegalStateException(context.stringResource(MR.strings.create_backup_file_error))
            }

            // AM (A_BACKUP_IS_WRITTEN_ONE_ENTRY_AT_A_TIME) -->
            // Entries are encoded and written one at a time, straight into the
            // gzip sink, rather than built into a list and handed whole to
            // encodeToByteArray - which held the entire object graph and a
            // complete second copy of it as bytes, and is what a large library
            // runs out of memory on. See BackupAnimeChunk for why concatenating
            // the records is equivalent to the single-shot encode.
            //
            // The source ids are collected as the entries go past, because
            // backupSources() used to derive them from the entry list that no
            // longer exists by the time it is needed.
            var bytesWritten = 0L
            val sourceIds = linkedSetOf<Long>()

            file.openOutputStream()
                .also {
                    // Force overwrite old file
                    (it as? FileOutputStream)?.channel?.truncate(0)
                }
                // AM (ENCRYPTED_BACKUPS)
                .let { key?.encrypting(it) ?: it }
                .sink().gzip().buffer().use { sink ->
                    if (options.libraryEntries) {
                        val session = animeBackupCreator.session(options)

                        suspend fun write(anime: Anime) {
                            val entry = session.create(anime)
                            sourceIds += entry.source
                            val bytes = parser.encodeToByteArray(
                                BackupAnimeChunk.serializer(),
                                BackupAnimeChunk(listOf(entry)),
                            )
                            sink.write(bytes)
                            bytesWritten += bytes.size
                        }

                        getFavorites.await().forEach { write(it) }

                        // AM (A_BACKUP_CARRIES_WHAT_A_MERGE_IS_MADE_OF) -->
                        // The children of merged entries that the walk above
                        // cannot reach, because "remove originals from library"
                        // cleared their favorite flag.
                        //
                        // Not behind options.seenEntries: these are not entries
                        // the user merely watched, they are what their merged
                        // entries are made of, and a merge whose children are
                        // absent from the file cannot be rebuilt on restore -
                        // MergeRestorer skips a child it cannot resolve, so the
                        // merge comes back holding only the part of itself that
                        // qualified some other way. They are written whenever
                        // the entries themselves are.
                        //
                        // They stay favorite = 0 on the wire, so restoring one
                        // puts it back as a child without putting it in the
                        // library - which is the whole point of the flag having
                        // been cleared.
                        mergeChildRepository.getNonFavoriteLibraryChildren()
                            .forEach { write(it) }
                        // <-- AM (A_BACKUP_CARRIES_WHAT_A_MERGE_IS_MADE_OF)

                        if (options.seenEntries) {
                            // Walked by id so the whole non-library side is
                            // never resident at once.
                            var afterId = 0L
                            while (true) {
                                val batch = animeRepository.getSeenAnimeNotReachableFromLibraryAfter(
                                    afterId,
                                    SEEN_ENTRY_BATCH_SIZE,
                                )
                                if (batch.isEmpty()) break
                                batch.forEach { write(it) }
                                afterId = batch.last().id
                            }
                        }
                    }

                    // Everything that is not an entry, as one message. Written
                    // last because the source ids are only known once the
                    // entries have been walked; proto fields carry their own
                    // numbers, so order on the wire does not matter - which
                    // BackupDetector already relies on to read a file whose
                    // entry field it does not declare.
                    val backup = Backup(
                        backupPreferences = backupAppPreferences(options),
                        backupSourcePreferences = backupSourcePreferences(options),

                        // AY -->
                        isLegacy = false,
                        backupAnime = emptyList(),
                        backupCategories = backupCategories(options),
                        backupSources = backupSources(sourceIds),
                        backupExtensions = backupExtensions(options),
                        backupExtensionStores = backupExtensionStores(options),
                        backupCustomButton = backupCustomButtons(options),
                        // <-- AY
                        // AM (JS_PROJECT_SOURCES) -->
                        backupJsProjects = backupJsProjects(options),
                        // AM (KOMIKKU_BROWSE)
                        backupSavedSearches = backupSavedSearches(options),
                        // AM (KOMIKKU_BROWSE)
                        backupFeeds = backupFeeds(options),
                        // AM (ENCRYPTED_BACKUPS)
                        backupPasswords = key?.passwords.orEmpty(),
                        // <-- AM (JS_PROJECT_SOURCES)
                    )
                    val metaBytes = parser.encodeToByteArray(Backup.serializer(), backup)
                    sink.write(metaBytes)
                    bytesWritten += metaBytes.size
                }

            // The emptiness guard can only run after the write now, where it
            // used to run before it. A failure below still deletes the file, and
            // backupFileValidator decodes what was written either way.
            if (bytesWritten == 0L) {
                throw IllegalStateException(context.stringResource(MR.strings.empty_backup_error))
            }
            // <-- AM (A_BACKUP_IS_WRITTEN_ONE_ENTRY_AT_A_TIME)
            val fileUri = file.uri

            // Make sure it's a valid backup file
            backupFileValidator.validate(fileUri)

            if (isAutoBackup) {
                backupPreferences.lastAutoBackupTimestamp.set(Clock.System.now().toEpochMilliseconds())
            }

            return fileUri.toString()
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            file?.delete()
            throw e
        }
    }

    internal suspend fun backupCategories(options: BackupOptions): List<BackupCategory> {
        if (!options.categories) return emptyList()

        return categoriesBackupCreator()
    }

    internal suspend fun backupAnimes(animes: List<Anime>, options: BackupOptions): List<BackupAnime> {
        if (!options.libraryEntries) return emptyList()

        return animeBackupCreator(animes, options)
    }

    internal fun backupSources(animes: List<BackupAnime>): List<BackupSource> {
        return sourcesBackupCreator(animes)
    }

    // AM (A_BACKUP_IS_WRITTEN_ONE_ENTRY_AT_A_TIME): from the ids collected while
    // streaming, since the entry list no longer outlives the write. The list
    // overload above stays for callers that do hold one - SyncManager builds a
    // Backup in memory for a sync payload, which is bounded by the library.
    internal fun backupSources(sourceIds: Set<Long>): List<BackupSource> {
        return sourcesBackupCreator(sourceIds)
    }

    internal fun backupAppPreferences(options: BackupOptions): List<BackupPreference> {
        if (!options.appSettings) return emptyList()

        return preferenceBackupCreator.createApp(includePrivatePreferences = options.privateSettings)
    }

    private suspend fun backupExtensionStores(options: BackupOptions): List<BackupExtensionStore> {
        if (!options.extensionStores) return emptyList()

        return extensionStoresBackupCreator()
    }

    internal fun backupSourcePreferences(options: BackupOptions): List<BackupSourcePreferences> {
        if (!options.sourceSettings) return emptyList()

        return preferenceBackupCreator.createSource(includePrivatePreferences = options.privateSettings)
    }

    // AM (KOMIKKU_BROWSE) -->
    // Saved searches are per-source settings, so they ride on that option rather than adding one.
    private suspend fun backupSavedSearches(options: BackupOptions): List<BackupSavedSearch> {
        if (!options.sourceSettings) return emptyList()

        return savedSearchBackupCreator()
    }

    private suspend fun backupFeeds(options: BackupOptions): List<BackupFeed> {
        if (!options.sourceSettings) return emptyList()

        return feedBackupCreator()
    }
    // <-- AM (KOMIKKU_BROWSE)

    // AY -->
    private suspend fun backupCustomButtons(options: BackupOptions): List<BackupCustomButtons> {
        if (!options.customButton) return emptyList()

        return customButtonBackupCreator()
    }

    private suspend fun backupExtensions(options: BackupOptions): List<BackupExtension> {
        if (!options.extensions) return emptyList()

        return extensionsBackupCreator()
    }
    // <-- AY

    // AM (JS_PROJECT_SOURCES) -->
    /**
     * Rides the extensions toggle rather than adding one of its own: both are
     * "the sources I installed or wrote", and projects are a few KB of text
     * where extension APKs are megabytes, so nothing is gained by splitting it.
     */
    // AM (JS_PROJECTS_ARE_NOT_OPTIONAL) -->
    // Ungated, unlike the extension list it used to ride with.
    //
    // The reasoning above - "the sources I installed or wrote" - put a few KB of
    // code the user TYPED behind a checkbox that is off by default, and an
    // automatic backup falls back to BackupOptions(), where extensions is false.
    // So every automatic backup carried no projects at all, and the one category
    // of content in this app that exists nowhere else was the only category not
    // being backed up. An extension APK can be reinstalled from its repo; a
    // project lives in filesDir and nothing but this file can bring it back.
    //
    // The extension LIST stays gated - that part really is a convenience.
    @Suppress("UNUSED_PARAMETER")
    private fun backupJsProjects(options: BackupOptions): List<BackupJsProject> {
        return jsProjectsBackupCreator()
    }
    // <-- AM (JS_PROJECTS_ARE_NOT_OPTIONAL)
    // <-- AM (JS_PROJECT_SOURCES)

    companion object {
        private const val MAX_AUTO_BACKUPS: Int = 4

        // AM (A_BACKUP_IS_WRITTEN_ONE_ENTRY_AT_A_TIME): how many non-library
        // entries are read per step of the id walk. Large enough that the walk
        // is not a query per entry, small enough that a batch is never the
        // allocation the streaming exists to avoid.
        private const val SEEN_ENTRY_BATCH_SIZE: Long = 200
        private val FILENAME_REGEX = """${BuildConfig.APPLICATION_ID}_\d{4}-\d{2}-\d{2}_\d{2}-\d{2}.tachibk(\.age)?""".toRegex()

        fun getFilename(isEncrypted: Boolean): String {
            val date = SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.ENGLISH).format(Date())
            return "${BuildConfig.APPLICATION_ID}_$date.tachibk" + if (isEncrypted) ".${AgeFile.EXTENSION}" else ""
        }
    }
}
