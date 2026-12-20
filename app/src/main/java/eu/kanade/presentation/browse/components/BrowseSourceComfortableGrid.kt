package eu.kanade.presentation.browse.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
// AM (A_THE_FEED_KEEPS_ITS_PLACE)
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.dp
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import eu.kanade.presentation.library.components.AnimeComfortableGridItem
import eu.kanade.presentation.library.components.CommonAnimeItemDefaults
import kotlinx.coroutines.flow.StateFlow
import tachiyomi.domain.anime.model.Anime
import tachiyomi.domain.anime.model.AnimeCover
import tachiyomi.presentation.core.util.plus

@Composable
fun BrowseSourceComfortableGrid(
    animeList: LazyPagingItems<StateFlow<Anime>>,
    // AM (MERGED_SOURCES)
    mergeChildIds: Set<Long>,
    columns: GridCells,
    contentPadding: PaddingValues,
    onAnimeClick: (Anime) -> Unit,
    onAnimeLongClick: (Anime) -> Unit,
    // AM (DOUBLE_TAP_QUEUE)
    onAnimeDoubleClick: ((Anime) -> Unit)? = null,
    // AM (BROWSE_SELECTION)
    selection: Set<Long> = emptySet(),
    // AM (A_A_RUN_NEEDS_THE_USER_TO_HAVE_GONE_PAST_IT)
    onEntryReached: (Long) -> Unit = {},
    // AM (A_A_BUDGET_NOTICE_IS_FOR_WHAT_IS_WATCHED)
    onEndReachedChange: (Boolean) -> Unit = {},
) {
    // AM (A_THE_FEED_KEEPS_ITS_PLACE) -->
    // Hoisted so the grid keeps its place when the entries beneath it change -
    // see BrowseListingAnchor. The anchor is the top of the viewport here: a
    // grid has no notion of the entry being looked at the way the scroller
    // does.
    val gridState = rememberLazyGridState()
    val leadingItemCount = { if (animeList.loadState.prepend is LoadState.Loading) 1 else 0 }
    val anchorTrail = rememberAnchorTrail(
        animeList = animeList,
        firstVisibleItemIndex = { gridState.firstVisibleItemIndex },
        leadingItemCount = leadingItemCount,
        onEntryReached = onEntryReached,
    )
    RestoreListingAnchor(
        animeList = animeList,
        anchorTrail = anchorTrail,
        firstVisibleItemIndex = { gridState.firstVisibleItemIndex },
        leadingItemCount = leadingItemCount,
        scrollToItem = { index -> gridState.scrollToItem(index) },
    )
    // <-- AM (A_THE_FEED_KEEPS_ITS_PLACE)
    // AM (A_A_BUDGET_NOTICE_IS_FOR_WHAT_IS_WATCHED)
    ListingEndEffect(
        canScrollForward = { gridState.canScrollForward },
        onEndReachedChange = onEndReachedChange,
    )

    LazyVerticalGrid(
        state = gridState,
        columns = columns,
        contentPadding = contentPadding + PaddingValues(8.dp),
        verticalArrangement = Arrangement.spacedBy(CommonAnimeItemDefaults.GridVerticalSpacer),
        horizontalArrangement = Arrangement.spacedBy(CommonAnimeItemDefaults.GridHorizontalSpacer),
    ) {
        if (animeList.loadState.prepend is LoadState.Loading) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                BrowseSourceLoadingItem()
            }
        }

        items(count = animeList.itemCount) { index ->
            val anime by animeList[index]?.collectAsState() ?: return@items
            BrowseSourceComfortableGridItem(
                anime = anime,
                // AM (MERGED_SOURCES)
                inMerge = anime.id in mergeChildIds,
                onClick = { onAnimeClick(anime) },
                onLongClick = { onAnimeLongClick(anime) },
                // AM (DOUBLE_TAP_QUEUE)
                onDoubleClick = onAnimeDoubleClick?.let { handler -> { handler(anime) } },
                // AM (BROWSE_SELECTION)
                isSelected = anime.id in selection,
            )
        }

        if (animeList.loadState.refresh is LoadState.Loading || animeList.loadState.append is LoadState.Loading) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                BrowseSourceLoadingItem()
            }
        }
    }
}

@Composable
private fun BrowseSourceComfortableGridItem(
    anime: Anime,
    // AM (MERGED_SOURCES)
    inMerge: Boolean,
    onClick: () -> Unit = {},
    onLongClick: () -> Unit = onClick,
    // AM (DOUBLE_TAP_QUEUE)
    onDoubleClick: (() -> Unit)? = null,
    // AM (BROWSE_SELECTION)
    isSelected: Boolean = false,
) {
    AnimeComfortableGridItem(
        title = anime.title,
        coverData = AnimeCover(
            animeId = anime.id,
            sourceId = anime.source,
            isAnimeFavorite = anime.favorite,
            url = anime.thumbnailUrl,
            lastModified = anime.coverLastModified,
        ),
        // AM (MERGED_SOURCES): dimmed for a merge child too - the cover is
        // how the eye reads "already have this" while scrolling, and the
        // badge is what says in which sense.
        coverAlpha = if (anime.favorite || inMerge) {
            CommonAnimeItemDefaults.BrowseFavoriteCoverAlpha
        } else {
            1f
        },
        coverBadgeStart = {
            InLibraryBadge(enabled = anime.favorite)
            // AM (MERGED_SOURCES)
            InMergeBadge(enabled = !anime.favorite && inMerge)
        },
        onLongClick = onLongClick,
        onClick = onClick,
        // AM (DOUBLE_TAP_QUEUE)
        onDoubleClick = onDoubleClick,
        // AM (BROWSE_SELECTION)
        isSelected = isSelected,
    )
}
