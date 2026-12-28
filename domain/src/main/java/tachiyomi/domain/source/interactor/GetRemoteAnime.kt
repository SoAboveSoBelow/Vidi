package tachiyomi.domain.source.interactor

import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
// AM (A_THE_SKIP_THRESHOLD_IS_THE_USERS)
import tachiyomi.domain.source.model.SourceCoverageSequence
import tachiyomi.domain.source.repository.SourcePagingSource
import tachiyomi.domain.source.repository.SourceRepository

@Inject
class GetRemoteAnime(
    private val repository: SourceRepository,
) {

    // AM (A_COVERAGE_IS_OBSERVED_NOT_INFERRED): listingKey is forwarded, not
    // interpreted.
    operator fun invoke(
        sourceId: Long,
        query: String,
        filterList: AnimeFilterList,
        listingKey: String? = null,
        // AM (A_SKIP_SERVES_THE_TRIM_ONLY): forwarded, not interpreted.
        skipCovered: () -> Boolean = { false },
        // AM (A_THE_SKIP_THRESHOLD_IS_THE_USERS): likewise.
        coveredFraction: () -> Float = { SourceCoverageSequence.COVERED_FRACTION },
        // AM (A_A_RUN_NEEDS_THE_USER_TO_HAVE_GONE_PAST_IT): likewise.
        currentEntry: () -> Long? = { null },
        // AM (A_A_PAGE_IS_TRIMMED_AS_IT_LOADS): likewise.
        noteViewedAtLoad: (Set<Long>) -> Unit = {},
        // AM (BROWSE_PAGE_COUNTER): likewise.
        notePageLoaded: (page: Long, ids: List<Long>) -> Unit = { _, _ -> },
    ): SourcePagingSource {
        return when (query) {
            QUERY_POPULAR -> repository.getPopular(
                sourceId,
                listingKey,
                skipCovered,
                coveredFraction,
                currentEntry,
                noteViewedAtLoad,
                // AM (BROWSE_PAGE_COUNTER)
                notePageLoaded,
            )
            QUERY_LATEST -> repository.getLatest(
                sourceId,
                listingKey,
                skipCovered,
                coveredFraction,
                currentEntry,
                noteViewedAtLoad,
                // AM (BROWSE_PAGE_COUNTER)
                notePageLoaded,
            )
            else -> repository.search(
                sourceId,
                query,
                filterList,
                listingKey,
                skipCovered,
                coveredFraction,
                currentEntry,
                noteViewedAtLoad,
                // AM (BROWSE_PAGE_COUNTER)
                notePageLoaded,
            )
        }
    }

    companion object {
        const val QUERY_POPULAR = "eu.kanade.domain.source.interactor.POPULAR"
        const val QUERY_LATEST = "eu.kanade.domain.source.interactor.LATEST"
    }
}
