// AM (KOMIKKU_BROWSE) -->
package eu.kanade.presentation.browse

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallExtendedFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Modifier
import eu.kanade.presentation.browse.components.FeedOrderListItem
import eu.kanade.presentation.browse.components.GlobalSearchCardRow
import eu.kanade.presentation.browse.components.GlobalSearchErrorResultItem
import eu.kanade.presentation.browse.components.GlobalSearchLoadingResultItem
import eu.kanade.presentation.browse.components.GlobalSearchResultItem
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.presentation.components.AppBarTitle
import eu.kanade.presentation.components.SearchToolbar
import eu.kanade.tachiyomi.ui.browse.source.feed.SourceFeedRow
import eu.kanade.tachiyomi.ui.browse.source.feed.SourceFeedViewModel
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.SearchItemResult
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import tachiyomi.domain.anime.model.Anime
import tachiyomi.domain.source.model.FeedSavedSearch
import tachiyomi.i18n.MR
import tachiyomi.i18n.animiru.AMMR
import tachiyomi.presentation.core.components.ScrollbarLazyColumn
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.components.material.topSmallPaddingValues
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.presentation.core.util.plus

/** Komikku's source feed: a search toolbar over the source's rows, and a Filter / Saved Searches button. */
@Composable
fun SourceFeedScreen(
    name: String,
    state: SourceFeedViewModel.State,
    getAnime: @Composable (Anime) -> State<Anime>,
    onFabClick: () -> Unit,
    onClickRow: (SourceFeedRow) -> Unit,
    onLongClickRow: (SourceFeedRow.Saved) -> Unit,
    onClickAnime: (Anime) -> Unit,
    onLongClickAnime: (Anime) -> Unit,
    onChangeSearchQuery: (String?) -> Unit,
    onSearch: (String) -> Unit,
    navigateUp: () -> Unit,
    onWebViewClick: (() -> Unit)?,
    onToggleIncognito: (() -> Unit)?,
    onSettingsClick: (() -> Unit)?,
    onSortFeedClick: (() -> Unit)?,
) {
    Scaffold(
        topBar = { scrollBehavior ->
            SearchToolbar(
                titleContent = { AppBarTitle(name) },
                searchQuery = state.searchQuery,
                onChangeSearchQuery = onChangeSearchQuery,
                onSearch = onSearch,
                navigateUp = navigateUp,
                onClickCloseSearch = navigateUp,
                scrollBehavior = scrollBehavior,
                placeholderText = stringResource(MR.strings.action_search_hint),
                actions = {
                    AppBarActions(
                        actions = buildList {
                            onWebViewClick?.let {
                                add(
                                    AppBar.Action(
                                        title = stringResource(MR.strings.action_web_view),
                                        icon = Icons.Outlined.Public,
                                        onClick = it,
                                    ),
                                )
                            }
                            onToggleIncognito?.let {
                                add(
                                    AppBar.OverflowAction(
                                        title = stringResource(MR.strings.pref_incognito_mode),
                                        onClick = it,
                                        isChecked = state.incognito,
                                    ),
                                )
                            }
                            onSortFeedClick?.let {
                                add(
                                    AppBar.OverflowAction(
                                        title = stringResource(AMMR.strings.am_action_sort_feed),
                                        onClick = it,
                                    ),
                                )
                            }
                            onSettingsClick?.let {
                                add(
                                    AppBar.OverflowAction(
                                        title = stringResource(MR.strings.label_settings),
                                        onClick = it,
                                    ),
                                )
                            }
                        },
                    )
                },
            )
        },
        floatingActionButton = {
            SmallExtendedFloatingActionButton(
                text = {
                    Text(
                        text = if (state.filters.isNotEmpty()) {
                            stringResource(MR.strings.action_filter)
                        } else {
                            stringResource(AMMR.strings.am_saved_searches)
                        },
                    )
                },
                icon = { Icon(Icons.Outlined.FilterList, contentDescription = null) },
                onClick = onFabClick,
            )
        },
    ) { paddingValues ->
        Crossfade(targetState = state.isLoading, label = "source_feed") { isLoading ->
            if (isLoading) {
                LoadingScreen()
            } else {
                SourceFeedList(
                    rows = state.rows.orEmpty(),
                    results = state.results,
                    mergeChildIds = state.mergeChildIds,
                    paddingValues = paddingValues,
                    getAnime = getAnime,
                    onClickRow = onClickRow,
                    onLongClickRow = onLongClickRow,
                    onClickAnime = onClickAnime,
                    onLongClickAnime = onLongClickAnime,
                )
            }
        }
    }
}

@Composable
private fun SourceFeedList(
    rows: List<SourceFeedRow>,
    results: Map<String, SearchItemResult>,
    mergeChildIds: Set<Long>,
    paddingValues: PaddingValues,
    getAnime: @Composable (Anime) -> State<Anime>,
    onClickRow: (SourceFeedRow) -> Unit,
    onLongClickRow: (SourceFeedRow.Saved) -> Unit,
    onClickAnime: (Anime) -> Unit,
    onLongClickAnime: (Anime) -> Unit,
) {
    ScrollbarLazyColumn(
        contentPadding = paddingValues + topSmallPaddingValues,
    ) {
        items(rows, key = { "source-feed-${it.key}" }) { row ->
            GlobalSearchResultItem(
                modifier = Modifier.animateItem(),
                title = row.title(),
                subtitle = null,
                onClick = { onClickRow(row) },
                onLongClick = (row as? SourceFeedRow.Saved)?.let { saved -> { onLongClickRow(saved) } },
            ) {
                when (val result = results[row.key]) {
                    null, SearchItemResult.Loading -> GlobalSearchLoadingResultItem()
                    is SearchItemResult.Error -> GlobalSearchErrorResultItem(message = result.throwable.message)
                    is SearchItemResult.Success -> if (result.isEmpty) {
                        GlobalSearchErrorResultItem(message = stringResource(MR.strings.no_results_found))
                    } else {
                        GlobalSearchCardRow(
                            titles = result.result,
                            getAnime = getAnime,
                            mergeChildIds = mergeChildIds,
                            onClick = onClickAnime,
                            onLongClick = onLongClickAnime,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SourceFeedRow.title(): String = when (this) {
    SourceFeedRow.Latest -> stringResource(MR.strings.latest)
    SourceFeedRow.Popular -> stringResource(MR.strings.browse)
    is SourceFeedRow.Saved -> savedSearch.name
}

/** Komikku's sort-feeds screen for a source feed: its saved-search rows, dragged into order or deleted. */
@Composable
fun SourceFeedOrderScreen(
    rows: List<SourceFeedRow.Saved>,
    isLoading: Boolean,
    onClickDelete: (FeedSavedSearch) -> Unit,
    onChangeOrder: (FeedSavedSearch, Int) -> Unit,
    navigateUp: () -> Unit,
) {
    Scaffold(
        topBar = { scrollBehavior ->
            AppBar(
                title = stringResource(AMMR.strings.am_action_sort_feed),
                navigateUp = navigateUp,
                scrollBehavior = scrollBehavior,
            )
        },
    ) { paddingValues ->
        FeedOrderList(
            items = rows.map { FeedOrderItem(key = it.key, title = it.savedSearch.name, feed = it.feed) },
            isLoading = isLoading,
            contentPadding = paddingValues,
            onClickDelete = onClickDelete,
            onChangeOrder = onChangeOrder,
        )
    }
}

/** A feed row as the sort-feeds list shows it. */
data class FeedOrderItem(val key: String, val title: String, val feed: FeedSavedSearch)

/**
 * The sort-feeds list shared by the source feed and the Feed tab: drag a row by its handle to move
 * it, or delete it.
 */
@Composable
fun FeedOrderList(
    items: List<FeedOrderItem>,
    isLoading: Boolean,
    contentPadding: PaddingValues,
    onClickDelete: (FeedSavedSearch) -> Unit,
    onChangeOrder: (FeedSavedSearch, Int) -> Unit,
) {
    when {
        isLoading -> LoadingScreen(Modifier.padding(contentPadding))
        items.isEmpty() -> EmptyScreen(
            stringRes = MR.strings.empty_screen,
            modifier = Modifier.padding(contentPadding),
        )
        else -> {
            val lazyListState = rememberLazyListState()
            // Moved locally while dragging and reported as it happens; refreshed from the
            // database only between drags, so a write landing mid-drag does not snap it back.
            val itemsState = remember { items.toMutableStateList() }
            val reorderableState = rememberReorderableLazyListState(lazyListState, contentPadding) { from, to ->
                val item = itemsState.removeAt(from.index)
                itemsState.add(to.index, item)
                onChangeOrder(item.feed, to.index)
            }

            LaunchedEffect(items) {
                if (!reorderableState.isAnyItemDragging) {
                    itemsState.clear()
                    itemsState.addAll(items)
                }
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                state = lazyListState,
                contentPadding = contentPadding +
                    topSmallPaddingValues +
                    PaddingValues(horizontal = MaterialTheme.padding.medium),
                verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
            ) {
                items(items = itemsState, key = { it.key }) { item ->
                    ReorderableItem(reorderableState, item.key) {
                        FeedOrderListItem(
                            modifier = Modifier.animateItem(),
                            title = item.title,
                            onDelete = { onClickDelete(item.feed) },
                        )
                    }
                }
            }
        }
    }
}

// <-- AM (KOMIKKU_BROWSE)
