// AM (RECENTS) -->
package eu.kanade.tachiyomi.ui.recents

import android.content.Context
import androidx.compose.animation.graphics.res.animatedVectorResource
import androidx.compose.animation.graphics.res.rememberAnimatedVectorPainter
import androidx.compose.animation.graphics.vector.AnimatedImageVector
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.PlayCircleOutline
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import animiru.domain.player.service.PlayerPreferences
import aniyomi.domain.queue.interactor.GetQueueResumePoint
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.currentOrThrow
import cafe.adriel.voyager.navigator.tab.LocalTabNavigator
import cafe.adriel.voyager.navigator.tab.TabOptions
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.history.HistoryTopBar
import eu.kanade.presentation.updates.UpdatesBottomBar
import eu.kanade.presentation.updates.UpdatesTopBar
import eu.kanade.presentation.util.Tab
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.connection.discord.DiscordRPCService
import eu.kanade.tachiyomi.data.connection.discord.DiscordScreen
import eu.kanade.tachiyomi.ui.download.DownloadQueueScreen
import eu.kanade.tachiyomi.ui.history.HistoryHalfTab
import eu.kanade.tachiyomi.ui.history.HistoryViewModel
import eu.kanade.tachiyomi.ui.history.resumeLastEpisodeSeenEvent
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.player.PlayerMediaHolder
import eu.kanade.tachiyomi.ui.player.SessionKey
import eu.kanade.tachiyomi.ui.updates.AnimeUpdatesHalfTab
import eu.kanade.tachiyomi.ui.updates.UpdatesSettingsViewModel
import eu.kanade.tachiyomi.ui.updates.UpdatesViewModel
import eu.kanade.tachiyomi.ui.updates.openEpisode
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import mihon.app.di.appGraph
import mihon.feature.upcoming.UpcomingScreen
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.i18n.MR
import tachiyomi.i18n.animiru.AMMR
import tachiyomi.i18n.aniyomi.AYMR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource

data object RecentsTab : Tab {

    override val options: TabOptions
        @Composable
        get() {
            val isSelected = LocalTabNavigator.current.current.key == key
            val image = AnimatedImageVector.animatedVectorResource(R.drawable.anim_recents_enter)
            return TabOptions(
                index = 1u,
                title = stringResource(AMMR.strings.label_recent_recents),
                icon = rememberAnimatedVectorPainter(image, isSelected),
            )
        }

    override suspend fun onReselect(navigator: Navigator) {
        resumeLastEpisodeSeenEvent.send(Unit)
    }

    override suspend fun onReselectHold(navigator: Navigator) {
        navigator.push(DownloadQueueScreen)
    }

    private val switchToHistoryTabChannel = Channel<Unit>(1, BufferOverflow.DROP_OLDEST)

    fun showHistory() {
        switchToHistoryTabChannel.trySend(Unit)
    }

    @Composable
    override fun Content() {
        val context = LocalContext.current

        val historyViewModel = metroViewModel<HistoryViewModel>()
        // AM (RECENTS_FILTER_CHIP) -->
        val updatesViewModel = metroViewModel<UpdatesViewModel>()
        val updatesSettingsViewModel = metroViewModel<UpdatesSettingsViewModel>()
        // AM (TAB_HOLD) -->
        val snackbarHostState = SnackbarHostState()
        // <-- AM (TAB_HOLD)
        // AM (SUBTAB_SELECTION_PERSISTED) -->
        // Must survive Content() being disposed and recomposed fresh when a pushed
        // screen (e.g. AnimeScreen) is popped back to it - a plain remember would
        // silently reset this to its default (Updates) regardless of which sub-tab
        // was actually showing before, discarding that sub-tab's own scroll position
        // along with it. rememberPagerState is rememberSaveable-backed, so that holds.
        // <-- AM (SUBTAB_SELECTION_PERSISTED)
        // AM (RECENTS_SWIPE_PAGER) -->
        // Was a Crossfade driven by a separate showHistoryScreen boolean, so the
        // sub-tabs could only be switched via the chips. The pager's state is now
        // the single source of truth - chips, the showHistory() channel and swipes
        // all drive it, and the top/bottom bars derive from its currentPage.
        val pagerState = rememberPagerState(initialPage = RECENTS_PAGE_UPDATES) { RECENTS_PAGE_COUNT }
        val scope = rememberCoroutineScope()
        val showHistoryScreen = pagerState.currentPage == RECENTS_PAGE_HISTORY
        val updatesState by updatesViewModel.state.collectAsState()

        RecentsScaffold(
            showHistoryScreen = showHistoryScreen,
            shouldShowHistoryScreen = { showHistory ->
                scope.launch {
                    pagerState.animateScrollToPage(
                        if (showHistory) RECENTS_PAGE_HISTORY else RECENTS_PAGE_UPDATES,
                    )
                }
            },
            updatesViewModel = updatesViewModel,
            historyViewModel = historyViewModel,
            snackbarHostState = snackbarHostState,
        ) { contentPadding ->
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.Top,
                // Updates' selection mode owns the top/bottom bars (and hides the
                // home bottom nav) - swiping away mid-selection would leave that
                // state stranded on a page that's no longer showing.
                userScrollEnabled = !updatesState.selectionMode,
            ) { page ->
                when (page) {
                    RECENTS_PAGE_UPDATES ->
                        AnimeUpdatesHalfTab(updatesViewModel, updatesSettingsViewModel, contentPadding)
                    RECENTS_PAGE_HISTORY ->
                        HistoryHalfTab(historyViewModel, snackbarHostState, contentPadding)
                }
            }
        }

        LaunchedEffect(Unit) {
            switchToHistoryTabChannel.receiveAsFlow().collectLatest {
                pagerState.scrollToPage(RECENTS_PAGE_HISTORY)
            }
        }
        // <-- AM (RECENTS_SWIPE_PAGER)
        // <-- AM (RECENTS_FILTER_CHIP)

        LaunchedEffect(Unit) {
            // AM (DISCORD_RPC) -->
            with(DiscordRPCService) {
                discordScope.launchIO { setScreen(context.applicationContext, DiscordScreen.RECENTS) }
            }
            // <-- AM (DISCORD_RPC)
            (context as? MainActivity)?.ready = true
            // AM (TAB_HOLD) -->
            resumeLastEpisodeSeenEvent.receiveAsFlow().collectLatest {
                // AM (PLAYBACK_QUEUE)
                openResumePoint(context, historyViewModel.getResumePoint(), snackbarHostState)
            }
            // <-- AM (TAB_HOLD)
        }
    }
}

// AM (RECENTS_SWIPE_PAGER) -->
private const val RECENTS_PAGE_UPDATES = 0
private const val RECENTS_PAGE_HISTORY = 1
private const val RECENTS_PAGE_COUNT = 2
// <-- AM (RECENTS_SWIPE_PAGER)

// AM (PLAYBACK_QUEUE) -->
/**
 * Picks up where the user left off, from the reselect gesture.
 *
 * Took an Episode and launched on episode.animeId. A queue item records the
 * entry it was queued as, which for an episode of a merged entry is not the
 * entry that owns the episode, so the pair travels from the resume point
 * rather than being read back off the episode row - see
 * GetQueueResumePoint.ResumePoint and AnimeScreen.openEpisode()'s
 * targetAnimeId.
 */
internal suspend fun openResumePoint(
    context: Context,
    resumePoint: GetQueueResumePoint.ResumePoint?,
    snackbarHostState: SnackbarHostState,
) {
    val playerPreferences: PlayerPreferences = context.appGraph.playerPreferences
    val extPlayer = playerPreferences.alwaysUseExternalPlayer.get()
    // A session that is still loaded needs nothing worked out: what it is on
    // IS where the user left off, down to the live position, and it outranks
    // anything derived from stored progress - which lags it by a cadence tick
    // and, for an episode already past the seen threshold, can read as
    // finished while it is still on screen.
    val holder = PlayerMediaHolder.current
    val liveKey = holder?.takeIf { it.hasAdoptedPlayer }?.state?.value?.sessionKey as? SessionKey.Library
    val liveTarget = liveKey?.let {
        GetQueueResumePoint.ResumePoint(animeId = it.animeId, episodeId = it.episodeId)
    }
    val target = liveTarget ?: resumePoint
    if (target == null) {
        snackbarHostState.showSnackbar(context.stringResource(AYMR.strings.no_next_episode))
        return
    }
    // The same unpause the Continue button does, for the same reason and
    // through the same process-wide holder rather than an Intent extra - see
    // AnimeScreen.openEpisode()'s forceResume param. This gesture means
    // "resume", so a live session already sitting paused on exactly this
    // episode should play rather than just be brought back on screen.
    if (holder != null && liveKey == SessionKey.Library(target.animeId, target.episodeId)) {
        holder.setPaused(false)
    }
    MainActivity.startPlayerActivity(
        context,
        target.animeId,
        target.episodeId,
        extPlayer,
        forceResume = true,
        continuesQueue = true,
    )
}
// <-- AM (PLAYBACK_QUEUE)

// AM (RECENTS_FILTER_CHIP) -->
@Composable
fun RecentsScaffold(
    showHistoryScreen: Boolean,
    shouldShowHistoryScreen: (Boolean) -> Unit,
    snackbarHostState: SnackbarHostState,
    updatesViewModel: UpdatesViewModel,
    historyViewModel: HistoryViewModel,
    content: @Composable (PaddingValues) -> Unit,
) {
    val context = LocalContext.current
    val navigator = LocalNavigator.currentOrThrow
    val scope = rememberCoroutineScope()

    val updatesState by updatesViewModel.state.collectAsState()
    val historyState by historyViewModel.state.collectAsState()

    Scaffold(
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = { scrollBehavior ->
            Column {
                if (!showHistoryScreen) {
                    UpdatesTopBar(
                        onCalendarClicked = { navigator.push(UpcomingScreen()) },
                        onFilterClicked = updatesViewModel::showFilterDialog,
                        hasFilters = updatesState.hasActiveFilters,
                        onUpdateLibrary = updatesViewModel::updateLibrary,
                        actionModeCounter = updatesState.selected.size,
                        onSelectAll = { updatesViewModel.toggleAllSelection(true) },
                        onInvertSelection = updatesViewModel::invertSelection,
                        onCancelActionMode = { updatesViewModel.toggleAllSelection(false) },
                        scrollBehavior = scrollBehavior,
                    )
                } else {
                    HistoryTopBar(
                        state = historyState,
                        onSearchQueryChange = historyViewModel::updateSearchQuery,
                        onDialogChange = historyViewModel::setDialog,
                        scrollBehavior = scrollBehavior,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = MaterialTheme.padding.small),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    FilterChip(
                        selected = !showHistoryScreen,
                        onClick = { shouldShowHistoryScreen(false) },
                        leadingIcon = {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_updates_outline_24dp),
                                contentDescription = null,
                                modifier = Modifier.size(FilterChipDefaults.IconSize),
                            )
                        },
                        label = { Text(text = stringResource(MR.strings.label_recent_updates)) },
                    )

                    // AM (HISTORY_ORIGIN) -->
                    // Tapping the chip that is already showing toggles the
                    // browse feed's own entries out of the list, so the two
                    // kinds of history are a tap apart rather than needing a
                    // menu. The icon is what says which of the two is showing.
                    FilterChip(
                        selected = showHistoryScreen,
                        onClick = {
                            if (showHistoryScreen) {
                                historyViewModel.togglePlayerOnly()
                            } else {
                                shouldShowHistoryScreen(true)
                            }
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = if (showHistoryScreen && historyState.playerOnly) {
                                    Icons.Outlined.PlayCircleOutline
                                } else {
                                    Icons.Outlined.History
                                },
                                contentDescription = null,
                                modifier = Modifier.size(FilterChipDefaults.IconSize),
                            )
                        },
                        label = { Text(text = stringResource(MR.strings.label_recent_manga)) },
                    )
                    // <-- AM (HISTORY_ORIGIN)
                }
            }
        },
        bottomBar = {
            if (!showHistoryScreen) {
                UpdatesBottomBar(
                    selected = updatesState.selected,
                    onDownloadEpisode = updatesViewModel::downloadEpisodes,
                    onMultiBookmarkClicked = updatesViewModel::bookmarkUpdates,
                    onMultiFillermarkClicked = updatesViewModel::fillermarkUpdates,
                    onMultiMarkAsSeenClicked = updatesViewModel::markUpdatesSeen,
                    onMultiDeleteClicked = updatesViewModel::showConfirmDeleteEpisodes,
                    // AM (ENCRYPT_ONE)
                    onClearSelection = { updatesViewModel.toggleAllSelection(false) },
                    onOpenEpisode = { updateItem, altPlayer ->
                        scope.launchIO {
                            openEpisode(context, updateItem, altPlayer)
                        }
                    },
                )
            }
        },
    ) { contentPadding ->
        content(contentPadding)
    }
}
// <-- AM (RECENTS_FILTER_CHIP)
// <-- AM (RECENTS)
