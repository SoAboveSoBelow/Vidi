package aniyomi.ui.browse.scroller

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
// AM (A_THE_WATCHED_CARD_IS_THE_ANCHOR) -->
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
// <-- AM (A_THE_WATCHED_CARD_IS_THE_ANCHOR)

// AM (ENTRY_SCROLLER) -->
/**
 * Scrolls [index] to the middle of the scrollable area.
 *
 * `scrollToItem` puts an item's top edge at the top of that area, which for a
 * feed is the wrong place: a card is the thing being watched, not the next
 * thing in a list, and the one being watched belongs in the middle.
 *
 * The middle of the SCROLLABLE AREA rather than of the screen - viewport
 * start and end offsets already account for the list's content padding, so
 * whatever the screen puts above the feed (a top bar, an entry's cover and
 * description) is excluded instead of pushing the card low.
 *
 * Two steps, because a feed's cards are not all the same height and an item's
 * height is only known once it is laid out: scroll it to the top, then read
 * its size and nudge it down by half the space left over. The second step is
 * a scroll of a few hundred px with the item already composed, so there is
 * nothing to load and nothing to see between them.
 */
suspend fun LazyListState.centreItem(index: Int) {
    scrollToItem(index)
    val info = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return
    val leftOver = (layoutInfo.viewportEndOffset - layoutInfo.viewportStartOffset) - info.size
    if (leftOver > 0) scrollBy(-(leftOver / 2).toFloat())
}

/** The same, for a feed drawn into a grid - see [LazyListState.centreItem]. */
suspend fun LazyGridState.centreItem(index: Int) {
    scrollToItem(index)
    val info = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return
    val leftOver = (layoutInfo.viewportEndOffset - layoutInfo.viewportStartOffset) - info.size.height
    if (leftOver > 0) scrollBy(-(leftOver / 2).toFloat())
}
// <-- AM (ENTRY_SCROLLER)

// AM (A_THE_WATCHED_CARD_IS_THE_ANCHOR) -->
/**
 * Which viewport the feed's layout has been anchored to its watched card for.
 *
 * A feed's selection rule - whichever card covers the most of the viewport -
 * answers "which card is the user looking at" only while the layout is the one
 * the user scrolled. A change of viewport breaks that without anyone scrolling:
 * the activity handles rotation itself (configChanges), so the list survives
 * and keeps its first visible item and offset, while every card's height is
 * its clip's shape at the NEW width. The card that was centred is then
 * somewhere else, a neighbour covers the most pixels, the rule elects it, and
 * the card being watched is paused for one nobody chose.
 *
 * The card being watched is the one fact that does not change on rotation, so
 * it is the anchor: on a new viewport the feed puts that card back in the
 * middle, and the selection rule is not consulted until it has. State rather
 * than a timing window - the rule waits for [isAnchored], which turns over on
 * the frame the re-centre lands, however long that takes.
 *
 * Keyed on the viewport's WIDTH, because width is the input every card's
 * geometry is computed from (its clip's shape at the screen's width), and so
 * the only change that moves cards under a user who did not scroll. A height
 * change - the keyboard, a bar showing or hiding - resizes no card; re-centring
 * on it would pull the feed away from a user mid-scroll.
 */
class ScrollerViewportAnchor {
    private var anchoredWidth by mutableIntStateOf(0)

    /** Whether the layout at [viewportWidth] has been anchored to the watched card. */
    fun isAnchored(viewportWidth: Int): Boolean = viewportWidth == anchoredWidth

    internal fun anchored(viewportWidth: Int) {
        anchoredWidth = viewportWidth
    }
}

/**
 * Re-centres the watched card whenever [listState]'s viewport changes, and
 * reports to [anchor] once it has.
 *
 * [watchedIndex] is the card's index in the list's own terms, leading items
 * included, or -1 for none - in which case there is nothing to restore and the
 * new viewport is simply recorded.
 */
@Composable
fun ScrollerViewportAnchorEffect(
    listState: LazyListState,
    anchor: ScrollerViewportAnchor,
    watchedIndex: () -> Int,
) {
    val currentWatchedIndex by rememberUpdatedState(watchedIndex)
    LaunchedEffect(listState, anchor) {
        snapshotFlow { listState.layoutInfo.viewportSize.width }
            .filter { it > 0 }
            .distinctUntilChanged()
            .collectLatest { width ->
                val index = currentWatchedIndex()
                if (index >= 0) listState.centreItem(index)
                anchor.anchored(width)
            }
    }
}

/** The same, for a feed drawn into a grid - see the list version. */
@Composable
fun ScrollerViewportAnchorEffect(
    gridState: LazyGridState,
    anchor: ScrollerViewportAnchor,
    watchedIndex: () -> Int,
) {
    val currentWatchedIndex by rememberUpdatedState(watchedIndex)
    LaunchedEffect(gridState, anchor) {
        snapshotFlow { gridState.layoutInfo.viewportSize.width }
            .filter { it > 0 }
            .distinctUntilChanged()
            .collectLatest { width ->
                val index = currentWatchedIndex()
                if (index >= 0) gridState.centreItem(index)
                anchor.anchored(width)
            }
    }
}
// <-- AM (A_THE_WATCHED_CARD_IS_THE_ANCHOR)
