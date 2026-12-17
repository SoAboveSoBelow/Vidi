// AM (KOMIKKU_BROWSE) -->
package eu.kanade.presentation.browse

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.browse.components.GlobalSearchCardRow
import eu.kanade.presentation.browse.components.GlobalSearchErrorResultItem
import eu.kanade.presentation.browse.components.GlobalSearchLoadingResultItem
import eu.kanade.presentation.browse.components.GlobalSearchResultItem
import eu.kanade.presentation.browse.components.SourceIcon
import eu.kanade.presentation.components.AlertDialog
import eu.kanade.presentation.components.SourcesSearchBox
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.source.getNameForAnimeInfo
import eu.kanade.tachiyomi.ui.browse.feed.FeedRow
import eu.kanade.tachiyomi.ui.browse.feed.FeedViewModel
import eu.kanade.tachiyomi.ui.browse.source.browse.SourceFilterDialog
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.SearchItemResult
import tachiyomi.domain.anime.model.Anime
import tachiyomi.domain.source.model.SavedSearch
import tachiyomi.domain.source.model.Source
import tachiyomi.i18n.MR
import tachiyomi.i18n.animiru.AMMR
import tachiyomi.presentation.core.components.ScrollbarLazyColumn
import tachiyomi.presentation.core.components.material.PullRefresh
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.components.material.topSmallPaddingValues
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.presentation.core.util.plus

/** Komikku's Feed tab: one row of covers per feed entry, pulled down to refresh. */
@Composable
fun FeedScreen(
    state: FeedViewModel.State,
    contentPadding: PaddingValues,
    getAnime: @Composable (Anime) -> State<Anime>,
    onClickRow: (FeedRow) -> Unit,
    onLongClickRow: (FeedRow) -> Unit,
    onClickAnime: (Anime) -> Unit,
    onLongClickAnime: (Anime) -> Unit,
    onRefresh: () -> Unit,
) {
    val rows = state.rows
    when {
        rows == null -> LoadingScreen(Modifier.padding(contentPadding))
        rows.isEmpty() -> EmptyScreen(
            stringRes = AMMR.strings.am_feed_tab_empty,
            modifier = Modifier.padding(contentPadding),
        )
        else -> {
            val isLoadingRows = state.results.values.any { it == SearchItemResult.Loading }
            PullRefresh(
                // Shown for a pull the user made, until every row it started has loaded.
                refreshing = state.refreshing,
                enabled = !isLoadingRows,
                onRefresh = onRefresh,
                indicatorPadding = contentPadding,
            ) {
                ScrollbarLazyColumn(
                    contentPadding = contentPadding + topSmallPaddingValues,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(items = rows, key = { "feed-${it.feed.id}" }) { row ->
                        GlobalSearchResultItem(
                            modifier = Modifier.animateItem(),
                            title = row.title,
                            subtitle = row.subtitle,
                            onClick = { onClickRow(row) },
                            onLongClick = { onLongClickRow(row) },
                        ) {
                            when (val result = state.results[row.feed.id]) {
                                null, SearchItemResult.Loading -> GlobalSearchLoadingResultItem()
                                is SearchItemResult.Error ->
                                    GlobalSearchErrorResultItem(message = result.throwable.message)
                                is SearchItemResult.Success -> if (result.isEmpty) {
                                    GlobalSearchErrorResultItem(message = stringResource(MR.strings.no_results_found))
                                } else {
                                    GlobalSearchCardRow(
                                        titles = result.result,
                                        getAnime = getAnime,
                                        mergeChildIds = state.mergeChildIds,
                                        onClick = onClickAnime,
                                        onLongClick = onLongClickAnime,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Komikku's first add-to-feed step: pick a source, with the source search box over the list. */
@Composable
fun FeedAddDialog(
    sources: List<AnimeSource>,
    onDismiss: () -> Unit,
    onClickAdd: (AnimeSource?) -> Unit,
) {
    val searchState = rememberTextFieldState()
    val query = searchState.text.toString()
    val sourceList = sources.filter { source ->
        if (query.isBlank()) return@filter true
        query.split(",").any {
            val input = it.trim()
            if (input.isEmpty()) return@any false
            source.name.contains(input, ignoreCase = true) || source.id == input.toLongOrNull()
        }
    }
    var selected by remember { mutableStateOf<AnimeSource?>(null) }

    BackHandler(enabled = query.isNotBlank()) { searchState.clearText() }

    AlertDialog(
        title = { Text(text = stringResource(AMMR.strings.am_feed)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                SourcesSearchBox(
                    state = searchState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = MaterialTheme.padding.small),
                )
                sourceList.forEach { source ->
                    RadioRow(selected = selected?.id == source.id, onClick = { selected = source }) {
                        SourceIcon(
                            source = Source(
                                id = source.id,
                                lang = source.lang,
                                name = source.name,
                                supportsLatest = source.supportsLatest,
                                isStub = false,
                            ),
                        )
                        Spacer(modifier = Modifier.width(MaterialTheme.padding.extraSmall))
                        Text(text = source.getNameForAnimeInfo(), maxLines = 1)
                    }
                }
            }
        },
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = { onClickAdd(selected) }) {
                Text(text = stringResource(MR.strings.action_ok))
            }
        },
    )
}

/**
 * Komikku's second step: the source's Latest (Popular when it has none), or one of its saved
 * searches - with a custom row, set up from scratch, offered under the source's own listing.
 */
@Composable
fun FeedAddSearchDialog(
    source: AnimeSource,
    savedSearches: List<SavedSearch?>,
    onDismiss: () -> Unit,
    onClickAdd: (AnimeSource, SavedSearch?) -> Unit,
    onClickCustom: (AnimeSource) -> Unit,
) {
    var selected by remember { mutableStateOf<AddChoice?>(null) }
    val ownListing = stringResource(if (source.supportsLatest) MR.strings.latest else MR.strings.popular)
    AlertDialog(
        title = { Text(text = source.name) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                savedSearches.forEachIndexed { index, savedSearch ->
                    val choice = AddChoice.Option(index)
                    RadioRow(selected = selected == choice, onClick = { selected = choice }) {
                        Text(text = savedSearch?.name ?: ownListing, maxLines = 1)
                    }
                    // The source's own listing is the first option; the custom row goes under it.
                    if (savedSearch == null) {
                        RadioRow(selected = selected == AddChoice.Custom, onClick = { selected = AddChoice.Custom }) {
                            Text(text = stringResource(AMMR.strings.am_feed_custom), maxLines = 1)
                        }
                    }
                }
            }
        },
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                onClick = {
                    when (val choice = selected) {
                        is AddChoice.Option -> onClickAdd(source, savedSearches[choice.index])
                        AddChoice.Custom -> onClickCustom(source)
                        null -> Unit
                    }
                },
                enabled = selected != null,
            ) {
                Text(text = stringResource(MR.strings.action_ok))
            }
        },
    )
}

private sealed interface AddChoice {
    data class Option(val index: Int) : AddChoice
    data object Custom : AddChoice
}

/**
 * A custom row's setup: the source's filter sheet, with the row's name and an optional search
 * above the filters. The row runs that search with those filters as its one request.
 */
@Composable
fun FeedCustomSetupSheet(
    filters: AnimeFilterList,
    onDismissRequest: () -> Unit,
    onReset: () -> Unit,
    onUpdate: (AnimeFilterList) -> Unit,
    onAdd: (name: String, query: String) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    SourceFilterDialog(
        onDismissRequest = onDismissRequest,
        filters = filters,
        onReset = onReset,
        onFilter = { onAdd(name, query) },
        onUpdate = onUpdate,
        header = {
            Column(
                modifier = Modifier.padding(
                    horizontal = MaterialTheme.padding.medium,
                    vertical = MaterialTheme.padding.small,
                ),
                verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(text = stringResource(MR.strings.name)) },
                    placeholder = { Text(text = stringResource(AMMR.strings.am_save_search_hint)) },
                )
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                    placeholder = { Text(text = stringResource(MR.strings.action_search_hint)) },
                )
            }
        },
        confirmLabel = stringResource(MR.strings.action_add),
        confirmEnabled = name.isNotBlank(),
    )
}

@Composable
private fun RadioRow(
    selected: Boolean,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(48.dp)
            .clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(MaterialTheme.padding.extraSmall))
        content()
    }
}
// <-- AM (KOMIKKU_BROWSE)
