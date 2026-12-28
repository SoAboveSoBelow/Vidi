package tachiyomi.domain.episode.interactor

import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.episode.model.Episode
import tachiyomi.domain.episode.repository.EpisodeRepository

@Inject
class GetEpisodesByAnimeId(
    private val episodeRepository: EpisodeRepository,
) {

    suspend fun await(animeId: Long, applyScanlatorFilter: Boolean = false): List<Episode> {
        return try {
            episodeRepository.getEpisodeByAnimeId(animeId, applyScanlatorFilter)
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            emptyList()
        }
    }

    // AM (SCROLLER_CARD_DOWNLOAD) -->
    /**
     * The same rows, as they change - for a feed card's download button, which
     * has to notice the rows that the download it starts writes.
     */
    fun subscribe(animeId: Long, applyScanlatorFilter: Boolean = false): Flow<List<Episode>> = flow {
        emitAll(episodeRepository.getEpisodeByAnimeIdAsFlow(animeId, applyScanlatorFilter))
    }
    // <-- AM (SCROLLER_CARD_DOWNLOAD)
}
