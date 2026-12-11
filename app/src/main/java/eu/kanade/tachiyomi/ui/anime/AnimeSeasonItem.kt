// AY -->
package eu.kanade.tachiyomi.ui.anime

import aniyomi.domain.anime.model.SeasonAnime

data class AnimeSeasonItem(
    val seasonAnime: SeasonAnime,
    val downloadCount: Long = -1L,
    val unseenCount: Long = -1L,
    val isLocal: Boolean = false,
    // AM (A_TRASHED_LOCAL_FILE_IS_NOT_DOWNLOADED) -->
    /**
     * Whether this season has anything on the device, for the downloaded
     * filter.
     *
     * Carried on the item rather than worked out in the filter, because the
     * filter runs inside AnimeViewModel.State.Success - a plain nested class
     * with no reach into the view model's injections, which is why the filter
     * used to settle for `downloadCount > 0 || isLocal` and a local entry in
     * the trash counted as downloaded. [downloadCount] is left alone: it is
     * what the overlay badge draws.
     */
    val isDownloaded: Boolean = false,
    // <-- AM (A_TRASHED_LOCAL_FILE_IS_NOT_DOWNLOADED)
    val sourceLanguage: String = "",
    val showContinueOverlay: Boolean = false,
)
// <-- AY
