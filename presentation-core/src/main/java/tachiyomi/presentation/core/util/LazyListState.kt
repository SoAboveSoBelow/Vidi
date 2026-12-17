package tachiyomi.presentation.core.util

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.distinctUntilChanged

fun LazyListState.shouldExpandFAB(): Boolean = lastScrolledBackward || !canScrollForward || !canScrollBackward

// AY -->
fun LazyGridState.shouldExpandFAB(): Boolean = lastScrolledBackward || !canScrollForward || !canScrollBackward
// <-- AY

// AM (KOMIKKU_BROWSE) -->
/**
 * Whether the list last moved towards its start, judged by whole items rather than pixels.
 *
 * Item granularity is the point: a pixel-level comparison flips on every small jitter of a
 * fling and makes anything bound to it (the floating source search box) flicker. Only a
 * change of first visible item counts as a direction.
 */
@Composable
fun LazyListState.isItemScrollingUp(initiallyVisible: Boolean = true): Boolean {
    var isScrollingUp by remember(this) { mutableStateOf(initiallyVisible) }

    LaunchedEffect(this) {
        var previousIndex = firstVisibleItemIndex
        snapshotFlow { firstVisibleItemIndex }
            .distinctUntilChanged()
            .collect { currentIndex ->
                // The first emission is the index the list started at, which is no movement.
                if (currentIndex == previousIndex) return@collect
                isScrollingUp = previousIndex > currentIndex
                previousIndex = currentIndex
            }
    }

    return isScrollingUp
}
// <-- AM (KOMIKKU_BROWSE)
