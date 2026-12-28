// AM (ADULT_NOTIFICATIONS) -->
package animiru.domain.anime.repository

import animiru.domain.anime.model.AdultContentInput
import kotlinx.coroutines.flow.Flow

interface AdultContentRepository {

    /**
     * The inputs for [animeId] and, when it is a merge parent, for each of its
     * children. Empty when the entry does not exist.
     */
    suspend fun getInputs(animeId: Long): List<AdultContentInput>

    /** The merges [animeId] is a child of. */
    suspend fun getMergeParentIds(animeId: Long): List<Long>

    /** Emits whenever any override is written or cleared. */
    fun overrideChanges(): Flow<Unit>

    /** The user's override for [animeId], or null when it is decided automatically. */
    suspend fun getOverride(animeId: Long): Boolean?

    /** Sets [animeId]'s override, or clears it with null. */
    suspend fun setOverride(animeId: Long, adult: Boolean?)
}
// <-- AM (ADULT_NOTIFICATIONS)
