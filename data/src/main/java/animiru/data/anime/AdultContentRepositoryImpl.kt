// AM (ADULT_NOTIFICATIONS) -->
package animiru.data.anime

import animiru.domain.anime.model.AdultContentInput
import animiru.domain.anime.repository.AdultContentRepository
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.data.Database
import tachiyomi.data.awaitList
import tachiyomi.data.awaitOneOrNull
import tachiyomi.data.subscribeToList

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class AdultContentRepositoryImpl(
    private val database: Database,
) : AdultContentRepository {

    override suspend fun getInputs(animeId: Long): List<AdultContentInput> {
        val rows = database.anime_adult_overrideQueries.getInputs(animeId) { id, source, adult ->
            Triple(id, source, adult)
        }.awaitList()
        if (rows.isEmpty()) return emptyList()

        val verdicts = database.anime_syncQueries.getAdultVerdicts(rows.map { it.first }) { id, adult ->
            id to adult
        }.awaitList()
        val trackerVerdictById = verdicts
            .groupBy({ it.first }, { it.second == true })
            .mapValues { (_, answers) -> answers.any { it } }

        return rows.map { (id, source, adult) ->
            AdultContentInput(
                animeId = id,
                source = source,
                override = adult,
                trackerVerdict = trackerVerdictById[id],
            )
        }
    }

    override suspend fun getMergeParentIds(animeId: Long): List<Long> {
        return database.anime_adult_overrideQueries.getMergeParentIds(animeId).awaitList()
    }

    override fun overrideChanges(): Flow<Unit> {
        return database.anime_adult_overrideQueries.getAll().subscribeToList().map { }
    }

    override suspend fun getOverride(animeId: Long): Boolean? {
        return database.anime_adult_overrideQueries.getByAnimeId(animeId).awaitOneOrNull()
    }

    override suspend fun setOverride(animeId: Long, adult: Boolean?) {
        // AM (A_QUERY_RUNS_WHERE_THE_DATABASE_LIVES): a write, off the caller's thread.
        withIOContext {
            if (adult != null) {
                database.anime_adult_overrideQueries.upsert(animeId, adult)
            } else {
                database.anime_adult_overrideQueries.delete(animeId)
            }
        }
    }
}
// <-- AM (ADULT_NOTIFICATIONS)
