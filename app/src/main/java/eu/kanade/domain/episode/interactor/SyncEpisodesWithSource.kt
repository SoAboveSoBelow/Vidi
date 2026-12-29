package eu.kanade.domain.episode.interactor

import dev.zacsweers.metro.Inject
import eu.kanade.domain.anime.interactor.GetExcludedScanlators
import eu.kanade.domain.anime.interactor.UpdateAnime
import eu.kanade.domain.anime.model.toSAnime
import eu.kanade.domain.episode.model.copyFromSEpisode
import eu.kanade.domain.episode.model.toSEpisode
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.data.download.DownloadManager
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import tachiyomi.data.episode.EpisodeSanitizer
import tachiyomi.domain.anime.model.Anime
import tachiyomi.domain.anime.repository.AnimeRepository
import tachiyomi.domain.episode.interactor.GetEpisodesByAnimeId
import tachiyomi.domain.episode.interactor.ShouldUpdateDbEpisode
import tachiyomi.domain.episode.interactor.UpdateEpisode
import tachiyomi.domain.episode.model.Episode
import tachiyomi.domain.episode.model.NoEpisodesException
import tachiyomi.domain.episode.model.toEpisodeUpdate
import tachiyomi.domain.episode.repository.EpisodeRepository
import tachiyomi.domain.episode.service.EpisodeRecognition
import tachiyomi.source.local.isLocal
import java.lang.Long.max
import java.util.TreeSet
import kotlin.time.Clock

@Inject
class SyncEpisodesWithSource(
    private val downloadManager: DownloadManager,
    private val episodeRepository: EpisodeRepository,
    private val shouldUpdateDbEpisode: ShouldUpdateDbEpisode,
    private val updateAnime: UpdateAnime,
    private val updateEpisode: UpdateEpisode,
    private val getEpisodesByAnimeId: GetEpisodesByAnimeId,
    private val getExcludedScanlators: GetExcludedScanlators,
    // AM (FIRST_FETCH_IS_NO_UPDATE)
    private val animeRepository: AnimeRepository,
) {

    /**
     * Method to synchronize db episodes with source ones
     *
     * @param rawSourceEpisodes the episodes from the source.
     * @param anime the anime the episodes belong to.
     * @param source the source the anime belongs to.
     * @return Newly added episodes
     */
    suspend fun await(
        rawSourceEpisodes: List<SEpisode>,
        anime: Anime,
        source: AnimeSource,
        manualFetch: Boolean = false,
        fetchWindow: Pair<Long, Long> = Pair(0, 0),
    ): List<Episode> {
        if (rawSourceEpisodes.isEmpty() && !source.isLocal()) {
            throw NoEpisodesException()
        }

        val timeZone = TimeZone.currentSystemDefault()
        val now = Clock.System.now().toLocalDateTime(timeZone)
        val nowMillis = now.toInstant(timeZone).toEpochMilliseconds()

        // AM (LOCAL_NAMES): a file can have been renamed since it was listed.
        if (source.isLocal()) {
            val listed = rawSourceEpisodes.mapTo(HashSet()) { it.url }
            rawSourceEpisodes.forEach { episode ->
                val current = downloadManager.currentLocalUrlOf(episode.url)
                if (current !in listed) episode.url = current
            }
        }

        val sourceEpisodes = rawSourceEpisodes
            .distinctBy { it.url }
            .mapIndexed { i, sEpisode ->
                Episode.create()
                    .copyFromSEpisode(sEpisode)
                    .copy(name = with(EpisodeSanitizer) { sEpisode.name.sanitize(anime.title) })
                    .copy(animeId = anime.id, sourceOrder = i.toLong())
            }

        val dbEpisodes = getEpisodesByAnimeId.await(anime.id)

        val newEpisodes = mutableListOf<Episode>()
        val updatedEpisodes = mutableListOf<Episode>()
        // AM (STABLE_EPISODE_IDENTITY): narrowed below by the episodes that only
        // changed address.
        var removedEpisodes = dbEpisodes.filterNot { dbEpisode ->
            sourceEpisodes.any { sourceEpisode ->
                dbEpisode.url == sourceEpisode.url
            }
        }

        // Used to not set upload date of older episodes
        // to a higher value than newer episodes
        var maxSeenUploadDate = 0L

        for (sourceEpisode in sourceEpisodes) {
            var episode = sourceEpisode

            // Update metadata from source if necessary.
            if (source is AnimeHttpSource) {
                val sEpisode = episode.toSEpisode()
                @Suppress("DEPRECATION")
                source.prepareNewEpisode(sEpisode, anime.toSAnime())
                episode = episode.copyFromSEpisode(sEpisode)
            }

            // Recognize episode number for the episode.
            val episodeNumber = EpisodeRecognition.parseEpisodeNumber(anime.title, episode.name, episode.episodeNumber)
            episode = episode.copy(episodeNumber = episodeNumber)

            val dbEpisode = dbEpisodes.find { it.url == episode.url }

            if (dbEpisode == null) {
                val toAddEpisode = if (episode.dateUpload == 0L) {
                    val altDateUpload = if (maxSeenUploadDate == 0L) nowMillis else maxSeenUploadDate
                    episode.copy(dateUpload = altDateUpload)
                } else {
                    maxSeenUploadDate = max(maxSeenUploadDate, sourceEpisode.dateUpload)
                    episode
                }
                newEpisodes.add(toAddEpisode)
            } else {
                if (shouldUpdateDbEpisode.await(dbEpisode, episode)) {
                    // AM (DOWNLOAD_REGISTRY): the episode's download folder is
                    // no longer renamed to follow its new name. Downloads are
                    // found by where they are recorded, never by a name rebuilt
                    // from the episode, so the rename only kept the folder
                    // readable - and every rename was a location that trash
                    // rows and other installs sharing the folder then had to be
                    // told about. A folder keeps the name it was created with.
                    var toChangeEpisode = dbEpisode.copy(
                        name = episode.name,
                        episodeNumber = episode.episodeNumber,
                        scanlator = episode.scanlator,
                        // AY -->
                        summary = episode.summary,
                        // <-- AY
                        sourceOrder = episode.sourceOrder,
                        memo = episode.memo,
                    )

                    if (episode.dateUpload != 0L) {
                        toChangeEpisode = toChangeEpisode.copy(dateUpload = episode.dateUpload)
                    }

                    // AY -->
                    if (!toChangeEpisode.fillermark) {
                        toChangeEpisode = toChangeEpisode.copy(
                            fillermark = sourceEpisode.fillermark,
                        )
                    }
                    // AM (THUMBNAIL_ON_DEMAND): a local scan always knows what an
                    // episode's thumbnail is now - an image that was added, or the
                    // video's own frame once one is removed.
                    if (toChangeEpisode.previewUrl.isNullOrBlank() || source.isLocal()) {
                        toChangeEpisode = toChangeEpisode.copy(
                            previewUrl = sourceEpisode.previewUrl,
                        )
                    }
                    // <-- AY

                    updatedEpisodes.add(toChangeEpisode)
                }
            }
        }

        // AM (STABLE_EPISODE_IDENTITY) -->
        // An episode the source now lists under another url is still the same
        // episode, and its row is kept and given the new url rather than deleted
        // and replaced. Replacing it gave it a new id, and everything keyed by
        // the old one - history, progress, its custom name, tags and order, a
        // planned download, a trash row, the recorded download - went with it.
        val rekeyed = matchRekeyedEpisodes(removedEpisodes, newEpisodes)
        if (rekeyed.isNotEmpty()) {
            rekeyed.forEach { (dbEpisode, episode) ->
                // Before the row: the registry write is flushed here, and a sync
                // interrupted between the two simply finds the same pair next
                // time, which re-keys nothing twice.
                downloadManager.rekeyEpisode(anime, dbEpisode.url, episode.url)

                var toChangeEpisode = dbEpisode.copy(
                    url = episode.url,
                    name = episode.name,
                    episodeNumber = episode.episodeNumber,
                    scanlator = episode.scanlator,
                    // AY -->
                    summary = episode.summary,
                    // <-- AY
                    sourceOrder = episode.sourceOrder,
                    memo = episode.memo,
                )
                if (episode.dateUpload != 0L) {
                    toChangeEpisode = toChangeEpisode.copy(dateUpload = episode.dateUpload)
                }
                // AY -->
                if (!toChangeEpisode.fillermark) {
                    toChangeEpisode = toChangeEpisode.copy(fillermark = episode.fillermark)
                }
                // AM (THUMBNAIL_ON_DEMAND): see the same test above.
                if (toChangeEpisode.previewUrl.isNullOrBlank() || source.isLocal()) {
                    toChangeEpisode = toChangeEpisode.copy(previewUrl = episode.previewUrl)
                }
                // <-- AY
                updatedEpisodes.add(toChangeEpisode)
            }
            val keptIds = rekeyed.mapTo(HashSet()) { it.first.id }
            val takenUrls = rekeyed.mapTo(HashSet()) { it.second.url }
            removedEpisodes = removedEpisodes.filterNot { it.id in keptIds }
            newEpisodes.removeAll { it.url in takenUrls }
        }
        // <-- AM (STABLE_EPISODE_IDENTITY)

        // Return if there's nothing to add, delete, or update to avoid unnecessary db transactions.
        if (newEpisodes.isEmpty() && removedEpisodes.isEmpty() && updatedEpisodes.isEmpty()) {
            if (manualFetch || anime.fetchInterval == 0 || anime.nextUpdate < fetchWindow.first) {
                updateAnime.awaitUpdateFetchInterval(
                    anime,
                    timeZone,
                    now,
                    fetchWindow,
                )
            }
            return emptyList()
        }

        val changedEpisodeUrls = mutableSetOf<String>()

        val deletedEpisodeNumbers = TreeSet<Double>()
        val deletedSeenEpisodeNumbers = TreeSet<Double>()
        val deletedBookmarkedEpisodeNumbers = TreeSet<Double>()

        removedEpisodes.forEach { episode ->
            if (episode.seen) deletedSeenEpisodeNumbers.add(episode.episodeNumber)
            if (episode.bookmark) deletedBookmarkedEpisodeNumbers.add(episode.episodeNumber)
            deletedEpisodeNumbers.add(episode.episodeNumber)
        }

        val deletedEpisodeNumberDateFetchMap = removedEpisodes.sortedByDescending { it.dateFetch }
            .associate { it.episodeNumber to it.dateFetch }

        // Date fetch is set in such a way that the upper ones will have bigger value than the lower ones
        // Sources MUST return the episodes from most to less recent, which is common.
        var itemCount = newEpisodes.size
        // AM (FIRST_FETCH_IS_NO_UPDATE) -->
        // Updates shows what was fetched after the entry was added. All of a list that was not
        // there before was out already, so it is dated to when that was. Asked for again, as the
        // user can have added it while this was loading.
        val fetchedAt = if (dbEpisodes.isEmpty()) {
            val addedAt = animeRepository.getAnimeById(anime.id).dateAdded
            (if (addedAt > 0) addedAt else nowMillis) - newEpisodes.size
        } else {
            nowMillis
        }
        // <-- AM (FIRST_FETCH_IS_NO_UPDATE)
        var updatedToAdd = newEpisodes.map { toAddItem ->
            var episode = toAddItem.copy(dateFetch = fetchedAt + itemCount--)

            if (!episode.isRecognizedNumber || episode.episodeNumber !in deletedEpisodeNumbers) return@map episode

            episode = episode.copy(
                seen = episode.episodeNumber in deletedSeenEpisodeNumbers,
                bookmark = episode.episodeNumber in deletedBookmarkedEpisodeNumbers,
            )

            // Try to to use the fetch date of the original entry to not pollute 'Updates' tab
            deletedEpisodeNumberDateFetchMap[episode.episodeNumber]?.let {
                episode = episode.copy(dateFetch = it)
            }

            changedEpisodeUrls.add(episode.url)

            episode
        }

        if (removedEpisodes.isNotEmpty()) {
            val toDeleteIds = removedEpisodes.map { it.id }
            episodeRepository.removeEpisodesWithIds(toDeleteIds)
        }

        if (updatedToAdd.isNotEmpty()) {
            updatedToAdd = episodeRepository.addAll(updatedToAdd)
        }

        if (updatedEpisodes.isNotEmpty()) {
            val episodeUpdates = updatedEpisodes.map { it.toEpisodeUpdate() }
            updateEpisode.awaitAll(episodeUpdates)
        }
        updateAnime.awaitUpdateFetchInterval(anime, timeZone, now, fetchWindow)

        // Set this anime as updated since episodes were changed
        // Note that last_update actually represents last time the episode list changed at all
        updateAnime.awaitUpdateLastUpdate(anime.id)

        val excludedScanlators = getExcludedScanlators.await(anime.id).toHashSet()

        return updatedToAdd.filterNot { it.url in changedEpisodeUrls || it.scanlator in excludedScanlators }
    }

    // AM (STABLE_EPISODE_IDENTITY) -->
    /**
     * Pairs each episode the source stopped listing with the one it now lists
     * in its place, where nothing but the url differs.
     *
     * Strict on purpose. A wrong pair moves one episode's history, progress and
     * download onto another, which is worse than the loss this prevents - so a
     * pair needs the same recognized episode number, scanlator, name and upload
     * date, and has to be the only candidate on both sides. The date is what
     * tells a re-addressed episode from a different one that happens to share
     * a generic name: a season delisted while the next one, numbered from 1
     * again, is added. Anything short of all of it - including a source that
     * gives no dates, whose episodes carry the date they were first seen - falls
     * back to being removed and added, as every url change used to.
     */
    private fun matchRekeyedEpisodes(removed: List<Episode>, added: List<Episode>): List<Pair<Episode, Episode>> {
        if (removed.isEmpty() || added.isEmpty()) return emptyList()
        fun identity(episode: Episode) = listOf(
            episode.episodeNumber,
            episode.scanlator.orEmpty(),
            episode.name,
            episode.dateUpload,
        )
        val addedByIdentity = added.filter { it.isRecognizedNumber }.groupBy(::identity)
        return removed.filter { it.isRecognizedNumber }
            .groupBy(::identity)
            .mapNotNull { (identity, olds) ->
                val news = addedByIdentity[identity] ?: return@mapNotNull null
                if (olds.size == 1 && news.size == 1) olds.single() to news.single() else null
            }
    }
    // <-- AM (STABLE_EPISODE_IDENTITY)
}
