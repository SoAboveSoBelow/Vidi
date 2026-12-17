// AM (KOMIKKU_BROWSE) -->
package eu.kanade.tachiyomi.ui.browse.feed

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.produceState
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import aniyomi.domain.merge.interactor.GetLibraryMergeChildIds
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import eu.kanade.domain.source.interactor.GetFeedPage
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.SearchItemResult
import eu.kanade.tachiyomi.util.system.LocaleHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.anime.interactor.GetAnime
import tachiyomi.domain.anime.model.Anime
import tachiyomi.domain.source.interactor.AddToGlobalFeed
import tachiyomi.domain.source.interactor.AddToSourceFeed
import tachiyomi.domain.source.interactor.DeleteFeed
import tachiyomi.domain.source.interactor.GetGlobalFeed
import tachiyomi.domain.source.interactor.GetSavedSearches
import tachiyomi.domain.source.interactor.ReorderFeed
import tachiyomi.domain.source.model.FeedSavedSearch
import tachiyomi.domain.source.model.SavedSearch
import tachiyomi.domain.source.model.SavedSearchFilters
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.service.SourceManager

/**
 * Komikku's Feed tab: rows the user picked from any source - a source's Latest (Popular when it has
 * no Latest), one of its saved searches, or a custom search set up for the row - each a row of covers.
 *
 * As in Komikku: every change to the feed fetches every row again, rows load one at a time, a pull
 * refreshes them all, and so does coming back to the tab - except coming back from a screen opened
 * from it, such as an entry.
 */
@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class FeedViewModel(
    private val sourceManager: SourceManager,
    private val sourcePreferences: SourcePreferences,
    getGlobalFeed: GetGlobalFeed,
    private val getSavedSearches: GetSavedSearches,
    private val addToGlobalFeed: AddToGlobalFeed,
    private val deleteFeed: DeleteFeed,
    private val reorderFeed: ReorderFeed,
    private val getFeedPage: GetFeedPage,
    private val getAnime: GetAnime,
    getLibraryMergeChildIds: GetLibraryMergeChildIds,
) : ViewModel() {

    // One row at a time, as Komikku loads this feed: its rows are spread over many sources,
    // so this keeps the tab from firing a burst of requests at once.
    private val fetchDispatcher = Dispatchers.IO.limitedParallelism(1)

    val state: StateFlow<State>
        field = MutableStateFlow(State())

    private val _events = Channel<Event>(Int.MAX_VALUE)
    val events = _events.receiveAsFlow()

    /**
     * Set when the tab leaves the screen because something was opened over it, and read when it
     * comes back: that return keeps its rows, any other return to the tab refreshes them.
     */
    var leftForPushedScreen: Boolean = false

    private var feedJob: Job? = null

    init {
        viewModelScope.launch {
            getGlobalFeed.subscribe()
                .distinctUntilChanged()
                .catch {
                    logcat(LogPriority.ERROR, it)
                    _events.send(Event.FailedFetchingSources)
                }
                .collect { feeds ->
                    sourceManager.isInitialized.first { it }
                    val rows = feeds.map { (feed, savedSearch) -> rowFor(feed, savedSearch) }
                    state.update { it.copy(rows = rows) }
                    fetchAll(rows)
                }
        }

        viewModelScope.launch {
            getLibraryMergeChildIds.subscribe().collect { ids ->
                state.update { it.copy(mergeChildIds = ids) }
            }
        }
    }

    private fun rowFor(feed: FeedSavedSearch, savedSearch: SavedSearch?): FeedRow {
        val source = sourceManager.get(feed.source)
        return FeedRow(
            feed = feed,
            savedSearch = savedSearch,
            source = source,
            title = savedSearch?.name ?: source?.name ?: feed.source.toString(),
            subtitle = if (savedSearch != null) {
                source?.name ?: feed.source.toString()
            } else {
                LocaleHelper.getLocalizedDisplayName(source?.lang)
            },
        )
    }

    /**
     * Re-fetches every row; [fromPull] shows the pull indicator until they have loaded. Before the
     * first read of the feed there is nothing to refresh: that read fetches every row anyway.
     */
    fun refresh(fromPull: Boolean) {
        val rows = state.value.rows ?: return
        if (fromPull) state.update { it.copy(refreshing = true) }
        fetchAll(rows)
    }

    /**
     * Fetches every row, replacing any load still running. The cancel and every write happen on
     * the main thread, and a cancelled row's withContext throws instead of returning, so an older
     * load never writes over a newer one.
     */
    private fun fetchAll(rows: List<FeedRow>) {
        feedJob?.cancel()
        state.update { current ->
            current.copy(results = rows.associate { it.feed.id to SearchItemResult.Loading })
        }
        feedJob = viewModelScope.launch {
            rows.map { row ->
                launch {
                    val source = row.source
                    // A row whose source is not installed shows as empty, as in Komikku.
                    val result = if (source == null) {
                        SearchItemResult.Success(emptyList())
                    } else {
                        try {
                            withContext(fetchDispatcher) { getFeedPage.await(source, row.query()) }
                                .let(SearchItemResult::Success)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            SearchItemResult.Error(e)
                        }
                    }
                    setResult(row, result)
                }
            }.forEach { it.join() }
            state.update { it.copy(refreshing = false) }
        }
    }

    private fun setResult(row: FeedRow, result: SearchItemResult) {
        state.update { it.copy(results = it.results + (row.feed.id to result)) }
    }

    private fun FeedRow.query(): GetFeedPage.FeedQuery = when {
        savedSearch != null -> GetFeedPage.FeedQuery.Saved(savedSearch)
        source?.supportsLatest == true -> GetFeedPage.FeedQuery.Latest
        else -> GetFeedPage.FeedQuery.Popular
    }

    @Composable
    fun getAnime(initialAnime: Anime): androidx.compose.runtime.State<Anime> {
        return produceState(initialValue = initialAnime) {
            getAnime.subscribe(initialAnime.url, initialAnime.source)
                .filterNotNull()
                .collectLatest { anime -> value = anime }
        }
    }

    fun openAddDialog() {
        viewModelScope.launchIO {
            if (addToGlobalFeed.isFull()) {
                _events.send(Event.TooManyFeeds)
                return@launchIO
            }
            state.update { it.copy(dialog = Dialog.AddFeed(enabledSources())) }
        }
    }

    fun openAddSearchDialog(source: AnimeSource) {
        viewModelScope.launchIO {
            // The source's own Latest (or Popular) first, then its saved searches.
            val options = listOf(null) + getSavedSearches.subscribe(source.id).first()
            state.update { it.copy(dialog = Dialog.AddFeedSearch(source, options)) }
        }
    }

    fun createFeed(source: AnimeSource, savedSearch: SavedSearch?) {
        viewModelScope.launchIO {
            if (addToGlobalFeed.await(source.id, savedSearch?.id) is AddToSourceFeed.Result.TooMany) {
                _events.send(Event.TooManyFeeds)
            }
        }
    }

    /** Opens the custom row's setup on the source's own filter list, read off the main thread. */
    fun openCustomFeedDialog(source: AnimeSource) {
        viewModelScope.launchIO {
            state.update { it.copy(dialog = Dialog.CustomFeed(source, source.getFilterList())) }
        }
    }

    fun setCustomFeedFilters(filters: AnimeFilterList) {
        state.update { current ->
            val dialog = current.dialog as? Dialog.CustomFeed ?: return@update current
            current.copy(dialog = dialog.copy(filters = filters))
        }
    }

    fun resetCustomFeedFilters() {
        val source = (state.value.dialog as? Dialog.CustomFeed)?.source ?: return
        viewModelScope.launchIO { setCustomFeedFilters(source.getFilterList()) }
    }

    /**
     * Adds a row showing [query] with [filters] on [source]: stored as a saved search made for this
     * row, so the row fetches it with one search call, like any saved-search row.
     */
    fun createCustomFeed(source: AnimeSource, name: String, query: String, filters: AnimeFilterList) {
        val savedSearch = SavedSearch(
            id = -1,
            source = source.id,
            name = name.trim(),
            query = query.takeIf { it.isNotBlank() },
            filtersJson = SavedSearchFilters.encode(filters),
        )
        viewModelScope.launchIO {
            if (addToGlobalFeed.awaitCustom(savedSearch) is AddToSourceFeed.Result.TooMany) {
                _events.send(Event.TooManyFeeds)
            }
        }
    }

    fun deleteFeed(feed: FeedSavedSearch) {
        viewModelScope.launchIO { deleteFeed.await(feed.id) }
    }

    fun moveFeed(feed: FeedSavedSearch, newIndex: Int) {
        viewModelScope.launchIO { reorderFeed.await(feed.id, newIndex) }
    }

    fun setLastUsedSource(sourceId: Long) {
        sourcePreferences.lastUsedSource.set(sourceId)
    }

    /** Komikku's list: enabled languages, not disabled, pinned first, then by language and name. */
    private fun enabledSources(): List<AnimeSource> {
        val languages = sourcePreferences.enabledLanguages.get()
        val pinned = sourcePreferences.pinnedSources.get()
        val disabled = sourcePreferences.disabledSources.get().mapNotNull { it.toLongOrNull() }.toSet()
        return sourceManager.getAll()
            .filter { it !is StubSource && it.lang in languages && it.id !in disabled }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { "(${it.lang}) ${it.name}" })
            .sortedBy { it.id.toString() !in pinned }
    }

    fun showDialog(dialog: Dialog) {
        state.update { it.copy(dialog = dialog) }
    }

    fun dismissDialog() {
        state.update { it.copy(dialog = null) }
    }

    sealed interface Dialog {
        data class AddFeed(val options: List<AnimeSource>) : Dialog
        data class AddFeedSearch(val source: AnimeSource, val options: List<SavedSearch?>) : Dialog
        data class CustomFeed(val source: AnimeSource, val filters: AnimeFilterList) : Dialog
        data class FeedActions(val row: FeedRow) : Dialog
        data class DeleteFeed(val feed: FeedSavedSearch) : Dialog
    }

    sealed interface Event {
        data object FailedFetchingSources : Event
        data object TooManyFeeds : Event
    }

    @Immutable
    data class State(
        /** Null until the feed has been read once. */
        val rows: List<FeedRow>? = null,
        val results: Map<Long, SearchItemResult> = emptyMap(),
        val refreshing: Boolean = false,
        val mergeChildIds: Set<Long> = emptySet(),
        val dialog: Dialog? = null,
    ) {
        val isLoading: Boolean
            get() = rows == null
    }
}

/** A row of the Feed tab. [savedSearch] null is the source's own Latest (or Popular) row. */
data class FeedRow(
    val feed: FeedSavedSearch,
    val savedSearch: SavedSearch?,
    val source: AnimeSource?,
    val title: String,
    val subtitle: String,
)
// <-- AM (KOMIKKU_BROWSE)
