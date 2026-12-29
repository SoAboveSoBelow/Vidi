// AM (CUSTOM_INFORMATION) -->
package tachiyomi.domain.anime.repository

import tachiyomi.domain.anime.model.CustomAnimeInfo

interface CustomAnimeRepository {

    fun get(animeId: Long): CustomAnimeInfo?

    fun set(animeInfo: CustomAnimeInfo)

    // AM (A_RESTORE_WRITES_ONCE)
    /** [set] for each of [animeInfos], all kept at once. */
    fun setAll(animeInfos: Collection<CustomAnimeInfo>)
}
// <-- AM (CUSTOM_INFORMATION)
