package eu.kanade.tachiyomi.data.backup.restore.restorers

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOne
import dev.zacsweers.metro.Inject
import eu.kanade.domain.anime.interactor.UpdateAnime
import eu.kanade.tachiyomi.data.backup.models.BackupAnime
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupEpisode
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import eu.kanade.tachiyomi.data.download.LocalFileEncrypter
import eu.kanade.tachiyomi.data.download.LocalNameStore
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import tachiyomi.data.Database
import tachiyomi.data.history.HistoryMapper
import tachiyomi.data.FetchTypeColumnAdapter
import tachiyomi.data.MemoColumnAdapter
import tachiyomi.data.UpdateStrategyColumnAdapter
import tachiyomi.domain.anime.interactor.FetchInterval
import tachiyomi.domain.anime.interactor.GetAnimeByUrlAndSourceId
import tachiyomi.domain.anime.interactor.SetCustomAnimeInfo
import tachiyomi.domain.anime.model.Anime
import tachiyomi.domain.anime.model.CustomAnimeInfo
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.episode.interactor.GetEpisodesByAnimeId
import tachiyomi.domain.episode.model.Episode
// AM (HISTORY_ORIGIN)
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.interactor.InsertTrack
import tachiyomi.domain.track.model.Track
import tachiyomi.domain.history.model.HistoryOrigin
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.image.VideoFrameUrl
import tachiyomi.source.local.io.Format
import tachiyomi.source.local.io.LocalSourceFileSystem
import java.util.Date
import kotlin.math.max
import kotlin.time.Clock

@Inject
class AnimeRestorer(
    private val database: Database,
    private val getCategories: GetCategories,
    private val getAnimeByUrlAndSourceId: GetAnimeByUrlAndSourceId,
    private val getEpisodesByAnimeId: GetEpisodesByAnimeId,
    private val updateAnime: UpdateAnime,
    private val getTracks: GetTracks,
    private val insertTrack: InsertTrack,
    // AM (CUSTOM_INFORMATION) -->
    private val setCustomAnimeInfo: SetCustomAnimeInfo,
    // <-- AM (CUSTOM_INFORMATION)
    // AM (ENCRYPT_ONE)
    private val localFileSystem: LocalSourceFileSystem,
    // AM (LOCAL_NAMES)
    private val localNames: LocalNameStore,
    fetchInterval: FetchInterval,
) {

    private val timeZone = TimeZone.currentSystemDefault()
    private val now = Clock.System.now().toLocalDateTime(timeZone)
    private val currentFetchWindow = fetchInterval.getWindow(now.date, timeZone)

    // AM (A_SORT_BY_NEW_IS_NOT_QUADRATIC) -->
    /**
     * Backup entries ordered so the ones this device does not have come first.
     *
     * The order is unchanged. What changed is how "does not have" is answered.
     *
     * It used to group every local entry's url into a LIST per source and then
     * ask `url in list` - a linear scan - from inside the comparator, which
     * sortedWith re-evaluates on every comparison. So the work was the number
     * of comparisons times the urls held by that entry's source: measured
     * against matched local and backup sets, 170ms at 5.7k entries, 7 seconds
     * at 30k, and 103 SECONDS at 100k.
     *
     * Hashing the pairs makes each test O(1), and computing each entry's answer
     * once before sorting takes it out of the comparator entirely - 4ms, 22ms
     * and 77ms at those same three sizes. Verified to produce identical output,
     * including when lastModifiedAt values collide, because sortedWith is stable
     * and the comparator below orders on the same two keys in the same
     * direction.
     *
     * The full table read stays: which backup entries already exist here cannot
     * be known without it, and source plus url for every row is a few MB even
     * at a hundred thousand.
     */
    suspend fun sortByNew(backupAnimes: List<BackupAnime>): List<BackupAnime> {
        val existing = database.animesQueries.getAllAnimeSourceAndUrl()
            .awaitAsList()
            .mapTo(HashSet()) { sourceUrlKey(it.source, it.url) }

        return backupAnimes
            .map { it to (sourceUrlKey(it.source, it.url) in existing) }
            .sortedWith(
                compareBy<Pair<BackupAnime, Boolean>> { it.second }
                    .then(compareByDescending { it.first.lastModifiedAt }),
            )
            .map { it.first }
    }

    /**
     * An entry's identity as one hashable value.
     *
     * NUL-separated rather than concatenated, so a source id and url cannot run
     * together into the same key as a different pair.
     */
    private fun sourceUrlKey(source: Long, url: String): String = "$source\u0000$url"
    // <-- AM (A_SORT_BY_NEW_IS_NOT_QUADRATIC)

    /**
     * Restores one entry and returns it, so the caller can map the backup's own
     * row id to the one this device just assigned.
     *
     * AM (SEASON_PARENT_LINK): a season used to be restored twice - once here as
     * an entry in its own right, and again from its parent's pass, which set the
     * correct new parentId. Both wrote the same row, so which value survived
     * depended on the order [sortByNew] happened to produce, and the standalone
     * pass wrote the parent id straight out of the backup: an id from the *source*
     * device, pointing at whatever occupies it here. Seasons therefore came back
     * attached to the wrong entry or to nothing.
     *
     * Now every entry is restored exactly once, with no parent set at all, and the
     * caller relinks them once all the ids are known (see [linkToParent]). Order
     * cannot matter, because nothing is written until every row exists.
     */
    suspend fun restore(
        backupAnime: BackupAnime,
        // AM (A_RESTORE_WRITES_ONCE): see [categoryIdsByOrder].
        categoryIdsByOrder: Map<Long, Long>,
    ): Anime {
        // AM (ENCRYPT_ONE)
        if (backupAnime.source == LocalSource.ID) findLocalEpisodes(backupAnime)
        return database.transactionWithResult {
            val dbAnime = findExistingAnime(backupAnime)
            // AM (SEASON_PARENT_LINK): dropped here rather than trusted - it is an
            // id from another device's database.
            val anime = backupAnime.getAnimeImpl().copy(parentId = null)
            val restoredAnime = if (dbAnime == null) {
                restoreNewAnime(anime)
            } else {
                restoreExistingAnime(anime, dbAnime)
            }

            restoreAnimeDetails(
                anime = restoredAnime,
                episodes = backupAnime.episodes,
                categories = backupAnime.categories,
                categoryIdsByOrder = categoryIdsByOrder,
                history = backupAnime.history,
                tracks = backupAnime.tracking,
                excludedScanlators = backupAnime.excludedScanlators,
                // AM (A_RESTORE_WRITES_ONCE)
                isNew = dbAnime == null,
            )

            restoredAnime
        }
    }

    // AM (ENCRYPT_ONE) -->
    /**
     * Has the episodes in [backup] go by what their files are called now. Encrypting or
     * decrypting one changes that, and so does hiding their names or showing them again. It
     * would come back as another episode next to the one there is.
     *
     * One that is known here stays what it is known as. Of both, or neither, it is the one
     * there is a file of.
     */
    private suspend fun findLocalEpisodes(backup: BackupAnime) {
        // AM (LOCAL_NAMES)
        val backedUpUrl = backup.url
        backup.url = localFileSystem.findEntryUrl(backedUpUrl, backup.title)
        val known = findExistingAnime(backup)?.let { getEpisodesByAnimeId.await(it.id) }.orEmpty()
            .mapTo(HashSet()) { it.url }
        val dir = localFileSystem.getAnimeDirectory(backup.url)
        val children = dir?.listFiles().orEmpty().filterNot { it.isDirectory }
        if (dir != null) localNames.learn(dir, children)
        val files = children.associateBy { "${backup.url}/${it.name}" }
        // The same for a file whether or not it is encrypted, or its name hidden.
        fun nameOf(url: String): String =
            LocalFileEncrypter.plain(localNames.realNameOf(url.substringAfterLast('/'))).lowercase()
        val videos = files.filterValues(Format::isSupported).keys
        val byName = (known + videos).groupBy(::nameOf)
        val byTitle = videos.groupBy { Format.titleOf(nameOf(it)) }
        val urls = HashMap<String, String>()
        fun currentUrlOf(url: String, title: String? = null): String = urls.getOrPut(url) {
            // It is in the same folder, whatever that is called now.
            val here = backup.url + url.removePrefix(backedUpUrl)
            val name = nameOf(here)
            val possible = byName[name]
                // Hidden when the backup was made, and nothing says any more what it was.
                ?: title?.takeIf { localNames.isHidden(name) }?.let { byTitle[it.lowercase()] }
            possible?.minWithOrNull(compareBy({ it !in known }, { it !in files }, { it != here })) ?: here
        }

        backup.episodes.forEach { episode ->
            val url = currentUrlOf(episode.url, episode.name)
            if (url == episode.url) return@forEach
            episode.url = url
            // Of the file that is gone.
            if (episode.previewUrl?.let(VideoFrameUrl::isFrameUrl) == true) {
                episode.previewUrl = files[url]?.let { VideoFrameUrl.ofFile(it.uri, it.lastModified()) }
            }
        }
        // Which are encrypted along with them.
        fun pictureAt(title: String): String? = children
            .firstOrNull { Format.pictureTitleOf(it).equals(title, ignoreCase = true) && Format.isPicture(it) }
            ?.uri?.toString()
        backup.thumbnailUrl = pictureAt("cover") ?: backup.thumbnailUrl
        backup.backgroundUrl = pictureAt("background") ?: backup.backgroundUrl
        // A backup from when there were two of them.
        backup.episodes = backup.episodes.groupBy { it.url }.values.map { it.reduce(::combine) }
        backup.history = backup.history.groupBy { currentUrlOf(it.url) }.map { (url, rows) ->
            rows.maxBy { it.lastSeen }.copy(
                url = url,
                origin = if (rows.any { it.origin == HistoryOrigin.Player.value }) {
                    HistoryOrigin.Player.value
                } else {
                    rows.first().origin
                },
            )
        }
        // AM (LOCAL_NAMES): the rest of the backup goes by what they were.
        localNames.noteMoved(urls + (backedUpUrl to backup.url))
    }

    private fun combine(episode: BackupEpisode, other: BackupEpisode): BackupEpisode = episode.apply {
        seen = seen || other.seen
        bookmark = bookmark || other.bookmark
        fillermark = fillermark || other.fillermark
        lastSecondSeen = max(lastSecondSeen, other.lastSecondSeen)
        totalSeconds = max(totalSeconds, other.totalSeconds)
        lastModifiedAt = max(lastModifiedAt, other.lastModifiedAt)
        version = max(version, other.version)
        customName = customName ?: other.customName
        tags = tags.ifEmpty { other.tags }
    }
    // <-- AM (ENCRYPT_ONE)

    // AM (SEASON_PARENT_LINK) -->
    /**
     * Attaches a restored season to its restored parent.
     *
     * Uses a setter of its own because animes.update writes parent_id through
     * coalesce(:parentId, parent_id), which can set a parent but never clear or
     * replace one with null.
     */
    suspend fun linkToParent(animeId: Long, parentId: Long?) {
        database.animesQueries.setParentId(parentId = parentId, animeId = animeId)
    }
    // <-- AM (SEASON_PARENT_LINK)

    private suspend fun findExistingAnime(backupAnime: BackupAnime): Anime? {
        return getAnimeByUrlAndSourceId.await(backupAnime.url, backupAnime.source)
    }

    // AM (SEASON_PARENT_LINK): the parentId forced through below is now always null,
    // since restore() strips it - and animes.update coalesces a null parent_id, so an
    // entry that already had a parent on this device keeps it until linkToParent
    // either confirms or replaces it.
    private suspend fun restoreExistingAnime(anime: Anime, dbAnime: Anime): Anime {
        return if (anime.version > dbAnime.version) {
            updateAnime(
                dbAnime.copyFrom(anime).copy(id = dbAnime.id, /* AY --> */ parentId = anime.parentId /* <-- AY */),
            )
        } else {
            updateAnime(
                anime.copyFrom(dbAnime).copy(id = dbAnime.id, /* AY --> */ parentId = anime.parentId /* <-- AY */),
            )
        }
    }

    private fun Anime.copyFrom(newer: Anime): Anime {
        return this.copy(
            favorite = this.favorite || newer.favorite,
            // AM (CUSTOM_INFORMATION) -->
            ogAuthor = newer.ogAuthor,
            ogArtist = newer.ogArtist,
            ogDescription = newer.ogDescription,
            ogGenre = newer.ogGenre,
            thumbnailUrl = newer.thumbnailUrl,
            ogStatus = newer.ogStatus,
            // <-- AM (CUSTOM_INFORMATION)
            initialized = this.initialized || newer.initialized,
            version = newer.version,
            // AY -->
            fetchType = newer.fetchType,
            parentId = newer.parentId,
            // <-- AY
        )
    }

    internal suspend fun updateAnime(anime: Anime): Anime {
        database.animesQueries.update(
            source = anime.source,
            url = anime.url,
            artist = anime.artist,
            author = anime.author,
            description = anime.description,
            genre = anime.genre?.joinToString(separator = ", "),
            title = anime.title,
            status = anime.status,
            thumbnailUrl = anime.thumbnailUrl,
            favorite = anime.favorite,
            lastUpdate = anime.lastUpdate,
            nextUpdate = null,
            calculateInterval = null,
            initialized = anime.initialized,
            viewer = anime.viewerFlags,
            episodeFlags = anime.episodeFlags,
            coverLastModified = anime.coverLastModified,
            dateAdded = anime.dateAdded,
            animeId = anime.id,
            updateStrategy = anime.updateStrategy.let(UpdateStrategyColumnAdapter::encode),
            version = anime.version,
            isSyncing = 1,
            notes = anime.notes,
            // AY -->
            fetchType = anime.fetchType.let(FetchTypeColumnAdapter::encode),
            parentId = anime.parentId,
            seasonFlags = anime.seasonFlags,
            seasonNumber = anime.seasonNumber,
            seasonSourceOrder = anime.seasonSourceOrder,
            backgroundUrl = anime.backgroundUrl,
            backgroundLastModified = anime.backgroundLastModified,
            memo = anime.memo.let(MemoColumnAdapter::encode),
            // <-- AY
        )
        return anime
    }

    private suspend fun restoreNewAnime(
        anime: Anime,
    ): Anime {
        return anime.copy(
            id = insertAnime(anime),
        )
    }

    private suspend fun restoreEpisodes(anime: Anime, backupEpisodes: List<BackupEpisode>, isNew: Boolean) {
        // AM (A_RESTORE_WRITES_ONCE): there are none yet to look for.
        if (isNew) {
            insertNewEpisodes(backupEpisodes.map { it.toEpisodeImpl().copy(animeId = anime.id) })
            return
        }
        val dbEpisodesByUrl = getEpisodesByAnimeId.await(anime.id)
            .associateBy { it.url }

        val (existingEpisodes, newEpisodes) = backupEpisodes
            .mapNotNull {
                val episode = it.toEpisodeImpl().copy(animeId = anime.id)

                val dbEpisode = dbEpisodesByUrl[episode.url]
                    ?: // New episode
                    return@mapNotNull episode

                if (episode.forComparison() == dbEpisode.forComparison()) {
                    // Same state; skip
                    return@mapNotNull null
                }

                // Update to an existing episode
                var updatedEpisode = episode
                    .copyFrom(dbEpisode)
                    .copy(
                        id = dbEpisode.id,
                        bookmark = episode.bookmark || dbEpisode.bookmark,
                        // AY -->
                        fillermark = episode.fillermark || dbEpisode.fillermark,
                        // <-- AY
                    )
                if (dbEpisode.seen && !updatedEpisode.seen) {
                    updatedEpisode = updatedEpisode.copy(
                        seen = true,
                        lastSecondSeen = dbEpisode.lastSecondSeen,
                    )
                } else if (updatedEpisode.lastSecondSeen == 0L && dbEpisode.lastSecondSeen != 0L) {
                    updatedEpisode = updatedEpisode.copy(
                        lastSecondSeen = dbEpisode.lastSecondSeen,
                    )
                }
                updatedEpisode
            }
            .partition { it.id > 0 }

        insertNewEpisodes(newEpisodes)
        updateExistingEpisodes(existingEpisodes)
    }

    private fun Episode.forComparison() =
        this.copy(id = 0L, animeId = 0L, dateFetch = 0L, dateUpload = 0L, lastModifiedAt = 0L, version = 0L)

    private suspend fun insertNewEpisodes(episodes: List<Episode>) {
        database.transaction {
            episodes.forEach { episode ->
                database.episodesQueries.insert(
                    episode.animeId,
                    episode.url,
                    episode.name,
                    episode.scanlator,
                    episode.seen,
                    episode.bookmark,
                    // AY -->
                    episode.fillermark,
                    // <-- AY
                    episode.lastSecondSeen,
                    // AY -->
                    episode.totalSeconds,
                    // <-- AY
                    episode.episodeNumber,
                    episode.sourceOrder,
                    episode.dateFetch,
                    episode.dateUpload,
                    episode.version,
                    // AY -->
                    episode.summary,
                    episode.previewUrl,
                    // <-- AY
                    episode.memo,
                )
            }
        }
    }

    private suspend fun updateExistingEpisodes(episodes: List<Episode>) {
        database.transaction {
            episodes.forEach { episode ->
                database.episodesQueries.update(
                    animeId = null,
                    url = null,
                    name = null,
                    scanlator = null,
                    // AY -->
                    summary = null,
                    previewUrl = null,
                    // <-- AY
                    seen = episode.seen,
                    bookmark = episode.bookmark,
                    // AY -->
                    fillermark = episode.fillermark,
                    // <-- AY
                    lastSecondSeen = episode.lastSecondSeen,
                    // AY -->
                    totalSeconds = episode.totalSeconds,
                    // <-- AY
                    episodeNumber = null,
                    sourceOrder = null,
                    dateFetch = null,
                    dateUpload = null,
                    episodeId = episode.id,
                    version = episode.version,
                    isSyncing = 0,
                    memo = episode.memo.let(MemoColumnAdapter::encode),
                )
            }
        }
    }

    /**
     * Inserts anime and returns id
     *
     * @return id of [Anime], null if not found
     */
    private suspend fun insertAnime(anime: Anime): Long {
        return database.animesQueries.insertReturningId(
            source = anime.source,
            url = anime.url,
            artist = anime.artist,
            author = anime.author,
            description = anime.description,
            genre = anime.genre,
            title = anime.title,
            status = anime.status,
            thumbnailUrl = anime.thumbnailUrl,
            favorite = anime.favorite,
            lastUpdate = anime.lastUpdate,
            nextUpdate = 0L,
            calculateInterval = 0L,
            initialized = anime.initialized,
            viewerFlags = anime.viewerFlags,
            episodeFlags = anime.episodeFlags,
            coverLastModified = anime.coverLastModified,
            dateAdded = anime.dateAdded,
            updateStrategy = anime.updateStrategy,
            version = anime.version,
            notes = anime.notes,
            // AY -->
            fetchType = anime.fetchType,
            parentId = anime.parentId,
            seasonFlags = anime.seasonFlags,
            seasonNumber = anime.seasonNumber,
            seasonSourceOrder = anime.seasonSourceOrder,
            backgroundUrl = anime.backgroundUrl,
            backgroundLastModified = anime.backgroundLastModified,
            // <-- AY
            memo = anime.memo,
        )
            .awaitAsOne()
    }

    private suspend fun restoreAnimeDetails(
        anime: Anime,
        episodes: List<BackupEpisode>,
        categories: List<Long>,
        categoryIdsByOrder: Map<Long, Long>,
        history: List<BackupHistory>,
        tracks: List<BackupTracking>,
        excludedScanlators: List<String>,
        // AM (A_RESTORE_WRITES_ONCE)
        isNew: Boolean,
    ): Anime {
        restoreCategories(anime, categories, categoryIdsByOrder)
        restoreEpisodes(anime, episodes, isNew)
        restoreTracking(anime, tracks, isNew)
        restoreHistory(anime, history, isNew)
        restoreExcludedScanlators(anime, excludedScanlators)
        updateAnime.awaitUpdateFetchInterval(
            anime,
            timeZone,
            now,
            currentFetchWindow,
            // AM (A_RESTORE_WRITES_ONCE): of a new one, there are just these.
            episodes = if (isNew) {
                episodes.filter { it.scanlator == null || it.scanlator !in excludedScanlators }
                    .map { it.toEpisodeImpl() }
            } else {
                null
            },
        )
        return anime
    }

    // AM (A_RESTORE_WRITES_ONCE) -->
    /** The categories there are here for those of a backup, which an entry in it names by their order. */
    suspend fun categoryIdsByOrder(backupCategories: List<BackupCategory>): Map<Long, Long> {
        if (backupCategories.isEmpty()) return emptyMap()
        val idsByName = getCategories.await().associate { it.name to it.id }
        return backupCategories.mapNotNull { category -> idsByName[category.name]?.let { category.order to it } }
            .toMap()
    }

    /** Keeps what the user has edited of some entries, by [CustomAnimeInfo.id]. */
    fun restoreEditedInfo(edited: Collection<CustomAnimeInfo>) = setCustomAnimeInfo.setAll(edited)
    // <-- AM (A_RESTORE_WRITES_ONCE)

    /**
     * Restores the categories an anime is in.
     *
     * @param anime the anime whose categories have to be restored.
     * @param categories the categories to restore.
     */
    private suspend fun restoreCategories(
        anime: Anime,
        categories: List<Long>,
        categoryIdsByOrder: Map<Long, Long>,
    ) {
        val animeCategoriesToUpdate = categories.mapNotNull { order ->
            categoryIdsByOrder[order]?.let { anime.id to it }
        }

        if (animeCategoriesToUpdate.isNotEmpty()) {
            database.transaction {
                database.animes_categoriesQueries.deleteAnimeCategoryByAnimeId(anime.id)
                animeCategoriesToUpdate.forEach { (animeId, categoryId) ->
                    database.animes_categoriesQueries.insert(animeId, categoryId)
                }
            }
        }
    }

    private suspend fun restoreHistory(anime: Anime, backupHistory: List<BackupHistory>, isNew: Boolean) {
        if (backupHistory.isEmpty()) return

        // AM (A_RESTORE_RESOLVES_HISTORY_IN_BULK) -->
        // Two reads for the entry rather than one or two per restored row. Each
        // row used to resolve its own episode url against the database, and an
        // entry with two dozen watched episodes therefore cost two dozen
        // lookups - the same N+1 the backup side had resolving ids back to urls.
        //
        // The pair below is everything those lookups were asking for: which id a
        // url belongs to, and what history already exists for it. Resolving in
        // memory from there is equivalent, including the skip when an episode is
        // absent, because getHistoryByEpisodeUrlAndAnimeId was itself just that
        // join.
        val episodeIdByUrl = database.episodesQueries
            .getEpisodeIdsAndUrlsByAnimeId(anime.id) { id, url -> url to id }
            .awaitAsList()
            .toMap()
        // AM (A_RESTORE_WRITES_ONCE)
        val existingByEpisodeId = if (isNew) {
            emptyMap()
        } else {
            database.historyQueries
                .getHistoryByAnimeId(anime.id, HistoryMapper::mapHistory)
                .awaitAsList()
                .associateBy { it.episodeId }
        }

        val toUpdate = backupHistory.mapNotNull { history ->
            val episodeId = episodeIdByUrl[history.url]
                // Episode doesn't exist; skip
                ?: return@mapNotNull null
            val item = history.getHistoryImpl()
            val existing = existingByEpisodeId[episodeId]

            if (existing == null) {
                // New history entry
                return@mapNotNull item.copy(episodeId = episodeId)
            }

            // Update history entry
            item.copy(
                id = existing.id,
                episodeId = existing.episodeId,
                seenAt = max(item.seenAt?.time ?: 0L, existing.seenAt?.time ?: 0L)
                    .takeIf { it > 0L }
                    ?.let { Date(it) },
            )
        }
        // <-- AM (A_RESTORE_RESOLVES_HISTORY_IN_BULK)

        if (toUpdate.isEmpty()) return
        database.transaction {
            toUpdate.forEach {
                database.historyQueries.upsert(
                    it.episodeId,
                    it.seenAt,
                    // AM (A_ORIGIN_SURVIVES_A_BACKUP): the row's own origin,
                    // not a flat Player. The note that used to stand here said
                    // the browse feed's entries are not backed up, so a
                    // restored row could only be a watch - they are: the feed
                    // writes progress through the same LibraryProgressStore,
                    // and getSeenAnimeNotReachableFromLibrary selects on
                    // `seen = 1 OR last_second_seen != 0`, which that progress
                    // satisfies. So every card ever scrolled past came back as
                    // genuinely watched, collapsing the one distinction
                    // HISTORY_ORIGIN exists to keep.
                    //
                    // Precedence is the upsert's own: its WHERE takes the write
                    // only when the incoming origin is Player or the stored row
                    // is Feed, so restoring a Feed row can never demote a watch
                    // that is already recorded here.
                    it.origin.value,
                )
            }
        }
    }

    private suspend fun restoreTracking(anime: Anime, backupTracks: List<BackupTracking>, isNew: Boolean) {
        // AM (A_RESTORE_WRITES_ONCE): most have none, or are new.
        if (backupTracks.isEmpty()) return
        val dbTrackByTrackerId = (if (isNew) emptyList() else getTracks.await(anime.id)).associateBy { it.trackerId }

        val (existingTracks, newTracks) = backupTracks
            .mapNotNull {
                val track = it.getTrackImpl()
                val dbTrack = dbTrackByTrackerId[track.trackerId]
                    ?: // New track
                    return@mapNotNull track.copy(
                        id = 0, // Let DB assign new ID
                        animeId = anime.id,
                    )

                if (track.forComparison() == dbTrack.forComparison()) {
                    // Same state; skip
                    return@mapNotNull null
                }

                // Update to an existing track
                dbTrack.copy(
                    remoteId = track.remoteId,
                    libraryId = track.libraryId,
                    lastEpisodeSeen = max(dbTrack.lastEpisodeSeen, track.lastEpisodeSeen),
                )
            }
            .partition { it.id > 0 }

        if (newTracks.isNotEmpty()) {
            insertTrack.awaitAll(newTracks)
        }
        if (existingTracks.isEmpty()) return
        database.transaction {
            existingTracks.forEach { track ->
                database.anime_syncQueries.update(
                    track.animeId,
                    track.trackerId,
                    track.remoteId,
                    track.libraryId,
                    track.title,
                    track.lastEpisodeSeen,
                    track.totalEpisodes,
                    track.status,
                    track.score,
                    track.remoteUrl,
                    track.startDate,
                    track.finishDate,
                    track.private,
                    track.id,
                )
            }
        }
    }

    private fun Track.forComparison() = this.copy(id = 0L, animeId = 0L)

    /**
     * Restores the excluded scanlators for the anime.
     *
     * @param anime the anime whose excluded scanlators have to be restored.
     * @param excludedScanlators the excluded scanlators to restore.
     */
    private suspend fun restoreExcludedScanlators(anime: Anime, excludedScanlators: List<String>) {
        if (excludedScanlators.isEmpty()) return
        val existingExcludedScanlators = database.excluded_scanlatorsQueries.getExcludedScanlatorsByAnimeId(anime.id)
            .awaitAsList()
        val toInsert = excludedScanlators.filter { it !in existingExcludedScanlators }
        if (toInsert.isEmpty()) return
        toInsert.forEach {
            database.excluded_scanlatorsQueries.insert(anime.id, it)
        }
    }
}
