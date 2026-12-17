// AM (KOMIKKU_BROWSE) -->
package eu.kanade.tachiyomi.ui.browse.feed

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.browse.FeedAddDialog
import eu.kanade.presentation.browse.FeedAddSearchDialog
import eu.kanade.presentation.browse.FeedCustomSetupSheet
import eu.kanade.presentation.browse.FeedOrderItem
import eu.kanade.presentation.browse.FeedOrderList
import eu.kanade.presentation.browse.FeedScreen
import eu.kanade.presentation.browse.components.FeedActionsDialog
import eu.kanade.presentation.browse.components.SourceFeedDeleteDialog
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.TabContent
import eu.kanade.tachiyomi.ui.anime.AnimeScreen
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreen
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceViewModel.Listing
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import tachiyomi.i18n.MR
import tachiyomi.i18n.animiru.AMMR
import tachiyomi.presentation.core.i18n.stringResource

/** Komikku's Feed tab of Browse. */
@Composable
fun feedTab(): TabContent {
    val navigator = LocalNavigator.currentOrThrow
    val viewModel = metroViewModel<FeedViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    var showingFeedOrder by rememberSaveable { mutableStateOf(false) }

    return TabContent(
        titleRes = AMMR.strings.am_feed,
        actions = if (showingFeedOrder) {
            listOf(
                AppBar.Action(
                    title = stringResource(AMMR.strings.am_action_sort_feed),
                    icon = Icons.Outlined.Close,
                    iconTint = MaterialTheme.colorScheme.primary,
                    onClick = { showingFeedOrder = false },
                ),
            )
        } else {
            listOf(
                AppBar.Action(
                    title = stringResource(MR.strings.action_add),
                    icon = Icons.Outlined.Add,
                    onClick = viewModel::openAddDialog,
                ),
                AppBar.Action(
                    title = stringResource(AMMR.strings.am_action_sort_feed),
                    icon = Icons.Outlined.SwapVert,
                    onClick = { showingFeedOrder = true },
                ),
            )
        },
        content = { contentPadding, snackbarHostState ->
            // Komikku refreshes the feed whenever the tab comes back, except when it comes back from a
            // screen opened over it (an entry, a listing). Which of the two a return is gets decided when
            // the tab leaves: if the navigator's stack grew, something was opened over it.
            DisposableEffect(Unit) {
                if (viewModel.leftForPushedScreen) {
                    viewModel.leftForPushedScreen = false
                } else {
                    viewModel.refresh(fromPull = false)
                }
                val depthWhenShown = navigator.items.size
                onDispose {
                    viewModel.leftForPushedScreen = navigator.items.size > depthWhenShown
                }
            }

            BackHandler(enabled = showingFeedOrder) { showingFeedOrder = false }

            Crossfade(targetState = showingFeedOrder, label = "feed_order_crossfade") { ordering ->
                if (ordering) {
                    FeedOrderList(
                        items = state.rows.orEmpty().map {
                            FeedOrderItem(key = "feed-${it.feed.id}", title = it.title, feed = it.feed)
                        },
                        isLoading = state.isLoading,
                        contentPadding = contentPadding,
                        onClickDelete = { viewModel.showDialog(FeedViewModel.Dialog.DeleteFeed(it)) },
                        onChangeOrder = viewModel::moveFeed,
                    )
                } else {
                    FeedScreen(
                        state = state,
                        contentPadding = contentPadding,
                        getAnime = { viewModel.getAnime(it) },
                        onClickRow = { row ->
                            val source = row.source
                            if (source != null) {
                                viewModel.setLastUsedSource(source.id)
                                val savedSearchId = row.savedSearch?.id
                                navigator.push(
                                    when {
                                        savedSearchId != null -> BrowseSourceScreen(
                                            sourceId = source.id,
                                            listingQuery = null,
                                            savedSearch = savedSearchId,
                                        )
                                        source.supportsLatest -> BrowseSourceScreen(source.id, Listing.Latest.query)
                                        else -> BrowseSourceScreen(source.id, Listing.Popular.query)
                                    },
                                )
                            }
                        },
                        onLongClickRow = { viewModel.showDialog(FeedViewModel.Dialog.FeedActions(it)) },
                        onClickAnime = { navigator.push(AnimeScreen(it.id, true)) },
                        onLongClickAnime = { navigator.push(AnimeScreen(it.id, true)) },
                        onRefresh = { viewModel.refresh(fromPull = true) },
                    )
                }
            }

            val onDismissRequest = viewModel::dismissDialog
            when (val dialog = state.dialog) {
                is FeedViewModel.Dialog.AddFeed -> {
                    FeedAddDialog(
                        sources = dialog.options,
                        onDismiss = onDismissRequest,
                        onClickAdd = { source ->
                            onDismissRequest()
                            if (source != null) viewModel.openAddSearchDialog(source)
                        },
                    )
                }
                is FeedViewModel.Dialog.AddFeedSearch -> {
                    FeedAddSearchDialog(
                        source = dialog.source,
                        savedSearches = dialog.options,
                        onDismiss = onDismissRequest,
                        onClickAdd = { source, savedSearch ->
                            viewModel.createFeed(source, savedSearch)
                            onDismissRequest()
                        },
                        onClickCustom = viewModel::openCustomFeedDialog,
                    )
                }
                is FeedViewModel.Dialog.CustomFeed -> {
                    FeedCustomSetupSheet(
                        filters = dialog.filters,
                        onDismissRequest = onDismissRequest,
                        onReset = viewModel::resetCustomFeedFilters,
                        onUpdate = viewModel::setCustomFeedFilters,
                        onAdd = { name, query ->
                            viewModel.createCustomFeed(dialog.source, name, query, dialog.filters)
                        },
                    )
                }
                is FeedViewModel.Dialog.FeedActions -> {
                    FeedActionsDialog(
                        title = dialog.row.title,
                        onDismissRequest = onDismissRequest,
                        onClickDelete = { viewModel.showDialog(FeedViewModel.Dialog.DeleteFeed(dialog.row.feed)) },
                    )
                }
                is FeedViewModel.Dialog.DeleteFeed -> {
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

            val internalErrString = stringResource(MR.strings.internal_error)
            val tooManyFeedsString = stringResource(AMMR.strings.am_too_many_in_feed)
            LaunchedEffect(Unit) {
                viewModel.events.collectLatest { event ->
                    when (event) {
                        FeedViewModel.Event.FailedFetchingSources ->
                            launch { snackbarHostState.showSnackbar(internalErrString) }
                        FeedViewModel.Event.TooManyFeeds ->
                            launch { snackbarHostState.showSnackbar(tooManyFeedsString) }
                    }
                }
            }
        },
    )
}
// <-- AM (KOMIKKU_BROWSE)
