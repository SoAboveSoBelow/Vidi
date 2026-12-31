package eu.kanade.tachiyomi.ui.browse.source.browse

import android.content.res.Configuration
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import aniyomi.domain.merge.interactor.GetLibraryMergeChildIds
import aniyomi.source.js.JsProjectSource
import aniyomi.domain.queue.interactor.AddToQueue
import aniyomi.domain.queue.interactor.AddToQueue.QueueSource
import aniyomi.domain.source.model.BrowseDisplayMode
import aniyomi.ui.browse.BrowseDisplayModeDefaults
import aniyomi.ui.browse.scroller.ScrollerSession
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.cachedIn
import androidx.paging.filter
import androidx.paging.map
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import eu.kanade.core.preference.asState
import eu.kanade.domain.anime.interactor.MergeAnimeEntries
import eu.kanade.domain.anime.interactor.UpdateAnime
import eu.kanade.domain.category.interactor.GetCategorySelection
import eu.kanade.domain.source.interactor.GetIncognitoState
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.track.interactor.AddTracks
import eu.kanade.tachiyomi.ui.player.PlayerMediaHolder
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
// AM (A_SEARCH_IS_A_PAGE)
import kotlinx.coroutines.flow.flow
// AM (BROWSE_PAGE_COUNTER)
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
// AM (BROWSE_PAGE_COUNTER)
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tachiyomi.core.common.preference.CheckboxState
import tachiyomi.core.common.preference.mapAsCheckboxState
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.domain.anime.interactor.GetAnime
import tachiyomi.domain.anime.interactor.GetDuplicateLibraryAnime
import tachiyomi.domain.anime.model.Anime
import tachiyomi.domain.anime.model.AnimeWithEpisodeCount
import tachiyomi.domain.anime.model.toAnimeUpdate
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.GetDefaultCategories
import tachiyomi.domain.category.interactor.GetVisibleCategories
import tachiyomi.domain.category.interactor.SetAnimeCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.episode.interactor.SetAnimeDefaultEpisodeFlags
import tachiyomi.domain.history.interactor.GetViewedAnimeIds
import tachiyomi.domain.history.model.ViewedAnimeIds
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.source.interactor.DeleteSavedSearch
import tachiyomi.domain.source.interactor.GetRemoteAnime
import tachiyomi.domain.source.interactor.GetSavedSearches
import tachiyomi.domain.source.interactor.InsertSavedSearch
import tachiyomi.domain.source.model.SavedSearch
import tachiyomi.domain.source.model.SavedSearchFilters
import tachiyomi.domain.source.model.listingKeyOf
import tachiyomi.domain.source.service.SourceManager
import kotlin.time.Clock
import eu.kanade.tachiyomi.animesource.model.AnimeFilter as SourceModelFilter

// AM (A_CARD_OBSERVES_ONLY_WHILE_IT_IS_WATCHED): how long a card's row observer
// outlives its last collector, so scrolling and configuration changes do not
// tear every visible card's listener down and immediately rebuild it.
private const val CARD_OBSERVER_KEEPALIVE_MS = 5_000L

@AssistedInject
class BrowseSourceViewModel(
    @Assisted private val sourceId: Long,
    @Assisted listingQuery: String?,
    // AM (KOMIKKU_BROWSE) -->
    // How a source feed hands over a listing that is not a plain query: a saved search by id,
    // or the feed's own filter sheet state as SavedSearchFilters encodes it.
    @Assisted private val initialSavedSearchId: Long?,
    @Assisted private val initialFiltersJson: String?,
    // <-- AM (KOMIKKU_BROWSE)
    // AM (A_SEARCH_IS_A_PAGE): a tag that was tapped, which only the source's filters can place.
    @Assisted private val initialTag: String?,
    sourceManager: SourceManager,
    sourcePreferences: SourcePreferences,
    private val libraryPreferences: LibraryPreferences,
    private val getRemoteAnime: GetRemoteAnime,
    private val getDuplicateLibraryAnime: GetDuplicateLibraryAnime,
    private val getCategories: GetCategories,
    // AM (DEFAULT_CATEGORIES)
    private val getDefaultCategories: GetDefaultCategories,
    // AM (BROWSE_SELECTION) -->
    private val getVisibleCategories: GetVisibleCategories,
    private val getCategorySelection: GetCategorySelection,
    // <-- AM (BROWSE_SELECTION)
    // AM (PLAYBACK_QUEUE)
    private val addToQueue: AddToQueue,
    private val setAnimeCategories: SetAnimeCategories,
    private val setAnimeDefaultEpisodeFlags: SetAnimeDefaultEpisodeFlags,
    private val getAnime: GetAnime,
    // AM (BROWSE_HIDE_VIEWED)
    private val getViewedAnimeIds: GetViewedAnimeIds,
    private val updateAnime: UpdateAnime,
    private val addTracks: AddTracks,
    // AM (MERGED_SOURCES)
    private val getLibraryMergeChildIds: GetLibraryMergeChildIds,
    private val mergeAnimeEntries: MergeAnimeEntries,
    getIncognitoState: GetIncognitoState,
    // AM (KOMIKKU_BROWSE) -->
    getSavedSearches: GetSavedSearches,
    private val insertSavedSearch: InsertSavedSearch,
    private val deleteSavedSearch: DeleteSavedSearch,
    // <-- AM (KOMIKKU_BROWSE)
) : ViewModel() {

    val state: StateFlow<BrowseSourceViewModel.State>
        field = MutableStateFlow<BrowseSourceViewModel.State>(State(Listing.valueOf(listingQuery)))

    @AssistedFactory
    @ManualViewModelAssistedFactoryKey
    @ContributesIntoMap(AppScope::class)
    interface Factory : ManualViewModelAssistedFactory {
        fun create(
            sourceId: Long,
            listingQuery: String?,
            // AM (KOMIKKU_BROWSE) -->
            initialSavedSearchId: Long?,
            initialFiltersJson: String?,
            // <-- AM (KOMIKKU_BROWSE)
            // AM (A_SEARCH_IS_A_PAGE)
            initialTag: String?,
        ): BrowseSourceViewModel
    }

    val source = sourceManager.getOrStub(sourceId)

    // AM (BROWSE_SCROLLER) -->
    // Resolution order: a per-source override the user set, then whatever the
    // source itself declares, then the browse-wide preference. Setting writes
    // the override, so changing the layout here does not change every other
    // source's layout with it.
    private val displayModeGlobal by sourcePreferences.sourceDisplayMode.asState(viewModelScope)

    private var displayModeOverride by sourcePreferences.sourceDisplayModeOverride(sourceId)
        .asState(viewModelScope)

    var displayMode: BrowseDisplayMode
        get() = displayModeOverride.takeIf { it.isNotEmpty() }?.let(BrowseDisplayMode::deserialize)
            ?: BrowseDisplayModeDefaults.forSource(source)
            ?: displayModeGlobal
        set(value) {
            displayModeOverride = value.serialize()
        }
    // <-- AM (BROWSE_SCROLLER)

    // AM (A_SEARCH_IS_A_PAGE) -->
    // Above init, whose work on another thread writes them.
    /** The source's filters untouched, as SavedSearchFilters encodes them. */
    @Volatile
    private var defaultFilters: String = SavedSearchFilters.encode(AnimeFilterList())

    @Volatile
    private var opened: Opened? = null

    /**
     * Whether the listing is the one that was asked for yet.
     *
     * One with a query, filters or a tag is not until the source's filters have
     * been read, and paging it before then asked the source for a page of
     * something else, only to drop it - on every search, now that each is
     * opened as a page.
     */
    private val listingReady = MutableStateFlow(
        initialSavedSearchId == null && initialFiltersJson == null && initialTag == null &&
            (state.value.listing as? Listing.Search)?.query == null,
    )
    // <-- AM (A_SEARCH_IS_A_PAGE)

    init {
        // AM (LOCAL_SOURCE_FILTER_OFF_MAIN) -->
        // getFilterList() is synchronous, and for the local source it scans
        // storage to build the app group filter - which made opening the
        // local source in browse freeze the UI for the whole scan on the main
        // thread, twice (this init called getFilterList() once for the listing
        // and again for the state). Fetch it once, on IO, and let the listing
        // flow start in the meantime: GetRemoteAnime routes by query, so
        // Popular/Latest never read filters at all and start immediately;
        // AM (A_SEARCH_IS_A_PAGE): only a listing that needs them waits.
        viewModelScope.launchIO {
            // A JS project's filters live in its runtime. Registration normally
            // warms it, but browse can win that race (or follow an edit) and
            // otherwise cache an empty list for the lifetime of this screen.
            if (source is JsProjectSource) source.warmUp()
            val filters = source.getFilterList()
            // AM (A_SEARCH_IS_A_PAGE)
            defaultFilters = SavedSearchFilters.encode(filters)
            // AM (KOMIKKU_BROWSE) -->
            // A saved search, or a feed's filter state, is restored onto these same filters before
            // the one state update below, so it replaces the placeholder listing in that update.
            val savedSearch = initialSavedSearchId?.let { getSavedSearches.await(it) }
            val handedFilters = savedSearch?.filtersJson ?: initialFiltersJson
            handedFilters?.let { SavedSearchFilters.applyTo(filters, it) }
            // <-- AM (KOMIKKU_BROWSE)
            // AM (A_SEARCH_IS_A_PAGE) -->
            val tagSelected = initialTag?.let { filters.selectTag(it) } == true
            opened = Opened(
                filters = filters,
                encoded = SavedSearchFilters.encode(filters),
                changes = SavedSearchFilters.encodeChanged(filters, defaultFilters),
            )
            // <-- AM (A_SEARCH_IS_A_PAGE)
            state.update {
                var query: String? = null
                var listing = it.listing

                if (listing is Listing.Search) {
                    query = listing.query
                    // AM (LOCAL_SOURCE_NO_DOUBLE_SCAN) -->
                    // A null query is the default browse state (Listing.valueOf
                    // hands out Search(null, emptyFilters) when no query was
                    // passed), not a real search. Replacing the listing with a
                    // new Search object would make the listing flow emit twice,
                    // and for the local source each emission is a full storage
                    // scan - so opening the source would scan everything twice.
                    // Only a genuine query needs the filters spliced in up
                    // front, and search() reads state.filters when the listing
                    // still carries its placeholder ones.
                    if (query != null) {
                        listing = Listing.Search(query, filters)
                    }
                    // <-- AM (LOCAL_SOURCE_NO_DOUBLE_SCAN)
                }

                // AM (KOMIKKU_BROWSE) -->
                if (savedSearch != null) {
                    query = savedSearch.query
                    listing = Listing.Search(query, filters, savedSearchId = savedSearch.id)
                } else if (initialFiltersJson != null) {
                    listing = Listing.Search(query, filters)
                }
                // <-- AM (KOMIKKU_BROWSE)
                // AM (A_SEARCH_IS_A_PAGE)
                if (initialTag != null) {
                    query = initialTag.takeUnless { tagSelected }
                    listing = Listing.Search(query, filters)
                }

                it.copy(
                    listing = listing,
                    filters = filters,
                    toolbarQuery = query,
                )
            }
            // AM (A_SEARCH_IS_A_PAGE)
            listingReady.value = true
        }
        // <-- AM (LOCAL_SOURCE_FILTER_OFF_MAIN)

        if (!getIncognitoState.await(source.id)) {
            sourcePreferences.lastUsedSource.set(source.id)
        }

        // AM (MERGED_SOURCES) -->
        // Results that are children of a merged entry in the library carry
        // favorite=0, so the rows themselves cannot say they are already held.
        // Kept as one set on the state rather than per row: the membership
        // table is small and this is a single query instead of one per result.
        viewModelScope.launch {
            getLibraryMergeChildIds.subscribe().collect { ids ->
                state.update { it.copy(mergeChildIds = ids) }
            }
        }
        // <-- AM (MERGED_SOURCES)

        // AM (KOMIKKU_BROWSE) -->
        viewModelScope.launch {
            getSavedSearches.subscribe(sourceId).collect { searches ->
                state.update { it.copy(savedSearches = searches) }
            }
        }
        // <-- AM (KOMIKKU_BROWSE)
    }

    /**
     * Flow of Pager flow tied to [State.listing]
     */
    private val hideInLibraryItems = sourcePreferences.hideInLibraryItems.get()

    // AM (BROWSE_HIDE_VIEWED) -->
    private val hideViewedPreference = sourcePreferences.hideViewedItems(sourceId)

    /**
     * The source's own hide-viewed state, read straight off the preference so
     * the overflow toggle and the listing below cannot disagree about it.
     */
    var hideViewed by hideViewedPreference.asState(viewModelScope)

    /**
     * The entries the trim is to drop, or null for no trim.
     *
     * Read once per answer and then held, which is what makes the trim a
     * decision rather than a running condition. Two things ask for a new one:
     * the toggle, and a listing change - which refetches from page one anyway.
     * Nothing else, and in particular not the history table: an entry becoming
     * viewed must not take itself off a listing that is already on screen.
     *
     * Hot, with the answer replayed, because the trim below is downstream of
     * cachedIn and so re-runs over the cached pages every time the screen is
     * collected again - leaving and coming back among them. A cold flow would
     * re-read here and hand those pages a newer answer, which is the same
     * entries disappearing, just later. Replaying the one answer means a
     * re-collection reaches every entry's same verdict and the listing comes
     * back as it was left.
     */
    // AM (A_A_RUN_NEEDS_THE_USER_TO_HAVE_GONE_PAST_IT) -->
    /**
     * The entry the listing has settled on, or null before it has settled once.
     *
     * Held here rather than in the pager because it is the UI that knows it and
     * the pager that needs it: the layouts already work out where the user is
     * for the anchor (see BrowseListingAnchor), and coverage needs the same
     * answer to tell a page the user went PAST from a page that merely loaded.
     * Read per load rather than collected, for the same reason the trim toggle
     * is - a walk in progress should see where the user is now.
     */
    private val reachedEntry = MutableStateFlow<Long?>(null)

    fun noteEntryReached(animeId: Long) {
        reachedEntry.value = animeId
    }
    // <-- AM (A_A_RUN_NEEDS_THE_USER_TO_HAVE_GONE_PAST_IT)

    // AM (BROWSE_PAGE_COUNTER) -->
    var showPageCounter by sourcePreferences.browsePageCounter.asState(viewModelScope)

    /**
     * Pages the user has asked the listing to start again at.
     *
     * Events rather than state, for two reasons. A request names a page, not a
     * listing, so it must not outlive the listing it was made against - and the
     * pager flow below subscribes to this afresh for each listing, which a
     * replay-free SharedFlow makes the whole of the rule: nothing made before
     * the subscription can reach it. And asking for the page already shown is
     * still a request, to go back to that page's first entry, which a state
     * holding the same value again would swallow.
     */
    private val pageJumps = MutableSharedFlow<Long>(extraBufferCapacity = 1)

    /**
     * The current walk's pages, replaced whenever a pager is built.
     *
     * One flow per walk rather than one flow reset per walk, so a paging source
     * that is still finishing a load after its pager was replaced can only
     * write into the walk it belongs to - never into the next one's map with
     * page numbers from the old ordering.
     */
    private val walk = MutableStateFlow(MutableStateFlow(WalkPages(startPage = 1L)))

    /**
     * The page the settled entry was drawn from - the same entry coverage reads
     * its position off - or the walk's first page while nothing from this walk
     * has settled yet, which is the moment straight after a jump.
     */
    val currentPage: StateFlow<Long> = walk
        .flatMapLatest { it }
        .combine(reachedEntry) { pages, entry -> entry?.let { pages.pageOf[it] } ?: pages.startPage }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 1L)

    fun jumpToPage(page: Long) {
        if (page < 1) return
        pageJumps.tryEmit(page)
        setDialog(null)
    }
    // <-- AM (BROWSE_PAGE_COUNTER)

    private val recordedTrim: Flow<ViewedAnimeIds?> = combine(
        state.map { it.listing }.distinctUntilChanged(),
        hideViewedPreference.changes().distinctUntilChanged(),
    ) { _, trimViewed -> trimViewed }
        .map { trimViewed -> if (trimViewed) getViewedAnimeIds.await(sourceId) else null }
        .shareIn(viewModelScope, SharingStarted.Eagerly, replay = 1)
    // <-- AM (BROWSE_HIDE_VIEWED)

    // AM (A_A_PAGE_IS_TRIMMED_AS_IT_LOADS) -->
    /**
     * Entries that were already viewed when the page carrying them loaded.
     *
     * The read above happens when the listing is OPENED, and that is the only
     * moment it happens, so it cannot answer for a page fetched later against a
     * table that has moved since. A refresh is where that shows: the pager
     * refetches from page one - a pull to refresh, or the restart a failed jump
     * triggers (see BaseSourcePagingSource) - and every one of those pages is
     * trimmed against a reading taken before the session's watching, so what
     * was watched comes back.
     *
     * So each page is read as it lands and its verdict kept here, which is
     * where the rule belongs: an entry with a history row is viewed, whatever
     * page it is on and whether or not that page is part of a run.
     *
     * Grows as pages load and holds only entries viewed BEFORE their own page
     * arrived, which is what keeps this a decision per page rather than a live
     * condition over the listing. Nothing already on screen is ever in a batch
     * added here, so watching a card never pulls it out from under the person
     * watching it.
     *
     * Reset when the listing changes, since the next ordering refetches from
     * page one and will report its own verdicts.
     */
    private val viewedAtLoad = MutableStateFlow<Set<Long>>(emptySet())

    /** The trim as one verdict: the listing's opening read plus each page's own. */
    private val viewedTrim: Flow<ViewedTrim?> = recordedTrim
        .combine(viewedAtLoad) { recorded, atLoad ->
            recorded?.let { ViewedTrim(recorded = it, atLoad = atLoad) }
        }
        .shareIn(viewModelScope, SharingStarted.Eagerly, replay = 1)
    // <-- AM (A_A_PAGE_IS_TRIMMED_AS_IT_LOADS)

    // AM (A_SEARCH_IS_A_PAGE): not before it is the listing that was asked for.
    val animePagerFlowFlow = flow {
        listingReady.first { it }
        emitAll(state.map { it.listing })
    }
        .distinctUntilChanged()
        // AM (BROWSE_PAGE_COUNTER) -->
        // A listing starts at page one and then at whatever page the user asks
        // for, each of them a new pager over the same listing. The listing's
        // own pager is rebuilt exactly as it was before; a jump is the same
        // rebuild with a different first key. The paging source's keys are the
        // source's own page numbers and nothing in it assumes a walk began at
        // one, so a walk that begins at twelve is an ordinary walk.
        .flatMapLatest { listing ->
            pageJumps
                .onStart { emit(1L) }
                .map { startPage -> listing to startPage }
        }
        .map { (listing, startPage) ->
            val pages = MutableStateFlow(WalkPages(startPage = startPage))
            walk.value = pages
            // <-- AM (BROWSE_PAGE_COUNTER)
            // AM (A_A_PAGE_IS_TRIMMED_AS_IT_LOADS): a new ordering refetches
            // from page one, so the verdicts of the old one describe pages that
            // no longer exist.
            viewedAtLoad.value = emptySet()
            // AM (BROWSE_PAGE_COUNTER): initialKey is the page the walk starts at.
            val pager = Pager(PagingConfig(pageSize = 25), initialKey = startPage) {
                // AM (A_COVERAGE_IS_OBSERVED_NOT_INFERRED): the ordering this
                // listing's page observations belong to. Filters are part of it,
                // so a filtered listing records separately and one listing's
                // coverage can never be read against another's.
                getRemoteAnime(
                    sourceId,
                    listing.query ?: "",
                    listing.filters,
                    listingKeyOf(listing.query, listing.filters),
                    // AM (A_SKIP_SERVES_THE_TRIM_ONLY): read per load, so
                    // turning the trim off stops pages being skipped without
                    // waiting for the pager to be rebuilt.
                    skipCovered = { hideViewedPreference.get() },
                    // AM (A_THE_SKIP_THRESHOLD_IS_THE_USERS): read per load for
                    // the same reason as skipCovered above - changing the
                    // setting must reach a walk already in progress.
                    coveredFraction = { sourcePreferences.browsePageSkipThreshold.get() },
                    // AM (A_A_RUN_NEEDS_THE_USER_TO_HAVE_GONE_PAST_IT): read per
                    // load, so a page folds into a run as soon as the user is
                    // past it rather than on whatever the position was when the
                    // listing opened.
                    currentEntry = { reachedEntry.value },
                    // AM (A_A_PAGE_IS_TRIMMED_AS_IT_LOADS): collected into the
                    // trim's second half, so the page is filtered by what the
                    // table said as it arrived.
                    noteViewedAtLoad = { viewed -> viewedAtLoad.update { it + viewed } },
                    // AM (BROWSE_PAGE_COUNTER): into this walk's own pages.
                    notePageLoaded = { page, ids -> pages.update { it.withPage(page, ids) } },
                )
            }.flow.map { pagingData ->
                // AM (A_CARD_OBSERVES_ONLY_WHILE_IT_IS_WATCHED) -->
                // One live row observer per card, started when something is
                // actually collecting it and stopped shortly after it is not.
                //
                // It used to be stateIn(viewModelScope) - the suspending
                // overload with eager, permanent sharing - which cost two
                // things per card, both of them unbounded:
                //
                //  - A DB QUERY BEFORE THE PAGE COULD BE PRESENTED. That
                //    overload suspends until the first emission, and this
                //    transform runs per item, so a page of N cards did N
                //    serial round trips to the animes table before any of it
                //    reached the screen. The three-argument overload does not
                //    suspend: the entry the PagingSource already read through
                //    NetworkToLocalAnime IS the persisted row, so it is the
                //    initial value rather than something to go and fetch.
                //  - A LISTENER THAT NEVER STOPPED. Eager sharing in
                //    viewModelScope collects forever, so every card ever
                //    scrolled past kept a SQLDelight listener on `animes`, and
                //    a listing change dropped the cached pages while leaving
                //    their listeners behind. Any write to that table re-runs
                //    every one of them, and browse writes a row per card it
                //    displays - so a scrolling session re-queried the table
                //    roughly in proportion to the square of the cards seen.
                //    WhileSubscribed bounds that to the cards on screen.
                //
                // distinctUntilChanged because the listener fires on every
                // write to `animes`, not just writes to this row; without it
                // each unrelated write recomposed every visible card with an
                // identical value.
                //
                // Compose drops and re-adds collectors across recomposition and
                // configuration changes, so the keepalive is what stops a
                // scroll from tearing listeners down and standing them back up;
                // it is sharing hysteresis, not a wait anything depends on.
                pagingData.map { anime ->
                    getAnime.subscribe(anime.url, anime.source)
                        .map { it ?: anime }
                        .distinctUntilChanged()
                        .stateIn(
                            viewModelScope,
                            SharingStarted.WhileSubscribed(CARD_OBSERVER_KEEPALIVE_MS),
                            anime,
                        )
                }
                    // <-- AM (A_CARD_OBSERVES_ONLY_WHILE_IT_IS_WATCHED)
                    .filter { !hideInLibraryItems || !it.value.favorite }
            }
                .cachedIn(viewModelScope)

            // AM (BROWSE_HIDE_VIEWED) -->
            // Deliberately AFTER cachedIn: a transform upstream of it runs once
            // per page and is cached with the page, so the trim would have
            // applied only to pages loaded after it was turned on. Downstream
            // the transform re-runs over everything the cache holds whenever
            // this flow emits again, which is what lets the toggle clean up -
            // or restore - the pages already on screen without refetching one.
            //
            // That re-run is also why [recordedTrim] holds its answer still:
            // the transform cannot tell a toggle from the screen merely being
            // collected again - leaving a source and coming back is the latter -
            // so the reading of the TABLE it is handed has to be the same one
            // either way. AM (A_A_PAGE_IS_TRIMMED_AS_IT_LOADS) is what covers
            // the pages fetched after that reading was taken, without turning
            // the trim into something that re-decides what is already drawn.
            combine(pager, viewedTrim) { pagingData, viewed ->
                if (viewed == null) return@combine pagingData
                pagingData.filter { it.value.id !in viewed }
            }
            // <-- AM (BROWSE_HIDE_VIEWED)
        }
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyFlow())

    fun getColumnsPreference(orientation: Int): GridCells {
        val isLandscape = orientation == Configuration.ORIENTATION_LANDSCAPE
        val columns = if (isLandscape) {
            libraryPreferences.landscapeColumns
        } else {
            libraryPreferences.portraitColumns
        }.get()
        return if (columns == 0) GridCells.Adaptive(128.dp) else GridCells.Fixed(columns)
    }

    // AY -->
    // returns the number from the size slider
    fun getColumnsPreferenceForCurrentOrientation(orientation: Int): Int {
        val isLandscape = orientation == Configuration.ORIENTATION_LANDSCAPE
        return if (isLandscape) {
            libraryPreferences.landscapeColumns
        } else {
            libraryPreferences.portraitColumns
        }.get()
    }
    // <-- AY

    // AM (LOCAL_SOURCE_FILTER_OFF_MAIN): same off-main-thread fetch as init -
    // resetting the filter sheet re-scans storage for the local source.
    fun resetFilters() {
        viewModelScope.launchIO {
            // AM (A_SEARCH_IS_A_PAGE): a fresh list is also the source's defaults as they now are,
            // which some sources only know in full once their tags have loaded.
            val filters = source.getFilterList()
            defaultFilters = SavedSearchFilters.encode(filters)
            state.update { it.copy(filters = filters) }
        }
    }

    fun setFilters(filters: AnimeFilterList) {
        state.update {
            it.copy(
                filters = filters,
            )
        }
    }

    // AM (LOCAL_SOURCE_FILTER_OFF_MAIN): see init - getFilterList() can scan
    // storage, so it is never called on the main thread.
    fun search(query: String? = null, filters: AnimeFilterList? = null) {
        viewModelScope.launchIO {
            // AM (LOCAL_SOURCE_NO_DOUBLE_SCAN): the default browse listing
            // keeps its placeholder filters (see init), so prefer the loaded
            // state.filters when the listing has none.
            val input = (state.value.listing as? Listing.Search)?.let {
                it.copy(filters = state.value.filters.ifEmpty { it.filters })
            } ?: Listing.Search(query = null, filters = source.getFilterList())

            state.update {
                it.copy(
                    listing = input.copy(
                        query = query ?: input.query,
                        filters = filters ?: input.filters,
                        // AM (KOMIKKU_BROWSE): a search made by hand is no longer the saved
                        // one it may have started from, so its chip stops showing as selected.
                        savedSearchId = null,
                    ),
                    toolbarQuery = query ?: input.query,
                )
            }
        }
    }

    // AM (KOMIKKU_BROWSE) -->
    /** Saves the current query and the filter sheet's state under [name]. */
    fun saveSearch(name: String) {
        val current = state.value
        val query = current.toolbarQuery ?: (current.listing as? Listing.Search)?.query
        val filtersJson = SavedSearchFilters.encode(current.filters)
        viewModelScope.launchIO {
            insertSavedSearch.await(
                SavedSearch(
                    id = -1,
                    source = source.id,
                    name = name.trim(),
                    query = query?.takeIf { it.isNotBlank() },
                    filtersJson = filtersJson,
                ),
            )
        }
    }

    fun deleteSavedSearch(savedSearchId: Long) {
        viewModelScope.launchIO {
            deleteSavedSearch.await(savedSearchId)
        }
    }
    // <-- AM (KOMIKKU_BROWSE)

    // AM (A_SEARCH_IS_A_PAGE) -->
    /**
     * This listing's filters, the very list it is paging with, as it was opened
     * with them. The sheet edits a filter list in place, so a search made from
     * here has already changed this one by the time it opens its own page.
     *
     * [changes] is those filters for another page to open with.
     */
    private class Opened(val filters: AnimeFilterList, val encoded: String, val changes: String)

    /** The filters a search made from this listing by name alone goes on with. */
    val openedFilters: String?
        get() = opened?.changes.takeIf { state.value.listing is Listing.Search }

    /** What a search opens its page with. */
    data class NextSearch(val query: String?, val filtersJson: String?)

    /**
     * The page a search for [query] opens, or for the filter sheet as it stands
     * where that is null. Null where this listing is already that one.
     */
    fun nextSearch(query: String? = null): NextSearch? {
        val current = state.value
        val listing = current.listing as? Listing.Search
        val nextQuery = query ?: listing?.query
        if (listing != null &&
            nextQuery.orEmpty() == listing.query.orEmpty() &&
            SavedSearchFilters.encode(current.filters) == opened?.encoded
        ) {
            return null
        }
        // Popular and latest have no filters of their own to carry into a text search.
        val filters = if (query == null || listing != null) {
            SavedSearchFilters.encodeChanged(current.filters, defaultFilters)
        } else {
            null
        }
        return NextSearch(nextQuery, filters)
    }

    /** Puts the sheet and the search box back to what this listing shows, for coming back to. */
    fun restoreOpened() {
        opened?.let { SavedSearchFilters.applyTo(it.filters, it.encoded) }
        state.update {
            it.copy(
                filters = opened?.filters ?: it.filters,
                toolbarQuery = (it.listing as? Listing.Search)?.query,
                dialog = null,
            )
        }
    }

    /** The scroller feed that is this page's alone, if it has one. */
    private var ownFeed: ScrollerSession.FeedKey? = null

    fun useFeed(key: ScrollerSession.FeedKey) {
        ownFeed = key
    }

    override fun onCleared() {
        ownFeed?.let(ScrollerSession::leave)
    }

    /** Sets the filter that stands for [tag], and returns whether there is one. */
    private fun AnimeFilterList.selectTag(tag: String): Boolean {
        for (sourceFilter in this) {
            if (sourceFilter is SourceModelFilter.Group<*>) {
                for (filter in sourceFilter.state) {
                    if (filter is SourceModelFilter<*> && filter.name.equals(tag, true)) {
                        when (filter) {
                            is SourceModelFilter.TriState -> filter.state = 1
                            is SourceModelFilter.CheckBox -> filter.state = true
                            else -> {}
                        }
                        return true
                    }
                }
            } else if (sourceFilter is SourceModelFilter.Select<*>) {
                val index = sourceFilter.values.filterIsInstance<String>()
                    .indexOfFirst { it.equals(tag, true) }

                if (index != -1) {
                    sourceFilter.state = index
                    return true
                }
            }
        }

        // AM (A_A_TAG_SEARCH_SEARCHES_THE_TAG) -->
        // The loop above only recognises a tag that the source declared as
        // a filter OF ITS OWN NAME - a checkbox called "Comedy", a Select
        // value called "Comedy". A source whose tags are open-ended (a feed
        // site, where every clip carries whatever words its uploader typed)
        // can never declare them, so nothing ever matched and every tag tap
        // became a free-text search: the tag went into the search box as
        // plain words and the site searched titles with it. That is not a
        // tag search, and it is nothing the Copy action in the same menu
        // could not already do.
        //
        // So: a source that cannot enumerate its tags can still accept one,
        // by declaring a text filter for them. Matched by name, which is
        // how the whole declared-filter protocol is keyed (see JsFilters -
        // a project reads back `args.filters['Tag']`), and a name is the
        // only thing the host can match on without the source handing over
        // a vocabulary it does not have.
        //
        // The free-text search stays for a source that declares neither,
        // because the alternative is a menu action that does nothing.
        val tagFilter = findTextFilterNamed(TAG_FILTER_NAMES) ?: return false
        tagFilter.state = tag
        return true
        // <-- AM (A_A_TAG_SEARCH_SEARCHES_THE_TAG)
    }
    // <-- AM (A_SEARCH_IS_A_PAGE)

    /**
     * Adds or removes an anime from the library.
     *
     * @param anime the anime to update.
     */
    fun changeAnimeFavorite(anime: Anime) {
        viewModelScope.launch {
            var new = anime.copy(
                favorite = !anime.favorite,
                dateAdded = when (anime.favorite) {
                    true -> 0
                    false -> Clock.System.now().toEpochMilliseconds()
                },
            )

            // AM (ART_SURVIVES_UNFAVORITE) -->
            // The !favorite branch here was removeCovers()/removeBackgrounds() -
            // unfavoriting from a source's browse list took the custom art with
            // it just like the other two paths. See removeCovers' own doc
            // comment; only the favorite branch has anything to do now.
            // <-- AM (ART_SURVIVES_UNFAVORITE)
            if (new.favorite) {
                setAnimeDefaultEpisodeFlags.await(anime)
                addTracks.bindEnhancedTrackers(anime, source)
            }

            updateAnime.await(new.toAnimeUpdate())
        }
    }

    // AM (DEFAULT_CATEGORIES)
    /** The scroller's heart: adds as everything else does, to the default categories or by asking. */
    fun toggleFavorite(anime: Anime) {
        if (anime.favorite) changeAnimeFavorite(anime) else addFavorite(anime)
    }

    fun addFavorite(anime: Anime) {
        viewModelScope.launch {
            val categories = getCategories()
            // AM (DEFAULT_CATEGORIES)
            val defaultCategories = getDefaultCategories.resolve(categories)

            when {
                // Default categories set
                defaultCategories.isNotEmpty() -> {
                    moveAnimeToCategories(anime, *defaultCategories.toTypedArray())

                    changeAnimeFavorite(anime)
                }

                // Nothing to choose from
                categories.isEmpty() -> {
                    moveAnimeToCategories(anime)

                    changeAnimeFavorite(anime)
                }

                // Choose a category
                else -> {
                    val preselectedIds = getCategories.await(anime.id).map { it.id }
                    setDialog(
                        Dialog.ChangeAnimeCategory(
                            listOf(anime),
                            categories.mapAsCheckboxState { it.id in preselectedIds },
                        ),
                    )
                }
            }
        }
    }

    // AM (BROWSE_SELECTION) -->
    fun toggleSelection(anime: Anime) {
        state.update { current ->
            current.copy(
                selection = if (anime.id in current.selection) {
                    current.selection - anime.id
                } else {
                    current.selection + anime.id
                },
            )
        }
    }

    fun clearSelection() {
        state.update { it.copy(selection = emptySet()) }
    }

    /**
     * Queues one result, without selecting it first - what a double tap does.
     *
     * Goes through the same [AddToQueue] call and the same fill request as the
     * selection action above rather than a path of its own: the only thing a
     * double tap decides is WHICH entry, and one entry is a selection of one.
     */
    fun addAnimeToQueue(
        anime: Anime,
        onRequestFill: () -> Unit,
        unwatchedOnly: Boolean? = null,
    ) {
        viewModelScope.launchIO {
            // AM (QUEUE_WATCH_FILTER) -->
            // AM (QUEUE_RESOLVE_ONCE): one resolve, shared by the question and
            // the add.
            val source = addToQueue.resolve(anime)
            if (unwatchedOnly == null && source.hasMixedWatchState) {
                setDialog(Dialog.AddToQueue(listOf(source)))
                return@launchIO
            }
            addToQueue.await(
                source = source,
                unwatchedOnly = unwatchedOnly ?: false,
                currentEpisodeId = PlayerMediaHolder.current?.viewModel?.stateData?.value?.currentEpisode?.id,
            )
            // <-- AM (QUEUE_WATCH_FILTER)
            withContext(Dispatchers.Main) { onRequestFill() }
        }
    }

    /**
     * Queues the selection, one block per entry.
     *
     * A browse result has no episodes in the database yet, so [AddToQueue]
     * records each block as pending and [QueueFillJob] fetches them - which is
     * why this asks for a fill run rather than doing the fetching itself. An
     * entry that HAS been opened before already has its episodes, and
     * AddToQueue fills its block outright; the run then finds nothing pending
     * and stops, so there is no need to work out which case applies here.
     */
    fun addSelectionToQueue(onRequestFill: () -> Unit) {
        viewModelScope.launchIO {
            val animeList = selectedAnime()
            clearSelection()
            if (animeList.isEmpty()) return@launchIO
            // AM (QUEUE_WATCH_FILTER) -->
            // One question for the whole selection, before anything is queued:
            // queueing the unambiguous ones first put them ahead of entries
            // selected before them, so the queue stopped matching the order
            // they were picked in.
            val sources = addToQueue.resolve(animeList)
            if (sources.any { it.hasMixedWatchState }) {
                setDialog(Dialog.AddToQueue(sources))
                return@launchIO
            }
            addToQueue.await(sources)
            // <-- AM (QUEUE_WATCH_FILTER)
            withContext(Dispatchers.Main) { onRequestFill() }
        }
    }

    // AM (QUEUE_WATCH_FILTER) -->

    /** Applies the one answer to the whole selection, in selection order. */
    fun addQueueChoice(
        sources: List<QueueSource>,
        unwatchedOnly: Boolean,
        onRequestFill: () -> Unit,
    ) {
        viewModelScope.launchIO {
            addToQueue.await(
                sources = sources,
                unwatchedOnly = unwatchedOnly,
                currentEpisodeId = PlayerMediaHolder.current?.viewModel?.stateData?.value?.currentEpisode?.id,
            )
            setDialog(null)
            withContext(Dispatchers.Main) { onRequestFill() }
        }
    }
    // <-- AM (QUEUE_WATCH_FILTER)

    /**
     * Resolved from the DB by id rather than from the pager: a selected result
     * can scroll out of the loaded pages, and the row is already local by the
     * time it renders (see networkToLocalAnime in the paging source).
     */
    private suspend fun selectedAnime(): List<Anime> {
        return state.value.selection.mapNotNull { getAnime.await(it) }
    }

    // AM (BROWSE_SELECTION_MERGE) -->
    private val _mergeResultEvent = MutableSharedFlow<Long?>()
    val mergeResultEvent = _mergeResultEvent.asSharedFlow()

    /**
     * Merges the browse selection.
     *
     * AM (BROWSE_MERGE_PARENT_ONLY): the sources themselves are deliberately NOT
     * added to the library. The merged entry is the thing being added, so it is
     * the one that gets favorited (createMerge inserts it favorite) and the one
     * the category dialog's choice is applied to. Children a selection already
     * had in the library keep the state they had - merging never takes an entry
     * back out either.
     *
     * The category dialog still comes first, so the merged entry appears in the
     * categories picked for it rather than landing uncategorized; see
     * [confirmCategorySelection].
     */
    fun mergeSelection() {
        viewModelScope.launchIO {
            val animeList = selectedAnime()
            if (animeList.size < 2) {
                clearSelection()
                return@launchIO
            }
            if (animeList.all { it.favorite }) {
                // Already in the library, so there is nothing to ask about:
                // createMerge unions their categories onto the merged entry.
                clearSelection()
                merge(animeList)
            } else {
                showCategoryDialog(animeList, mergeAfter = true)
            }
        }
    }

    /**
     * [categoryIds] are the merged entry's categories, replacing the union of the
     * children's that createMerge seeds it with. Empty leaves that union alone,
     * which is what the all-favorites path above wants.
     */
    private suspend fun merge(animeList: List<Anime>, categoryIds: List<Long> = emptyList()) {
        val current = animeList.mapNotNull { getAnime.await(it.id) }
        val merged = try {
            mergeAnimeEntries.mergeSelection(current)
        } catch (_: IllegalArgumentException) {
            null
        }
        if (merged != null && categoryIds.isNotEmpty()) {
            setAnimeCategories.await(merged.id, categoryIds)
        }
        _mergeResultEvent.emit(merged?.id)
    }

    /**
     * The selection's one library action: the library screen's own
     * multi-select category dialog, over browse's selection.
     *
     * A selection of one that is not in the library yet still goes through the
     * duplicate check first, so the migrate option the old long-press offered
     * stays reachable.
     */
    fun openChangeCategoryDialog() {
        viewModelScope.launchIO {
            val animeList = selectedAnime()
            if (animeList.isEmpty()) {
                clearSelection()
                return@launchIO
            }
            showCategoryDialog(animeList)
        }
    }

    // AM (BROWSE_SCROLLER_CARD_ACTIONS) -->

    /**
     * The same dialog for one entry that was never selected - the scroller
     * card's add-to-library button under a long press.
     *
     * Shares the selection's own path rather than adding a second one, so the
     * duplicate check and the empty-categories fallback stay identical
     * whichever gesture asked for it - including clearing the selection on
     * the way, which a long press in the feed has nothing to clear.
     */
    fun openChangeCategoryDialog(anime: Anime) {
        viewModelScope.launchIO { showCategoryDialog(listOf(anime)) }
    }
    // <-- AM (BROWSE_SCROLLER_CARD_ACTIONS)

    private suspend fun showCategoryDialog(animeList: List<Anime>, mergeAfter: Boolean = false) {
        val single = animeList.singleOrNull()
        if (single != null && !single.favorite) {
            val duplicates = getDuplicateLibraryAnime(single)
            if (duplicates.isNotEmpty()) {
                clearSelection()
                setDialog(Dialog.AddDuplicateAnime(single, duplicates))
                return
            }
        }

        // No categories to show means no dialog to show them in, so this
        // falls back to the per-entry add the long-press always used.
        val categories = getCategories()
        if (categories.isEmpty()) {
            clearSelection()
            // AM (BROWSE_MERGE_PARENT_ONLY): with nothing to merge into a
            // category, a merge has nothing to ask - and the sources still do
            // not join the library, so there is no per-entry add to fall back
            // to here either.
            if (mergeAfter) {
                merge(animeList)
            } else {
                animeList.filterNot { it.favorite }.forEach { addFavorite(it) }
            }
            return
        }

        val preselected = getCategorySelection.await(animeList.map { it.id }, categories)
        clearSelection()
        setDialog(Dialog.ChangeAnimeCategory(animeList, preselected, mergeAfter))
    }

    /**
     * The dialog's result, per entry, through the same two calls the anime and
     * history screens use for it (moveAnimeToCategoriesAndAddToLibrary):
     * categories first, then favorite if it is not already.
     *
     * [include] and [exclude] are the dialog's own lists. A category left on
     * the dash is in neither and keeps whatever each entry had, which is what
     * [exclude] rather than "everything not included" is for.
     *
     * The one thing with no existing counterpart is the last line: nothing
     * anywhere else in the app takes an entry back OUT of the library from a
     * category dialog. It is here because the bar has no separate remove
     * action, so clearing an entry's last category has to be what removes it.
     */
    fun confirmCategorySelection(
        animeList: List<Anime>,
        include: List<Long>,
        exclude: List<Long>,
        mergeAfter: Boolean = false,
    ) {
        viewModelScope.launchIO {
            // AM (BROWSE_MERGE_PARENT_ONLY): for a merge the dialog is picking
            // categories for the entry about to be created, not for the sources
            // going into it, so none of the per-entry writes below apply - the
            // selection's own library state is left exactly as it was.
            if (mergeAfter) {
                setDialog(null)
                merge(animeList, include)
                return@launchIO
            }
            animeList.forEach { anime ->
                val categoryIds = getVisibleCategories.await(anime.id)
                    .map { it.id }
                    .subtract(exclude.toSet())
                    .plus(include)
                    .toList()

                setAnimeCategories.await(anime.id, categoryIds)

                if (anime.favorite == categoryIds.isNotEmpty()) return@forEach
                updateAnime.awaitUpdateFavorite(anime.id, categoryIds.isNotEmpty())
            }
            setDialog(null)
        }
    }
    // <-- AM (BROWSE_SELECTION)
    // <-- AM (BROWSE_SELECTION_MERGE)

    /**
     * Get user categories.
     *
     * @return List of categories, not including the default category
     */
    suspend fun getCategories(): List<Category> {
        return getCategories.subscribe()
            .firstOrNull()
            ?.filterNot { it.isSystemCategory }
            .orEmpty()
    }

    suspend fun getDuplicateLibraryAnime(anime: Anime): List<AnimeWithEpisodeCount> {
        return getDuplicateLibraryAnime.invoke(anime)
    }

    private fun moveAnimeToCategories(anime: Anime, vararg categories: Category) {
        moveAnimeToCategories(anime, categories.filter { it.id != 0L }.map { it.id })
    }

    fun moveAnimeToCategories(anime: Anime, categoryIds: List<Long>) {
        viewModelScope.launchIO {
            setAnimeCategories.await(
                animeId = anime.id,
                categoryIds = categoryIds.toList(),
            )
        }
    }

    fun openFilterSheet() {
        setDialog(Dialog.Filter)
    }

    fun setDialog(dialog: Dialog?) {
        state.update { it.copy(dialog = dialog) }
    }

    fun setToolbarQuery(query: String?) {
        state.update { it.copy(toolbarQuery = query) }
    }

    sealed class Listing(open val query: String?, open val filters: AnimeFilterList) {
        data object Popular : Listing(query = GetRemoteAnime.QUERY_POPULAR, filters = AnimeFilterList())
        data object Latest : Listing(query = GetRemoteAnime.QUERY_LATEST, filters = AnimeFilterList())
        data class Search(
            override val query: String?,
            override val filters: AnimeFilterList,
            // AM (KOMIKKU_BROWSE): the saved search this listing was opened from, if any.
            val savedSearchId: Long? = null,
        ) : Listing(query = query, filters = filters)

        companion object {
            fun valueOf(query: String?): Listing {
                return when (query) {
                    GetRemoteAnime.QUERY_POPULAR -> Popular
                    GetRemoteAnime.QUERY_LATEST -> Latest
                    else -> Search(query = query, filters = AnimeFilterList()) // filters are filled in later
                }
            }
        }
    }

    sealed interface Dialog {
        data object Filter : Dialog

        data class AddDuplicateAnime(val anime: Anime, val duplicates: List<AnimeWithEpisodeCount>) : Dialog

        // AM (QUEUE_WATCH_FILTER)
        // AM (QUEUE_RESOLVE_ONCE)
        data class AddToQueue(val sources: List<QueueSource>) : Dialog
        data class ChangeAnimeCategory(
            val animeList: List<Anime>,
            // AM (BROWSE_SELECTION): CheckboxState rather than its State
            // subtype, because a selection can leave a category in the mixed
            // TriState the dialog already knows how to render.
            val initialSelection: List<CheckboxState<Category>>,
            val mergeAfter: Boolean = false,
        ) : Dialog
        data class Migrate(val target: Anime, val current: Anime) : Dialog

        // AM (KOMIKKU_BROWSE) -->
        data object SaveSearch : Dialog
        data class DeleteSavedSearch(val savedSearch: SavedSearch) : Dialog
        // <-- AM (KOMIKKU_BROWSE)

        // AM (BROWSE_PAGE_COUNTER)
        data object GoToPage : Dialog
    }

    @Immutable
    data class State(
        val listing: Listing,
        val filters: AnimeFilterList = AnimeFilterList(),
        val toolbarQuery: String? = null,
        val dialog: Dialog? = null,
        // AM (MERGED_SOURCES)
        val mergeChildIds: Set<Long> = emptySet(),
        // AM (BROWSE_SELECTION)
        val selection: Set<Long> = emptySet(),
        // AM (KOMIKKU_BROWSE)
        val savedSearches: List<SavedSearch> = emptyList(),
    ) {
        val isUserQuery get() = listing is Listing.Search && !listing.query.isNullOrEmpty()

        // AM (BROWSE_SELECTION)
        val selectionMode get() = selection.isNotEmpty()
    }
}

// AM (A_A_PAGE_IS_TRIMMED_AS_IT_LOADS) -->
/**
 * One trim verdict over two readings of the same table.
 *
 * [recorded] is the source's viewed entries as of the listing being opened or
 * the toggle flipped - one read, held still, because the trim runs over pages
 * that are already on screen and must reach the same verdict every time it
 * does. [atLoad] is what each page since was read against as it arrived, which
 * the first read cannot answer for and which is viewed just the same.
 *
 * A pair rather than one merged structure: [recorded] is built once for up to a
 * hundred thousand ids and is immutable (see ViewedAnimeIds), and rebuilding it
 * per page to add a handful would undo the point of it. Two membership tests,
 * the cheap one second.
 */
private class ViewedTrim(
    private val recorded: ViewedAnimeIds,
    private val atLoad: Set<Long>,
) {
    operator fun contains(id: Long): Boolean = id in recorded || id in atLoad
}
// <-- AM (A_A_PAGE_IS_TRIMMED_AS_IT_LOADS)

// AM (BROWSE_PAGE_COUNTER) -->
/**
 * One walk's pages: the page it started at, and the page each entry it has put
 * on screen was requested as.
 *
 * Keyed by entry rather than by rendered index, because the trim removes
 * entries without the pages knowing - the id is the one thing the layout and
 * the paging source agree on, which is the same reason coverage's position is
 * an entry (see BaseSourcePagingSource.currentEntry).
 */
private data class WalkPages(
    val startPage: Long,
    val pageOf: Map<Long, Long> = emptyMap(),
) {
    /** First page wins: an entry is drawn where it first appeared. */
    fun withPage(page: Long, ids: List<Long>): WalkPages {
        val added = ids.filter { it !in pageOf }
        if (added.isEmpty()) return this
        return copy(pageOf = pageOf + added.associateWith { page })
    }
}
// <-- AM (BROWSE_PAGE_COUNTER)

// AM (A_A_TAG_SEARCH_SEARCHES_THE_TAG) -->
/**
 * The names a text filter may carry to be offered a tapped tag.
 *
 * Lower case; a declared name is trimmed and lowered before it is matched.
 */
private val TAG_FILTER_NAMES = setOf("tag", "tags", "genre", "genres")

/**
 * The first text filter declared under one of [names], a group's children
 * included.
 *
 * One level of nesting, which is as deep as the filter sheet renders and as
 * deep as the host ever builds (see JsFilters.toAnimeFilter).
 */
private fun AnimeFilterList.findTextFilterNamed(names: Set<String>): SourceModelFilter.Text? {
    fun matches(filter: SourceModelFilter<*>): SourceModelFilter.Text? =
        (filter as? SourceModelFilter.Text)?.takeIf { it.name.trim().lowercase() in names }

    forEach { filter ->
        matches(filter)?.let { return it }
        if (filter is SourceModelFilter.Group<*>) {
            filter.state.forEach { child ->
                if (child is SourceModelFilter<*>) matches(child)?.let { return it }
            }
        }
    }
    return null
}
// <-- AM (A_A_TAG_SEARCH_SEARCHES_THE_TAG)
