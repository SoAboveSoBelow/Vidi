// AM (KOMIKKU_BROWSE) -->
package eu.kanade.tachiyomi.ui.browse.source.feed

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.produceState
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import aniyomi.domain.merge.interactor.GetLibraryMergeChildIds
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import eu.kanade.domain.source.interactor.GetFeedPage
import eu.kanade.domain.source.interactor.GetIncognitoState
import eu.kanade.domain.source.interactor.ToggleIncognito
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.SearchItemResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.domain.anime.interactor.GetAnime
import tachiyomi.domain.anime.model.Anime
import tachiyomi.domain.source.interactor.AddToSourceFeed
import tachiyomi.domain.source.interactor.DeleteFeed
import tachiyomi.domain.source.interactor.GetSavedSearches
import tachiyomi.domain.source.interactor.GetSourceFeed
import tachiyomi.domain.source.interactor.ReorderFeed
import tachiyomi.domain.source.model.FeedSavedSearch
import tachiyomi.domain.source.model.SavedSearch
import tachiyomi.domain.source.model.SavedSearchFilters
import tachiyomi.domain.source.service.SourceManager

/**
 * Komikku's source feed: a source's Latest and Popular first pages and one row per saved search
 * the user added to it, each a row of covers like global search's.
 *
 * Each row's result is kept by row key beside the rows. Any change to the feed fetches every row
 * again, as in Komikku.
 */
@AssistedInject
class SourceFeedViewModel(
    @Assisted val sourceId: Long,
    sourceManager: SourceManager,
    getSourceFeed: GetSourceFeed,
    private val getSavedSearches: GetSavedSearches,
    private val addToSourceFeed: AddToSourceFeed,
    private val deleteFeed: DeleteFeed,
    private val reorderFeed: ReorderFeed,
    private val getFeedPage: GetFeedPage,
    private val getAnime: GetAnime,
    getIncognitoState: GetIncognitoState,
    private val toggleIncognito: ToggleIncognito,
    private val extensionManager: ExtensionManager,
    sourcePreferences: SourcePreferences,
    getLibraryMergeChildIds: GetLibraryMergeChildIds,
) : ViewModel() {

    @AssistedFactory
    @ManualViewModelAssistedFactoryKey
    @ContributesIntoMap(AppScope::class)
    interface Factory : ManualViewModelAssistedFactory {
        fun create(sourceId: Long): SourceFeedViewModel
    }

    val source = sourceManager.getOrStub(sourceId)

    // A cap shared by the rows, on Dispatchers.IO's threads, as global search's is.
    private val fetchDispatcher = Dispatchers.IO.limitedParallelism(5)

    val state: StateFlow<State>
        field = MutableStateFlow(State())

    private val _events = Channel<Event>(Int.MAX_VALUE)
    val events = _events.receiveAsFlow()

    init {
        if (!getIncognitoState.await(source.id)) {
            sourcePreferences.lastUsedSource.set(source.id)
        }

        viewModelScope.launchIO {
            val filters = source.getFilterList()
            state.update { it.copy(filters = filters) }
        }

        viewModelScope.launch {
            getIncognitoState.subscribe(sourceId).collect { incognito ->
                state.update { it.copy(incognito = incognito) }
            }
        }

        viewModelScope.launch {
            getLibraryMergeChildIds.subscribe().collect { ids ->
                state.update { it.copy(mergeChildIds = ids) }
            }
        }

        viewModelScope.launch {
            combine(
                getSourceFeed.subscribe(sourceId),
                getSavedSearches.subscribe(sourceId),
            ) { feeds, savedSearches -> feeds to savedSearches }
                .collect { (feeds, savedSearches) -> onFeedChanged(feeds, savedSearches) }
        }
    }

    private fun onFeedChanged(feeds: List<FeedSavedSearch>, savedSearches: List<SavedSearch>) {
        val savedSearchesById = savedSearches.associateBy { it.id }
        val rows = buildList {
            if (source.supportsLatest) add(SourceFeedRow.Latest)
            add(SourceFeedRow.Popular)
            feeds.forEach { feed ->
                // A row whose search is gone is about to be removed by the cascade.
                val savedSearch = feed.savedSearch?.let(savedSearchesById::get) ?: return@forEach
                add(SourceFeedRow.Saved(feed, savedSearch))
            }
        }

        // As Komikku does: every change to the feed rebuilds every row and fetches them all again.
        state.update { current ->
            current.copy(
                rows = rows,
                savedSearches = savedSearches,
                results = rows.associate { it.key to SearchItemResult.Loading },
            )
        }
        fetchAll(rows)
    }

    private var feedJob: Job? = null

    /**
     * Fetches every row of [rows], replacing any load still running for an older set of rows.
     * The cancel and the result writes both happen on the main thread, and a cancelled row's
     * withContext throws instead of returning, so an older load can never write over a newer one.
     */
    private fun fetchAll(rows: List<SourceFeedRow>) {
        feedJob?.cancel()
        feedJob = viewModelScope.launch {
            rows.forEach { row ->
                launch {
                    val result = try {
                        withContext(fetchDispatcher) {
                            val query = when (row) {
                                SourceFeedRow.Latest -> GetFeedPage.FeedQuery.Latest
                                SourceFeedRow.Popular -> GetFeedPage.FeedQuery.Popular
                                is SourceFeedRow.Saved -> GetFeedPage.FeedQuery.Saved(row.savedSearch)
                            }
                            getFeedPage.await(source, query)
                        }.let(SearchItemResult::Success)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        SearchItemResult.Error(e)
                    }
                    state.update { it.copy(results = it.results + (row.key to result)) }
                }
            }
        }
    }

    @Composable
    fun getAnime(initialAnime: Anime): androidx.compose.runtime.State<Anime> {
        return produceState(initialValue = initialAnime) {
            getAnime.subscribe(initialAnime.url, initialAnime.source)
                .filterNotNull()
                .collectLatest { anime -> value = anime }
        }
    }

    fun search(query: String?) {
        state.update { it.copy(searchQuery = query) }
    }

    fun setFilters(filters: AnimeFilterList) {
        state.update { it.copy(filters = filters) }
    }

    fun resetFilters() {
        viewModelScope.launchIO {
            val filters = source.getFilterList()
            state.update { it.copy(filters = filters) }
        }
    }

    /**
     * Hands the filter sheet's query and state to [onBrowse], the state encoded for the browse
     * screen - or null when every filter is at its default, so it opens on the plain query.
     * Off the main thread: a source's filter list can be costly to build (the local source scans
     * storage for it).
     */
    fun onFilter(onBrowse: (query: String?, filtersJson: String?) -> Unit) {
        viewModelScope.launchIO {
            val current = state.value
            val encoded = SavedSearchFilters.encode(current.filters)
            val default = SavedSearchFilters.encode(source.getFilterList())
            withContext(Dispatchers.Main) {
                dismissDialog()
                onBrowse(current.searchQuery?.takeIf { it.isNotBlank() }, encoded.takeIf { it != default })
            }
        }
    }

    fun requestAddToFeed(savedSearch: SavedSearch) {
        state.update { it.copy(dialog = Dialog.AddFeed(savedSearch)) }
    }

    fun addToFeed(savedSearch: SavedSearch) {
        viewModelScope.launchIO {
            val result = addToSourceFeed.await(sourceId, savedSearch.id)
            if (result is AddToSourceFeed.Result.TooMany) _events.send(Event.TooManyFeeds)
        }
    }

    fun deleteFeed(feed: FeedSavedSearch) {
        viewModelScope.launchIO { deleteFeed.await(feed.id) }
    }

    fun moveFeed(feed: FeedSavedSearch, newIndex: Int) {
        viewModelScope.launchIO { reorderFeed.await(feed.id, newIndex) }
    }

    fun toggleIncognito() {
        val packageName = extensionManager.getExtensionPackage(sourceId) ?: return
        toggleIncognito.await(packageName, !state.value.incognito)
    }

    fun showDialog(dialog: Dialog) {
        state.update { it.copy(dialog = dialog) }
    }

    fun dismissDialog() {
        state.update { it.copy(dialog = null) }
    }

    sealed interface Dialog {
        data object Filter : Dialog
        data class AddFeed(val savedSearch: SavedSearch) : Dialog
        data class FeedActions(val row: SourceFeedRow.Saved) : Dialog
        data class DeleteFeed(val feed: FeedSavedSearch) : Dialog
    }

    sealed interface Event {
        data object TooManyFeeds : Event
    }

    @Immutable
    data class State(
        /** Null until the feed has been read once. */
        val rows: List<SourceFeedRow>? = null,
        val results: Map<String, SearchItemResult> = emptyMap(),
        val savedSearches: List<SavedSearch> = emptyList(),
        val filters: AnimeFilterList = AnimeFilterList(),
        val searchQuery: String? = null,
        val incognito: Boolean = false,
        val mergeChildIds: Set<Long> = emptySet(),
        val dialog: Dialog? = null,
    ) {
        val isLoading: Boolean
            get() = rows == null

        val savedSearchRows: List<SourceFeedRow.Saved>
            get() = rows.orEmpty().filterIsInstance<SourceFeedRow.Saved>()
    }
}

/** A row of a source feed. [key] identifies the row across reorders, for its result and its list item. */
sealed interface SourceFeedRow {
    val key: String

    data object Latest : SourceFeedRow {
        override val key = "latest"
    }

    data object Popular : SourceFeedRow {
        override val key = "popular"
    }

    data class Saved(val feed: FeedSavedSearch, val savedSearch: SavedSearch) : SourceFeedRow {
        override val key = "feed-${feed.id}"
    }
}
// <-- AM (KOMIKKU_BROWSE)
