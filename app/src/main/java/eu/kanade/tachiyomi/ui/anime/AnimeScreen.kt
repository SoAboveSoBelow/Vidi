package eu.kanade.tachiyomi.ui.anime

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.zacsweers.metrox.viewmodel.assistedMetroViewModel
import eu.kanade.core.util.ifSourcesLoaded
import eu.kanade.domain.anime.model.hasCustomBackground
import eu.kanade.domain.anime.model.hasCustomCover
import eu.kanade.domain.anime.model.toSAnime
import eu.kanade.presentation.anime.AnimeScreen
import eu.kanade.presentation.anime.DuplicateAnimeDialog
import eu.kanade.presentation.anime.EditCoverAction
import eu.kanade.presentation.anime.EpisodeOptionsDialogScreen
import eu.kanade.presentation.anime.EpisodeSettingsDialog
import eu.kanade.presentation.anime.SeasonSettingsDialog
import eu.kanade.presentation.anime.components.AnimeImagesDialog
import eu.kanade.presentation.anime.season.ChangeSeasonDialog
import eu.kanade.presentation.anime.components.ClearAnimeDialog
import eu.kanade.presentation.anime.components.ConfirmRemoveFromMergeDialog
// AM (MERGE_SEASONS) -->
import eu.kanade.presentation.anime.components.RenameEpisodeDialog
import eu.kanade.tachiyomi.data.queue.QueueFillJob
import eu.kanade.tachiyomi.ui.anime.merged.MergeSettingsDialog
// <-- AM (MERGE_SEASONS)
import eu.kanade.presentation.anime.components.DeleteEpisodesDialog
import eu.kanade.presentation.anime.components.EpisodeReorderActions
import eu.kanade.presentation.anime.components.ScanlatorFilterDialog
import eu.kanade.presentation.anime.components.SetIntervalDialog
import eu.kanade.presentation.category.components.ChangeCategoryDialog
import eu.kanade.presentation.queue.AddToQueueDialog
import eu.kanade.presentation.components.NavigatorAdaptiveSheet
// AM (TRASH)
import eu.kanade.presentation.more.download.TrashConfirmDeleteDialog
import eu.kanade.presentation.more.settings.screen.player.PlayerSettingsGesturesScreen.SkipIntroLengthDialog
import eu.kanade.presentation.util.AssistContentScreen
import eu.kanade.presentation.util.Screen
import eu.kanade.presentation.util.formatEpisodeNumber
import eu.kanade.presentation.util.isTabletUi
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import eu.kanade.tachiyomi.animesource.model.FetchType
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.data.torrent.service.TorrentServerService
// AM (MERGED_SOURCES) -->
import eu.kanade.tachiyomi.source.MergedSource
// <-- AM (MERGED_SOURCES)
import eu.kanade.tachiyomi.source.isLocalOrStub
import eu.kanade.tachiyomi.source.isSourceForTorrents
import eu.kanade.tachiyomi.ui.anime.notes.AnimeNotesScreen
import eu.kanade.tachiyomi.ui.anime.season.EntrySeasonsScreen
import eu.kanade.tachiyomi.ui.anime.track.TrackInfoDialogHomeScreen
import eu.kanade.tachiyomi.ui.browse.extension.details.SourcePreferencesScreen
import eu.kanade.tachiyomi.ui.browse.migration.merge.MigrateMergeScreen
import eu.kanade.tachiyomi.ui.browse.migration.season.MigrateSeasonSelectScreen
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreen
import eu.kanade.tachiyomi.ui.browse.source.browse.pushListing
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalSearchScreen
import eu.kanade.tachiyomi.ui.category.CategoryScreen
import eu.kanade.tachiyomi.ui.home.HomeScreen
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.player.PlayerMediaHolder
import eu.kanade.tachiyomi.ui.player.SessionKey
import eu.kanade.tachiyomi.ui.setting.SettingsScreen
import eu.kanade.tachiyomi.ui.webview.WebViewScreen
import eu.kanade.tachiyomi.util.system.copyToClipboard
import eu.kanade.tachiyomi.util.system.toShareIntent
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.launch
import logcat.LogPriority
import mihon.feature.migration.config.MigrationConfigScreen
import mihon.feature.migration.dialog.MigrateAnimeDialog
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.anime.model.Anime
import tachiyomi.domain.episode.model.Episode
import tachiyomi.domain.source.model.StubSource
import tachiyomi.i18n.animiru.AMMR
import tachiyomi.i18n.aniyomi.AYMR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.LoadingScreen

class AnimeScreen(
    private val animeId: Long,
    val fromSource: Boolean = false,
) : Screen(), AssistContentScreen {

    private var assistUrl: String? = null

    override fun onProvideAssistUrl() = assistUrl

    @Composable
    override fun Content() {
        if (!ifSourcesLoaded()) {
            LoadingScreen()
            return
        }

        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val haptic = LocalHapticFeedback.current
        val scope = rememberCoroutineScope()
        val viewModel = assistedMetroViewModel<AnimeViewModel, AnimeViewModel.Factory> {
            create(animeId = animeId, isFromSource = fromSource)
        }

        val state by viewModel.state.collectAsStateWithLifecycle()

        if (state is AnimeViewModel.State.Loading) {
            LoadingScreen()
            return
        }

        val successState = state as AnimeViewModel.State.Success
        val isHttpSource = remember { successState.source is AnimeHttpSource }
        // AY -->
        val isConfigurableSource = remember { successState.source is ConfigurableAnimeSource }
        // <-- AY

        LaunchedEffect(successState.anime, viewModel.source) {
            if (isHttpSource) {
                try {
                    withIOContext {
                        assistUrl = getAnimeUrl(viewModel.anime, viewModel.source)
                    }
                } catch (e: Exception) {
                    logcat(LogPriority.ERROR, e) { "Failed to get anime URL" }
                }
            }
        }

        var showScanlatorsDialog by remember { mutableStateOf(false) }

        val onDismissRequest = {
            viewModel.dismissDialog()
            // AY -->
            if (viewModel.autoOpenTrack && viewModel.isFromChangeCategory &&
                successState.anime.fetchType == FetchType.Episodes
            ) {
                viewModel.isFromChangeCategory = false
                viewModel.showTrackDialog()
            }
            // <-- AY
        }

        // AM (ICON_ACTION_LABELS) -->
        // Every open dialog is composed, oldest first, so one opened over
        // another draws on top of it with the one underneath still on screen -
        // AppDialogLayer draws its entries in the order they registered, which
        // is this order. Dismissing pops the top, which is the only one taking
        // input, since the topmost entry's scrim and back handler win.
        //
        // Composed BEFORE the screen's content, deliberately. The tag popout is
        // composed with the content rather than here (its actions touch the
        // episode search field's local state), so it registers after everything
        // in this block and draws over it - which is what lets the quick-edit
        // dialog stay on screen underneath the popout it opened instead of
        // being torn down and rebuilt around it.
        successState.dialogStack.forEach { dialog ->
            when (dialog) {
                is AnimeViewModel.Dialog.ChangeCategory -> {
                    ChangeCategoryDialog(
                        initialSelection = dialog.initialSelection,
                        onDismissRequest = onDismissRequest,
                        onEditCategories = { navigator.push(CategoryScreen()) },
                        // AM (HEART_OPENS_CATEGORIES): the heart's dialog decides
                        // membership by what is checked; "Set categories" on an
                        // entry already in the library only moves it between them.
                        onConfirm = { include, _ ->
                            if (dialog.removeOnEmpty) {
                                viewModel.applyFavoriteCategories(dialog.anime, include)
                            } else {
                                viewModel.moveAnimeToCategoriesAndAddToLibrary(dialog.anime, include)
                            }
                        },
                    )
                }
                is AnimeViewModel.Dialog.DeleteEpisodes -> {
                    DeleteEpisodesDialog(
                        onDismissRequest = onDismissRequest,
                        onConfirm = {
                            viewModel.toggleAllSelection(false)
                            viewModel.deleteEpisodes(dialog.episodes)
                        },
                    )
                }

                // AM (QUEUE_WATCH_FILTER) -->
                is AnimeViewModel.Dialog.AddToQueue -> {
                    AddToQueueDialog(
                        // AM (QUEUE_RESOLVE_ONCE): one entry here, so the title
                        // is what the question is about.
                        mixedCount = 1,
                        mixedTitle = dialog.source.anime.title,
                        onAddUnwatched = {
                            onDismissRequest()
                            viewModel.addAnimeToQueue(
                                anime = dialog.source.anime,
                                unwatchedOnly = true,
                                onRequestFill = { QueueFillJob.start(context) },
                            )
                            context.toast(AMMR.strings.am_action_added_to_queue)
                        },
                        onAddAll = {
                            onDismissRequest()
                            viewModel.addAnimeToQueue(
                                anime = dialog.source.anime,
                                unwatchedOnly = false,
                                onRequestFill = { QueueFillJob.start(context) },
                            )
                            context.toast(AMMR.strings.am_action_added_to_queue)
                        },
                        onDismissRequest = onDismissRequest,
                    )
                }
                // <-- AM (QUEUE_WATCH_FILTER)
                is AnimeViewModel.Dialog.DuplicateAnime -> {
                    DuplicateAnimeDialog(
                        duplicates = dialog.duplicates,
                        onDismissRequest = onDismissRequest,
                        // AM (HEART_OPENS_CATEGORIES): back to the categories
                        // dialog when the long press is what raised this.
                        onConfirm = {
                            if (dialog.fromCategoriesPrompt) {
                                viewModel.showFavoriteCategoriesDialog(checkDuplicate = false)
                            } else {
                                viewModel.toggleFavorite(onRemoved = {}, checkDuplicate = false)
                            }
                        },
                        onOpenAnime = { navigator.push(AnimeScreen(it.id)) },
                        onMigrate = { viewModel.showMigrateDialog(it) },
                    )
                }

                is AnimeViewModel.Dialog.Migrate -> {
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
                AnimeViewModel.Dialog.EpisodeSettingsSheet -> EpisodeSettingsDialog(
                    onDismissRequest = onDismissRequest,
                    anime = successState.anime,
                    onDownloadFilterChanged = viewModel::setDownloadedFilter,
                    onUnseenFilterChanged = viewModel::setUnseenFilter,
                    onBookmarkedFilterChanged = viewModel::setBookmarkedFilter,
                    // AY -->
                    onFillermarkedFilterChanged = viewModel::setFillermarkedFilter,
                    // <-- AY
                    onSortModeChanged = viewModel::setSorting,
                    onDisplayModeChanged = viewModel::setDisplayMode,
                    // AY -->
                    onShowPreviewsEnabled = viewModel::showEpisodePreviews,
                    onShowSummariesEnabled = viewModel::showEpisodeSummaries,
                    // <-- AY
                    onSetAsDefault = viewModel::setCurrentSettingsAsDefault,
                    onResetToDefault = viewModel::resetToDefaultSettings,
                    // AM (CUSTOM_EPISODE_ORDER)
                    onDeleteCustomOrdering = viewModel::deleteCustomOrdering
                        .takeIf { successState.hasCustomOrdering },
                    scanlatorFilterActive = successState.scanlatorFilterActive,
                    onScanlatorFilterClicked = { showScanlatorsDialog = true },
                )
                // AY -->
                AnimeViewModel.Dialog.SeasonSettingsSheet -> SeasonSettingsDialog(
                    onDismissRequest = onDismissRequest,
                    anime = successState.anime,
                    onDownloadFilterChanged = viewModel::setSeasonDownloadedFilter,
                    onUnseenFilterChanged = viewModel::setSeasonUnseenFilter,
                    onStartedFilterChanged = viewModel::setSeasonStartedFilter,
                    onCompletedFilterChanged = viewModel::setSeasonCompletedFilter,
                    onBookmarkedFilterChanged = viewModel::setSeasonBookmarkedFilter,
                    onFillermarkedFilterChanged = viewModel::setSeasonFillermarkedFilter,
                    onSortModeChanged = viewModel::setSeasonSorting,
                    onDisplayGridModeChanged = viewModel::setSeasonDisplayGridMode,
                    onDisplayGridSizeChanged = viewModel::setSeasonDisplayGridSize,
                    onOverlayDownloadedChanged = viewModel::setSeasonDownloadOverlay,
                    onOverlayUnseenChanged = viewModel::setSeasonUnseenOverlay,
                    onOverlayLocalChanged = viewModel::setSeasonLocalOverlay,
                    onOverlayLangChanged = viewModel::setSeasonLangOverlay,
                    onOverlayContinueChanged = viewModel::setSeasonContinueOverlay,
                    onDisplayModeChanged = viewModel::setSeasonDisplayMode,
                    onSetAsDefault = viewModel::setSeasonCurrentSettingsAsDefault,
                )
                // <-- AY
                AnimeViewModel.Dialog.TrackSheet -> {
                    NavigatorAdaptiveSheet(
                        screen = TrackInfoDialogHomeScreen(
                            animeId = successState.anime.id,
                            animeTitle = successState.anime.title,
                            // AM -->
                            isSeason = successState.anime.fetchType == FetchType.Seasons,
                            // <-- AM
                            sourceId = successState.source.id,
                        ),
                        enableSwipeDismiss = { it.lastItem is TrackInfoDialogHomeScreen },
                        onDismissRequest = onDismissRequest,
                    )
                }
                AnimeViewModel.Dialog.FullImages -> {
                    val vm = assistedMetroViewModel<AnimeImageViewModel, AnimeImageViewModel.Factory> {
                        create(animeId = animeId)
                    }
                    val anime by vm.state.collectAsStateWithLifecycle()
                    if (anime != null) {
                        val getContent = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) {
                            if (it == null) return@rememberLauncherForActivityResult
                            vm.editImage(context, it)
                        }
                        AnimeImagesDialog(
                            anime = anime!!,
                            snackbarHostState = vm.snackbarHostState,
                            // AY -->
                            pagerState = vm.pagerState,
                            // <-- AY
                            isCustomCover = remember(anime) { anime!!.hasCustomCover() },
                            // AY -->
                            isCustomBackground = remember(anime) { anime!!.hasCustomBackground() },
                            // <-- AY
                            onShareClick = { vm.shareImage(context) },
                            onSaveClick = { vm.saveImage(context) },
                            onEditClick = {
                                when (it) {
                                    EditCoverAction.EDIT -> getContent.launch("image/*")
                                    EditCoverAction.DELETE -> vm.deleteCustomImage(context)
                                }
                            },
                            onDismissRequest = onDismissRequest,
                        )
                    } else {
                        LoadingScreen(Modifier.systemBarsPadding())
                    }
                }
                is AnimeViewModel.Dialog.SetFetchInterval -> {
                    SetIntervalDialog(
                        interval = dialog.anime.fetchInterval,
                        nextUpdate = dialog.anime.expectedNextUpdate,
                        onDismissRequest = onDismissRequest,
                        onValueChanged = { interval: Int -> viewModel.setFetchInterval(dialog.anime, interval) }
                            .takeIf { viewModel.isUpdateIntervalEnabled },
                    )
                }
                // AY -->
                AnimeViewModel.Dialog.ChangeAnimeSkipIntro -> {
                    fun updateSkipIntroLength(newLength: Long) {
                        scope.launchIO {
                            viewModel.setAnimeViewerFlags.awaitSetSkipIntroLength(animeId, newLength)
                        }
                    }
                    SkipIntroLengthDialog(
                        initialSkipIntroLength = if (!successState.anime.skipIntroDisable &&
                            successState.anime.skipIntroLength == 0
                        ) {
                            viewModel.gesturePreferences.defaultIntroLength.get()
                        } else {
                            successState.anime.skipIntroLength
                        },
                        onDismissRequest = onDismissRequest,
                        onValueChanged = {
                            updateSkipIntroLength(it.toLong())
                            onDismissRequest()
                        },
                    )
                }
                is AnimeViewModel.Dialog.ShowQualities -> {
                    EpisodeOptionsDialogScreen.onDismissDialog = onDismissRequest
                    // AM (MERGED_SOURCES): named the way this screen's rows are.
                    val episodeTitle = if (successState.anime.displayMode == Anime.EPISODE_DISPLAY_NUMBER) {
                        stringResource(
                            AYMR.strings.display_mode_episode,
                            formatEpisodeNumber(dialog.episode.episodeNumber),
                        )
                    } else {
                        dialog.episode.name
                    }
                    NavigatorAdaptiveSheet(
                        screen = EpisodeOptionsDialogScreen(
                            useExternalDownloader = viewModel.useExternalDownloader,
                            episodeTitle = episodeTitle,
                            episodeId = dialog.episode.id,
                            animeId = dialog.anime.id,
                            sourceId = dialog.source.id,
                            // AM (REDOWNLOAD)
                            replaceExisting = dialog.replaceExisting,
                        ),
                        onDismissRequest = onDismissRequest,
                    )
                }
                // <-- AY
                // AM (TRASH) -->
                is AnimeViewModel.Dialog.ConfirmPurge -> {
                    TrashConfirmDeleteDialog(
                        name = dialog.item.episode.name,
                        onConfirm = { viewModel.purgeTrashedEpisode(dialog.item) },
                        onDismissRequest = onDismissRequest,
                    )
                }
                // <-- AM (TRASH)
                // AM (CUSTOM_INFORMATION) -->
                is AnimeViewModel.Dialog.EditAnimeInfo -> {
                    EditAnimeDialog(
                        anime = successState.anime,
                        onDismissRequest = viewModel::dismissDialog,
                        onPositiveClick = viewModel::updateAnimeInfo,
                    )
                }
                // <-- AM (CUSTOM_INFORMATION)
                // AM (CLEAR_ANIME) -->
                AnimeViewModel.Dialog.ClearAnime -> {
                    ClearAnimeDialog(
                        onDismissRequest = onDismissRequest,
                        onConfirm = viewModel::clearAnime,
                    )
                }
                // <-- AM (CLEAR_ANIME)
                // AM (EPISODE_NAMES) -->
                is AnimeViewModel.Dialog.RenameEpisode -> {
                    RenameEpisodeDialog(
                        currentName = dialog.currentName,
                        onConfirm = { viewModel.renameEpisode(dialog.episodeId, it) },
                        onDismissRequest = onDismissRequest,
                        // AM (TAG_LIMIT) -->
                        // AM (EPISODE_TAGS): the popout opens on the EPISODE now -
                    // its own tags over what its owner lends it.
                    onEditTags = { viewModel.showEpisodeTagsDialog(dialog.episodeId, dialog.ownerAnimeId) },
                        onOpenEntry = { navigator.push(AnimeScreen(dialog.ownerAnimeId)) },
                        // <-- AM (TAG_LIMIT)
                        // AM (MERGE_EPISODE_EXCLUSION) -->
                        onRemoveFromMerge = { viewModel.showRemoveEpisodeFromMergeDialog(dialog.episodeId) }
                            .takeIf { dialog.isMerged },
                        // <-- AM (MERGE_EPISODE_EXCLUSION)
                        // AM (ICON_ACTION_LABELS) -->
                        onChangeSeason = { viewModel.showChangeEpisodeSeasonDialog(dialog.episodeId) },
                        onToggleFillermark = { viewModel.toggleEpisodeFillermark(dialog.episodeId) },
                        isFillermarked = dialog.isFillermarked,
                        // <-- AM (ICON_ACTION_LABELS)
                    )
                }
                // <-- AM (EPISODE_NAMES)
                // AM (ICON_ACTION_LABELS) -->
                is AnimeViewModel.Dialog.ConfirmRemoveEpisodeFromMerge -> {
                    ConfirmRemoveFromMergeDialog(
                        onConfirm = { viewModel.removeEpisodeFromMerge(dialog.episodeId) },
                        onDismissRequest = onDismissRequest,
                    )
                }
                // <-- AM (ICON_ACTION_LABELS)
                // AM (CUSTOM_EPISODE_ORDER) -->
                is AnimeViewModel.Dialog.ChangeEpisodeSeason -> {
                    // AM (ICON_ACTION_LABELS): the same picker either way - the one
                    // episode the quick-edit dialog opened it for, or the reorder
                    // selection it has always moved.
                    val episodeId = dialog.episodeId
                    ChangeSeasonDialog(
                        seasons = dialog.seasons,
                        onSeasonSelected = if (episodeId != null) {
                            { viewModel.moveEpisodeToSeason(episodeId, it) }
                        } else {
                            viewModel::moveSelectionToSeason
                        },
                        // AM (NAMED_SEASONS) -->
                        onCreateNextSeason = if (episodeId != null) {
                            { viewModel.moveEpisodeToNextSeason(episodeId) }
                        } else {
                            viewModel::moveSelectionToNextSeason
                        },
                        onEditSeasons = { navigator.push(EntrySeasonsScreen(successState.anime.id)) },
                        // <-- AM (NAMED_SEASONS)
                        onDismissRequest = onDismissRequest,
                        selectedSeason = dialog.selectedSeason,
                    )
                }
                // <-- AM (CUSTOM_EPISODE_ORDER)
                // AM (MERGE_SETTINGS) -->
                is AnimeViewModel.Dialog.MergeSettings -> {
                    MergeSettingsDialog(
                        dialog = dialog,
                        onDismissRequest = onDismissRequest,
                        onDeleteClick = viewModel::removeSourceFromMerge,
                        onPositiveClick = viewModel::applyMergeSettings,
                        // Pushed without dismissing, as in Komikku: the dialog is
                        // ViewModel state, so it's back on returning.
                        onOpenEntryClick = { navigator.push(AnimeScreen(it.id)) },
                        onEditSeasonsClick = { navigator.push(EntrySeasonsScreen(successState.anime.id)) },
                        // AM (MERGE_EPISODE_EXCLUSION) -->
                        onRestoreEpisodeClick = viewModel::restoreEpisodeToMerge,
                        // <-- AM (MERGE_EPISODE_EXCLUSION)
                    )
                }
                // <-- AM (MERGE_SETTINGS)
                // AM (TAG_LIMIT) -->
                // Rendered by the entry screen's content instead of here: one of the
                // tag actions it offers scopes the episode search, whose field state
                // is local to AnimeScreenSmallImpl / AnimeScreenLargeImpl.
                is AnimeViewModel.Dialog.Tags -> {}
                // <-- AM (TAG_LIMIT)
            }
        }

        AnimeScreen(
            state = successState,
            snackbarHostState = viewModel.snackbarHostState,
            nextUpdate = successState.anime.expectedNextUpdate,
            isTabletUi = isTabletUi(),
            episodeSwipeStartAction = viewModel.episodeSwipeStartAction,
            episodeSwipeEndAction = viewModel.episodeSwipeEndAction,
            // AY -->
            showNextEpisodeAirTime = viewModel.showNextEpisodeAirTime,
            alwaysUseExternalPlayer = viewModel.alwaysUseExternalPlayer,
            // <-- AY
            navigateUp = navigator::pop,
            // AM (FILE_SIZE) -->
            showFileSize = viewModel.showFileSize,
            // <-- AM (FILE_SIZE)
            onEpisodeClicked = { episode, /* AY --> */ alt /* <-- AY */ ->
                // AY -->
                scope.launchIO {
                    if (viewModel.isTorrentEnabled() && successState.source.isSourceForTorrents()) {
                        TorrentServerService.start(context)
                    }
                    val extPlayer = viewModel.alwaysUseExternalPlayer != alt
                    openEpisode(context, successState.anime, episode, extPlayer)
                }
                // <-- AY
            },
            onDownloadEpisode = viewModel::runEpisodeDownloadActions.takeIf {
                // AY -->
                // AM (TRASH): local entries have this now. The exclusion was
                // right while the only action behind it was "download" and
                // "delete a download", neither of which a local entry has -
                // but its files are deletable through the same menu now, and
                // leaving the callback null was why the Delete item in that
                // menu did nothing at all: the menu is the indicator's own
                // state, so it opened and had nowhere to send the tap.
                // A stub source still has nothing to act on.
                successState.source !is StubSource && successState.anime.fetchType == FetchType.Episodes
                // <-- AY
            },
            onAddToLibraryClicked = {
                viewModel.toggleFavorite()
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            },
            // AM (HEART_OPENS_CATEGORIES) -->
            onLongClickFavorite = {
                viewModel.showFavoriteCategoriesDialog()
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            },
            // <-- AM (HEART_OPENS_CATEGORIES)
            onWebViewClicked = {
                openAnimeInWebView(
                    navigator,
                    viewModel.anime,
                    viewModel.source,
                )
            }.takeIf { isHttpSource },
            onWebViewLongClicked = {
                copyAnimeUrl(
                    context,
                    viewModel.anime,
                    viewModel.source,
                )
            }.takeIf { isHttpSource },
            // AM (SCROLLER_CARD_ACTIONS_ROW): not gated on the entry's own
            // source - a merged entry has none with pages, but each card's
            // child does, and the feed asks per card.
            onEpisodeWebViewClicked = { anime, source ->
                openAnimeInWebView(navigator, anime, source)
            },
            onTrackingClicked = {
                if (!successState.hasLoggedInTrackers) {
                    navigator.push(SettingsScreen(SettingsScreen.Destination.Tracking))
                } else {
                    viewModel.showTrackDialog()
                }
            },
            onTagSearch = { scope.launch { performGenreSearch(navigator, it, viewModel.source!!) } },
            // AM (TAG_SEARCH_MENU) -->
            onTagGlobalSearch = { scope.launch { performSearch(navigator, it, global = true) } },
            // <-- AM (TAG_SEARCH_MENU)
            onFilterButtonClicked = viewModel::showSettingsDialog,
            onShuffleClicked = { viewModel.toggleEpisodeShuffle() },
            onRefresh = viewModel::fetchAllFromSource,
            onContinueWatching = {
                // AY -->
                scope.launchIO {
                    val extPlayer = viewModel.alwaysUseExternalPlayer
                    continueWatching(context, successState.anime, viewModel.getNextUnseenEpisode(), extPlayer)
                }
                // <-- AY
            },
            onSearch = { query, global -> scope.launch { performSearch(navigator, query, global) } },
            onCoverClicked = viewModel::showImagesDialog,
            onShareClicked = { shareAnime(context, viewModel.anime, viewModel.source) }.takeIf { isHttpSource },
            onDownloadActionClicked = viewModel::runDownloadAction.takeIf {
                // AY -->
                !successState.source.isLocalOrStub() && successState.anime.fetchType == FetchType.Episodes
                // <-- AY
            },
            onEditCategoryClicked = viewModel::showChangeCategoryDialog.takeIf { successState.anime.favorite },
            onEditFetchIntervalClicked = viewModel::showSetFetchIntervalDialog.takeIf {
                successState.anime.favorite
            },
            onMigrateClicked = {
                // AM (MERGED_SOURCES): a merged entry has no catalogue of its
                // own to search, so migrating one means migrating the sources
                // inside it - picked first, then handed to the ordinary flow.
                if (successState.anime.source == MergedSource.ID) {
                    navigator.push(MigrateMergeScreen(successState.anime.id))
                } else {
                    navigator.push(MigrationConfigScreen(successState.anime.id))
                }
            }.takeIf { successState.anime.favorite },
            // AY -->
            onSettingsClicked = {
                navigator.push(SourcePreferencesScreen(successState.source.id))
            }.takeIf { isConfigurableSource },
            onSkipIntroClicked = viewModel::showAnimeSkipIntroDialog.takeIf {
                // AY -->
                successState.anime.favorite && successState.anime.fetchType == FetchType.Episodes
                // <-- AY
            },
            // <-- AY
            // AM (CUSTOM_INFORMATION) -->
            onEditInfoClicked = viewModel::showEditAnimeInfoDialog,
            // AM (MERGE_SEASONS) -->
            onMergeSettingsClicked = viewModel::showMergeSettingsDialog,
            // <-- AM (MERGE_SEASONS)
            // AM (CUSTOM_EPISODE_ORDER) -->
            onSeasonSelected = viewModel::selectSeason,
            // <-- AM (CUSTOM_EPISODE_ORDER)
            // <-- AM (CUSTOM_INFORMATION)
            // AM (CLEAR_ANIME) -->
            onClearAnimeClicked = viewModel::showClearAnimeDialog,
            // <-- AM (CLEAR_ANIME)
            onMultiBookmarkClicked = viewModel::bookmarkEpisodes,
            // AY -->
            onMultiFillermarkClicked = viewModel::fillermarkEpisodes,
            // <-- AY
            onEditNotesClicked = { navigator.push(AnimeNotesScreen(anime = successState.anime)) },
            // AM (EPISODE_VIEW_MODE) -->
            episodeViewMode = successState.anime.episodeViewMode(),
            onEpisodeViewModeSelected = viewModel::setEpisodeViewMode,
            // <-- AM (EPISODE_VIEW_MODE)
            onMultiMarkAsSeenClicked = viewModel::markEpisodesSeen,
            onMarkPreviousAsSeenClicked = viewModel::markPreviousEpisodeSeen,
            onMultiDeleteClicked = viewModel::showDeleteEpisodeDialog,
            // AM (QUEUE_EPISODE_SELECTION)
            onAddEpisodesToQueue = {
                viewModel.addEpisodesToQueue(successState.selectedEpisodes)
                context.toast(AMMR.strings.am_action_added_to_queue)
            },
            onEpisodeSwipe = viewModel::episodeSwipe,
            onEpisodeSelected = viewModel::toggleSelection,
            onAllEpisodeSelected = viewModel::toggleAllSelection,
            onInvertSelection = viewModel::invertSelection,
            // AM (EPISODE_NAMES) -->
            onRenameEpisode = { viewModel.showRenameEpisodeDialog() },
            onEpisodeRenameRequest = {
                viewModel.showRenameEpisodeDialog(
                    episodeId = it.id,
                    currentName = it.displayName,
                    ownerAnimeId = it.owner?.id ?: successState.anime.id,
                )
            },
            // <-- AM (EPISODE_NAMES)
            // AM (CUSTOM_EPISODE_ORDER) -->
            reorderActions = remember(viewModel) {
                EpisodeReorderActions(
                    onEnter = viewModel::enterReorderMode,
                    onLeave = viewModel::leaveReorderMode,
                    onExit = viewModel::exitReorderMode,
                    onMove = viewModel::moveEpisodes,
                    onChangeSeason = viewModel::showChangeEpisodeSeasonDialog,
                )
            },
            // <-- AM (CUSTOM_EPISODE_ORDER)
            // AY -->
            onSeasonClicked = {
                navigator.push(AnimeScreen(it.id))
            },
            // AM (DOUBLE_TAP_QUEUE)
            onSeasonDoubleClicked = { seasonAnime ->
                viewModel.addAnimeToQueue(
                    anime = seasonAnime.anime,
                    onRequestFill = {
                        QueueFillJob.start(context)
                        context.toast(AMMR.strings.am_action_added_to_queue)
                    },
                )
            },
            onContinueWatchingClicked = {
                scope.launchIO {
                    val episode = viewModel.getNextUnseenEpisode(it.anime)
                    episode?.let { ep ->
                        openEpisode(context, it.anime, ep, viewModel.alwaysUseExternalPlayer)
                    }
                }
            },
            onRelatedAnimeClicked = { relatedAnime ->
                navigator.push(AnimeScreen(relatedAnime.id, fromSource = !relatedAnime.favorite))
            },
            onRelatedAnimeLongClicked = { relatedAnime ->
                navigator.push(GlobalSearchScreen(relatedAnime.title))
            },
            // AM (DOUBLE_TAP_QUEUE) -->
            // A related result is a browse result: it may have no episodes in
            // the database yet, so the fill worker is asked for, exactly as in
            // Browse.
            onRelatedAnimeDoubleClicked = { relatedAnime ->
                viewModel.addAnimeToQueue(
                    anime = relatedAnime,
                    onRequestFill = {
                        QueueFillJob.start(context)
                        context.toast(AMMR.strings.am_action_added_to_queue)
                    },
                )
            },
            // <-- AM (DOUBLE_TAP_QUEUE)
            relatedAnimeDisplayMode = viewModel.relatedAnimeDisplayMode,
            // <-- AY
            // AM (TAG_LIMIT) -->
            onMoreTagsClicked = viewModel::showTagsDialog,
            onSetTagsVisible = viewModel::setTagsVisible,
            onUnpinTags = viewModel::unpinTags,
            // AM (TAG_LOCKS)
            onToggleTagLock = viewModel::toggleTagLock,
            // AM (ADULT_NOTIFICATIONS)
            onToggleTagsAdult = viewModel::toggleTagsAdult,
            // AM (TAG_BLACKLIST)
            onRestoreTags = viewModel::restoreTags,
            onAddTag = viewModel::addTag,
            onDeleteTags = viewModel::deleteAddedTags,
            onDismissTagsDialog = viewModel::dismissDialog,
            // AM (EPISODE_TAGS)
            onToggleTagsFillermark = viewModel::toggleTagsFillermark,
            // <-- AM (TAG_LIMIT)
        )


        if (showScanlatorsDialog) {
            ScanlatorFilterDialog(
                availableScanlators = successState.availableScanlators,
                excludedScanlators = successState.excludedScanlators,
                onDismissRequest = { showScanlatorsDialog = false },
                onConfirm = viewModel::setExcludedScanlators,
            )
        }
    }

    private suspend fun continueWatching(
        context: Context,
        // AM (MERGED_SOURCES) -->
        hostAnime: Anime,
        // <-- AM (MERGED_SOURCES)
        unseenEpisode: Episode?,
        useExternalPlayer: Boolean,
    ) {
        // AM (CONTINUE_BUTTON_RESUME_FIX) -->
        // forceResume = true: this is specifically the "Continue" action, not an
        // ordinary episode-list tap - see openEpisode()'s forceResume param.
        if (unseenEpisode != null) openEpisode(context, hostAnime, unseenEpisode, useExternalPlayer, forceResume = true)
        // <-- AM (CONTINUE_BUTTON_RESUME_FIX)
    }

    private suspend fun openEpisode(
        context: Context,
        // AM (MERGED_SOURCES) -->
        hostAnime: Anime,
        // <-- AM (MERGED_SOURCES)
        episode: Episode,
        useExternalPlayer: Boolean,
        // AM (CONTINUE_BUTTON_RESUME_FIX) -->
        // Only the "Continue" button passes true. Opening from the notification, or
        // tapping a specific episode in the list, should leave a reattached-but-
        // paused live session exactly as the user left it - "Continue" is the one
        // action that specifically means "resume playing".
        //
        // Acting directly on PlayerMediaHolder here, at click time, rather than
        // threading a forceResume flag through the Intent -> onCreate/onNewIntent ->
        // ViewModel construction -> onServiceConnected chain (the original approach):
        // confirmed via testing that the Intent-extra version didn't reliably land,
        // even after fixing the specific ordering race between onNewIntent()'s
        // init() and onServiceConnected()'s reconcilePausedFromPlayer() found while
        // investigating why. That whole chain depends on this Intent successfully
        // being redelivered via onNewIntent() to the correct, already-live
        // PlayerActivity instance - the same redelivery this codebase has an
        // unresolved, intermittent duplicate-instance bug around (see
        // DUPLICATE_INSTANCE_SELF_TERMINATE / SVC_RACE_DEBUG investigation). If that
        // redelivery fails or lands on a doomed duplicate, forceResume never reaches
        // anything that matters. PlayerMediaHolder.current is a process-wide,
        // Service-owned reference independent of any Activity or Intent at all -
        // setPaused(false) here runs synchronously before startActivity() is even
        // called, so by the time any PlayerActivity (the correct one, a duplicate,
        // or a fresh instance) reads mpv's state via reconcilePausedFromPlayer(),
        // the answer is already correct regardless of which Activity lifecycle path
        // actually executes. Guarded on matching animeId AND episodeId - "Continue"
        // should only ever resume the exact paused session it's continuing, never
        // blindly flip whatever happens to be currently loaded.
        forceResume: Boolean = false,
        // <-- AM (CONTINUE_BUTTON_RESUME_FIX)
    ) {
        // AM (MERGED_SOURCES) -->
        // A merged entry's displayed episodes are the union of its children's
        // episodes, so episode.animeId points at the child that owns it, not
        // the entry the user is looking at. Launching the player with
        // episode.animeId would initialize the session on that child and trap
        // next/previous inside the child's native playlist; launching with the
        // merged entry's own id makes the player build its playlist from the
        // merged union and resolve each episode's real source at load time
        // (PlayerViewModel.setupEpisodeList / resolveEpisodeAnimeAndSource).
        val targetAnimeId = if (hostAnime.source == MergedSource.ID) hostAnime.id else episode.animeId
        // <-- AM (MERGED_SOURCES)
        // AM (CONTINUE_BUTTON_RESUME_FIX) -->
        if (forceResume) {
            val holder = PlayerMediaHolder.current
            val liveState = holder?.state?.value
            if (holder != null && holder.hasAdoptedPlayer &&
                // AM (MERGED_SOURCES) -->
                // episode.animeId -> targetAnimeId: the session's anime is what
                // we launch with, not necessarily the episode's owning child.
                // <-- AM (MERGED_SOURCES)
                liveState?.sessionKey == SessionKey.Library(targetAnimeId, episode.id)
            ) {
                holder.setPaused(false)
            }
        }
        // <-- AM (CONTINUE_BUTTON_RESUME_FIX)
        // AY -->
        withIOContext {
            MainActivity.startPlayerActivity(
                context,
                // AM (MERGED_SOURCES) -->
                // episode.animeId -> targetAnimeId (see above).
                // <-- AM (MERGED_SOURCES)
                targetAnimeId,
                episode.id,
                useExternalPlayer,
                forceResume = forceResume,
            )
        }
        // <-- AY
    }

    private fun getAnimeUrl(anime_: Anime?, source_: AnimeSource?): String? {
        val anime = anime_ ?: return null
        val source = source_ as? AnimeHttpSource ?: return null

        return try {
            source.getAnimeUrl(anime.toSAnime())
        } catch (e: Exception) {
            null
        }
    }

    private fun openAnimeInWebView(navigator: Navigator, anime_: Anime?, source_: AnimeSource?) {
        getAnimeUrl(anime_, source_)?.let { url ->
            navigator.push(
                WebViewScreen(
                    url = url,
                    initialTitle = anime_?.title,
                    sourceId = source_?.id,
                ),
            )
        }
    }

    private fun shareAnime(context: Context, anime_: Anime?, source_: AnimeSource?) {
        try {
            getAnimeUrl(anime_, source_)?.let { url ->
                val intent = url.toUri().toShareIntent(context, type = "text/plain")
                context.startActivity(intent)
            }
        } catch (e: Exception) {
            context.toast(e.message)
        }
    }

    /**
     * Perform a search using the provided query.
     *
     * @param query the search query to the parent controller
     */
    private suspend fun performSearch(navigator: Navigator, query: String, global: Boolean) {
        if (global) {
            navigator.push(GlobalSearchScreen(query))
            return
        }

        if (navigator.size < 2) {
            return
        }

        when (val previousController = navigator.items[navigator.size - 2]) {
            is HomeScreen -> {
                navigator.pop()
                previousController.search(query)
            }
            is BrowseSourceScreen -> {
                // AM (A_SEARCH_IS_A_PAGE): over the entry, which back returns to.
                navigator.pushListing(previousController.pageFor(query))
            }
        }
    }

    /**
     * Performs a genre search using the provided genre name.
     *
     * @param genreName the search genre to the parent controller
     */
    private suspend fun performGenreSearch(navigator: Navigator, genreName: String, source: AnimeSource) {
        if (navigator.size < 2) {
            return
        }

        val previousController = navigator.items[navigator.size - 2]
        if (previousController is BrowseSourceScreen && source is AnimeHttpSource) {
            // AM (A_SEARCH_IS_A_PAGE): over the entry, or back to the listing where it is of that tag.
            val page = previousController.pageForTag(genreName)
            if (page != null) navigator.pushListing(page) else navigator.pop()
        } else {
            performSearch(navigator, genreName, global = false)
        }
    }

    /**
     * Copy Anime URL to Clipboard
     */
    private fun copyAnimeUrl(context: Context, anime_: Anime?, source_: AnimeSource?) {
        val anime = anime_ ?: return
        val source = source_ as? AnimeHttpSource ?: return
        val url = source.getAnimeUrl(anime.toSAnime())
        context.copyToClipboard(url, url)
    }
}
