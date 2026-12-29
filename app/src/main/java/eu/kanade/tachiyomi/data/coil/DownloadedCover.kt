// AM (DOWNLOADS_HAVE_THEIR_PICTURES) -->
package eu.kanade.tachiyomi.data.coil

import aniyomi.domain.merge.model.MERGED_SOURCE_ID
import aniyomi.domain.merge.repository.MergeChildRepository
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.animesource.model.FetchType
import eu.kanade.tachiyomi.data.download.DownloadProvider
import tachiyomi.domain.anime.model.Anime
import tachiyomi.domain.anime.repository.AnimeRepository
import tachiyomi.domain.episode.repository.EpisodeRepository
import tachiyomi.source.local.isLocal

/**
 * What to show for an entry whose cover cannot be had - the source has none, or it is gone or out
 * of reach - but which has videos on this phone: a frame of the first of them.
 */
@Inject
@SingleIn(AppScope::class)
class DownloadedCover(
    private val animeRepository: AnimeRepository,
    private val episodeRepository: EpisodeRepository,
    private val mergeChildRepository: MergeChildRepository,
    private val downloadProvider: DownloadProvider,
) {

    /** Null if nothing is downloaded, or [url] is not that of the cover but of something else. */
    suspend fun frameUrlOf(animeId: Long, url: String?): String? {
        val anime = try {
            animeRepository.getAnimeById(animeId)
        } catch (_: NullPointerException) {
            // Shown from somewhere it is not from the database.
            return null
        } catch (_: IllegalStateException) {
            return null
        }
        if (!url.isNullOrBlank() && url != anime.thumbnailUrl) return null
        return frameUrlOf(anime, HashSet())
    }

    private suspend fun frameUrlOf(anime: Anime, seen: MutableSet<Long>): String? {
        if (!seen.add(anime.id)) return null
        val parts = when {
            anime.source == MERGED_SOURCE_ID -> mergeChildRepository.getChildrenByMergeParentId(anime.id)
            anime.fetchType == FetchType.Seasons -> animeRepository.getChildrenByParentId(anime.id)
            else -> null
        }
        if (parts != null) return parts.firstNotNullOfOrNull { frameUrlOf(it, seen) }
        if (!anime.isLocal() && !downloadProvider.hasDownloads(anime)) return null
        return episodeRepository.getEpisodeByAnimeId(anime.id)
            .sortedBy { it.episodeNumber }
            .firstNotNullOfOrNull { episode ->
                if (anime.isLocal()) {
                    episode.previewUrl?.takeIf { it.isNotBlank() }
                } else {
                    downloadProvider.frameUrlOf(anime.source, episode.url)
                }
            }
    }
}
// <-- AM (DOWNLOADS_HAVE_THEIR_PICTURES)
