package eu.kanade.presentation.browse

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import aniyomi.domain.source.model.BrowseDisplayMode
import aniyomi.ui.browse.scroller.ScrollerSession
import eu.kanade.presentation.browse.components.BrowseSourceComfortableGrid
import eu.kanade.presentation.browse.components.BrowseSourceCompactGrid
import eu.kanade.presentation.browse.components.BrowseSourceList
import eu.kanade.presentation.browse.components.BrowseSourceScroller
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.util.formattedMessage
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.network.SourceBudgetExceededException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.domain.anime.model.Anime
import tachiyomi.domain.library.model.LibraryDisplayMode
import tachiyomi.domain.source.model.StubSource
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.screens.EmptyScreenAction
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.source.local.LocalSource
import kotlin.time.Duration
import kotlin.time.TimeSource

@Composable
fun BrowseSourceContent(
    source: AnimeSource?,
    animeList: LazyPagingItems<StateFlow<Anime>>,
    columns: GridCells,
    // AY -->
    entries: Int = 0,
    topBarHeight: Int = 0,
    // <-- AY
    // AM (BROWSE_SCROLLER)
    displayMode: BrowseDisplayMode,
    snackbarHostState: SnackbarHostState,
    contentPadding: PaddingValues,
    onWebViewClick: () -> Unit,
    onHelpClick: () -> Unit,
    onLocalSourceHelpClick: () -> Unit,
    onAnimeClick: (Anime) -> Unit,
    onAnimeLongClick: (Anime) -> Unit,
    // AM (DOUBLE_TAP_QUEUE): null on the screens that pick a migration target,
    // where queueing a result means nothing - and where a non-null handler
    // would make every tap wait out the double-tap timeout for nothing.
    onAnimeDoubleClick: ((Anime) -> Unit)? = null,
    // AM (MERGED_SOURCES): ids of results that already belong to a merged
    // entry in the library. Defaulted so the screens that pick a migration
    // target, where merge membership says nothing useful, need not supply it.
    mergeChildIds: Set<Long> = emptySet(),
    // AM (BROWSE_SELECTION): defaulted for the same reason - a migration
    // target picker has nothing to select across.
    selection: Set<Long> = emptySet(),
    // AM (BROWSE_SCROLLER): the scroller needs to know whether a row tap
    // means "select" or nothing at all - unlike the grids, it does not treat a
    // row tap as "open". Defaulted for the screens that pick a migration
    // target, which have no selection mode.
    selectionMode: Boolean = false,
    // AM (BROWSE_SCROLLER): used only by the scroller, whose cards carry their
    // own add-to-library button.
    onAnimeFavoriteClick: ((Anime) -> Unit)? = null,
    // AM (BROWSE_SCROLLER_CARD_ACTIONS): the scroller's card actions - the
    // category dialog behind a long press on its add-to-library button, and
    // the entry screen's tag and creator searches on its header and footer.
    // Used by no other layout, and null on the screens that pick a migration
    // target, where none of the three has anywhere to go.
    onAnimeFavoriteLongClick: ((Anime) -> Unit)? = null,
    onTagSearch: ((String) -> Unit)? = null,
    onTagGlobalSearch: ((String) -> Unit)? = null,
    onCreatorSearch: ((String) -> Unit)? = null,
    // AM (BROWSE_SCROLLER): the settled item in the scroller layout, for
    // whoever wants to act on it. Ignored by every other layout.
    onActiveIndexChange: (Int) -> Unit = {},
    // AM (A_A_RUN_NEEDS_THE_USER_TO_HAVE_GONE_PAST_IT): the entry the user has
    // settled on, which is what tells coverage which pages they have gone past
    // rather than merely loaded. Defaulted for the screens that pick a
    // migration target, whose walks record nothing.
    onEntryReached: (Long) -> Unit = {},
    // AM (SCROLLER_CARD_ACTIONS_ROW): used only by the scroller, whose cards
    // carry a WebView button. Null on the screens that pick a migration target.
    onAnimeWebViewClick: ((Anime) -> Unit)? = null,
    // AM (A_SEARCH_IS_A_PAGE): the scroller feed of a page over another of its
    // source. Null for the source's own.
    ownFeed: ScrollerSession.FeedKey? = null,
) {
    val context = LocalContext.current

    val errorState = animeList.loadState.refresh.takeIf { it is LoadState.Error }
        ?: animeList.loadState.append.takeIf { it is LoadState.Error }

    val getErrorMessage: (LoadState.Error) -> String = { state ->
        with(context) { state.error.formattedMessage }
    }

    // AM (A_A_BUDGET_WAIT_COUNTS_ITSELF_DOWN) -->
    // A budget refusal is a wait, not a failure, and the two do not belong in
    // the same piece of UI. The retry button it used to get was wrong twice
    // over: it offered the user a job - press this again in some number of
    // seconds you have to time yourself - for a permit that comes back on its
    // own, and it sat there indefinitely, so a listing the user was mid-scroll
    // through kept a bar across the bottom of it until they dismissed it.
    //
    // So the notice says how long and then fades, and the walk resumes itself
    // when the window has passed. "Still on said extension" is this effect's
    // own lifetime: leaving the screen disposes it and cancels the wait, which
    // is the point - a retry fired at a source the user has walked away from is
    // a request spent on nothing, which is what the budget is for.
    val budgetError = (errorState as? LoadState.Error)?.error as? SourceBudgetExceededException

    // AM (A_A_BUDGET_NOTICE_IS_FOR_WHAT_IS_WATCHED) -->
    // Whether the layout is scrolled to the end of what is loaded - see
    // ListingEndEffect. Per listing, so a new one starts out not there.
    var atListingEnd by remember(animeList) { mutableStateOf(false) }
    // <-- AM (A_A_BUDGET_NOTICE_IS_FOR_WHAT_IS_WATCHED)

    LaunchedEffect(budgetError) {
        if (budgetError != null) {
            // AM (A_A_BUDGET_NOTICE_IS_FOR_WHAT_IS_WATCHED): from here rather
            // than from when the notice shows, so a notice shown part way
            // through the window names what is left of it.
            val refusedAt = TimeSource.Monotonic.markNow()
            // Shown and waited on at the same time, not one after the other: the
            // notice's own fade is unrelated to the window, and awaiting it
            // first would add its few seconds to a wait that is already over.
            launch {
                // AM (A_A_BUDGET_NOTICE_IS_FOR_WHAT_IS_WATCHED) -->
                // Only once the refusal is in the way of what the user is
                // watching. An append is asked for well ahead of the end and,
                // under hide-viewed, in chains, so most refusals land while
                // there is still listing left to scroll and the retry below
                // fills it in before the user gets there - a notice about
                // those is a notice about nothing they can see. The listing
                // itself refused (refresh), or the user arriving at the end
                // while the window is still running, are the two cases where
                // the wait is theirs. Cancelled with the effect, so a retry
                // that lands first means no notice at all.
                snapshotFlow { animeList.loadState.refresh is LoadState.Error || atListingEnd }
                    .first { it }
                val remaining = (budgetError.retryIn - refusedAt.elapsedNow()).coerceAtLeast(Duration.ZERO)
                // <-- AM (A_A_BUDGET_NOTICE_IS_FOR_WHAT_IS_WATCHED)
                snackbarHostState.showSnackbar(
                    message = with(context) {
                        SourceBudgetExceededException(budgetError.sourceId, remaining).formattedMessage
                    },
                    duration = SnackbarDuration.Short,
                )
            }
            delay(budgetError.retryIn)
            // Not reset(): the window has genuinely passed, so the permit is
            // there to be taken. reset() is for a continue the user asked for
            // in spite of the budget, and using it here would hand the next
            // walk a fresh allowance it has not waited for.
            animeList.retry()
        }
    }
    // <-- AM (A_A_BUDGET_WAIT_COUNTS_ITSELF_DOWN)

    LaunchedEffect(errorState) {
        // AM (A_A_BUDGET_WAIT_COUNTS_ITSELF_DOWN): the budget's own notice is
        // above, and a second indefinite bar offering a retry would contradict
        // it.
        if (animeList.itemCount > 0 && errorState != null && errorState is LoadState.Error &&
            budgetError == null
        ) {
            val result = snackbarHostState.showSnackbar(
                message = getErrorMessage(errorState),
                actionLabel = context.stringResource(MR.strings.action_retry),
                duration = SnackbarDuration.Indefinite,
            )
            when (result) {
                SnackbarResult.Dismissed -> snackbarHostState.currentSnackbarData?.dismiss()
                SnackbarResult.ActionPerformed -> animeList.retry()
            }
        }
    }

    if (
        animeList.itemCount == 0 &&
        (
            animeList.loadState.refresh is LoadState.Loading ||
                animeList.loadState.append is LoadState.Loading ||
                animeList.loadState.prepend is LoadState.Loading
        )
    ) {
        // Paging can expose an empty item snapshot before a successful page
        // insertion. That is still loading, not an empty source.
        LoadingScreen(Modifier.padding(contentPadding))
        return
    }

    if (animeList.itemCount == 0) {
        EmptyScreen(
            modifier = Modifier.padding(contentPadding),
            message = when (errorState) {
                is LoadState.Error -> getErrorMessage(errorState)
                else -> stringResource(MR.strings.no_results_found)
            },
            actions = if (source is LocalSource) {
                listOf(
                    EmptyScreenAction(
                        stringRes = MR.strings.local_source_help_guide,
                        icon = Icons.AutoMirrored.Outlined.HelpOutline,
                        onClick = onLocalSourceHelpClick,
                    ),
                )
            } else {
                listOfNotNull(
                    // AM (A_A_BUDGET_WAIT_COUNTS_ITSELF_DOWN): no retry button
                    // while a window is being waited out - the effect above
                    // takes that walk itself once it has passed, and a button
                    // beside the countdown would only let the user spend a
                    // request on another refusal.
                    EmptyScreenAction(
                        stringRes = MR.strings.action_retry,
                        icon = Icons.Outlined.Refresh,
                        onClick = animeList::refresh,
                    ).takeIf { budgetError == null },
                    EmptyScreenAction(
                        stringRes = MR.strings.action_open_in_web_view,
                        icon = Icons.Outlined.Public,
                        onClick = onWebViewClick,
                    ),
                    EmptyScreenAction(
                        stringRes = MR.strings.label_help,
                        icon = Icons.AutoMirrored.Outlined.HelpOutline,
                        onClick = onHelpClick,
                    ),
                )
            },
        )

        return
    }

    // AM (BROWSE_SCROLLER) -->
    if (displayMode == BrowseDisplayMode.Scroller) {
        BrowseSourceScroller(
            animeList = animeList,
            source = source,
            // AM (MERGED_SOURCES)
            mergeChildIds = mergeChildIds,
            contentPadding = contentPadding,
            onAnimeClick = onAnimeClick,
            onAnimeLongClick = onAnimeLongClick,
            // AM (DOUBLE_TAP_QUEUE)
            onAnimeDoubleClick = onAnimeDoubleClick,
            // AM (BROWSE_SELECTION)
            selection = selection,
            selectionMode = selectionMode,
            onAnimeFavoriteClick = onAnimeFavoriteClick,
            // AM (BROWSE_SCROLLER_CARD_ACTIONS) -->
            onAnimeFavoriteLongClick = onAnimeFavoriteLongClick,
            onTagSearch = onTagSearch,
            onTagGlobalSearch = onTagGlobalSearch,
            onCreatorSearch = onCreatorSearch,
            // <-- AM (BROWSE_SCROLLER_CARD_ACTIONS)
            onActiveIndexChange = onActiveIndexChange,
            // AM (A_A_RUN_NEEDS_THE_USER_TO_HAVE_GONE_PAST_IT)
            onEntryReached = onEntryReached,
            // AM (A_A_BUDGET_NOTICE_IS_FOR_WHAT_IS_WATCHED)
            onEndReachedChange = { atListingEnd = it },
            // AM (SCROLLER_CARD_ACTIONS_ROW)
            onAnimeWebViewClick = onAnimeWebViewClick,
            // AM (A_SEARCH_IS_A_PAGE)
            ownFeed = ownFeed,
        )
        return
    }

    when (displayMode.standard) {
        LibraryDisplayMode.ComfortableGrid -> {
            BrowseSourceComfortableGrid(
                animeList = animeList,
                // AM (MERGED_SOURCES)
                mergeChildIds = mergeChildIds,
                columns = columns,
                contentPadding = contentPadding,
                onAnimeClick = onAnimeClick,
                onAnimeLongClick = onAnimeLongClick,
                // AM (DOUBLE_TAP_QUEUE)
                onAnimeDoubleClick = onAnimeDoubleClick,
                // AM (BROWSE_SELECTION)
                selection = selection,
                // AM (A_A_RUN_NEEDS_THE_USER_TO_HAVE_GONE_PAST_IT)
                onEntryReached = onEntryReached,
                // AM (A_A_BUDGET_NOTICE_IS_FOR_WHAT_IS_WATCHED)
                onEndReachedChange = { atListingEnd = it },
            )
        }
        LibraryDisplayMode.List -> {
            BrowseSourceList(
                animeList = animeList,
                // AM (MERGED_SOURCES)
                mergeChildIds = mergeChildIds,
                // AY -->
                entries = entries,
                topBarHeight = topBarHeight,
                // <-- AY
                contentPadding = contentPadding,
                onAnimeClick = onAnimeClick,
                onAnimeLongClick = onAnimeLongClick,
                // AM (DOUBLE_TAP_QUEUE)
                onAnimeDoubleClick = onAnimeDoubleClick,
                // AM (BROWSE_SELECTION)
                selection = selection,
                // AM (A_A_RUN_NEEDS_THE_USER_TO_HAVE_GONE_PAST_IT)
                onEntryReached = onEntryReached,
                // AM (A_A_BUDGET_NOTICE_IS_FOR_WHAT_IS_WATCHED)
                onEndReachedChange = { atListingEnd = it },
            )
        }
        LibraryDisplayMode.CompactGrid, LibraryDisplayMode.CoverOnlyGrid -> {
            BrowseSourceCompactGrid(
                animeList = animeList,
                // AM (MERGED_SOURCES)
                mergeChildIds = mergeChildIds,
                columns = columns,
                contentPadding = contentPadding,
                onAnimeClick = onAnimeClick,
                onAnimeLongClick = onAnimeLongClick,
                // AM (DOUBLE_TAP_QUEUE)
                onAnimeDoubleClick = onAnimeDoubleClick,
                // AM (BROWSE_SELECTION)
                selection = selection,
                // AM (A_A_RUN_NEEDS_THE_USER_TO_HAVE_GONE_PAST_IT)
                onEntryReached = onEntryReached,
                // AM (A_A_BUDGET_NOTICE_IS_FOR_WHAT_IS_WATCHED)
                onEndReachedChange = { atListingEnd = it },
            )
        }
    }
    // <-- AM (BROWSE_SCROLLER)
}

@Composable
internal fun MissingSourceScreen(
    source: StubSource,
    navigateUp: () -> Unit,
) {
    Scaffold(
        topBar = { scrollBehavior ->
            AppBar(
                title = source.name,
                navigateUp = navigateUp,
                scrollBehavior = scrollBehavior,
            )
        },
    ) { paddingValues ->
        EmptyScreen(
            message = stringResource(MR.strings.source_not_installed, source.toString()),
            modifier = Modifier.padding(paddingValues),
        )
    }
}
