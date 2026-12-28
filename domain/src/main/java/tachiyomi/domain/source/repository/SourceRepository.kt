package tachiyomi.domain.source.repository

import androidx.paging.PagingSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import kotlinx.coroutines.flow.Flow
import tachiyomi.domain.anime.model.Anime
import tachiyomi.domain.source.model.Source
// AM (A_THE_SKIP_THRESHOLD_IS_THE_USERS)
import tachiyomi.domain.source.model.SourceCoverageSequence

typealias SourcePagingSource = PagingSource<Long, Anime>

interface SourceRepository {

    fun getSources(): Flow<List<Source>>

    fun getOnlineSources(): Flow<List<Source>>

    // AM (MERGED_SOURCES): counts everything a source contributes to the
    // library, merge children included - see animes.sq.
    fun getSourcesWithLibraryCount(): Flow<List<Pair<Source, Long>>>

    // AM (A_SKIP_SERVES_THE_TRIM_ONLY): skipCovered is read at load time, not
    // captured, because the hide-viewed toggle changes without the pager being
    // rebuilt. It gates SKIPPING only - recording continues either way, since an
    // observation is valid whatever the toggle says and is what makes a later
    // skip possible. Default false: a caller that is not a user-driven browse
    // with the trim on has no business dropping pages.
    //
    // AM (A_COVERAGE_IS_OBSERVED_NOT_INFERRED): listingKey names the ordering a
    // page's composition is recorded against - see listingKeyOf. Null records
    // nothing, which is what a caller that is not a user-driven browse should
    // pass.
    fun search(
        sourceId: Long,
        query: String,
        filterList: AnimeFilterList,
        listingKey: String? = null,
        skipCovered: () -> Boolean = { false },
        // AM (A_THE_SKIP_THRESHOLD_IS_THE_USERS)
        coveredFraction: () -> Float = { SourceCoverageSequence.COVERED_FRACTION },
        // AM (A_A_RUN_NEEDS_THE_USER_TO_HAVE_GONE_PAST_IT): the entry the user
        // is on, which is what says a page was gone past rather than merely
        // loaded. Null records nothing new, which is what a caller that is not
        // a user-driven browse should pass.
        currentEntry: () -> Long? = { null },
        // AM (A_A_PAGE_IS_TRIMMED_AS_IT_LOADS): which of a page's entries were
        // already viewed when it loaded, reported outward so the trim can drop
        // them. Ignored by a caller that does not trim.
        noteViewedAtLoad: (Set<Long>) -> Unit = {},
        // AM (BROWSE_PAGE_COUNTER): the entries each page put on screen, under
        // the page number they were requested as, so browse can say which page
        // the user is on. Ignored by a caller that shows no counter.
        notePageLoaded: (page: Long, ids: List<Long>) -> Unit = { _, _ -> },
    ): SourcePagingSource

    fun getPopular(
        sourceId: Long,
        listingKey: String? = null,
        skipCovered: () -> Boolean = { false },
        // AM (A_THE_SKIP_THRESHOLD_IS_THE_USERS)
        coveredFraction: () -> Float = { SourceCoverageSequence.COVERED_FRACTION },
        // AM (A_A_RUN_NEEDS_THE_USER_TO_HAVE_GONE_PAST_IT): the entry the user
        // is on, which is what says a page was gone past rather than merely
        // loaded. Null records nothing new, which is what a caller that is not
        // a user-driven browse should pass.
        currentEntry: () -> Long? = { null },
        // AM (A_A_PAGE_IS_TRIMMED_AS_IT_LOADS): which of a page's entries were
        // already viewed when it loaded, reported outward so the trim can drop
        // them. Ignored by a caller that does not trim.
        noteViewedAtLoad: (Set<Long>) -> Unit = {},
        // AM (BROWSE_PAGE_COUNTER): the entries each page put on screen, under
        // the page number they were requested as, so browse can say which page
        // the user is on. Ignored by a caller that shows no counter.
        notePageLoaded: (page: Long, ids: List<Long>) -> Unit = { _, _ -> },
    ): SourcePagingSource

    fun getLatest(
        sourceId: Long,
        listingKey: String? = null,
        skipCovered: () -> Boolean = { false },
        // AM (A_THE_SKIP_THRESHOLD_IS_THE_USERS)
        coveredFraction: () -> Float = { SourceCoverageSequence.COVERED_FRACTION },
        // AM (A_A_RUN_NEEDS_THE_USER_TO_HAVE_GONE_PAST_IT): the entry the user
        // is on, which is what says a page was gone past rather than merely
        // loaded. Null records nothing new, which is what a caller that is not
        // a user-driven browse should pass.
        currentEntry: () -> Long? = { null },
        // AM (A_A_PAGE_IS_TRIMMED_AS_IT_LOADS): which of a page's entries were
        // already viewed when it loaded, reported outward so the trim can drop
        // them. Ignored by a caller that does not trim.
        noteViewedAtLoad: (Set<Long>) -> Unit = {},
        // AM (BROWSE_PAGE_COUNTER): the entries each page put on screen, under
        // the page number they were requested as, so browse can say which page
        // the user is on. Ignored by a caller that shows no counter.
        notePageLoaded: (page: Long, ids: List<Long>) -> Unit = { _, _ -> },
    ): SourcePagingSource
}
