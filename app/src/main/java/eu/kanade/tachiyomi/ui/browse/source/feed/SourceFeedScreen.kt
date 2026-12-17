// AM (KOMIKKU_BROWSE) -->
package eu.kanade.tachiyomi.ui.browse.source.feed

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.zacsweers.metrox.viewmodel.assistedMetroViewModel
import eu.kanade.core.util.ifSourcesLoaded
import eu.kanade.presentation.browse.MissingSourceScreen
import eu.kanade.presentation.browse.SourceFeedOrderScreen
import eu.kanade.presentation.browse.SourceFeedScreen
import eu.kanade.presentation.browse.components.FeedActionsDialog
import eu.kanade.presentation.browse.components.SourceFeedAddDialog
import eu.kanade.presentation.browse.components.SourceFeedDeleteDialog
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.ui.anime.AnimeScreen
import eu.kanade.tachiyomi.ui.browse.extension.details.SourcePreferencesScreen
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreen
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceViewModel.Listing
import eu.kanade.tachiyomi.ui.browse.source.browse.SourceFilterDialog
import eu.kanade.tachiyomi.ui.webview.WebViewScreen
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.flow.collectLatest
import tachiyomi.domain.source.model.StubSource
import tachiyomi.i18n.animiru.AMMR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.LoadingScreen

/** Where tapping a source lands when "Replace latest button" is on, as in Komikku. */
class SourceFeedScreen(val sourceId: Long) : Screen() {

    @Composable
    override fun Content() {
        if (!ifSourcesLoaded()) {
            LoadingScreen()
            return
        }

        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val viewModel = assistedMetroViewModel<SourceFeedViewModel, SourceFeedViewModel.Factory> {
            create(sourceId = sourceId)
        }
        val state by viewModel.state.collectAsStateWithLifecycle()
        val source = viewModel.source

        if (source is StubSource) {
            MissingSourceScreen(source = source, navigateUp = navigator::pop)
            return
        }

        var showingFeedOrder by rememberSaveable { mutableStateOf(false) }
        BackHandler(enabled = showingFeedOrder) { showingFeedOrder = false }

        Crossfade(targetState = showingFeedOrder, label = "feed_order_crossfade") { ordering ->
            if (ordering) {
                SourceFeedOrderScreen(
                    rows = state.savedSearchRows,
                    isLoading = state.isLoading,
                    onClickDelete = { viewModel.showDialog(SourceFeedViewModel.Dialog.DeleteFeed(it)) },
                    onChangeOrder = viewModel::moveFeed,
                    navigateUp = { showingFeedOrder = false },
                )
            } else {
                SourceFeedScreen(
                    name = source.name,
                    state = state,
                    getAnime = { viewModel.getAnime(it) },
                    onFabClick = { viewModel.showDialog(SourceFeedViewModel.Dialog.Filter) },
                    onClickRow = { row ->
                        navigator.push(
                            when (row) {
                                SourceFeedRow.Latest -> BrowseSourceScreen(sourceId, Listing.Latest.query)
                                SourceFeedRow.Popular -> BrowseSourceScreen(sourceId, Listing.Popular.query)
                                is SourceFeedRow.Saved ->
                                    BrowseSourceScreen(sourceId, listingQuery = null, savedSearch = row.savedSearch.id)
                            },
                        )
                    },
                    onLongClickRow = { viewModel.showDialog(SourceFeedViewModel.Dialog.FeedActions(it)) },
                    onClickAnime = { navigator.push(AnimeScreen(it.id, true)) },
                    onLongClickAnime = { navigator.push(AnimeScreen(it.id, true)) },
                    onChangeSearchQuery = viewModel::search,
                    onSearch = { query ->
                        navigator.push(BrowseSourceScreen(sourceId, query.takeIf { it.isNotBlank() }))
                    },
                    navigateUp = navigator::pop,
                    onWebViewClick = (source as? AnimeHttpSource)?.let { httpSource ->
                        {
                            navigator.push(
                                WebViewScreen(
                                    url = httpSource.getHomeUrl(),
                                    initialTitle = httpSource.name,
                                    sourceId = httpSource.id,
                                ),
                            )
                        }
                    },
                    onToggleIncognito = viewModel::toggleIncognito,
                    onSettingsClick = { navigator.push(SourcePreferencesScreen(sourceId)) }
                        .takeIf { source is ConfigurableAnimeSource },
                    onSortFeedClick = { showingFeedOrder = true }
                        .takeIf { state.savedSearchRows.isNotEmpty() },
                )
            }
        }

        val onDismissRequest = viewModel::dismissDialog
        when (val dialog = state.dialog) {
            SourceFeedViewModel.Dialog.Filter -> {
                SourceFilterDialog(
                    onDismissRequest = onDismissRequest,
                    filters = state.filters,
                    onReset = viewModel::resetFilters,
                    onFilter = {
                        viewModel.onFilter { query, filtersJson ->
                            navigator.push(BrowseSourceScreen(sourceId, query, filtersJson = filtersJson))
                        }
                    },
                    onUpdate = viewModel::setFilters,
                    savedSearches = state.savedSearches,
                    onSavedSearch = { savedSearch ->
                        onDismissRequest()
                        navigator.push(BrowseSourceScreen(sourceId, listingQuery = null, savedSearch = savedSearch.id))
                    },
                    onSavedSearchLongClick = viewModel::requestAddToFeed,
                    savedSearchesLabel = stringResource(AMMR.strings.am_saved_searches_add_feed),
                )
            }
            is SourceFeedViewModel.Dialog.AddFeed -> {
                SourceFeedAddDialog(
                    onDismissRequest = onDismissRequest,
                    name = dialog.savedSearch.name,
                    addFeed = {
                        viewModel.addToFeed(dialog.savedSearch)
                        onDismissRequest()
                    },
                )
            }
            is SourceFeedViewModel.Dialog.FeedActions -> {
                FeedActionsDialog(
                    title = dialog.row.savedSearch.name,
                    onDismissRequest = onDismissRequest,
                    onClickDelete = {
                        viewModel.showDialog(SourceFeedViewModel.Dialog.DeleteFeed(dialog.row.feed))
                    },
                )
            }
            is SourceFeedViewModel.Dialog.DeleteFeed -> {
                SourceFeedDeleteDialog(
                    onDismissRequest = onDismissRequest,
                    deleteFeed = {
                        viewModel.deleteFeed(dialog.feed)
                        onDismissRequest()
                    },
                )
            }
            null -> Unit
        }

        LaunchedEffect(Unit) {
            viewModel.events.collectLatest { event ->
                when (event) {
                    SourceFeedViewModel.Event.TooManyFeeds -> context.toast(AMMR.strings.am_too_many_in_feed)
                }
            }
        }
    }
}
// <-- AM (KOMIKKU_BROWSE)
