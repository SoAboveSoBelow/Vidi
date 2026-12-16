package eu.kanade.tachiyomi.util.episode

import eu.kanade.tachiyomi.data.download.DownloadCache
import tachiyomi.domain.anime.model.Anime
import tachiyomi.domain.episode.model.Episode
import tachiyomi.source.local.isLocal

/**
 * Returns a copy of the list with not downloaded episodes removed.
 */
fun List<Episode>.filterDownloaded(anime: Anime, downloadCache: DownloadCache): List<Episode> {
    // AM (A_TRASHED_LOCAL_FILE_IS_NOT_DOWNLOADED): a local entry used to be
    // returned whole and unexamined here, trashed files included.
    if (anime.isLocal()) return filter { downloadCache.isLocalEpisodeDownloaded(it.url) }

    return filter {
        downloadCache.isEpisodeDownloaded(
            it.name,
            it.scanlator,
            it.url,
            // AM (CUSTOM_INFORMATION) -->
            anime.ogTitle,
            // <-- AM (CUSTOM_INFORMATION)
            anime.source,
            false,
        )
    }
}
