package eu.kanade.tachiyomi.ui.browse.source.browse

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Favorite
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import aniyomi.ui.browse.scroller.ScrollerSession
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.zacsweers.metrox.viewmodel.assistedMetroViewModel
import eu.kanade.core.util.ifSourcesLoaded
import eu.kanade.presentation.anime.DuplicateAnimeDialog
import eu.kanade.presentation.browse.BrowseSourceContent
import eu.kanade.presentation.browse.MissingSourceScreen
import eu.kanade.presentation.browse.components.BrowseSourceSelectionBottomBar
import eu.kanade.presentation.browse.components.BrowseSourceSelectionToolbar
import eu.kanade.presentation.browse.components.BrowseSourceToolbar
// AM (BROWSE_PAGE_COUNTER) -->
import eu.kanade.presentation.browse.components.BrowsePageCounter
import eu.kanade.presentation.browse.components.GoToPageDialog
// <-- AM (BROWSE_PAGE_COUNTER)
import eu.kanade.presentation.browse.components.SavedSearchCreateDialog
import eu.kanade.presentation.browse.components.SavedSearchDeleteDialog
import eu.kanade.presentation.category.components.ChangeCategoryDialog
import eu.kanade.presentation.queue.AddToQueueDialog
import eu.kanade.presentation.util.AssistContentScreen
import eu.kanade.presentation.util.Screen
// AM (SCROLLER_CARD_ACTIONS_ROW)
import eu.kanade.domain.anime.model.toSAnime
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.data.queue.QueueFillJob
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.ui.anime.AnimeScreen
import eu.kanade.tachiyomi.ui.browse.extension.details.SourcePreferencesScreen
import eu.kanade.tachiyomi.ui.browse.migration.season.MigrateSeasonSelectScreen
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceViewModel.Listing
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalSearchScreen
import eu.kanade.tachiyomi.ui.category.CategoryScreen
import eu.kanade.tachiyomi.ui.webview.WebViewScreen
import mihon.feature.migration.dialog.MigrateAnimeDialog
import mihon.presentation.core.util.collectAsLazyPagingItems
import tachiyomi.core.common.Constants
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.domain.anime.model.Anime
import tachiyomi.domain.source.model.SavedSearch
import tachiyomi.domain.source.model.StubSource
import tachiyomi.i18n.MR
import tachiyomi.i18n.animiru.AMMR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.source.local.LocalSource

// AM (A_SEARCH_IS_A_PAGE)
/**
 * One listing of a source: popular, latest or a search.
 *
 * A search made from a listing is another of these on top of it rather than
 * something else shown in its place, so back returns to the listing before with
 * its pages and position still there, the way it returns from an entry.
 *
 * Not a data class: two pages of the same listing are two pages, and the screen
 * transition tells them apart by equality.
 */
class BrowseSourceScreen(
    val sourceId: Long,
    private val listingQuery: String?,
    // AM (KOMIKKU_BROWSE): what a source feed opens a listing with, beside a plain query.
    private val savedSearch: Long? = null,
    private val filtersJson: String? = null,
    // AM (A_SEARCH_IS_A_PAGE)
    private val tag: String? = null,
) : Screen(), AssistContentScreen {

    private var assistUrl: String? = null

    // AM (A_SEARCH_IS_A_PAGE) -->
    /** The filters this listing is of, for a search made from an entry opened from it. */
    private var searchFilters: String? = null

    /** A search for [query] from an entry of this listing. */
    fun pageFor(query: String) = BrowseSourceScreen(sourceId, query, filtersJson = searchFilters)

    /** [name]'s tag search from an entry of this listing, or null where this listing is it. */
    fun pageForTag(name: String): BrowseSourceScreen? =
        BrowseSourceScreen(sourceId, listingQuery = null, tag = name).takeUnless { name.equals(tag, ignoreCase = true) }
    // <-- AM (A_SEARCH_IS_A_PAGE)

    override fun onProvideAssistUrl() = assistUrl

    @Composable
    override fun Content() {
        if (!ifSourcesLoaded()) {
            LoadingScreen()
            return
        }

        val viewModel = assistedMetroViewModel<BrowseSourceViewModel, BrowseSourceViewModel.Factory> {
            create(
                sourceId = sourceId,
                listingQuery = listingQuery,
                // AM (KOMIKKU_BROWSE)
                initialSavedSearchId = savedSearch,
                initialFiltersJson = filtersJson,
                // AM (A_SEARCH_IS_A_PAGE)
                initialTag = tag,
            )
        }
        val state by viewModel.state.collectAsState()

        val navigator = LocalNavigator.currentOrThrow
        val navigateUp: () -> Unit = {
            when {
                // AM (BROWSE_SELECTION): the selection goes before the search
                // query for the same reason the query goes before the pop -
                // back undoes the most recent thing the user put on screen.
                state.selectionMode -> viewModel.clearSelection()
                !state.isUserQuery && state.toolbarQuery != null -> viewModel.setToolbarQuery(null)
                else -> navigator.pop()
            }
        }

        // AM (A_SEARCH_IS_A_PAGE) -->
        LaunchedEffect(state.listing) { searchFilters = viewModel.openedFilters }

        // Opens a page on top of this one, which is left as it was opened. Null
        // is a search for what is already here, which loads it again.
        val openPage: (BrowseSourceScreen?) -> Unit = { page ->
            viewModel.restoreOpened()
            if (page != null) navigator.pushListing(page) else viewModel.jumpToPage(1)
        }
        val openSearch: (String?) -> Unit = { query ->
            openPage(
                viewModel.nextSearch(query)?.let {
                    BrowseSourceScreen(sourceId, it.query, filtersJson = it.filtersJson)
                },
            )
        }
        val openListing: (Listing) -> Unit = { listing ->
            if (state.listing == listing) {
                viewModel.resetFilters()
            } else {
                openPage(BrowseSourceScreen(sourceId, listing.query))
            }
        }
        val openSavedSearch: (SavedSearch) -> Unit = { search ->
            openPage(
                BrowseSourceScreen(sourceId, listingQuery = null, savedSearch = search.id)
                    .takeUnless { (state.listing as? Listing.Search)?.savedSearchId == search.id },
            )
        }

        // A page over another of the same source plays through a feed of its
        // own. The two are both on screen while one replaces the other, and with
        // one feed between them the page leaving let go of the other's players.
        val ownFeed = remember(viewModel) {
            ScrollerSession.FeedKey.Source(sourceId, page = key)
                .takeIf {
                    navigator.items.takeWhile { it.key != key }
                        .any { it is BrowseSourceScreen && it.sourceId == sourceId }
                }
                ?.also(viewModel::useFeed)
        }
        // <-- AM (A_SEARCH_IS_A_PAGE)

        // AM (BROWSE_SELECTION)
        BackHandler(enabled = state.selectionMode, onBack = viewModel::clearSelection)

        if (viewModel.source is StubSource) {
            MissingSourceScreen(
                source = viewModel.source,
                navigateUp = navigateUp,
            )
            return
        }

        // AM (PLAYBACK_QUEUE)
        val context = LocalContext.current
        val haptic = LocalHapticFeedback.current
        val uriHandler = LocalUriHandler.current
        val snackbarHostState = remember { SnackbarHostState() }

        val onHelpClick = { uriHandler.openUri(LocalSource.HELP_URL) }
        val onWebViewClick = f@{
            val source = viewModel.source as? AnimeHttpSource ?: return@f
            navigator.push(
                WebViewScreen(
                    url = source.getHomeUrl(),
                    initialTitle = source.name,
                    sourceId = source.id,
                ),
            )
        }

        LaunchedEffect(viewModel.source) {
            assistUrl = (viewModel.source as? AnimeHttpSource)?.getHomeUrl()
        }

        // AY -->
        var topBarHeight by remember { mutableIntStateOf(0) }
        // <-- AY
        Scaffold(
            topBar = {
                Column(
                    modifier = Modifier
                        .background(MaterialTheme.colorScheme.surface)
                        .pointerInput(Unit) {}
                        // AY -->
                        .onSizeChanged { topBarHeight = it.height },
                    // <-- AY
                ) {
                    // AM (BROWSE_SELECTION): swapped inside the Column rather
                    // than replacing it, so the measured top bar height the
                    // list sizes itself against stays one measurement.
                    if (state.selectionMode) {
                        BrowseSourceSelectionToolbar(
                            selectedCount = state.selection.size,
                            onClickUnselectAll = viewModel::clearSelection,
                        )
                        return@Column
                    }

                    BrowseSourceToolbar(
                        searchQuery = state.toolbarQuery,
                        onSearchQueryChange = viewModel::setToolbarQuery,
                        source = viewModel.source,
                        displayMode = viewModel.displayMode,
                        onDisplayModeChange = { viewModel.displayMode = it },
                        // AM (BROWSE_HIDE_VIEWED)
                        hideViewed = viewModel.hideViewed,
                        onHideViewedChange = { viewModel.hideViewed = it },
                        // AM (BROWSE_PAGE_COUNTER)
                        showPageCounter = viewModel.showPageCounter,
                        onShowPageCounterChange = { viewModel.showPageCounter = it },
                        navigateUp = navigateUp,
                        onWebViewClick = onWebViewClick,
                        onHelpClick = onHelpClick,
                        onSettingsClick = { navigator.push(SourcePreferencesScreen(sourceId)) },
                        // AM (A_SEARCH_IS_A_PAGE)
                        onSearch = openSearch,
                    )

                    // AM (BROWSE_PAGE_COUNTER) -->
                    // The counter is pinned at the row's end, outside the
                    // scroll, so a long run of saved searches scrolls under it
                    // rather than pushing it off screen.
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Row(
                            modifier = Modifier
                                // AM (BROWSE_PAGE_COUNTER)
                                .weight(1f)
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = MaterialTheme.padding.small),
                            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                        ) {
                            FilterChip(
                                selected = state.listing == Listing.Popular,
                                // AM (A_SEARCH_IS_A_PAGE)
                                onClick = { openListing(Listing.Popular) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Outlined.Favorite,
                                        contentDescription = null,
                                        modifier = Modifier
                                            .size(FilterChipDefaults.IconSize),
                                    )
                                },
                                label = {
                                    Text(text = stringResource(MR.strings.popular))
                                },
                            )
                            if (viewModel.source.supportsLatest) {
                                FilterChip(
                                    selected = state.listing == Listing.Latest,
                                    // AM (A_SEARCH_IS_A_PAGE)
                                    onClick = { openListing(Listing.Latest) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Outlined.NewReleases,
                                            contentDescription = null,
                                            modifier = Modifier
                                                .size(FilterChipDefaults.IconSize),
                                        )
                                    },
                                    label = {
                                        Text(text = stringResource(MR.strings.latest))
                                    },
                                )
                            }
                            if (state.filters.isNotEmpty()) {
                                FilterChip(
                                    // AM (KOMIKKU_BROWSE): a listing opened from a saved search
                                    // selects that search's chip instead.
                                    selected = (state.listing as? Listing.Search)
                                        ?.let { it.savedSearchId == null } == true,
                                    onClick = viewModel::openFilterSheet,
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Outlined.FilterList,
                                            contentDescription = null,
                                            modifier = Modifier
                                                .size(FilterChipDefaults.IconSize),
                                        )
                                    },
                                    label = {
                                        Text(text = stringResource(MR.strings.action_filter))
                                    },
                                )
                            }
                            // AM (KOMIKKU_BROWSE) -->
                            state.savedSearches.forEach { savedSearch ->
                                FilterChip(
                                    selected = (state.listing as? Listing.Search)?.savedSearchId == savedSearch.id,
                                    // AM (A_SEARCH_IS_A_PAGE)
                                    onClick = { openSavedSearch(savedSearch) },
                                    label = {
                                        Text(text = savedSearch.name)
                                    },
                                )
                            }
                            // <-- AM (KOMIKKU_BROWSE)
                        }
                        if (viewModel.showPageCounter) {
                            val currentPage by viewModel.currentPage.collectAsState()
                            BrowsePageCounter(
                                page = currentPage,
                                onClick = { viewModel.setDialog(BrowseSourceViewModel.Dialog.GoToPage) },
                                modifier = Modifier.padding(end = MaterialTheme.padding.small),
                            )
                        }
                    }
                    // <-- AM (BROWSE_PAGE_COUNTER)

                    HorizontalDivider()
                }
            },
            // AM (BROWSE_SELECTION) -->
            bottomBar = {
                BrowseSourceSelectionBottomBar(
                    visible = state.selectionMode,
                    onChangeCategoryClicked = viewModel::openChangeCategoryDialog,
                    onMergeClicked = viewModel::mergeSelection.takeIf { state.selection.size >= 2 },
                    // AM (PLAYBACK_QUEUE): the worker is started from here
                    // rather than the ViewModel, which has no Context.
                    onAddToQueueClicked = {
                        viewModel.addSelectionToQueue { QueueFillJob.start(context) }
                    },
                )
            },
            // <-- AM (BROWSE_SELECTION)
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        ) { paddingValues ->
            BrowseSourceContent(
                source = viewModel.source,
                animeList = viewModel.animePagerFlowFlow.collectAsLazyPagingItems(),
                columns = viewModel.getColumnsPreference(LocalConfiguration.current.orientation),
                // AY -->
                entries = viewModel.getColumnsPreferenceForCurrentOrientation(LocalConfiguration.current.orientation),
                topBarHeight = topBarHeight,
                // <-- AY
                displayMode = viewModel.displayMode,
                // AM (BROWSE_SCROLLER)
                selectionMode = state.selectionMode,
                onAnimeFavoriteClick = viewModel::toggleFavorite,
                // AM (BROWSE_SCROLLER_CARD_ACTIONS) -->
                onAnimeFavoriteLongClick = { anime -> viewModel.openChangeCategoryDialog(anime) },
                // AM (A_SEARCH_IS_A_PAGE)
                onTagSearch = { openPage(pageForTag(it)) },
                ownFeed = ownFeed,
                onTagGlobalSearch = { navigator.push(GlobalSearchScreen(it)) },
                onCreatorSearch = { navigator.push(GlobalSearchScreen(it)) },
                // <-- AM (BROWSE_SCROLLER_CARD_ACTIONS)
                snackbarHostState = snackbarHostState,
                contentPadding = paddingValues,
                onWebViewClick = onWebViewClick,
                onHelpClick = { uriHandler.openUri(Constants.URL_HELP) },
                onLocalSourceHelpClick = onHelpClick,
                // AM (BROWSE_SELECTION) -->
                // Long press selects instead of adding to the library; the
                // library actions moved to the selection's own bottom bar, so
                // they apply to one entry or twenty through one path.
                onAnimeClick = { anime ->
                    if (state.selectionMode) {
                        viewModel.toggleSelection(anime)
                    } else {
                        navigator.push(AnimeScreen(anime.id, true))
                    }
                },
                onAnimeLongClick = { anime ->
                    viewModel.toggleSelection(anime)
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                },
                // AM (DOUBLE_TAP_QUEUE) -->
                // Queues the result outright.
                //
                // AM (BROWSE_SELECTION_TAP_LAG_FIX): null while a selection is
                // running, rather than a handler that checks the mode and does
                // nothing. combinedClickable cannot know a second tap is not
                // coming, so ANY non-null handler makes every single tap wait
                // out the double-tap timeout before it commits - and in
                // selection mode that tap is a checkbox, which is the gesture
                // being repeated the most. Dropping the handler drops the wait
                // with it; the bottom bar's own queue action is what acts on a
                // selection. The library's grids are wired the same way, which
                // is why they never had the lag (see LibraryContent).
                onAnimeDoubleClick = if (state.selectionMode) {
                    null
                } else {
                    { anime ->
                        viewModel.addAnimeToQueue(
                            anime = anime,
                            onRequestFill = {
                                QueueFillJob.start(context)
                                context.toast(AMMR.strings.am_action_added_to_queue)
                            },
                        )
                    }
                },
                // <-- AM (DOUBLE_TAP_QUEUE)
                selection = state.selection,
                // <-- AM (BROWSE_SELECTION)
                // AM (MERGED_SOURCES)
                mergeChildIds = state.mergeChildIds,
                // AM (A_A_RUN_NEEDS_THE_USER_TO_HAVE_GONE_PAST_IT)
                onEntryReached = viewModel::noteEntryReached,
                // AM (SCROLLER_CARD_ACTIONS_ROW): the entry's page, the one the
                // entry screen's own WebView button opens. Null for a source
                // with no pages (local), so its cards draw no button that would
                // do nothing.
                onAnimeWebViewClick = (viewModel.source as? AnimeHttpSource)?.let { source ->
                    f@{ anime: Anime ->
                        val url = runCatching { source.getAnimeUrl(anime.toSAnime()) }.getOrNull() ?: return@f
                        navigator.push(
                            WebViewScreen(
                                url = url,
                                initialTitle = anime.title,
                                sourceId = source.id,
                            ),
                        )
                    }
                },
            )
        }

        val onDismissRequest = { viewModel.setDialog(null) }
        when (val dialog = state.dialog) {
            is BrowseSourceViewModel.Dialog.Filter -> {
                SourceFilterDialog(
                    onDismissRequest = onDismissRequest,
                    filters = state.filters,
                    onReset = viewModel::resetFilters,
                    // AM (A_SEARCH_IS_A_PAGE)
                    onFilter = { openSearch(null) },
                    onUpdate = viewModel::setFilters,
                    // AM (KOMIKKU_BROWSE) -->
                    savedSearches = state.savedSearches,
                    onSave = { viewModel.setDialog(BrowseSourceViewModel.Dialog.SaveSearch) },
                    // AM (A_SEARCH_IS_A_PAGE)
                    onSavedSearch = openSavedSearch,
                    onSavedSearchLongClick = {
                        viewModel.setDialog(BrowseSourceViewModel.Dialog.DeleteSavedSearch(it))
                    },
                    // <-- AM (KOMIKKU_BROWSE)
                )
            }
            // AM (KOMIKKU_BROWSE) -->
            is BrowseSourceViewModel.Dialog.SaveSearch -> {
                SavedSearchCreateDialog(
                    onDismissRequest = onDismissRequest,
                    currentSavedSearches = state.savedSearches.map { it.name },
                    saveSearch = viewModel::saveSearch,
                )
            }
            is BrowseSourceViewModel.Dialog.DeleteSavedSearch -> {
                SavedSearchDeleteDialog(
                    onDismissRequest = onDismissRequest,
                    name = dialog.savedSearch.name,
                    deleteSavedSearch = { viewModel.deleteSavedSearch(dialog.savedSearch.id) },
                )
            }
            // <-- AM (KOMIKKU_BROWSE)
            // AM (BROWSE_PAGE_COUNTER) -->
            is BrowseSourceViewModel.Dialog.GoToPage -> {
                val currentPage by viewModel.currentPage.collectAsState()
                GoToPageDialog(
                    currentPage = currentPage,
                    onDismissRequest = onDismissRequest,
                    onGoToPage = viewModel::jumpToPage,
                )
            }
            // <-- AM (BROWSE_PAGE_COUNTER)
            // AM (QUEUE_WATCH_FILTER) -->
            is BrowseSourceViewModel.Dialog.AddToQueue -> {
                // AM (QUEUE_RESOLVE_ONCE)
                val mixed = dialog.sources.filter { it.hasMixedWatchState }
                AddToQueueDialog(
                    mixedCount = mixed.size,
                    mixedTitle = mixed.singleOrNull()?.anime?.title,
                    onAddUnwatched = {
                        viewModel.addQueueChoice(dialog.sources, unwatchedOnly = true) {
                            QueueFillJob.start(context)
                        }
                    },
                    onAddAll = {
                        viewModel.addQueueChoice(dialog.sources, unwatchedOnly = false) {
                            QueueFillJob.start(context)
                        }
                    },
                    onDismissRequest = onDismissRequest,
                )
            }
            // <-- AM (QUEUE_WATCH_FILTER)
            is BrowseSourceViewModel.Dialog.AddDuplicateAnime -> {
                DuplicateAnimeDialog(
                    duplicates = dialog.duplicates,
                    onDismissRequest = onDismissRequest,
                    onConfirm = { viewModel.addFavorite(dialog.anime) },
                    onOpenAnime = { navigator.push(AnimeScreen(it.id)) },
                    onMigrate = { viewModel.setDialog(BrowseSourceViewModel.Dialog.Migrate(dialog.anime, it)) },
                )
            }

            is BrowseSourceViewModel.Dialog.Migrate -> {
                MigrateAnimeDialog(
                    current = dialog.current,
                    target = dialog.target,
                    // Initiated from the context of [dialog.target] so we show [dialog.current].
                    onClickTitle = { navigator.push(AnimeScreen(dialog.current.id)) },
                    // AY -->
                    onClickSeasons = { navigator.push(MigrateSeasonSelectScreen(dialog.current, dialog.target)) },
                    // <-- AY
                    onDismissRequest = onDismissRequest,
                )
            }
            is BrowseSourceViewModel.Dialog.ChangeAnimeCategory -> {
                ChangeCategoryDialog(
                    initialSelection = dialog.initialSelection,
                    onDismissRequest = onDismissRequest,
                    onEditCategories = { navigator.push(CategoryScreen()) },
                    // AM (BROWSE_SELECTION): both lists, like the library
                    // screen passes them - exclude is what makes a mixed
                    // category clearable.
                    onConfirm = { include, exclude ->
                        viewModel.confirmCategorySelection(
                            dialog.animeList,
                            include,
                            exclude,
                            mergeAfter = dialog.mergeAfter,
                        )
                    },
                )
            }
            else -> {}
        }

        // AM (BROWSE_SELECTION_MERGE)
        LaunchedEffect(Unit) {
            viewModel.mergeResultEvent.collect { mergedId ->
                val message = if (mergedId == null) {
                    AMMR.strings.am_merge_failed
                } else {
                    AMMR.strings.am_merge_entry_merged
                }
                snackbarHostState.showSnackbar(context.stringResource(message))
            }
        }
    }
}

// AM (A_SEARCH_IS_A_PAGE) -->
/**
 * Pushes [screen] onto a trail of at most [MAX_LISTINGS] listings.
 *
 * Past that the second one goes, with whatever was opened from it: the first is
 * how the user got into the source and the rest are where they have been most
 * recently, so backing all the way out still ends where it began.
 */
fun Navigator.pushListing(screen: BrowseSourceScreen) {
    val listings = items.indices.filter { items[it] is BrowseSourceScreen }
    if (listings.size < MAX_LISTINGS) {
        push(screen)
    } else {
        replaceAll(items.subList(0, listings[1]) + items.subList(listings[2], items.size) + screen)
    }
}

/**
 * Each keeps every row it has loaded, which is what makes coming back to it
 * immediate, and nothing else of any size: the scroller's players are shared,
 * and a page that is not on screen draws nothing.
 */
private const val MAX_LISTINGS = 10
// <-- AM (A_SEARCH_IS_A_PAGE)
