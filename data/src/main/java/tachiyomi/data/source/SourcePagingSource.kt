package tachiyomi.data.source

import androidx.paging.PagingState
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.FaultRecoverableSource
import eu.kanade.tachiyomi.animesource.SnapshotInvalidatingSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.network.SourceBudgetExceededException
import eu.kanade.tachiyomi.network.SourceRequestBudget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import logcat.LogPriority
import mihon.domain.anime.model.toDomainAnime
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.anime.interactor.NetworkToLocalAnime
import tachiyomi.domain.anime.model.Anime
import tachiyomi.domain.source.model.LocatedSequence
import tachiyomi.domain.source.model.PageObservation
import tachiyomi.domain.source.model.SequenceSkip
import tachiyomi.domain.source.model.SequenceWrite
import tachiyomi.domain.source.model.SourceCoverageSequence
import tachiyomi.domain.source.model.applied
import tachiyomi.domain.source.model.foldPage
import tachiyomi.domain.source.model.HeadMatch
import tachiyomi.domain.source.model.matchHead
import tachiyomi.domain.source.model.TailMatch
import tachiyomi.domain.source.model.matchTail
import tachiyomi.domain.source.model.skipFrom
import tachiyomi.domain.source.model.mergedWith
import tachiyomi.domain.source.repository.SourceCoverageRepository
import tachiyomi.domain.source.repository.SourcePagingSource
import java.io.IOException
import kotlin.time.Clock

class SourceSearchPagingSource(
    source: AnimeSource,
    private val query: String,
    private val filters: AnimeFilterList,
    networkToLocalAnime: NetworkToLocalAnime,
    requestBudget: SourceRequestBudget? = null,
    coverage: SourceCoverageRepository? = null,
    listingKey: String? = null,
    skipCovered: () -> Boolean = { false },
    // AM (A_THE_SKIP_THRESHOLD_IS_THE_USERS)
    coveredFraction: () -> Float = { SourceCoverageSequence.COVERED_FRACTION },
    // AM (A_A_RUN_NEEDS_THE_USER_TO_HAVE_GONE_PAST_IT)
    currentEntry: () -> Long? = { null },
    // AM (A_A_PAGE_IS_TRIMMED_AS_IT_LOADS)
    noteViewedAtLoad: (Set<Long>) -> Unit = {},
    // AM (BROWSE_PAGE_COUNTER)
    notePageLoaded: (page: Long, ids: List<Long>) -> Unit = { _, _ -> },
) : BaseSourcePagingSource(
    source,
    networkToLocalAnime,
    requestBudget,
    coverage,
    listingKey,
    skipCovered,
    coveredFraction,
    currentEntry,
    noteViewedAtLoad,
    // AM (BROWSE_PAGE_COUNTER)
    notePageLoaded,
) {
    override suspend fun requestNextPage(currentPage: Int): AnimesPage {
        return source.getSearchAnime(currentPage, query, filters)
    }
}

class SourcePopularPagingSource(
    source: AnimeSource,
    networkToLocalAnime: NetworkToLocalAnime,
    requestBudget: SourceRequestBudget? = null,
    coverage: SourceCoverageRepository? = null,
    listingKey: String? = null,
    skipCovered: () -> Boolean = { false },
    // AM (A_THE_SKIP_THRESHOLD_IS_THE_USERS)
    coveredFraction: () -> Float = { SourceCoverageSequence.COVERED_FRACTION },
    // AM (A_A_RUN_NEEDS_THE_USER_TO_HAVE_GONE_PAST_IT)
    currentEntry: () -> Long? = { null },
    // AM (A_A_PAGE_IS_TRIMMED_AS_IT_LOADS)
    noteViewedAtLoad: (Set<Long>) -> Unit = {},
    // AM (BROWSE_PAGE_COUNTER)
    notePageLoaded: (page: Long, ids: List<Long>) -> Unit = { _, _ -> },
) : BaseSourcePagingSource(
    source,
    networkToLocalAnime,
    requestBudget,
    coverage,
    listingKey,
    skipCovered,
    coveredFraction,
    currentEntry,
    noteViewedAtLoad,
    // AM (BROWSE_PAGE_COUNTER)
    notePageLoaded,
) {
    override suspend fun requestNextPage(currentPage: Int): AnimesPage {
        return source.getPopularAnime(currentPage)
    }
}

class SourceLatestPagingSource(
    source: AnimeSource,
    networkToLocalAnime: NetworkToLocalAnime,
    requestBudget: SourceRequestBudget? = null,
    coverage: SourceCoverageRepository? = null,
    listingKey: String? = null,
    skipCovered: () -> Boolean = { false },
    // AM (A_THE_SKIP_THRESHOLD_IS_THE_USERS)
    coveredFraction: () -> Float = { SourceCoverageSequence.COVERED_FRACTION },
    // AM (A_A_RUN_NEEDS_THE_USER_TO_HAVE_GONE_PAST_IT)
    currentEntry: () -> Long? = { null },
    // AM (A_A_PAGE_IS_TRIMMED_AS_IT_LOADS)
    noteViewedAtLoad: (Set<Long>) -> Unit = {},
    // AM (BROWSE_PAGE_COUNTER)
    notePageLoaded: (page: Long, ids: List<Long>) -> Unit = { _, _ -> },
) : BaseSourcePagingSource(
    source,
    networkToLocalAnime,
    requestBudget,
    coverage,
    listingKey,
    skipCovered,
    coveredFraction,
    currentEntry,
    noteViewedAtLoad,
    // AM (BROWSE_PAGE_COUNTER)
    notePageLoaded,
) {
    override suspend fun requestNextPage(currentPage: Int): AnimesPage {
        return source.getLatestUpdates(currentPage)
    }
}

abstract class BaseSourcePagingSource(
    protected val source: AnimeSource,
    private val networkToLocalAnime: NetworkToLocalAnime,
    // AM (A_BROWSE_HAS_A_REQUEST_BUDGET): consulted before each page is
    // requested - see SourceRequestBudget for why this is here rather than in
    // an interceptor. Null leaves the listing unmetered, which is what a caller
    // that is not a user-driven browse walk should pass.
    private val requestBudget: SourceRequestBudget? = null,
    // AM (A_COVERAGE_IS_A_SEQUENCE_NOT_A_PAGE) -->
    /**
     * Where this listing's covered runs are recorded, or null to record nothing.
     *
     * This is the only place that sees a page as a page. The hide-viewed trim is
     * a PagingData.filter, which runs per item with no notion of where one page
     * ended and the next began, so the counting cannot live there.
     */
    private val coverage: SourceCoverageRepository? = null,
    /** The ordering coverage is relative to - see listingKeyOf. */
    private val listingKey: String? = null,
    // <-- AM (A_COVERAGE_IS_A_SEQUENCE_NOT_A_PAGE)
    // AM (A_SKIP_SERVES_THE_TRIM_ONLY) -->
    /**
     * Whether a covered run may be passed over, asked at each load.
     *
     * Skipping exists to reach unviewed entries sooner, which is the
     * hide-viewed trim's purpose and nothing else's. With the trim off the
     * viewed entries are wanted, so there is nothing to skip and a skip is a
     * hole in a listing the user asked to see whole.
     *
     * Called rather than captured: the toggle changes without the pager being
     * rebuilt, so a value read at construction would keep skipping for a
     * listing whose trim had since been turned off.
     *
     * Recording is deliberately NOT gated on this. An observation of what a
     * page held is true whatever the toggle says, and it is what makes a later
     * skip possible at all.
     */
    private val skipCovered: () -> Boolean = { false },
    // <-- AM (A_SKIP_SERVES_THE_TRIM_ONLY)
    // AM (A_THE_SKIP_THRESHOLD_IS_THE_USERS) -->
    /**
     * How much of a run must have been viewed before it may be skipped - the
     * user's setting, see SourceCoverageSequence.COVERED_FRACTION for the
     * default.
     *
     * Called rather than captured, for the same reason [skipCovered] is: the
     * setting changes without the pager being rebuilt, and a walk already in
     * progress should obey the value as it is now rather than the one that
     * happened to be set when the listing was opened.
     */
    private val coveredFraction: () -> Float = { SourceCoverageSequence.COVERED_FRACTION },
    // <-- AM (A_THE_SKIP_THRESHOLD_IS_THE_USERS)
    // AM (A_A_RUN_NEEDS_THE_USER_TO_HAVE_GONE_PAST_IT) -->
    /**
     * The entry the user is on right now, or null if nothing has settled yet.
     *
     * This is the pass evidence, and it is the whole of what makes a run
     * truthful. Coverage used to be read off `history` at load time: how many
     * of a page's entries had been viewed, and whether the last one had. Both
     * are facts about an entry rather than about this walk, so a page whose
     * entries were watched a month ago in some other ordering read as freshly
     * covered the instant it loaded - and with the trim on those entries are
     * not even drawn, so no amount of scrolling was required to "cover" them.
     *
     * What a run needs instead is that the user went PAST it, which is a fact
     * about position, and position is what the listing already tracks for its
     * own reasons (see BrowseListingAnchor). Supplied as the current entry
     * rather than as a page number because the id is the only thing both ends
     * agree on: the trim removes entries, so a rendered index means nothing
     * here, while the page an id was loaded in is known exactly.
     *
     * Where it WOULD have been, not where it is: entries hidden by the trim are
     * still counted in the position this resolves to, because the pages this
     * walk loaded are mapped before the trim ever sees them.
     */
    private val currentEntry: () -> Long? = { null },
    // <-- AM (A_A_RUN_NEEDS_THE_USER_TO_HAVE_GONE_PAST_IT)
    // AM (A_A_PAGE_IS_TRIMMED_AS_IT_LOADS) -->
    /**
     * Reports which of a page's entries were already viewed when the page
     * loaded, so the trim can drop them.
     *
     * The trim is a PagingData.filter and runs per item with no idea which page
     * an item came from, so the one moment a page can be read against the
     * history table is here, as it arrives. Reported outward rather than
     * filtered here on purpose: removing the entries upstream would bake the
     * removal into the cached page, and turning the toggle off could then no
     * longer put them back without refetching. This hands over the verdict and
     * leaves the decision where the toggle is.
     *
     * It also only ever concerns entries this page brought with it, which is
     * what keeps the trim a decision about a page rather than a running
     * condition over the listing: an entry becomes viewed long after its own
     * page loaded, so nothing already on screen is in a set reported here.
     */
    private val noteViewedAtLoad: (Set<Long>) -> Unit = {},
    // <-- AM (A_A_PAGE_IS_TRIMMED_AS_IT_LOADS)
    // AM (BROWSE_PAGE_COUNTER) -->
    /**
     * Reports the entries a page put on screen, under the page number it was
     * requested as.
     *
     * The page number is this class's own key and the source's own numbering,
     * so it stays true across a skip - a page reached by passing over a covered
     * run is reported as the page it is, not as the next one in sequence.
     * Reported after the duplicate filter, so an entry a later page repeats
     * keeps the page it is actually drawn from.
     *
     * Separate from [pageOfEntry] on purpose: that map exists for coverage, is
     * only kept while the listing is tracked, and is read on the paging thread.
     * This answer is wanted whether or not coverage is, and by the UI.
     */
    private val notePageLoaded: (page: Long, ids: List<Long>) -> Unit = { _, _ -> },
    // <-- AM (BROWSE_PAGE_COUNTER)
) : SourcePagingSource() {

    // AM (LOCAL_SOURCE_SNAPSHOT) -->
    // Snapshot-served sources (the local source) refresh in the background;
    // when the snapshot changes they emit here and the page invalidates
    // itself, so the UI shows the fresh listing without a manual refresh.
    private val invalidateScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    init {
        (source as? SnapshotInvalidatingSource)?.let { snapshotSource ->
            snapshotSource.snapshotRefreshes
                .onEach { invalidate() }
                .launchIn(invalidateScope)
        }
    }
    // <-- AM (LOCAL_SOURCE_SNAPSHOT)

    private val seenAnime = hashSetOf<String>()

    // AM (A_A_SEQUENCE_IS_CONTENT_NOT_PAGES) -->

    /** This listing's recorded sequences, read once per paging source. */
    private var recordedSequences: List<SourceCoverageSequence>? = null

    /**
     * The sequences this walk has found in the listing as it stands now.
     *
     * A record says nothing about where it is - see SourceCoverageSequence - so
     * a sequence enters this list when its head anchors turn up on a page the
     * walk loaded, which also fixes how many entries lie above it.
     */
    private var located: List<LocatedSequence> = emptyList()

    /**
     * Heads the walk has stopped looking for: located, or dropped.
     *
     * Without this every page would re-search for every sequence already found,
     * and a sequence folded by this walk would be hunted for on pages far below
     * the one it starts on.
     */
    private val settledHeads = hashSetOf<String>()

    /**
     * Entries per full page of this listing, measured on the first page loaded.
     *
     * Measured and never assumed: sources differ, and an extension can change
     * its own structure between releases. Everything about where a sequence
     * reaches is derived from this, which is why it is taken fresh each walk
     * rather than read off a record.
     */
    private var pageLength: Int? = null

    /**
     * The last entries of the previous page this walk loaded.
     *
     * The whole of what finding a sequence needs beyond the pages already being
     * fetched: anchors can begin near the end of one page and continue into the
     * next, and a search of one page alone cannot see them whole. Cleared across
     * any discontinuity - a skip, or a page whose parser crashed - so nothing can
     * appear to straddle a boundary that was never read across.
     */
    private var anchorCarry: List<String> = emptyList()

    /** Cleared for the rest of the walk once a sequence contradicts itself. */
    private var maySkip = true

    /**
     * The tail check a skip left waiting on its landing page.
     *
     * A skip is only as good as this: the head said where the sequence began
     * and its entry count said how long it is, so the tail either sits exactly
     * that far along or something was inserted or removed inside the sequence.
     * Null when the skip landed past a sequence that ended on a page boundary,
     * which leaves nothing on the landing page to check against.
     */
    private var expectedTail: ExpectedTail? = null

    /**
     * A tail the walk is still looking for.
     *
     * AM (A_A_TAIL_IS_LOOKED_FOR_UNTIL_IT_IS_FOUND): held open across pages
     * rather than checked on one. With drift standing the sequence's end is
     * anywhere between [SourceCoverageSequence.entryCount] less the drift and
     * the count itself, so the page a jump lands on may sit before it - and
     * looking only there, then dropping the record for the tail being absent,
     * threw away sequences for the very thing the drift count was recorded to
     * describe. Each page from [fromPage] on is checked until the tail turns
     * up, and where it turns up IS the amount of drift.
     */
    private data class ExpectedTail(
        /** First page the tail could be on. */
        val fromPage: Long,
        val sequence: SourceCoverageSequence,
        /** Entries above the sequence's head, so its end can be placed per page. */
        val headIndex: Long,
        /**
         * Where the walk carries on once the tail is settled.
         *
         * A tail that turns out to be EARLIER than the record says is on a page
         * the walk has already gone past. The page key is ours to choose, so
         * that page is asked for next and its entries are shown like any
         * other - they are part of the listing, and inside a covered region
         * nearly all of them are hidden anyway. This is where to pick the
         * listing back up afterwards.
         */
        val resumePage: Long,
        /** Pages stepped back so far, against [MAX_TAIL_PROBE_PAGES]. */
        val stepsBack: Int = 0,
    )
    // <-- AM (A_A_SEQUENCE_IS_CONTENT_NOT_PAGES)

    // AM (A_A_RUN_NEEDS_THE_USER_TO_HAVE_GONE_PAST_IT) -->

    /** Which page each entry this walk has loaded came from. */
    private val pageOfEntry = hashMapOf<Long, Long>()

    /** Pages loaded but not yet gone past, waiting to be folded into a sequence. */
    private val pendingPages = linkedMapOf<Long, PendingPage>()

    /** Highest page the user has been seen to go past. */
    private var passedThrough = 0L


    /**
     * One loaded page, held until the user is seen to go past it.
     *
     * The ids are kept rather than a viewed count, because the count is sampled
     * when the page is folded in and not when it was loaded: the cards watched
     * while the page sat on screen are exactly the ones a load-time sample
     * misses, and they are most of the difference between a page reading 0.71
     * covered and reading covered.
     */
    private data class PendingPage(
        val ids: List<Long>,
        val urls: List<String>,
        val pageLength: Int,
    )
    // <-- AM (A_A_RUN_NEEDS_THE_USER_TO_HAVE_GONE_PAST_IT)

    // AM (A_AN_UNSTABLE_LISTING_STOPS_BEING_TRACKED) -->

    /**
     * Whether this listing is worth tracking at all, resolved once per walk.
     *
     * Null until the first load. False suppresses reading AND writing coverage
     * for the rest of the walk - see SourceListingHealth for why they go
     * together.
     */
    private var tracked: Boolean? = null
    // <-- AM (A_AN_UNSTABLE_LISTING_STOPS_BEING_TRACKED)

    // AY -->
    // Counts consecutive pages skipped due to a source's own parser crashing (see below).
    private var consecutiveSkippedPages = 0
    // <-- AY

    abstract suspend fun requestNextPage(currentPage: Int): AnimesPage

    override suspend fun load(params: LoadParams<Long>): LoadResult<Long, Anime> {
        val page = params.key ?: 1

        // AM (A_A_SEQUENCE_IS_CONTENT_NOT_PAGES) -->
        // Nothing is decided here any more, because a record does not say where
        // it is. A page is skipped by the load that FOUND the sequence - it
        // hands Paging a next key further down the listing - so this reads the
        // records, folds in whatever the user has gone past, and gets out of the
        // way. Nothing in it spends a request.
        val coverageRepo = coverage
        val coverageKey = listingKey
        if (coverageRepo != null && coverageKey != null) {
            // AM (A_AN_UNSTABLE_LISTING_STOPS_BEING_TRACKED): resolved once,
            // and on failure treated as tracked - a health lookup that errored
            // is not evidence of instability, and the checks below are what
            // keep a wrong guess here from costing anything.
            val isTracked = tracked
                ?: runCatching {
                    coverageRepo.health(source.id, coverageKey)
                        ?.isSuppressed(Clock.System.now().toEpochMilliseconds()) != true
                }
                    .getOrDefault(true)
                    .also { tracked = it }

            if (isTracked && recordedSequences == null) {
                recordedSequences = runCatching { coverageRepo.getByListing(source.id, coverageKey) }
                    .getOrDefault(emptyList())
            }

            // AM (A_A_RUN_NEEDS_THE_USER_TO_HAVE_GONE_PAST_IT): folded here
            // rather than when the pass happens, because a pass is a scroll and
            // this class only runs on a load. Paging appends the moment the user
            // reaches the end of what is loaded, so a pass is followed by a load
            // almost immediately; a pass that is never followed by one leaves
            // the sequence one page shorter than the truth, which is the
            // direction that declines to hide rather than the one that
            // over-hides.
            if (isTracked) foldPassedPages(coverageRepo, coverageKey)
        }
        // <-- AM (A_A_SEQUENCE_IS_CONTENT_NOT_PAGES)

        // AM (A_BROWSE_HAS_A_REQUEST_BUDGET) -->
        // Refused before the request is made, not after it fails. Hide-viewed
        // filters downstream of cachedIn, so a heavily-viewed listing yields a
        // couple of visible entries per page and Paging issues the next append
        // the moment this one returns - a chain paced by response latency
        // rather than by the user. The budget is what stops that chain from
        // walking a source into a rate limit or a ban.
        //
        // Surfaced as an error rather than as the end of the listing, because
        // the two mean different things: there IS more, and continuing is the
        // user's call. LoadState.Error already gives them a retry, and
        // SourceBudgetExceededException carries how long until that retry can
        // succeed. Blocking instead would make the refusal invisible and turn
        // it back into the wait it exists to prevent.
        if (requestBudget != null && !requestBudget.tryAcquire(source.id)) {
            return LoadResult.Error(
                SourceBudgetExceededException(
                    sourceId = source.id,
                    retryIn = requestBudget.timeUntilPermit(source.id),
                ),
            )
        }
        // <-- AM (A_BROWSE_HAS_A_REQUEST_BUDGET)

        return try {
            // AM (LOCAL_SOURCE_PERF_TRACE)
            val startedAt = System.nanoTime()
            val animesPage = withIOContext {
                requestNextPage(page.toInt())
                    .takeIf { it.animes.isNotEmpty() }
                    ?: throw NoResultsException()
            }

            // AY -->
            consecutiveSkippedPages = 0
            // <-- AY

            // AM (A_COVERAGE_IS_A_SEQUENCE_NOT_A_PAGE) -->
            // Resolved to local entries BEFORE the duplicate filter, so what is
            // recorded is what the page held rather than what survived a
            // de-duplication against earlier pages of this same walk. The
            // returned list is unchanged - networkToLocalAnime preserves order
            // and the url the filter keys on - at the cost of resolving the few
            // entries a page repeats, which it would have resolved anyway on
            // their first appearance.
            // AM (LOCAL_SOURCE_PERF_TRACE)
            val requestedAt = System.nanoTime()
            val pageAnime = animesPage.animes
                .map { it.toDomainAnime(source.id) }
                .let { networkToLocalAnime(it) }
            // AM (LOCAL_SOURCE_PERF_TRACE)
            logcat(LogPriority.INFO) {
                "[perf] page $page of ${source.name}, ${pageAnime.size} entries: " +
                    "source ${(requestedAt - startedAt) / 1_000_000} ms, " +
                    "database ${(System.nanoTime() - requestedAt) / 1_000_000} ms"
            }

            // AM (A_A_PAGE_IS_TRIMMED_AS_IT_LOADS) -->
            // Asked of every page as it lands, whatever page it is and whether
            // or not it belongs to a recorded sequence: an entry with a history
            // row is viewed, and that is the whole of the rule.
            //
            // Asked whether or not the trim is on, because two things read it:
            // the trim, which only wants it when it is hiding something, and
            // AM (A_AN_INVISIBLE_PAGE_IS_RECORDED_WHERE_IT_LANDS) below, which
            // needs to know whether the page had anything left on it at all.
            // One indexed query per page either way - see history.sq's
            // A_THE_VIEWED_PROBE_READS_ONLY_INDEXES.
            //
            // Separate from the sample the fold takes later, deliberately. This
            // one asks what was viewed BEFORE the page was shown, which is what
            // decides whether to show it; the fold asks again once the user has
            // gone past, which is what counts the cards watched while the page
            // was on screen. Same query, two different questions, and reading
            // one off the other would get one of them wrong.
            val viewedAtLoad = if (coverageRepo != null) {
                runCatching { coverageRepo.viewedAmong(pageAnime.map { it.id }) }
                    .onFailure { logcat(LogPriority.WARN, it) { "viewed probe failed, page=$page" } }
                    .getOrNull()
            } else {
                null
            }
            if (viewedAtLoad != null && viewedAtLoad.isNotEmpty() && skipCovered()) {
                noteViewedAtLoad(viewedAtLoad)
            }
            // <-- AM (A_A_PAGE_IS_TRIMMED_AS_IT_LOADS)

            var nextPage = if (animesPage.hasNextPage) page + 1 else null

            if (coverageRepo != null && coverageKey != null && tracked != false) {
                val urls = pageAnime.map { it.url }
                // AM (A_A_PAGE_LENGTH_IS_MEASURED_AT_ITS_LONGEST) -->
                // The largest page this walk has seen, which is the only
                // reading of it that is safe in both directions.
                //
                // Underestimating is what loses content: the skip works in
                // entries and lands by page number, so believing pages are
                // shorter than they are puts the landing FURTHER into the
                // listing than the entry arithmetic intended - past the end of
                // what was verified clear. Overestimating lands the jump early,
                // inside the covered region, which costs a page load and hides
                // nothing.
                //
                // Re-measuring to whatever the last page held would walk
                // straight into the dangerous direction, because the page that
                // ends a listing is short by definition and a parser that drops
                // entries makes any page short. A maximum cannot be pulled down
                // by either, and the first page - which is a full one unless
                // there is no second - sets it immediately.
                pageLength = maxOf(pageLength ?: 0, pageAnime.size)
                val length = pageLength ?: pageAnime.size
                // <-- AM (A_A_PAGE_LENGTH_IS_MEASURED_AT_ITS_LONGEST)
                // Entries above this page's first one. Derived, because the
                // page length was measured a moment ago and a page number is
                // only ever a count of pages at that length.
                val pageFirstIndex = (page - 1) * length

                // AM (A_A_TAIL_IS_LOOKED_FOR_UNTIL_IT_IS_FOUND) -->
                // The tail a skip is still waiting on. Its position is where
                // the record says the sequence ends, which with drift standing
                // is only an upper bound - so it is looked for here and on
                // every page after, and WHERE it turns up is the real length.
                val awaited = expectedTail?.takeIf { page >= it.fromPage }
                if (awaited != null) {
                    // Entries of the sequence that would sit on this page if
                    // nothing more had gone: negative once the recorded end is
                    // behind the walk, more than a page while it is still ahead.
                    val endOnThisPage = awaited.headIndex + awaited.sequence.entryCount - pageFirstIndex
                    when {
                        endOnThisPage <= 0 -> {
                            // The record's end is behind this page, so the tail
                            // is on an earlier one - asked for next.
                            nextPage = stepBackForTail(awaited, coverageRepo, coverageKey, page)
                        }
                        else -> {
                            // AM (A_A_TAIL_IS_MEASURED_NOT_ASSERTED): where the
                            // tail actually ends, not merely whether it is where
                            // the count said. The difference is what tells
                            // removals apart from insertions, and they deserve
                            // opposite answers.
                            val expected = endOnThisPage.coerceAtMost(urls.size.toLong()).toInt()
                            val tail = matchTail(awaited.sequence.tailAnchors, urls, expected)
                            // The sequence's true length, if the tail is here.
                            val found = tail as? TailMatch.Found
                            val trueLength = found?.let {
                                (pageFirstIndex + it.entries - awaited.headIndex).toInt()
                            }
                            when {
                                trueLength == null &&
                                    awaited.stepsBack == 0 &&
                                    endOnThisPage > urls.size -> {
                                    // Still ahead of us: the recorded end is
                                    // past this page, so there is nothing to
                                    // conclude yet and the expectation stands.
                                    // Not so once the walk is stepping BACK -
                                    // there the recorded end is always ahead,
                                    // and the point is to find the real one
                                    // behind it.
                                    Unit
                                }
                                trueLength == null -> {
                                    // It should have been here and is not, so
                                    // more has gone than the record knows and
                                    // the end is earlier still. The page before
                                    // is asked for next, and the one before
                                    // that, until it turns up.
                                    nextPage = stepBackForTail(awaited, coverageRepo, coverageKey, page)
                                }
                                trueLength > awaited.sequence.entryCount -> {
                                    // The tail is FURTHER than recorded, so
                                    // entries were added inside the sequence and
                                    // the skip crossed content nobody has seen.
                                    // That is the one direction a corrected
                                    // count must not paper over.
                                    expectedTail = null
                                    logcat(LogPriority.DEBUG) {
                                        "coverage: ${awaited.sequence.headUrl} grew inside " +
                                            "(${awaited.sequence.entryCount} to $trueLength) at page=$page, dropped"
                                    }
                                    dropSequence(coverageRepo, coverageKey, awaited.sequence, page)
                                }
                                else -> {
                                    expectedTail = null
                                    // Back to where the listing was, if looking
                                    // for this took the walk backwards.
                                    if (awaited.stepsBack > 0) nextPage = awaited.resumePage
                                    val gone = awaited.sequence.viewedBits.size - trueLength
                                    val corrected = awaited.sequence.copy(
                                        entryCount = trueLength,
                                        // AM (A_DRIFT_IS_A_COUNT_NOT_A_CORRECTION):
                                        // the end is now placed, so the count of
                                        // what went is exact - where from is
                                        // still not, and the bitmap is left as it
                                        // is for a loaded page to settle.
                                        drift = gone.coerceAtLeast(0),
                                        updatedAt = Clock.System.now().toEpochMilliseconds(),
                                    )
                                    if (corrected != awaited.sequence) {
                                        runCatching {
                                            coverageRepo.commit(
                                                SequenceWrite.Save(
                                                    sequence = corrected,
                                                    firstIndex = awaited.headIndex,
                                                ),
                                            )
                                        }
                                            .onSuccess {
                                                recordedSequences = recordedSequences.orEmpty().map {
                                                    if (it.headUrl == corrected.headUrl) corrected else it
                                                }
                                                located = located.map {
                                                    if (it.sequence.headUrl == corrected.headUrl) {
                                                        it.copy(sequence = corrected)
                                                    } else {
                                                        it
                                                    }
                                                }
                                            }
                                            .onFailure {
                                                logcat(LogPriority.WARN, it) {
                                                    "coverage tail correction failed, page=$page"
                                                }
                                            }
                                        logcat(LogPriority.DEBUG) {
                                            "coverage: tail of ${corrected.headUrl} found at page=$page, " +
                                                "entries ${corrected.entryCount}, drift ${corrected.drift}"
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                // <-- AM (A_A_TAIL_IS_LOOKED_FOR_UNTIL_IT_IS_FOUND)

                // AM (A_A_SEQUENCE_IS_CONTENT_NOT_PAGES) -->
                // Where the recorded sequences actually are. Searched on the
                // pages the walk is fetching anyway - every page above a
                // sequence is uncovered and has to be fetched regardless - so
                // finding one costs nothing but the carry.
                //
                // This is what replaces checking a page against the offset a
                // record was written at. That check asked the wrong question: a
                // listing that has gained entries at the top has moved
                // everything in it, and reading the first new entry as a
                // mismatch threw away a sequence whose content was untouched
                // and counted it against the listing's health, which is how a
                // listing that does nothing but gain new entries suppressed
                // itself after three walks.
                if (tracked != false) {
                    // AM (A_A_PAGE_IS_LOCATED_BEFORE_IT_IS_SKIPPED_FROM): the
                    // furthest-reaching reading this page produced. The skip is
                    // computed from it once, after every record has had its
                    // turn, rather than by whichever record matched first.
                    var candidate: LocatedSequence? = null
                    var candidateMissing = 0
                    for (sequence in recordedSequences.orEmpty()) {
                        if (sequence.headUrl in settledHeads) continue
                        // A merge earlier on THIS page may have absorbed this
                        // record and deleted its row, and the list being
                        // iterated is the snapshot from before that. Locating it
                        // now would put a sequence back that no longer exists
                        // and skip on its stale entry count.
                        if (recordedSequences.orEmpty().none { it.headUrl == sequence.headUrl }) continue
                        val match = matchHead(sequence.headAnchors, anchorCarry, urls)
                        if (match is HeadMatch.Changed) {
                            // The head is here and what follows it is not what
                            // was recorded, so nothing will ever match this
                            // record again - which is the only way a stale row
                            // gets noticed at all, now that there are no page
                            // numbers to find it out of date.
                            dropSequence(coverageRepo, coverageKey, sequence, page)
                            continue
                        }
                        val found = match as? HeadMatch.Found ?: continue
                        val at = found.offset
                        settledHeads += sequence.headUrl
                        val newlyLocated = LocatedSequence(
                            sequence = sequence,
                            firstIndex = pageFirstIndex + at,
                        )
                        located = located + newlyLocated
                        // AM (A_TWO_SEQUENCES_THAT_MEET_ARE_ONE): two walks can
                        // leave two records of one region - the second reaching
                        // back into the first - and no page is ever folded
                        // between them, because there is no gap there to fold.
                        // Both are located in entries now, so the overlap is
                        // visible and the two rows become one.
                        mergeLocated(coverageRepo, newlyLocated)
                        // AM (A_AN_UNSTABLE_LISTING_STOPS_BEING_TRACKED): a
                        // sequence that was found is evidence the listing is
                        // stable. Entries added above it are not a failure -
                        // that is what a latest listing does - and nothing here
                        // counts one.
                        runCatching { coverageRepo.noteStable(source.id, coverageKey) }
                            .onFailure { logcat(LogPriority.WARN, it) { "listing health reset failed" } }

                        // AM (A_SKIP_SERVES_THE_TRIM_ONLY) and
                        // AM (A_THE_SKIP_THRESHOLD_IS_THE_USERS): with the trim
                        // off the viewed entries are wanted, so there is nothing
                        // to skip and a skip would be a hole in a listing the
                        // user asked to see whole.
                        // The sequence as it stands AFTER any merge, which is
                        // the one that says how far the covered region actually
                        // reaches. Skipping on the record that was just absorbed
                        // stops at the end of the smaller of the two - the whole
                        // point of joining them is that the region is longer
                        // than either knew.
                        val effective = located.firstOrNull {
                            newlyLocated.firstIndex in it.firstIndex..it.lastIndex
                        } ?: newlyLocated
                        // AM (A_A_HEALED_HEAD_IS_WRITTEN_ONCE): anchors that
                        // did not survive at the head are entries removed from
                        // inside the sequence, seen without having to travel
                        // for them. A merge that moved this head owns the
                        // anchors now, so there the loss is only charged
                        // against this walk's skip.
                        val reading = if (found.missing == 0) {
                            effective
                        } else if (effective.sequence.headUrl != sequence.headUrl) {
                            effective.copy(
                                sequence = effective.sequence.copy(
                                    drift = effective.sequence.drift + found.missing,
                                ),
                            )
                        } else {
                            healHead(
                                repo = coverageRepo,
                                current = effective,
                                missing = found.missing,
                                window = anchorCarry + urls,
                                start = at + anchorCarry.size,
                                page = page,
                            )
                        }
                        // AM (A_A_PAGE_IS_LOCATED_BEFORE_IT_IS_SKIPPED_FROM):
                        // held, not acted on. Skipping here ended the loop on
                        // the first record that matched, and two records of one
                        // region have head anchors that match the SAME page - so
                        // the second was never tested, never located, and never
                        // merged. The jump then crossed the pages its anchors
                        // sit on, so no later page could match it either, and
                        // the next walk repeated the whole thing from the top.
                        // One region, two rows, permanently: the merge was
                        // reached (it is called above) but ran against a
                        // `located` that did not hold the other record yet.
                        val best = candidate
                        if (best == null || reading.lastIndex > best.lastIndex) {
                            candidate = reading
                            candidateMissing = found.missing
                        }
                    }
                    val chosen = candidate
                    if (chosen != null) {
                        // The region as it stands after every merge this page
                        // made, which is what says how far it actually reaches.
                        // The comment on `effective` above wanted this and could
                        // not have it: the records that would be merged into it
                        // had not been looked at.
                        val reading = located.firstOrNull {
                            chosen.firstIndex in it.firstIndex..it.lastIndex
                        } ?: chosen
                        // A record that disagreed with itself on this page has
                        // cleared maySkip by now, which it could not do when the
                        // jump was already taken before it was examined.
                        val skip = skipFor(reading, page, pageFirstIndex, length)
                        if (skip != null) {
                            val headOffset = (reading.firstIndex - pageFirstIndex).toInt()
                            // Handed straight to Paging as the next key, so the
                            // pages in between are never asked for - no empty
                            // page standing in for each of them, and no request.
                            nextPage = skip.nextPage
                            expectedTail = ExpectedTail(
                                fromPage = skip.nextPage,
                                sequence = reading.sequence,
                                headIndex = reading.firstIndex,
                                resumePage = skip.nextPage + 1,
                            )
                            // A landing page that does not follow this one
                            // leaves a carry that would make a sequence look
                            // like it straddled a boundary nothing was read
                            // across.
                            if (skip.nextPage > page + 1) anchorCarry = emptyList()
                            logcat(LogPriority.DEBUG) {
                                "coverage: sequence of ${reading.sequence.entryCount} entries " +
                                    "found at page=$page offset=$headOffset " +
                                    "(bits ${reading.sequence.viewedBits.size}, " +
                                    "drift ${reading.sequence.drift}" +
                                    (if (candidateMissing > 0) ", $candidateMissing gone at head" else "") +
                                    "), " +
                                    "skipping to ${skip.nextPage} (tail ${skip.tailEntriesOnLanding})"
                            }
                        }
                    }
                }
                // <-- AM (A_A_SEQUENCE_IS_CONTENT_NOT_PAGES)

                if (nextPage == null || nextPage == page + 1) {
                    // Carried for the next page, so anchors that straddle the
                    // boundary are still found whole.
                    anchorCarry = urls.takeLast(SourceCoverageSequence.ANCHOR_SPAN)
                }

                // AM (A_AN_UNSTABLE_LISTING_STOPS_BEING_TRACKED): re-checked
                // because the tail check above may have just turned tracking
                // off. Holding the very page that exposed it would fold it into
                // a sequence nothing can read while the listing is suppressed.
                if (tracked != false) {
                    pageAnime.forEach { pageOfEntry[it.id] = page }
                    // AM (A_AN_INVISIBLE_PAGE_IS_RECORDED_WHERE_IT_LANDS) -->
                    // A page with nothing left on it after the trim is folded
                    // in HERE, at load, rather than held for the user to scroll
                    // past - because there is nothing on it to scroll past.
                    //
                    // This is the loop that was broken, and it is what every
                    // walk being rate-limited came down to. Pass evidence is
                    // the right rule for a page the user was shown: it stops a
                    // region being claimed as covered when they never reached
                    // the unviewed entries on it. But a page whose entries are
                    // ALL already viewed shows nothing, so nothing can be
                    // scrolled past, so it was never recorded - while the trim
                    // leaving the list empty makes Paging append the next page
                    // immediately, which is also invisible, which appends
                    // again. Every walk fetched the whole viewed region at a
                    // request per page, recorded none of it, and the next walk
                    // did it over.
                    //
                    // Recording it claims nothing the user has not had a chance
                    // to see: every entry in it is already in their history.
                    // That is exactly the promise pass evidence protects, so
                    // this page does not need it, and the first walk through a
                    // region is the only one that pays for it.
                    val wholePageViewed = viewedAtLoad != null &&
                        pageAnime.isNotEmpty() &&
                        viewedAtLoad.size >= pageAnime.size
                    if (wholePageViewed) {
                        // AM (A_A_SEQUENCES_BITS_KEEP_UP_WITH_WHAT_IS_WATCHED):
                        // a page inside a sequence has its bits rewritten where
                        // it sits rather than folded, which is what a fold of an
                        // interior page would have come to anyway - nothing.
                        val inSequence = rewriteBits(
                            repo = coverageRepo,
                            key = coverageKey,
                            page = page,
                            pageFirstIndex = pageFirstIndex,
                            viewed = List(pageAnime.size) { true },
                        )
                        if (!inSequence) {
                            foldOnePage(
                                repo = coverageRepo,
                                key = coverageKey,
                                page = page,
                                observation = PageObservation(
                                    firstIndex = pageFirstIndex,
                                    entryCount = pageAnime.size,
                                    // Every one of them, which is what made the
                                    // page invisible in the first place.
                                    viewed = List(pageAnime.size) { true },
                                    pageLength = length,
                                    urls = urls,
                                ),
                            )
                        }
                    } else {
                        // AM (A_A_RUN_NEEDS_THE_USER_TO_HAVE_GONE_PAST_IT): held,
                        // not written. It becomes part of a sequence when the
                        // user is seen past it, and never otherwise - the page
                        // they stop on is the one page a walk must not claim to
                        // have covered.
                        pendingPages[page] = PendingPage(
                            ids = pageAnime.map { it.id },
                            urls = urls,
                            pageLength = length,
                        )
                    }
                    // <-- AM (A_AN_INVISIBLE_PAGE_IS_RECORDED_WHERE_IT_LANDS)

                    // AM (A_A_SKIP_IS_RECONSIDERED_WHEN_THE_REGION_GROWS): the
                    // fold above may have joined this page onto a sequence that
                    // reaches well past it - an invisible page extending one
                    // record into another - and the region that is now covered
                    // was not covered when the head search ran. Without this the
                    // rest of it is fetched a page at a time, which is most of
                    // what a re-learning walk spends.
                    if (nextPage == page + 1) {
                        val covering = located.firstOrNull {
                            pageFirstIndex + length - 1 in it.firstIndex..it.lastIndex
                        }
                        val grown = covering?.let { skipFor(it, page, pageFirstIndex, length) }
                        if (covering != null && grown != null) {
                            nextPage = grown.nextPage
                            expectedTail = ExpectedTail(
                                fromPage = grown.nextPage,
                                sequence = covering.sequence,
                                headIndex = covering.firstIndex,
                                resumePage = grown.nextPage + 1,
                            )
                            if (grown.nextPage > page + 1) anchorCarry = emptyList()
                            logcat(LogPriority.DEBUG) {
                                "coverage: region grew to ${covering.sequence.entryCount} entries at " +
                                    "page=$page, skipping to ${grown.nextPage} " +
                                    "(tail ${grown.tailEntriesOnLanding})"
                            }
                        }
                    }
                }
            }

            val anime = pageAnime.filter { seenAnime.add(it.url) }
            // AM (BROWSE_PAGE_COUNTER)
            if (anime.isNotEmpty()) notePageLoaded(page, anime.map { it.id })

            LoadResult.Page(
                data = anime,
                prevKey = null,
                nextKey = nextPage,
            )
            // AY -->
        } catch (e: IOException) {
            // Network-level failure (timeout, HTTP error, etc) - the same page may well
            // succeed on retry, so surface it normally via the retry snackbar.
            logcat(LogPriority.ERROR, e) { "SourcePagingSource.load() network failure, page=$page" }
            LoadResult.Error(e)
        } catch (e: NoResultsException) {
            LoadResult.Error(e)
        } catch (e: Exception) {
            // AM (JS_FAULT_MANUAL_RECOVERY) -->
            // A latched source fault (JS projects) is not a parser crash, and
            // treating it as one was doubly wrong: the page-skip below would
            // silently walk past the whole listing, and every retry the UI
            // offered just re-hit the latch - which is why a faulted source
            // looked like it could never be refreshed. Surface it like a
            // network failure, and reset the source's runtime so the retry
            // the user then triggers IS the manual refresh: a fresh attempt,
            // not an instant re-fault. On a genuinely wedged script each
            // retry costs one more hard-timeout wait and one orphaned thread
            // (see JsProjectSource.clearFault) - the documented price of a
            // recovery the user explicitly asked for.
            val faultedSource = (source as? FaultRecoverableSource)?.takeIf { it.isFaulted }
            if (faultedSource != null) {
                logcat(LogPriority.ERROR, e) {
                    "SourcePagingSource.load() source fault, page=$page - runtime reset for retry"
                }
                runCatching { faultedSource.clearFault() }
                LoadResult.Error(e)
            } else {
            // <-- AM (JS_FAULT_MANUAL_RECOVERY)
            // Parser crash; skip page
            logcat(LogPriority.ERROR, e) {
                "SourcePagingSource: source parser crashed on page=$page, skipping page"
            }
            consecutiveSkippedPages++
            // AM (A_A_RUN_IS_FOUND_RATHER_THAN_LOOKED_UP): nothing was read for
            // this page, so the carry no longer abuts the next one.
            anchorCarry = emptyList()
            if (consecutiveSkippedPages > MAX_CONSECUTIVE_SKIPPED_PAGES) {
                consecutiveSkippedPages = 0
                LoadResult.Error(e)
            } else {
                LoadResult.Page(
                    data = emptyList(),
                    prevKey = null,
                    nextKey = page + 1,
                )
            }
            }
        }
        // <-- AY
    }

    // AM (A_A_RUN_NEEDS_THE_USER_TO_HAVE_GONE_PAST_IT) -->
    /**
     * Folds into their sequences every held page the user has now gone past.
     *
     * The rule is the whole of the promise a sequence makes, and it is about
     * position rather than about watching: the page the user is ON is where they
     * stopped, so the pages BEFORE it are the ones they went past. A page that
     * holds ten entries of an old sequence and five the user actually reached is
     * therefore not folded in at all - it is the page they stopped on - which is
     * the case that would otherwise hide entries nobody was ever shown.
     *
     * Viewed counts are sampled here, against the entries as they stand now.
     */
    private suspend fun foldPassedPages(repo: SourceCoverageRepository, key: String) {
        val anchorPage = currentEntry()?.let { pageOfEntry[it] } ?: return
        // Monotonic: scrolling back up is not un-passing a region, and a
        // sequence never shrinks on the strength of where the user is now.
        val passed = anchorPage - 1
        if (passed > passedThrough) passedThrough = passed
        if (passedThrough < 1) return

        // Every held page behind the mark, not only the ones it just moved
        // past: a page whose write failed is still held, and this is where it
        // gets its next attempt.
        val ready = pendingPages.keys.filter { it <= passedThrough }.sorted()
        for (page in ready) {
            val held = pendingPages[page] ?: continue
            val firstIndex = (page - 1) * held.pageLength
            // Held onto when the probe fails, so the next load tries this page
            // again rather than losing it from the sequence for good.
            val viewed = runCatching { repo.viewedAmong(held.ids) }
                .onFailure { logcat(LogPriority.WARN, it) { "coverage viewed probe failed, page=$page" } }
                .getOrNull()
                ?: continue
            // AM (A_A_SEQUENCES_BITS_KEEP_UP_WITH_WHAT_IS_WATCHED): a page
            // already inside a sequence is not folded again - it is rewritten
            // with what the user has watched on it since, which is exactly what
            // this moment knows and the load did not.
            if (rewriteBits(
                    repo = repo,
                    key = key,
                    page = page,
                    pageFirstIndex = firstIndex,
                    viewed = held.ids.map { it in viewed },
                )
            ) {
                pendingPages.remove(page)
                continue
            }
            val folded = foldOnePage(
                repo = repo,
                key = key,
                page = page,
                observation = PageObservation(
                    firstIndex = firstIndex,
                    entryCount = held.ids.size,
                    // AM (A_WHICH_ENTRIES_WERE_VIEWED_IS_A_BITMAP): in page
                    // order, so each bit belongs to the entry that earned it.
                    viewed = held.ids.map { it in viewed },
                    pageLength = held.pageLength,
                    urls = held.urls,
                ),
            )
            // The page stays held when the write failed, so it is folded again
            // next load instead of leaving a sequence the table never got.
            if (folded) pendingPages.remove(page)
        }
    }

    /**
     * Folds one page into the sequences around it, and joins what it meets.
     *
     * Returns whether the record now holds it: false only when a write failed,
     * which is never allowed to fail a load - this is an observation, and a
     * listing is worth more than a row in a table.
     */
    private suspend fun foldOnePage(
        repo: SourceCoverageRepository,
        key: String,
        page: Long,
        observation: PageObservation,
    ): Boolean {
        val write = located.foldPage(
            sourceId = source.id,
            listingKey = key,
            observation = observation,
            now = Clock.System.now().toEpochMilliseconds(),
        )
        if (write !is SequenceWrite.Save) return true
        var stored = false
        runCatching { repo.commit(write) }
            .onSuccess {
                stored = true
                located = located.applied(write)
                recordedSequences = recordedSequences.orEmpty()
                    .filterNot { it.headUrl == write.sequence.headUrl || it.headUrl in write.dropHeads }
                    .plus(write.sequence)
                // A sequence this walk just wrote is located by construction -
                // its entries are entries this walk read - so it is never
                // searched for again.
                settledHeads += write.sequence.headUrl
                // AM (A_TWO_SEQUENCES_THAT_MEET_ARE_ONE): the page may have
                // joined its two neighbours, and the result can still meet a
                // third that was located rather than folded.
                mergeLocated(
                    repo,
                    LocatedSequence(sequence = write.sequence, firstIndex = write.firstIndex),
                )
            }
            .onFailure { logcat(LogPriority.WARN, it) { "coverage fold failed, page=$page" } }
        return stored
    }
    // <-- AM (A_A_RUN_NEEDS_THE_USER_TO_HAVE_GONE_PAST_IT)

    // AM (A_A_TAIL_IS_LOOKED_FOR_UNTIL_IT_IS_FOUND) -->
    /**
     * Asks for the page before [page], to look for a tail that is earlier than
     * the record says, or gives up on the sequence.
     *
     * The walk only ever goes forward through a listing, but the page it asks
     * for next is ours to choose - so it steps back a source page while still
     * moving forward through the stream. The entries on that page are shown as
     * any page's are; it sits inside a covered region, so nearly all of them
     * are hidden and what is left is a handful of entries slightly out of
     * listing order, against a record that would otherwise be thrown away.
     *
     * Bounded by [MAX_TAIL_PROBE_PAGES] and by the sequence's own head, since
     * it cannot end above where it begins. Past that the record is dropped: the
     * pages a longer search would cost are worth more than the region it would
     * save.
     */
    private suspend fun stepBackForTail(
        awaited: ExpectedTail,
        repo: SourceCoverageRepository,
        key: String,
        page: Long,
    ): Long? {
        val headPage = awaited.headIndex / (pageLength ?: 1) + 1
        val back = page - 1
        if (awaited.stepsBack >= MAX_TAIL_PROBE_PAGES || back < headPage || back < 1) {
            expectedTail = null
            logcat(LogPriority.DEBUG) {
                "coverage: tail of ${awaited.sequence.headUrl} not found within " +
                    "${awaited.stepsBack} pages back of $page, dropped"
            }
            dropSequence(repo, key, awaited.sequence, page)
            return if (awaited.stepsBack > 0) awaited.resumePage else page + 1
        }
        expectedTail = awaited.copy(
            fromPage = back,
            stepsBack = awaited.stepsBack + 1,
            // Where the listing was before the search started.
            resumePage = if (awaited.stepsBack == 0) page + 1 else awaited.resumePage,
        )
        // The page asked for next does not follow this one, so a carry would
        // make a sequence look like it straddled a boundary nothing was read
        // across.
        anchorCarry = emptyList()
        logcat(LogPriority.DEBUG) {
            "coverage: tail of ${awaited.sequence.headUrl} not at page=$page, stepping back"
        }
        return back
    }
    // <-- AM (A_A_TAIL_IS_LOOKED_FOR_UNTIL_IT_IS_FOUND)

    // AM (A_A_SEQUENCES_BITS_KEEP_UP_WITH_WHAT_IS_WATCHED) -->
    /**
     * Rewrites a sequence's bits for one page of it, where that page now sits.
     *
     * Returns false only when there is no sequence here to rewrite, so the
     * caller knows to fold the page as a region of its own instead.
     *
     * TWO THINGS NEED THIS, and neither was served before. A page inside a
     * sequence was recorded once and never again, so the entries watched on it
     * afterwards stayed recorded as unviewed - at a threshold of 0.95 the walk
     * loads the page for its one unviewed entry, the user watches it, and the
     * next walk loads the page again for an entry that has been seen. The bits
     * have to keep up with what is watched, and a page the walk has in hand is
     * the only place that can happen.
     *
     * AM (A_DRIFT_IS_RESOLVED_BY_COMPARING_WHAT_IS_THERE): it is also what
     * resolves drift, and the only thing that can - the page says which of its
     * entries are viewed AND where they sit now. But only where the match is
     * unique: an ambiguous page writes nothing at all, because a wrong offset
     * would set 1s over entries nobody has seen.
     */
    private suspend fun rewriteBits(
        repo: SourceCoverageRepository,
        key: String,
        page: Long,
        pageFirstIndex: Long,
        viewed: List<Boolean>,
    ): Boolean {
        if (viewed.isEmpty()) return false
        val holder = located.firstOrNull { pageFirstIndex in it.firstIndex..it.lastIndex } ?: return false
        val sequence = holder.sequence
        // Where this page sits in the listing as it stands NOW, counted from
        // the sequence's head.
        val from = (pageFirstIndex - holder.firstIndex).toInt()

        // AM (A_DRIFT_IS_RESOLVED_BY_COMPARING_WHAT_IS_THERE) -->
        // With entries missing from somewhere above, the bitmap is indexed as
        // the listing stood when it was recorded, and this page's bits are that
        // many places further along than its current position. Writing at the
        // current position would land on its neighbours' bits and resolve
        // nothing, which is what an earlier build did.
        //
        // So the page is matched against the bitmap - and AM
        // (A_ONLY_A_UNIQUE_FIT_IS_EVIDENCE): only when exactly one offset
        // survives is anything written at all.
        //
        // A page that is entirely viewed now fits every offset, because a
        // recorded 0 may since have been watched. Below a threshold of 1.0 even
        // an unviewed entry is ambiguous on its own: the skip leaves unviewed
        // entries inside the pages it crosses, so one turning up where the
        // bitmap has one is as easily the entry that was never shown as the
        // sign of a removal. Committing on the closest fit would be the
        // assumption that hides what nobody saw, so an ambiguous page writes
        // nothing and the walk carries on - the next page, or the one after,
        // narrows it, and until then the count is discounted from every span.
        val shifts = if (sequence.drift > 0) {
            sequence.viewedBits.shiftsFor(from, sequence.drift, viewed)
        } else {
            listOf(0)
        }
        if (shifts.isEmpty()) {
            // The bitmap claims entries were viewed that are not viewed now, at
            // every offset it could sit at. Viewed does not go backwards, so
            // this record is not describing this content at all.
            logcat(LogPriority.DEBUG) {
                "coverage: ${sequence.headUrl} fits nowhere at page=$page, dropped"
            }
            dropSequence(repo, key, sequence, page)
            return true
        }
        if (shifts.size > 1) {
            logcat(LogPriority.DEBUG) {
                "coverage: ${sequence.headUrl} fits ${shifts.size} offsets at page=$page, " +
                    "${sequence.drift} drift unresolved"
            }
            return true
        }
        val shift = shifts.single()
        // Closing the gap the match proved puts this page - and everything below
        // it - back at its current index, so the bits go in at [from].
        val closed = if (shift > 0) {
            sequence.viewedBits.droppingFirstViewed(shift)
        } else {
            sequence.viewedBits
        }
        // <-- AM (A_DRIFT_IS_RESOLVED_BY_COMPARING_WHAT_IS_THERE)

        val updated = sequence.copy(
            viewedBits = closed.withPageAt(from, viewed),
            drift = sequence.drift - shift,
            updatedAt = Clock.System.now().toEpochMilliseconds(),
        )
        if (updated.viewedBits == sequence.viewedBits && updated.drift == sequence.drift) return true
        val write = SequenceWrite.Save(sequence = updated, firstIndex = holder.firstIndex)
        runCatching { repo.commit(write) }
            .onSuccess {
                located = located.applied(write)
                recordedSequences = recordedSequences.orEmpty()
                    .map { if (it.headUrl == updated.headUrl) updated else it }
                if (shift > 0) {
                    logcat(LogPriority.DEBUG) {
                        "coverage: ${updated.headUrl} drift $shift resolved above page=$page, " +
                            "${updated.drift} left"
                    }
                }
            }
            .onFailure { logcat(LogPriority.WARN, it) { "coverage bit rewrite failed, page=$page" } }
        return true
    }
    // <-- AM (A_A_SEQUENCES_BITS_KEEP_UP_WITH_WHAT_IS_WATCHED)

    // AM (A_A_SKIP_IS_RECONSIDERED_WHEN_THE_REGION_GROWS) -->
    /**
     * The skip [covering] allows from [page], or null if it allows none.
     *
     * Asked at two moments, which is the point of it being here rather than
     * inline. A sequence found by its head anchors can be skipped at once. But a
     * sequence can also GROW mid-page - an invisible page folds onto its end and
     * the result merges with one located further down - and the region that is
     * now covered reaches past the page in hand without any head having been
     * matched on it. Asking only at the first moment left those pages to be
     * fetched one at a time, which is most of a re-learning walk.
     */
    private fun skipFor(
        covering: LocatedSequence,
        page: Long,
        pageFirstIndex: Long,
        length: Int,
    ): SequenceSkip? {
        // AM (A_SKIP_SERVES_THE_TRIM_ONLY) and
        // AM (A_THE_SKIP_THRESHOLD_IS_THE_USERS): with the trim off the viewed
        // entries are wanted, so there is nothing to skip and a skip would be a
        // hole in a listing the user asked to see whole.
        if (!maySkip || !skipCovered()) return null
        // AM (A_A_TAIL_IS_LOOKED_FOR_UNTIL_IT_IS_FOUND): a tail still being
        // looked for is looked for on the pages that follow, so jumping again
        // would carry the walk past the one thing that would confirm the last
        // jump.
        if (expectedTail != null) return null
        // Where the sequence's head sits relative to this page, which is far
        // negative when it began well above. The count runs from the head, so
        // the arithmetic holds either way.
        val headOffset = (covering.firstIndex - pageFirstIndex).toInt()
        // AM (A_A_PAGE_IS_JUDGED_ON_ITS_OWN_ENTRIES): the threshold goes in
        // here rather than gating the whole sequence, because it is a question
        // about each page the skip would cross.
        return covering.sequence.skipFrom(page, headOffset, length, coveredFraction())
    }
    // <-- AM (A_A_SKIP_IS_RECONSIDERED_WHEN_THE_REGION_GROWS)

    // AM (A_TWO_SEQUENCES_THAT_MEET_ARE_ONE) -->
    /**
     * Joins [newly] to any located sequence it meets, so one region is one row.
     *
     * Repeated until nothing more meets, because a sequence landing between two
     * others joins all three - the same case a folded page handles, arriving by
     * a different route.
     */
    // AM (A_A_HEALED_HEAD_IS_WRITTEN_ONCE) -->
    /**
     * The sequence with the entries that have gone from inside its head block
     * accounted for, written down so the next walk does not find them again.
     *
     * The bitmap is indexed from the head, so entries removed inside the head
     * block put every bit after them out of place. Charging the loss to this
     * walk alone would leave that standing: the stored anchors still describe
     * the listing as it was, every later walk measures the same loss from them,
     * and the bits stay misaligned on disk where nothing can settle them.
     *
     * So the loss is moved into the drift count, where an unplaced removal
     * belongs and where a loaded page can resolve it, AND the anchors are
     * rewritten to what the listing holds now - in one write, because either
     * without the other is wrong. New anchors without the drift loses the
     * evidence; the drift without new anchors has the next walk add the same
     * removals over again.
     *
     * [SourceCoverageSequence.entryCount] comes down by the same amount, which
     * is the invariant the bitmap's length rests on: the bits are the entries
     * the sequence had when it was recorded, and a current count plus what went
     * is what that comes to. The skip then discounts the drift a second time
     * through its earliest-end guard, so a healed head is slightly MORE
     * cautious than it has to be - a few entries of a page, in the direction
     * that loads rather than hides.
     *
     * Written only when the whole block is in hand. A partial block would be
     * stored as the anchors in full, and a shorter anchor list is a lower bar
     * for every match after it.
     */
    private suspend fun healHead(
        repo: SourceCoverageRepository,
        current: LocatedSequence,
        missing: Int,
        window: List<String>,
        start: Int,
        page: Long,
    ): LocatedSequence {
        val sequence = current.sequence
        val charged = current.copy(sequence = sequence.copy(drift = sequence.drift + missing))
        val fresh = if (start < 0) {
            emptyList()
        } else {
            window.drop(start).take(SourceCoverageSequence.ANCHOR_SPAN)
        }
        // Not all of it on the page, or a sequence so short that correcting it
        // would take the count below what the bitmap describes: charged to this
        // walk and left for a walk that can see the whole head.
        if (fresh.size < minOf(SourceCoverageSequence.ANCHOR_SPAN, sequence.headAnchors.size) ||
            sequence.entryCount <= missing
        ) {
            return charged
        }
        val healed = sequence.copy(
            headUrl = fresh.first(),
            headAnchors = fresh,
            entryCount = sequence.entryCount - missing,
            drift = sequence.drift + missing,
            updatedAt = Clock.System.now().toEpochMilliseconds(),
        )
        val write = SequenceWrite.Save(
            sequence = healed,
            firstIndex = current.firstIndex,
            // The old row is keyed on a head that is not the head any more.
            dropHeads = if (healed.headUrl != sequence.headUrl) {
                listOf(sequence.headUrl)
            } else {
                emptyList()
            },
        )
        val saved = runCatching { repo.commit(write) }
            .onFailure { logcat(LogPriority.WARN, it) { "coverage head heal failed, page=$page" } }
            .isSuccess
        if (!saved) return charged
        settledHeads += healed.headUrl
        recordedSequences = recordedSequences.orEmpty()
            .map { if (it.headUrl == sequence.headUrl) healed else it }
        located = located.map {
            if (it.sequence.headUrl == sequence.headUrl) it.copy(sequence = healed) else it
        }
        logcat(LogPriority.DEBUG) {
            "coverage: head of ${sequence.headUrl} lost $missing entries, now " +
                "${healed.headUrl} (${healed.entryCount} entries, drift ${healed.drift})"
        }
        // Where it begins has not moved: the offset the search reported is the
        // position of the first anchor that survived, which is this head.
        return current.copy(sequence = healed)
    }
    // <-- AM (A_A_HEALED_HEAD_IS_WRITTEN_ONCE)

    private suspend fun mergeLocated(repo: SourceCoverageRepository, newly: LocatedSequence) {
        var head = newly
        while (true) {
            val neighbour = located.firstOrNull {
                it.sequence.headUrl != head.sequence.headUrl && head.mergedWith(it, 0L) != null
            } ?: return
            val write = head.mergedWith(neighbour, Clock.System.now().toEpochMilliseconds()) ?: return
            val stored = runCatching { repo.commit(write) }
                .onFailure { logcat(LogPriority.WARN, it) { "coverage merge failed" } }
                .isSuccess
            if (!stored) return
            located = located.applied(write)
            recordedSequences = recordedSequences.orEmpty()
                .filterNot { it.headUrl == write.sequence.headUrl || it.headUrl in write.dropHeads }
                .plus(write.sequence)
            settledHeads += write.sequence.headUrl
            logcat(LogPriority.DEBUG) {
                "coverage: merged ${write.dropHeads} into ${write.sequence.headUrl}, " +
                    "now ${write.sequence.entryCount} entries"
            }
            head = LocatedSequence(sequence = write.sequence, firstIndex = write.firstIndex)
        }
    }
    // <-- AM (A_TWO_SEQUENCES_THAT_MEET_ARE_ONE)

    // AM (A_A_SEQUENCE_CHANGED_INSIDE_IS_THE_ONE_WORTH_DROPPING) -->
    /**
     * Drops one sequence, because its tail was not where its entry count said.
     *
     * Only this sequence: each is identified by its own content, so a sequence
     * whose interior changed says nothing about the others, and dropping a
     * listing's whole coverage over one bad record was throwing away good
     * observations to punish a single one.
     *
     * Skipping stops for the rest of the walk even so. A sequence that
     * disagreed with itself is evidence about this listing as a whole, and the
     * walk has already crossed a region on the strength of it - the cautious
     * reading is that the rest of what was recorded here is no better.
     */
    private suspend fun dropSequence(
        repo: SourceCoverageRepository,
        key: String,
        sequence: SourceCoverageSequence,
        page: Long,
    ) {
        maySkip = false
        expectedTail = null
        anchorCarry = emptyList()
        located = located.filterNot { it.sequence.headUrl == sequence.headUrl }
        recordedSequences = recordedSequences.orEmpty().filterNot { it.headUrl == sequence.headUrl }
        settledHeads += sequence.headUrl
        runCatching { repo.deleteSequence(source.id, key, sequence.headUrl) }
            .onFailure { logcat(LogPriority.WARN, it) { "coverage drop failed, page=$page" } }
        // AM (A_AN_UNSTABLE_LISTING_STOPS_BEING_TRACKED): counted against the
        // listing, so one that reorders itself every walk stops being recorded
        // at all.
        runCatching { repo.noteShift(source.id, key) }
            .onFailure { logcat(LogPriority.WARN, it) { "listing health note failed" } }
        logcat(LogPriority.DEBUG) {
            "coverage: sequence ${sequence.headUrl} failed its tail at page=$page, dropped"
        }
    }
    // <-- AM (A_A_SEQUENCE_CHANGED_INSIDE_IS_THE_ONE_WORTH_DROPPING)
    override fun getRefreshKey(state: PagingState<Long, Anime>): Long? {
        return state.anchorPosition?.let { anchorPosition ->
            val anchorPage = state.closestPageToPosition(anchorPosition)
            anchorPage?.prevKey ?: anchorPage?.nextKey
        }
    }

    // AY -->
    private companion object {
        const val MAX_CONSECUTIVE_SKIPPED_PAGES = 3

        // AM (A_A_TAIL_IS_LOOKED_FOR_UNTIL_IT_IS_FOUND)
        /**
         * Pages a walk will step back through looking for a tail that is
         * earlier than its record says.
         *
         * Four is around a hundred entries of a sequence having been removed
         * since it was recorded, which is already far more than the ordinary
         * case. The bound is what stops a record that is simply wrong from
         * costing a page of requests for every page it is wrong by - see
         * SourceRequestBudget for the cost that matters.
         */
        const val MAX_TAIL_PROBE_PAGES = 4
    }
    // <-- AY
}

class NoResultsException : Exception()
