package eu.kanade.presentation.anime

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.DragHandle
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.SmallExtendedFloatingActionButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.animateFloatingActionButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.util.fastAll
import androidx.compose.ui.util.fastAny
import androidx.compose.ui.util.fastMap
import aniyomi.domain.anime.model.SeasonAnime
// AM (MERGE_SEASONS) -->
import aniyomi.domain.merge.model.MERGED_SOURCE_ID
// <-- AM (MERGE_SEASONS)
import aniyomi.domain.anime.model.SeasonDisplayMode
import aniyomi.domain.merge.model.MERGE_DEFAULT_SEASON_NUMBER
import eu.kanade.presentation.anime.components.AnimeActionRow
import eu.kanade.presentation.anime.components.AnimeBottomActionMenu
import eu.kanade.presentation.anime.components.AnimeEpisodeListItem
import eu.kanade.presentation.anime.components.AnimeInfoBox
import eu.kanade.presentation.anime.components.AnimeSeasonListItem
import eu.kanade.presentation.anime.components.AnimeToolbar
// AM (CUSTOM_EPISODE_ORDER) -->
import eu.kanade.presentation.anime.components.EpisodeReorderActions
import eu.kanade.presentation.anime.components.EpisodeReorderRow
import eu.kanade.presentation.anime.components.EpisodeSeasonSwitcher
// <-- AM (CUSTOM_EPISODE_ORDER)
import eu.kanade.presentation.anime.components.EpisodeDownloadAction
import eu.kanade.presentation.anime.components.EpisodeScrollerActiveCardEffect
import eu.kanade.presentation.anime.components.EpisodeScrollerFullscreenHost
import eu.kanade.presentation.anime.components.episodeScrollerItems
import eu.kanade.presentation.anime.components.rememberEpisodeScrollerState
import eu.kanade.presentation.anime.components.ExpandableAnimeDescription
import eu.kanade.presentation.anime.components.ItemHeader
import eu.kanade.presentation.anime.components.MIN_EPISODES_FOR_SEARCH
import eu.kanade.presentation.anime.components.MissingEpisodeCountListItem
import eu.kanade.presentation.anime.components.NextEpisodeAiringListItem
import eu.kanade.presentation.anime.components.TagVisibilityDialog
import eu.kanade.presentation.anime.components.rememberEpisodeReorder
import eu.kanade.presentation.components.encryptionOptionsOf
import eu.kanade.presentation.components.fileEncryptionOf
import eu.kanade.presentation.components.relativeDateText
import eu.kanade.presentation.util.formatEpisodeNumber
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.FetchType
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.source.getNameForAnimeInfo
import eu.kanade.tachiyomi.ui.anime.AnimeSeasonItem
import eu.kanade.tachiyomi.ui.anime.AnimeViewModel
import eu.kanade.tachiyomi.ui.anime.EpisodeList
import eu.kanade.tachiyomi.ui.player.PlaylistSearchScope
// AM (NOW_PLAYING_INDICATOR) -->
import eu.kanade.tachiyomi.ui.player.PlayerMediaHolder
// <-- AM (NOW_PLAYING_INDICATOR)
import eu.kanade.tachiyomi.util.system.copyToClipboard
import kotlinx.coroutines.delay
// AM (NOW_PLAYING_INDICATOR) -->
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
// <-- AM (NOW_PLAYING_INDICATOR)
import mihon.app.di.appGraph
import sh.calvin.reorderable.ReorderableItem
import tachiyomi.core.common.util.lang.withIOContext
import mihon.domain.library.model.search.QueryNode
import mihon.feature.library.EpisodeSearchFields
import mihon.feature.library.matches
import tachiyomi.domain.anime.model.Anime
import tachiyomi.domain.anime.model.EpisodeViewMode
import tachiyomi.domain.episode.model.Episode
import tachiyomi.domain.episode.service.missingEntriesCount
import tachiyomi.domain.library.model.LibraryDisplayMode
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.source.model.StubSource
import tachiyomi.i18n.MR
import tachiyomi.i18n.animiru.AMMR
import tachiyomi.i18n.aniyomi.AYMR
import tachiyomi.presentation.core.components.FastScrollIrregularLazyVerticalGrid
import tachiyomi.presentation.core.components.Scroller.EXACT_HEIGHT_KEY_PREFIX
import tachiyomi.presentation.core.components.TwoPanelBox
import tachiyomi.presentation.core.components.material.PullRefresh
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.selectedBackground
import tachiyomi.presentation.core.util.shouldExpandFAB
import tachiyomi.source.local.isLocal
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

@Composable
fun AnimeScreen(
    state: AnimeViewModel.State.Success,
    snackbarHostState: SnackbarHostState,
    nextUpdate: Instant?,
    isTabletUi: Boolean,
    episodeSwipeStartAction: LibraryPreferences.EpisodeSwipeAction,
    episodeSwipeEndAction: LibraryPreferences.EpisodeSwipeAction,
    // AY -->
    showNextEpisodeAirTime: Boolean,
    alwaysUseExternalPlayer: Boolean,
    // <-- AY
    navigateUp: () -> Unit,
    // AM (FILE_SIZE) -->
    showFileSize: Boolean,
    // <-- AM (FILE_SIZE)
    // AY -->
    onEpisodeClicked: (episode: Episode, alt: Boolean) -> Unit,
    // <-- AY
    onDownloadEpisode: ((List<EpisodeList.Item>, EpisodeDownloadAction) -> Unit)?,
    onAddToLibraryClicked: () -> Unit,
    // AM (HEART_OPENS_CATEGORIES) -->
    onLongClickFavorite: () -> Unit,
    // <-- AM (HEART_OPENS_CATEGORIES)
    onWebViewClicked: (() -> Unit)?,
    onWebViewLongClicked: (() -> Unit)?,
    // AM (SCROLLER_CARD_ACTIONS_ROW): a merge child's WebView target, for the
    // episode cards that belong to that child.
    onEpisodeWebViewClicked: ((Anime, AnimeSource) -> Unit)?,
    // AY -->
    onTrackingClicked: (() -> Unit)?,
    // <-- AY

    // For tags menu
    onTagSearch: (String) -> Unit,
    // AM (TAG_SEARCH_MENU) -->
    onTagGlobalSearch: (String) -> Unit,
    // <-- AM (TAG_SEARCH_MENU)

    onFilterButtonClicked: () -> Unit,
    onShuffleClicked: () -> Unit,
    onRefresh: () -> Unit,
    onContinueWatching: () -> Unit,
    onSearch: (query: String, global: Boolean) -> Unit,

    // For cover dialog
    onCoverClicked: () -> Unit,

    // For top action menu
    onShareClicked: (() -> Unit)?,
    onDownloadActionClicked: ((DownloadAction) -> Unit)?,
    onEditCategoryClicked: (() -> Unit)?,
    onEditFetchIntervalClicked: (() -> Unit)?,
    onMigrateClicked: (() -> Unit)?,
    // AY -->
    onSettingsClicked: (() -> Unit)?,
    onSkipIntroClicked: (() -> Unit)?,
    // <-- AY
    // AM (CLEAR_ANIME) -->
    onClearAnimeClicked: () -> Unit,
    // <-- AM (CLEAR_ANIME)
    // AM (CUSTOM_INFORMATION) -->
    onEditInfoClicked: () -> Unit,
    // AM (MERGE_SEASONS) -->
    onMergeSettingsClicked: () -> Unit,
    // <-- AM (MERGE_SEASONS)
    // AM (CUSTOM_EPISODE_ORDER) -->
    onSeasonSelected: (Long) -> Unit,
    // <-- AM (CUSTOM_EPISODE_ORDER)
    // <-- AM (CUSTOM_INFORMATION)
    onEditNotesClicked: () -> Unit,
    // AM (LOCAL_THUMBNAIL_LOOKUP) -->
    // AM (EPISODE_VIEW_MODE) -->
    episodeViewMode: EpisodeViewMode,
    onEpisodeViewModeSelected: (EpisodeViewMode) -> Unit,
    // <-- AM (EPISODE_VIEW_MODE)
    // <-- AM (LOCAL_THUMBNAIL_LOOKUP)

    // For bottom action menu
    onMultiBookmarkClicked: (List<Episode>, bookmarked: Boolean) -> Unit,
    // AY -->
    onMultiFillermarkClicked: (List<Episode>, fillermarked: Boolean) -> Unit,
    // <-- AY
    onMultiMarkAsSeenClicked: (List<Episode>, markAsSeen: Boolean) -> Unit,
    onMarkPreviousAsSeenClicked: (Episode) -> Unit,
    onMultiDeleteClicked: (List<Episode>) -> Unit,
    // AM (QUEUE_EPISODE_SELECTION)
    onAddEpisodesToQueue: () -> Unit,

    // For episode swipe
    onEpisodeSwipe: (EpisodeList.Item, LibraryPreferences.EpisodeSwipeAction) -> Unit,

    // Episode selection
    onEpisodeSelected: (EpisodeList.Item, Boolean, Boolean) -> Unit,
    onAllEpisodeSelected: (Boolean) -> Unit,
    onInvertSelection: () -> Unit,
    // AM (EPISODE_NAMES) -->
    onRenameEpisode: () -> Unit,
    onEpisodeRenameRequest: (EpisodeList.Item) -> Unit,
    // <-- AM (EPISODE_NAMES)
    // AM (CUSTOM_EPISODE_ORDER) -->
    reorderActions: EpisodeReorderActions,
    // <-- AM (CUSTOM_EPISODE_ORDER)

    // AY -->
    // Season clicked
    onSeasonClicked: (SeasonAnime) -> Unit,
    // AM (DOUBLE_TAP_QUEUE)
    onSeasonDoubleClicked: ((SeasonAnime) -> Unit)? = null,
    onContinueWatchingClicked: ((SeasonAnime) -> Unit)?,

    // Related anime clicked
    onRelatedAnimeClicked: (Anime) -> Unit,
    onRelatedAnimeLongClicked: (Anime) -> Unit,
    // AM (DOUBLE_TAP_QUEUE)
    onRelatedAnimeDoubleClicked: ((Anime) -> Unit)? = null,
    relatedAnimeDisplayMode: LibraryDisplayMode,
    // <-- AY
    // AM (TAG_LIMIT) -->
    onMoreTagsClicked: () -> Unit,
    onSetTagsVisible: (tags: Collection<String>, visible: Boolean) -> Unit,
    onUnpinTags: (tags: Collection<String>) -> Unit,
    // AM (TAG_LOCKS)
    onToggleTagLock: () -> Unit,
    // AM (ADULT_NOTIFICATIONS)
    onToggleTagsAdult: () -> Unit,
    // AM (TAG_BLACKLIST)
    onRestoreTags: (tags: Collection<String>) -> Unit,
    onAddTag: (String) -> Unit,
    onDeleteTags: (tags: Collection<String>) -> Unit,
    onDismissTagsDialog: () -> Unit,
    // AM (EPISODE_TAGS)
    onToggleTagsFillermark: () -> Unit,
    // <-- AM (TAG_LIMIT)
) {
    val context = LocalContext.current
    val onCopyTagToClipboard: (tag: String) -> Unit = {
        if (it.isNotEmpty()) {
            context.copyToClipboard(it, it)
        }
    }

    if (!isTabletUi) {
        AnimeScreenSmallImpl(
            state = state,
            snackbarHostState = snackbarHostState,
            nextUpdate = nextUpdate,
            episodeSwipeStartAction = episodeSwipeStartAction,
            episodeSwipeEndAction = episodeSwipeEndAction,
            // AY -->
            showNextEpisodeAirTime = showNextEpisodeAirTime,
            alwaysUseExternalPlayer = alwaysUseExternalPlayer,
            // <-- AY
            navigateUp = navigateUp,
            // AM (FILE_SIZE) -->
            showFileSize = showFileSize,
            // <-- AM (FILE_SIZE)
            // AM (MINIMAL_EPISODE_LIST) -->
            // <-- AM (MINIMAL_EPISODE_LIST)
            onEpisodeClicked = onEpisodeClicked,
            onDownloadEpisode = onDownloadEpisode,
            onAddToLibraryClicked = onAddToLibraryClicked,
            // AM (HEART_OPENS_CATEGORIES)
            onLongClickFavorite = onLongClickFavorite,
            onWebViewClicked = onWebViewClicked,
            onWebViewLongClicked = onWebViewLongClicked,
            // AM (SCROLLER_CARD_ACTIONS_ROW)
            onEpisodeWebViewClicked = onEpisodeWebViewClicked,
            onTrackingClicked = onTrackingClicked,
            onTagSearch = onTagSearch,
            // AM (TAG_SEARCH_MENU) -->
            onTagGlobalSearch = onTagGlobalSearch,
            // <-- AM (TAG_SEARCH_MENU)
            onCopyTagToClipboard = onCopyTagToClipboard,
            onFilterClicked = onFilterButtonClicked,
            onShuffleClicked = onShuffleClicked,
            onRefresh = onRefresh,
            onContinueWatching = onContinueWatching,
            onSearch = onSearch,
            onCoverClicked = onCoverClicked,
            onShareClicked = onShareClicked,
            onDownloadActionClicked = onDownloadActionClicked,
            onEditCategoryClicked = onEditCategoryClicked,
            onEditIntervalClicked = onEditFetchIntervalClicked,
            onMigrateClicked = onMigrateClicked,
            // AY -->
            onSettingsClicked = onSettingsClicked,
            onSkipIntroClicked = onSkipIntroClicked,
            // <-- AY
            // AM (CUSTOM_INFORMATION) -->
            onClearAnimeClicked = onClearAnimeClicked,
            onEditInfoClicked = onEditInfoClicked,
            // AM (MERGE_SEASONS) -->
            onMergeSettingsClicked = onMergeSettingsClicked,
            // <-- AM (MERGE_SEASONS)
            // AM (CUSTOM_EPISODE_ORDER) -->
            onSeasonSelected = onSeasonSelected,
            // <-- AM (CUSTOM_EPISODE_ORDER)
            // <-- AM (CUSTOM_INFORMATION)
            onEditNotesClicked = onEditNotesClicked,
            // AM (LOCAL_THUMBNAIL_LOOKUP) -->
            episodeViewMode = episodeViewMode,
            onEpisodeViewModeSelected = onEpisodeViewModeSelected,
            // <-- AM (LOCAL_THUMBNAIL_LOOKUP)
            onMultiBookmarkClicked = onMultiBookmarkClicked,
            // AY -->
            onMultiFillermarkClicked = onMultiFillermarkClicked,
            // <-- AY
            onMultiMarkAsSeenClicked = onMultiMarkAsSeenClicked,
            onMarkPreviousAsSeenClicked = onMarkPreviousAsSeenClicked,
            onMultiDeleteClicked = onMultiDeleteClicked,
            onAddEpisodesToQueue = onAddEpisodesToQueue,
            onEpisodeSwipe = onEpisodeSwipe,
            onEpisodeSelected = onEpisodeSelected,
            onAllEpisodeSelected = onAllEpisodeSelected,
            onInvertSelection = onInvertSelection,
            // AM (EPISODE_NAMES) -->
            onRenameEpisode = onRenameEpisode,
            onEpisodeRenameRequest = onEpisodeRenameRequest,
            // <-- AM (EPISODE_NAMES)
            // AM (CUSTOM_EPISODE_ORDER) -->
            reorderActions = reorderActions,
            // <-- AM (CUSTOM_EPISODE_ORDER)
            // AY -->
            onSeasonClicked = onSeasonClicked,
            // AM (DOUBLE_TAP_QUEUE)
            onSeasonDoubleClicked = onSeasonDoubleClicked,
            onClickContinueWatching = onContinueWatchingClicked,
            onRelatedAnimeClicked = onRelatedAnimeClicked,
            onRelatedAnimeLongClicked = onRelatedAnimeLongClicked,
            // AM (DOUBLE_TAP_QUEUE)
            onRelatedAnimeDoubleClicked = onRelatedAnimeDoubleClicked,
            relatedAnimeDisplayMode = relatedAnimeDisplayMode,
            // <-- AY
            // AM (TAG_LIMIT) -->
            onMoreTagsClicked = onMoreTagsClicked,
            onSetTagsVisible = onSetTagsVisible,
            onUnpinTags = onUnpinTags,
            // AM (TAG_LOCKS)
            onToggleTagLock = onToggleTagLock,
            // AM (ADULT_NOTIFICATIONS)
            onToggleTagsAdult = onToggleTagsAdult,
            // AM (TAG_BLACKLIST)
            onRestoreTags = onRestoreTags,
            onAddTag = onAddTag,
            onDeleteTags = onDeleteTags,
            onDismissTagsDialog = onDismissTagsDialog,
            // AM (EPISODE_TAGS)
            onToggleTagsFillermark = onToggleTagsFillermark,
            // <-- AM (TAG_LIMIT)
        )
    } else {
        AnimeScreenLargeImpl(
            state = state,
            snackbarHostState = snackbarHostState,
            nextUpdate = nextUpdate,
            episodeSwipeStartAction = episodeSwipeStartAction,
            episodeSwipeEndAction = episodeSwipeEndAction,
            // AY -->
            showNextEpisodeAirTime = showNextEpisodeAirTime,
            alwaysUseExternalPlayer = alwaysUseExternalPlayer,
            // <-- AY
            navigateUp = navigateUp,
            // AM (FILE_SIZE) -->
            showFileSize = showFileSize,
            // <-- AM (FILE_SIZE)
            // AM (MINIMAL_EPISODE_LIST) -->
            // <-- AM (MINIMAL_EPISODE_LIST)
            onEpisodeClicked = onEpisodeClicked,
            onDownloadEpisode = onDownloadEpisode,
            onAddToLibraryClicked = onAddToLibraryClicked,
            // AM (HEART_OPENS_CATEGORIES)
            onLongClickFavorite = onLongClickFavorite,
            onWebViewClicked = onWebViewClicked,
            onWebViewLongClicked = onWebViewLongClicked,
            // AM (SCROLLER_CARD_ACTIONS_ROW)
            onEpisodeWebViewClicked = onEpisodeWebViewClicked,
            onTrackingClicked = onTrackingClicked,
            onTagSearch = onTagSearch,
            // AM (TAG_SEARCH_MENU) -->
            onTagGlobalSearch = onTagGlobalSearch,
            // <-- AM (TAG_SEARCH_MENU)
            onCopyTagToClipboard = onCopyTagToClipboard,
            onFilterButtonClicked = onFilterButtonClicked,
            onShuffleClicked = onShuffleClicked,
            onRefresh = onRefresh,
            onContinueWatching = onContinueWatching,
            onSearch = onSearch,
            onCoverClicked = onCoverClicked,
            onShareClicked = onShareClicked,
            onDownloadActionClicked = onDownloadActionClicked,
            onEditCategoryClicked = onEditCategoryClicked,
            onEditIntervalClicked = onEditFetchIntervalClicked,
            onMigrateClicked = onMigrateClicked,
            // AY -->
            onSettingsClicked = onSettingsClicked,
            onSkipIntroClicked = onSkipIntroClicked,
            // <-- AY
            // AM (CUSTOM_INFORMATION) -->
            onClearAnimeClicked = onClearAnimeClicked,
            onEditInfoClicked = onEditInfoClicked,
            // AM (MERGE_SEASONS) -->
            onMergeSettingsClicked = onMergeSettingsClicked,
            // <-- AM (MERGE_SEASONS)
            // AM (CUSTOM_EPISODE_ORDER) -->
            onSeasonSelected = onSeasonSelected,
            // <-- AM (CUSTOM_EPISODE_ORDER)
            // <-- AM (CUSTOM_INFORMATION)
            onEditNotesClicked = onEditNotesClicked,
            // AM (LOCAL_THUMBNAIL_LOOKUP) -->
            episodeViewMode = episodeViewMode,
            onEpisodeViewModeSelected = onEpisodeViewModeSelected,
            // <-- AM (LOCAL_THUMBNAIL_LOOKUP)
            onMultiBookmarkClicked = onMultiBookmarkClicked,
            // AY -->
            onMultiFillermarkClicked = onMultiFillermarkClicked,
            // <-- AY
            onMultiMarkAsSeenClicked = onMultiMarkAsSeenClicked,
            onMarkPreviousAsSeenClicked = onMarkPreviousAsSeenClicked,
            onMultiDeleteClicked = onMultiDeleteClicked,
            onAddEpisodesToQueue = onAddEpisodesToQueue,
            onEpisodeSwipe = onEpisodeSwipe,
            onEpisodeSelected = onEpisodeSelected,
            onAllEpisodeSelected = onAllEpisodeSelected,
            onInvertSelection = onInvertSelection,
            // AM (EPISODE_NAMES) -->
            onRenameEpisode = onRenameEpisode,
            onEpisodeRenameRequest = onEpisodeRenameRequest,
            // <-- AM (EPISODE_NAMES)
            // AM (CUSTOM_EPISODE_ORDER) -->
            reorderActions = reorderActions,
            // <-- AM (CUSTOM_EPISODE_ORDER)
            // AY -->
            onSeasonClicked = onSeasonClicked,
            // AM (DOUBLE_TAP_QUEUE)
            onSeasonDoubleClicked = onSeasonDoubleClicked,
            onClickContinueWatching = onContinueWatchingClicked,
            onRelatedAnimeClicked = onRelatedAnimeClicked,
            onRelatedAnimeLongClicked = onRelatedAnimeLongClicked,
            // AM (DOUBLE_TAP_QUEUE)
            onRelatedAnimeDoubleClicked = onRelatedAnimeDoubleClicked,
            relatedAnimeDisplayMode = relatedAnimeDisplayMode,
            // <-- AY
            // AM (TAG_LIMIT) -->
            onMoreTagsClicked = onMoreTagsClicked,
            onSetTagsVisible = onSetTagsVisible,
            onUnpinTags = onUnpinTags,
            // AM (TAG_LOCKS)
            onToggleTagLock = onToggleTagLock,
            // AM (ADULT_NOTIFICATIONS)
            onToggleTagsAdult = onToggleTagsAdult,
            // AM (TAG_BLACKLIST)
            onRestoreTags = onRestoreTags,
            onAddTag = onAddTag,
            onDeleteTags = onDeleteTags,
            onDismissTagsDialog = onDismissTagsDialog,
            // AM (EPISODE_TAGS)
            onToggleTagsFillermark = onToggleTagsFillermark,
            // <-- AM (TAG_LIMIT)
        )
    }
}

@Composable
private fun AnimeScreenSmallImpl(
    state: AnimeViewModel.State.Success,
    snackbarHostState: SnackbarHostState,
    nextUpdate: Instant?,
    episodeSwipeStartAction: LibraryPreferences.EpisodeSwipeAction,
    episodeSwipeEndAction: LibraryPreferences.EpisodeSwipeAction,
    // AY -->
    showNextEpisodeAirTime: Boolean,
    alwaysUseExternalPlayer: Boolean,
    // <-- AY
    navigateUp: () -> Unit,
    // AM (FILE_SIZE) -->
    showFileSize: Boolean,
    // <-- AM (FILE_SIZE)
    // AY -->
    onEpisodeClicked: (Episode, Boolean) -> Unit,
    // <-- AY
    onDownloadEpisode: ((List<EpisodeList.Item>, EpisodeDownloadAction) -> Unit)?,
    onAddToLibraryClicked: () -> Unit,
    // AM (HEART_OPENS_CATEGORIES) -->
    onLongClickFavorite: () -> Unit,
    // <-- AM (HEART_OPENS_CATEGORIES)
    onWebViewClicked: (() -> Unit)?,
    onWebViewLongClicked: (() -> Unit)?,
    // AM (SCROLLER_CARD_ACTIONS_ROW): a merge child's WebView target, for the
    // episode cards that belong to that child.
    onEpisodeWebViewClicked: ((Anime, AnimeSource) -> Unit)?,
    // AY -->
    onTrackingClicked: (() -> Unit)?,
    // <-- AY

    // For tags menu
    onTagSearch: (String) -> Unit,
    // AM (TAG_SEARCH_MENU) -->
    onTagGlobalSearch: (String) -> Unit,
    // <-- AM (TAG_SEARCH_MENU)
    onCopyTagToClipboard: (tag: String) -> Unit,

    onFilterClicked: () -> Unit,
    onShuffleClicked: () -> Unit,
    onRefresh: () -> Unit,
    onContinueWatching: () -> Unit,
    onSearch: (query: String, global: Boolean) -> Unit,

    // For cover dialog
    onCoverClicked: () -> Unit,

    // For top action menu
    onShareClicked: (() -> Unit)?,
    onDownloadActionClicked: ((DownloadAction) -> Unit)?,
    onEditCategoryClicked: (() -> Unit)?,
    onEditIntervalClicked: (() -> Unit)?,
    onMigrateClicked: (() -> Unit)?,
    // AY -->
    onSettingsClicked: (() -> Unit)?,
    onSkipIntroClicked: (() -> Unit)?,
    // <-- AY
    // AM (CLEAR_ANIME) -->
    onClearAnimeClicked: () -> Unit,
    // <-- AM (CLEAR_ANIME)
    // AM (CUSTOM_INFORMATION) -->
    onEditInfoClicked: () -> Unit,
    // AM (MERGE_SEASONS) -->
    onMergeSettingsClicked: () -> Unit,
    // <-- AM (MERGE_SEASONS)
    // AM (CUSTOM_EPISODE_ORDER) -->
    onSeasonSelected: (Long) -> Unit,
    // <-- AM (CUSTOM_EPISODE_ORDER)
    // <-- AM (CUSTOM_INFORMATION)
    onEditNotesClicked: () -> Unit,
    // AM (LOCAL_THUMBNAIL_LOOKUP) -->
    // AM (EPISODE_VIEW_MODE) -->
    episodeViewMode: EpisodeViewMode,
    onEpisodeViewModeSelected: (EpisodeViewMode) -> Unit,
    // <-- AM (EPISODE_VIEW_MODE)
    // <-- AM (LOCAL_THUMBNAIL_LOOKUP)

    // For bottom action menu
    onMultiBookmarkClicked: (List<Episode>, bookmarked: Boolean) -> Unit,
    // AY -->
    onMultiFillermarkClicked: (List<Episode>, fillermarked: Boolean) -> Unit,
    // <-- AY
    onMultiMarkAsSeenClicked: (List<Episode>, markAsSeen: Boolean) -> Unit,
    onMarkPreviousAsSeenClicked: (Episode) -> Unit,
    onMultiDeleteClicked: (List<Episode>) -> Unit,
    // AM (QUEUE_EPISODE_SELECTION)
    onAddEpisodesToQueue: () -> Unit,

    // For episode swipe
    onEpisodeSwipe: (EpisodeList.Item, LibraryPreferences.EpisodeSwipeAction) -> Unit,

    // Episode selection
    onEpisodeSelected: (EpisodeList.Item, Boolean, Boolean) -> Unit,
    onAllEpisodeSelected: (Boolean) -> Unit,
    onInvertSelection: () -> Unit,
    // AM (EPISODE_NAMES) -->
    onRenameEpisode: () -> Unit,
    onEpisodeRenameRequest: (EpisodeList.Item) -> Unit,
    // <-- AM (EPISODE_NAMES)
    // AM (CUSTOM_EPISODE_ORDER) -->
    reorderActions: EpisodeReorderActions,
    // <-- AM (CUSTOM_EPISODE_ORDER)

    // AY -->
    // Season clicked
    onSeasonClicked: (SeasonAnime) -> Unit,
    // AM (DOUBLE_TAP_QUEUE)
    onSeasonDoubleClicked: ((SeasonAnime) -> Unit)? = null,
    onClickContinueWatching: ((SeasonAnime) -> Unit)?,

    // Related anime clicked
    onRelatedAnimeClicked: (Anime) -> Unit,
    onRelatedAnimeLongClicked: (Anime) -> Unit,
    // AM (DOUBLE_TAP_QUEUE)
    onRelatedAnimeDoubleClicked: ((Anime) -> Unit)? = null,
    relatedAnimeDisplayMode: LibraryDisplayMode,
    // <-- AY
    // AM (TAG_LIMIT) -->
    onMoreTagsClicked: () -> Unit,
    onSetTagsVisible: (tags: Collection<String>, visible: Boolean) -> Unit,
    onUnpinTags: (tags: Collection<String>) -> Unit,
    // AM (TAG_LOCKS)
    onToggleTagLock: () -> Unit,
    // AM (ADULT_NOTIFICATIONS)
    onToggleTagsAdult: () -> Unit,
    // AM (TAG_BLACKLIST)
    onRestoreTags: (tags: Collection<String>) -> Unit,
    onAddTag: (String) -> Unit,
    onDeleteTags: (tags: Collection<String>) -> Unit,
    onDismissTagsDialog: () -> Unit,
    // AM (EPISODE_TAGS)
    onToggleTagsFillermark: () -> Unit,
    // <-- AM (TAG_LIMIT)
) {
    // AY -->
    val density = LocalDensity.current
    val offsetGridPaddingPx = with(density) { GRID_PADDING.roundToPx() }
    val gridSize = remember(state.anime) { state.anime.seasonDisplayGridSize }
    val itemListState = rememberLazyGridState()

    val (episodes, seasons, listItem, isAnySelected) = remember(state) {
        StateUIData(
            episodes = state.processedEpisodes,
            seasons = state.processedSeasons,
            listItem = state.episodeListItems,
            isAnySelected = state.isAnySelected,
        )
    }

    // AM (EPISODE_SEARCH) -->
    // AM (PLAYLIST_SEARCH_SCOPE) -->
    // Deliberately NOT seeded from the submitted query - the field opens empty
    // and collapsed every time, as it did before scoping existed. An entry
    // screen that arrived pre-filtered hid episodes with no visible cause, and
    // the submitted query is already shown in the player's episode-list dialog,
    // which is where it is legible while something is playing. Submission still
    // happens on episode tap below, so the dialog stays current with whatever
    // was last filtered here.
    // <-- AM (PLAYLIST_SEARCH_SCOPE)
    var episodeSearchQuery by remember { mutableStateOf("") }
    // AM (TAG_LIMIT) -->
    // Rendered here rather than with the screen's other dialogs because one of the
    // tag actions it offers scopes the episode search, whose field state is local to
    // this composable.
    val tagsDialog = state.dialog
    if (tagsDialog is AnimeViewModel.Dialog.Tags) {
        TagVisibilityDialog(
            // AM (EPISODE_TAGS): pointed at one episode, the split is that
            // episode's - its own tags against the rest of its owner's.
            displayedTags = state.episodeDisplayedTags.takeIf { tagsDialog.episodeId != null }
                ?: state.displayedTags,
            sourceCounts = tagsDialog.sourceCounts,
            // AM (EPISODE_TAGS)
            fillermark = tagsDialog.isFillermarked.takeIf { tagsDialog.episodeId != null },
            onToggleFillermark = onToggleTagsFillermark,
            // AM (TAG_LOCKS)
            locked = state.tagsLocked,
            onToggleLock = onToggleTagLock,
            // AM (ADULT_NOTIFICATIONS)
            adult = tagsDialog.adult,
            onToggleAdult = onToggleTagsAdult,
            // AM (EPISODE_TAGS): the user's own tags in the scope the popout is
            // actually about - the episode's placed rows, or the entry's added
            // tags plus the ones it only has because its episodes carry them.
            deletableTags = tagsDialog.deletableTags,
            // AM (TAG_BLACKLIST)
            blacklistedTags = tagsDialog.blacklistedTags,
            onRestoreTags = onRestoreTags,
            canSearchPlaylist = listItem.size >= MIN_EPISODES_FOR_SEARCH,
            onDismissRequest = onDismissTagsDialog,
            onSetTagsVisible = onSetTagsVisible,
            onUnpinTags = onUnpinTags,
            onAddTag = onAddTag,
            onDeleteTags = onDeleteTags,
            onTagSearch = onTagSearch,
            onTagGlobalSearch = onTagGlobalSearch,
            onTagEpisodeSearch = { episodeSearchQuery = it },
            onCopyTagToClipboard = onCopyTagToClipboard,
        )
    }
    // <-- AM (TAG_LIMIT)
    // AM (CUSTOM_EPISODE_ORDER) -->
    // Search is a display layer too: reorder mode edits the whole order.
    val filteredListItem = remember(listItem, episodeSearchQuery, state.isReordering) {
        val query = episodeSearchQuery
        if (query.isBlank() || state.isReordering) {
            // <-- AM (CUSTOM_EPISODE_ORDER)
            listItem
        } else {
            // AM (EPISODE_TAG_SEARCH) -->
            // The library search grammar, matched per episode against the
            // entry it belongs to - the child on a merged entry, so tag: and
            // source: mean that child's tags and source rather than the
            // parent's. Matching displayName rather than episode.name also
            // makes a renamed episode, or a single-episode source showing its
            // source's title, findable by the only name the list shows it
            // under.
            val queryNode = QueryNode.from(query)
            listItem.filterIsInstance<EpisodeList.Item>().filter { item ->
                queryNode.matches(
                    item.toSearchFields(
                        state.anime,
                        state.source.name,
                        // AM (EPISODE_TAGS)
                        state.episodeTags.byEpisodeId,
                    ),
                )
            }
            // <-- AM (EPISODE_TAG_SEARCH)
        }
    }
    // <-- AM (EPISODE_SEARCH)

    // AM (CUSTOM_EPISODE_ORDER) -->
    val reorderUi = rememberEpisodeReorder(
        enabled = state.isReordering,
        gridState = itemListState,
        items = remember(filteredListItem) { filteredListItem.filterIsInstance<EpisodeList.Item>() },
        selectedIds = remember(state.selectedEpisodes) { state.selectedEpisodes.mapTo(HashSet()) { it.id } },
        mirrored = state.anime.sortDescending(),
        seasonOf = { id ->
            state.activeSeasonNumber ?: state.episodeSeasonById[id] ?: MERGE_DEFAULT_SEASON_NUMBER
        },
        onMove = reorderActions.onMove,
    )
    // <-- AM (CUSTOM_EPISODE_ORDER)

    // AM (NOW_PLAYING_INDICATOR) -->
    val nowPlaying = rememberNowPlaying(state.anime.id)
    // <-- AM (NOW_PLAYING_INDICATOR)

    var toolbarHeight by remember { mutableIntStateOf(0) }
    // <-- AY

    // AM (CUSTOM_EPISODE_ORDER) -->
    BackHandler(enabled = isAnySelected || state.isReordering) {
        if (state.isReordering) reorderActions.onExit() else onAllEpisodeSelected(false)
    }
    // <-- AM (CUSTOM_EPISODE_ORDER)

    // AM (ENTRY_SCROLLER) -->
    // The episode feed's own state, built only while the entry is in scroller
    // view: in the other two views nothing here holds a player or starts
    // anything. Reorder mode falls back to rows - dragging a card that is
    // playing is not a gesture this view has.
    val scrollerItems = remember(filteredListItem) { filteredListItem.filterIsInstance<EpisodeList.Item>() }
    val episodeScroller = rememberEpisodeScrollerState(
        enabled = state.anime.fetchType == FetchType.Episodes &&
            state.anime.episodeViewMode() == EpisodeViewMode.SCROLLER &&
            !state.isReordering,
        anime = state.anime,
        source = state.source,
        gridState = itemListState,
    )
    if (episodeScroller != null) {
        EpisodeScrollerActiveCardEffect(
            state = episodeScroller,
            gridState = itemListState,
            items = scrollerItems,
        )
    }
    // <-- AM (ENTRY_SCROLLER)

    // AY -->
    BoxWithConstraints {
        val density = LocalDensity.current
        val containerHeightPx = with(density) { this@BoxWithConstraints.maxHeight.roundToPx() }
        // <-- AY
        Scaffold(
            topBar = {
                // AM (CUSTOM_EPISODE_ORDER) -->
                val selectedEpisodeCount: Int = state.selectedEpisodes.size
                // <-- AM (CUSTOM_EPISODE_ORDER)
                val isFirstItemVisible by remember {
                    derivedStateOf { itemListState.firstVisibleItemIndex == 0 }
                }
                val isFirstItemScrolled by remember {
                    derivedStateOf { itemListState.firstVisibleItemScrollOffset > 0 }
                }
                val titleAlpha by animateFloatAsState(
                    if (!isFirstItemVisible) 1f else 0f,
                    label = "Top Bar Title",
                )
                val backgroundAlpha by animateFloatAsState(
                    if (!isFirstItemVisible || isFirstItemScrolled) 1f else 0f,
                    label = "Top Bar Background",
                )
                AnimeToolbar(
                    title = state.anime.title,
                    hasFilters = state.filterActive,
                    navigateUp = navigateUp,
                    onClickFilter = onFilterClicked,
                    onClickShare = onShareClicked,
                    onClickDownload = onDownloadActionClicked,
                    onClickEditCategory = onEditCategoryClicked,
                    onClickRefresh = onRefresh,
                    onClickMigrate = onMigrateClicked,
                    // AY -->
                    onClickSettings = onSettingsClicked,
                    onClickSkipIntro = onSkipIntroClicked,
                    // <-- AY
                    // AM (CUSTOM_INFORMATION) -->
                    onClickClearAnime = onClearAnimeClicked,
                    onClickEditInfo = onEditInfoClicked.takeIf { state.anime.favorite },
                    // AM (MERGE_SEASONS) -->
                    onClickMergeSettings = onMergeSettingsClicked.takeIf {
                        state.anime.source == MERGED_SOURCE_ID
                    },
                    // <-- AM (MERGE_SEASONS)
                    // <-- AM (CUSTOM_INFORMATION)
                    // AM (ENCRYPT_ONE)
                    animeId = state.anime.id,
                    onClickEditNotes = onEditNotesClicked,
                    // AM (LOCAL_THUMBNAIL_LOOKUP) -->
                    episodeViewMode = state.anime.episodeViewMode(),
                    onEpisodeViewModeSelected = onEpisodeViewModeSelected,
                    // <-- AM (LOCAL_THUMBNAIL_LOOKUP)
                    actionModeCounter = selectedEpisodeCount,
                    // AM (CUSTOM_EPISODE_ORDER) -->
                    onCancelActionMode = {
                        if (state.isReordering) reorderActions.onExit() else onAllEpisodeSelected(false)
                    },
                    // <-- AM (CUSTOM_EPISODE_ORDER)
                    onSelectAll = { onAllEpisodeSelected(true) },
                    onInvertSelection = { onInvertSelection() },
                    // AM (CUSTOM_EPISODE_ORDER) -->
                    isReordering = state.isReordering,
                    onToggleReorder = {
                        if (state.isReordering) reorderActions.onLeave() else reorderActions.onEnter()
                    }.takeIf { state.canReorder },
                    // <-- AM (CUSTOM_EPISODE_ORDER)
                    // AM (EPISODE_SEARCH) -->
                    episodeSearchQuery = episodeSearchQuery,
                    // AM (PLAYLIST_SEARCH_SCOPE) -->
                    // Emptying the field unscopes the playlist without waiting
                    // for an episode tap. Back and the X both route through
                    // here, so closing the search and clearing it unfilter by
                    // the same path rather than needing a case each.
                    //
                    // The transition gate the closed state needed is gone with
                    // it: nothing sends "" to mean "opened empty" any more, so
                    // an empty value here is always the user having emptied it.
                    //
                    // No rebuild is kicked off from here: changeEpisode already
                    // compares the stored query against the one the playlist
                    // was built from, so the next episode change picks this up.
                    // Doing it with a collector instead is what was racing the
                    // load and anchoring the index on whichever won.
                    onEpisodeSearchQueryChange = { query ->
                        episodeSearchQuery = query
                        if (query.isEmpty()) {
                            PlaylistSearchScope.clearFor(state.anime.id)
                        }
                    },
                    // <-- AM (PLAYLIST_SEARCH_SCOPE)
                    // AM (EPISODE_SEARCH_MIN_COUNT) -->
                    // listItem, not the filtered list: filtering down to a handful
                    // of results must not make the control that did the filtering
                    // disappear.
                    episodeCount = listItem.size,
                    // <-- AM (EPISODE_SEARCH_MIN_COUNT)
                    // <-- AM (EPISODE_SEARCH)
                    titleAlphaProvider = { titleAlpha },
                    backgroundAlphaProvider = { backgroundAlpha },
                    // AY -->
                    modifier = Modifier.onSizeChanged { toolbarHeight = it.height },
                    // <-- AY
                )
            },
            bottomBar = {
                // AM (CUSTOM_EPISODE_ORDER) -->
                val selectedEpisodes = state.selectedEpisodes
                // <-- AM (CUSTOM_EPISODE_ORDER)
                SharedAnimeBottomActionMenu(
                    selected = selectedEpisodes,
                    // AM (ENCRYPT_ONE)
                    onClearSelection = { onAllEpisodeSelected(false) },
                    // AY -->
                    onEpisodeClicked = onEpisodeClicked,
                    alwaysUseExternalPlayer = alwaysUseExternalPlayer,
                    // <-- AY
                    onMultiBookmarkClicked = onMultiBookmarkClicked,
                    // AY -->
                    onMultiFillermarkClicked = onMultiFillermarkClicked,
                    // <-- AY
                    onMultiMarkAsSeenClicked = onMultiMarkAsSeenClicked,
                    onMarkPreviousAsSeenClicked = onMarkPreviousAsSeenClicked,
                    onDownloadEpisode = onDownloadEpisode,
                    onMultiDeleteClicked = onMultiDeleteClicked,
                    onAddEpisodesToQueue = onAddEpisodesToQueue,
                    // AM (EPISODE_NAMES) -->
                    onRenameEpisode = onRenameEpisode,
                    // <-- AM (EPISODE_NAMES)
                    // AM (CUSTOM_EPISODE_ORDER)
                    onChangeSeason = reorderActions.onChangeSeason,
                    fillFraction = 1f,
                )
            },
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            floatingActionButton = {
                val isFABVisible = remember(episodes, state.isReordering) {
                    episodes.fastAny { !it.episode.seen } && !isAnySelected && !state.isReordering
                }
                SmallExtendedFloatingActionButton(
                    text = {
                        val isWatching = remember(state.episodes) {
                            state.episodes.fastAny { it.episode.seen }
                        }
                        Text(
                            text = stringResource(
                                if (isWatching) MR.strings.action_resume else MR.strings.action_start,
                            ),
                        )
                    },
                    icon = { Icon(imageVector = Icons.Filled.PlayArrow, contentDescription = null) },
                    onClick = onContinueWatching,
                    expanded = itemListState.shouldExpandFAB(),
                    modifier = Modifier.animateFloatingActionButton(
                        // AM (A_FEED_BEING_WATCHED_HAS_NO_CONTINUE_BUTTON)
                        visible = isFABVisible && episodeScroller?.hidesContinueButton(itemListState) != true,
                        alignment = Alignment.BottomEnd,
                    ),
                )
            },
        ) { contentPadding ->
            val topPadding = contentPadding.calculateTopPadding()

            PullRefresh(
                refreshing = state.isRefreshingData,
                onRefresh = onRefresh,
                enabled = !isAnySelected,
                indicatorPadding = PaddingValues(top = topPadding),
            ) {
                val layoutDirection = LocalLayoutDirection.current
                // AY -->
                FastScrollIrregularLazyVerticalGrid(
                    // AM (ENTRY_SCROLLER): the scroll deltas the grid consumed
                    // are what the feed's speed gate reads.
                    modifier = Modifier
                        .fillMaxHeight()
                        .then(episodeScroller?.let { Modifier.nestedScroll(it.speed) } ?: Modifier),
                    state = itemListState,
                    columns = if (gridSize == 0) GridCells.Adaptive(128.dp) else GridCells.Fixed(gridSize),
                    contentPadding = PaddingValues(
                        start = GRID_PADDING + contentPadding.calculateStartPadding(layoutDirection),
                        end = GRID_PADDING + contentPadding.calculateEndPadding(layoutDirection),
                        bottom = contentPadding.calculateBottomPadding(),
                    ),
                    topContentPadding = contentPadding.calculateTopPadding(),
                ) {
                    // <-- AY
                    item(
                        key = EXACT_HEIGHT_KEY_PREFIX + AnimeScreenItem.INFO_BOX,
                        contentType = AnimeScreenItem.INFO_BOX,
                        // AY -->
                        span = { GridItemSpan(maxLineSpan) },
                        // <-- AY
                    ) {
                        AnimeInfoBox(
                            isTabletUi = false,
                            appBarPadding = topPadding,
                            anime = state.anime,
                            sourceName = remember { state.source.getNameForAnimeInfo() },
                            isStubSource = remember { state.source is StubSource },
                            onCoverClick = onCoverClicked,
                            doSearch = onSearch,
                            // AY -->
                            modifier = Modifier.ignorePadding(offsetGridPaddingPx),
                            // <-- AY
                        )
                    }

                    item(
                        key = EXACT_HEIGHT_KEY_PREFIX + AnimeScreenItem.ACTION_ROW,
                        contentType = AnimeScreenItem.ACTION_ROW,
                        // AY -->
                        span = { GridItemSpan(maxLineSpan) },
                        // <-- AY
                    ) {
                        AnimeActionRow(
                            favorite = state.anime.favorite,
                            trackingCount = state.trackingCount,
                            nextUpdate = nextUpdate,
                            isUserIntervalMode = state.anime.fetchInterval < 0,
                            // AM -->
                            isSyncingTrackers = state.isSyncingTrackers,
                            // <-- AM
                            onAddToLibraryClicked = onAddToLibraryClicked,
                            // AM (HEART_OPENS_CATEGORIES)
                            onLongClickFavorite = onLongClickFavorite,
                            onWebViewClicked = onWebViewClicked,
                            onWebViewLongClicked = onWebViewLongClicked,
                            onTrackingClicked = onTrackingClicked,
                            onEditIntervalClicked = onEditIntervalClicked,
                            // AY -->
                            modifier = Modifier.ignorePadding(offsetGridPaddingPx),
                            // <-- AY
                        )
                    }

                    item(
                        key = EXACT_HEIGHT_KEY_PREFIX + AnimeScreenItem.DESCRIPTION_WITH_TAG,
                        contentType = AnimeScreenItem.DESCRIPTION_WITH_TAG,
                        // AY -->
                        span = { GridItemSpan(maxLineSpan) },
                        // <-- AY
                    ) {
                        ExpandableAnimeDescription(
                            defaultExpandState = state.isFromSource,
                            description = state.anime.description,
                            // AM (TAG_LIMIT) -->
                            displayedTags = state.displayedTags,
                            onMoreTagsClicked = onMoreTagsClicked,
                            // <-- AM (TAG_LIMIT)
                            notes = state.anime.notes,
                            onTagSearch = onTagSearch,
                            // AM (TAG_SEARCH_MENU) -->
                            // The tag goes in as plain text. The field is a plain search
                            // field, and putting query syntax in it would show the user a
                            // format they never typed and have to understand to edit.
                            onTagEpisodeSearch = { episodeSearchQuery = it },
                            onTagGlobalSearch = onTagGlobalSearch,
                            canSearchPlaylist = listItem.size >= MIN_EPISODES_FOR_SEARCH,
                            // <-- AM (TAG_SEARCH_MENU)
                            onCopyTagToClipboard = onCopyTagToClipboard,
                            onEditNotes = onEditNotesClicked,
                            // AY -->
                            relations = state.relatedAnime,
                            onRelatedClick = onRelatedAnimeClicked,
                            onRelatedLongClick = onRelatedAnimeLongClicked,
                            // AM (DOUBLE_TAP_QUEUE)
                            onRelatedDoubleClick = onRelatedAnimeDoubleClicked,
                            relatedDisplayMode = relatedAnimeDisplayMode,
                            // <-- AY
                            // AY -->
                            modifier = Modifier.ignorePadding(offsetGridPaddingPx),
                            // <-- AY
                        )
                    }

                    item(
                        key = EXACT_HEIGHT_KEY_PREFIX + AnimeScreenItem.EPISODE_HEADER,
                        contentType = AnimeScreenItem.EPISODE_HEADER,
                        // AY -->
                        span = { GridItemSpan(maxLineSpan) },
                        // <-- AY
                    ) {
                        val missingEpisodeCount = remember(episodes) {
                            episodes.map { it.episode.episodeNumber }.missingEntriesCount()
                        }
                        // AY -->
                        val missingSeasonsCount = remember(seasons) {
                            seasons.map { it.seasonAnime.anime.seasonNumber }.missingEntriesCount()
                        }
                        ItemHeader(
                            enabled = !isAnySelected,
                            itemCount = when (state.anime.fetchType) {
                                FetchType.Seasons -> seasons.size
                                // AM (PLAYLIST_SEARCH_SCOPE) -->
                                // Counted off the visible list, so a search
                                // reduces it the way the filters already do.
                                // processedEpisodes has the filters applied but
                                // not the search, which is applied a layer
                                // later in filteredListItem.
                                FetchType.Episodes -> filteredListItem.count { it is EpisodeList.Item }
                                // <-- AM (PLAYLIST_SEARCH_SCOPE)
                            },
                            missingItemsCount = if (state.hideMissingEpisodes) {
                                0
                            } else {
                                when (state.anime.fetchType) {
                                    FetchType.Seasons -> missingSeasonsCount
                                    FetchType.Episodes -> missingEpisodeCount
                                }
                            },
                            onClick = onFilterClicked,
                            fetchType = state.anime.fetchType,
                            isShuffleEnabled = state.isShuffleEnabled,
                            onShuffleClick = onShuffleClicked,
                            modifier = Modifier.ignorePadding(offsetGridPaddingPx),
                        )
                        // <-- AY
                    }

                    // AY -->
                    when (state.anime.fetchType) {
                        FetchType.Seasons -> {
                            sharedSeasons(
                                anime = state.anime,
                                seasons = seasons,
                                containerHeight = containerHeightPx - toolbarHeight,
                                onSeasonClicked = onSeasonClicked,
                                // AM (DOUBLE_TAP_QUEUE)
                                onSeasonDoubleClicked = onSeasonDoubleClicked,
                                onClickContinueWatching = onClickContinueWatching,
                                listItemModifier = Modifier.ignorePadding(offsetGridPaddingPx),
                            )
                        }
                        // <-- AY
                        FetchType.Episodes -> {
                            // AM (CUSTOM_EPISODE_ORDER) -->
                            if (state.hasSeasonSwitcher) {
                                item(
                                    // Exact-height: keeps this row out of the fast scroller's
                                    // average episode-row height, like the airing-time row.
                                    key = EXACT_HEIGHT_KEY_PREFIX + AnimeScreenItem.SEASON_SWITCHER,
                                    contentType = AnimeScreenItem.SEASON_SWITCHER,
                                    span = { GridItemSpan(maxLineSpan) },
                                ) {
                                    EpisodeSeasonSwitcher(
                                        seasons = state.entrySeasons,
                                        seasonNumbers = state.seasonNumbers,
                                        activeSeasonNumber = state.activeSeasonNumber,
                                        onSeasonSelected = onSeasonSelected,
                                        modifier = Modifier.ignorePadding(offsetGridPaddingPx),
                                    )
                                }
                            }
                            // <-- AM (CUSTOM_EPISODE_ORDER)
                            // AY -->
                            if (state.airingTime > 0L) {
                                item(
                                    key = EXACT_HEIGHT_KEY_PREFIX + AnimeScreenItem.AIRING_TIME,
                                    contentType = AnimeScreenItem.AIRING_TIME,
                                    span = { GridItemSpan(maxLineSpan) },
                                ) {
                                    // Handles the second by second countdown
                                    var timer by remember { mutableLongStateOf(state.airingTime) }
                                    LaunchedEffect(key1 = timer) {
                                        if (timer > 0L) {
                                            delay(1.seconds)
                                            timer -= 1000L
                                        }
                                    }
                                    if (timer > 0L &&
                                        showNextEpisodeAirTime &&
                                        state.anime.status.toInt() != SAnime.COMPLETED
                                    ) {
                                        NextEpisodeAiringListItem(
                                            title = stringResource(
                                                AYMR.strings.display_mode_episode,
                                                formatEpisodeNumber(state.airingEpisodeNumber),
                                            ),
                                            date = formatTime(state.airingTime, useDayFormat = true),
                                            modifier = Modifier.ignorePadding(offsetGridPaddingPx),
                                        )
                                    }
                                }
                            }
                            // <-- AY

                            // AM (ENTRY_SCROLLER) -->
                            if (episodeScroller != null) {
                                episodeScrollerItems(
                                    state = episodeScroller,
                                    items = scrollerItems,
                                    anime = state.anime,
                                    isAnyEpisodeSelected = state.isAnySelected,
                                    onEpisodeClicked = onEpisodeClicked,
                                    onEpisodeSelected = onEpisodeSelected,
                                    onDownloadEpisode = onDownloadEpisode,
                                    onEpisodeRenameRequest = onEpisodeRenameRequest,
                                    onSubmitEpisodeSearch = {
                                        PlaylistSearchScope.submit(state.anime.id, episodeSearchQuery)
                                    },
                                    // AM (SCROLLER_CARD_ACTIONS_ROW)
                                    onWebViewClick = onEpisodeWebViewClicked,
                                    isDialogOpen = state.dialog != null,
                                    horizontalInset = GRID_PADDING,
                                )
                            } else {
                                sharedEpisodeItems(
                                    anime = state.anime,
                                    // AM (FILE_SIZE) -->
                                    source = state.source,
                                    showFileSize = showFileSize,
                                    // <-- AM (FILE_SIZE)
                                    // AM (MINIMAL_EPISODE_LIST) -->
                                    // <-- AM (MINIMAL_EPISODE_LIST)
                                    // AM (CUSTOM_EPISODE_ORDER) -->
                                    episodes = if (reorderUi.row != null) reorderUi.items else filteredListItem,
                                    // <-- AM (CUSTOM_EPISODE_ORDER)
                                    // AM (CUSTOM_EPISODE_ORDER) -->
                                    // Reorder mode: a tap always selects, even with nothing selected yet.
                                    isAnyEpisodeSelected = state.isAnySelected || state.isReordering,
                                    // <-- AM (CUSTOM_EPISODE_ORDER)
                                    // AY -->
                                    showSummaries = state.showSummaries,
                                    showPreviews = state.showPreviews,
                                    // <-- AY
                                    // AM (NOW_PLAYING_INDICATOR) -->
                                    nowPlaying = nowPlaying,
                                    // <-- AM (NOW_PLAYING_INDICATOR)
                                    // AM (CUSTOM_EPISODE_ORDER) -->
                                    episodeSwipeStartAction = if (state.isReordering) {
                                        LibraryPreferences.EpisodeSwipeAction.Disabled
                                    } else {
                                        episodeSwipeStartAction
                                    },
                                    episodeSwipeEndAction = if (state.isReordering) {
                                        LibraryPreferences.EpisodeSwipeAction.Disabled
                                    } else {
                                        episodeSwipeEndAction
                                    },
                                    reorder = reorderUi.row,
                                    // <-- AM (CUSTOM_EPISODE_ORDER)
                                    onEpisodeClicked = onEpisodeClicked,
                                    onDownloadEpisode = onDownloadEpisode,
                                    onEpisodeSelected = onEpisodeSelected,
                                    onEpisodeSwipe = onEpisodeSwipe,
                                    // AM (EPISODE_NAMES) -->
                                    onEpisodeRenameRequest = onEpisodeRenameRequest,
                                    isDialogOpen = state.dialog != null,
                                    // <-- AM (EPISODE_NAMES)
                                    // AM (PLAYLIST_SEARCH_SCOPE) -->
                                    onSubmitEpisodeSearch = {
                                        PlaylistSearchScope.submit(state.anime.id, episodeSearchQuery)
                                    },
                                    // <-- AM (PLAYLIST_SEARCH_SCOPE)
                                    itemModifier = Modifier.ignorePadding(offsetGridPaddingPx),
                                )
                            }
                            // <-- AM (ENTRY_SCROLLER)
                        }
                    }
                }
            }
        }

        // AM (ENTRY_SCROLLER) -->
        // Hosted here rather than by a card: a card is an item in a lazy grid
        // and can be scrolled out of composition, which would take the
        // expanded view down with it.
        if (episodeScroller != null) {
            EpisodeScrollerFullscreenHost(
                state = episodeScroller,
                items = scrollerItems,
                gridState = itemListState,
            )
        }
        // <-- AM (ENTRY_SCROLLER)
    }
}

@Composable
fun AnimeScreenLargeImpl(
    state: AnimeViewModel.State.Success,
    snackbarHostState: SnackbarHostState,
    nextUpdate: Instant?,
    episodeSwipeStartAction: LibraryPreferences.EpisodeSwipeAction,
    episodeSwipeEndAction: LibraryPreferences.EpisodeSwipeAction,
    // AY -->
    showNextEpisodeAirTime: Boolean,
    alwaysUseExternalPlayer: Boolean,
    // <-- AY
    navigateUp: () -> Unit,
    // AM (FILE_SIZE) -->
    showFileSize: Boolean,
    // <-- AM (FILE_SIZE)
    // AY -->
    onEpisodeClicked: (Episode, Boolean) -> Unit,
    // <-- AY
    onDownloadEpisode: ((List<EpisodeList.Item>, EpisodeDownloadAction) -> Unit)?,
    onAddToLibraryClicked: () -> Unit,
    // AM (HEART_OPENS_CATEGORIES) -->
    onLongClickFavorite: () -> Unit,
    // <-- AM (HEART_OPENS_CATEGORIES)
    onWebViewClicked: (() -> Unit)?,
    onWebViewLongClicked: (() -> Unit)?,
    // AM (SCROLLER_CARD_ACTIONS_ROW): a merge child's WebView target, for the
    // episode cards that belong to that child.
    onEpisodeWebViewClicked: ((Anime, AnimeSource) -> Unit)?,
    // AY -->
    onTrackingClicked: (() -> Unit)?,
    // <-- AY

    // For tags menu
    onTagSearch: (String) -> Unit,
    // AM (TAG_SEARCH_MENU) -->
    onTagGlobalSearch: (String) -> Unit,
    // <-- AM (TAG_SEARCH_MENU)
    onCopyTagToClipboard: (tag: String) -> Unit,

    onFilterButtonClicked: () -> Unit,
    onShuffleClicked: () -> Unit,
    onRefresh: () -> Unit,
    onContinueWatching: () -> Unit,
    onSearch: (query: String, global: Boolean) -> Unit,

    // For cover dialog
    onCoverClicked: () -> Unit,

    // For top action menu
    onShareClicked: (() -> Unit)?,
    onDownloadActionClicked: ((DownloadAction) -> Unit)?,
    onEditCategoryClicked: (() -> Unit)?,
    onEditIntervalClicked: (() -> Unit)?,
    onMigrateClicked: (() -> Unit)?,
    // AY -->
    onSettingsClicked: (() -> Unit)?,
    onSkipIntroClicked: (() -> Unit)?,
    // <-- AY
    // AM (CLEAR_ANIME) -->
    onClearAnimeClicked: () -> Unit,
    // <-- AM (CLEAR_ANIME)
    // AM (CUSTOM_INFORMATION) -->
    onEditInfoClicked: () -> Unit,
    // AM (MERGE_SEASONS) -->
    onMergeSettingsClicked: () -> Unit,
    // <-- AM (MERGE_SEASONS)
    // AM (CUSTOM_EPISODE_ORDER) -->
    onSeasonSelected: (Long) -> Unit,
    // <-- AM (CUSTOM_EPISODE_ORDER)
    // <-- AM (CUSTOM_INFORMATION)
    onEditNotesClicked: () -> Unit,
    // AM (LOCAL_THUMBNAIL_LOOKUP) -->
    // AM (EPISODE_VIEW_MODE) -->
    episodeViewMode: EpisodeViewMode,
    onEpisodeViewModeSelected: (EpisodeViewMode) -> Unit,
    // <-- AM (EPISODE_VIEW_MODE)
    // <-- AM (LOCAL_THUMBNAIL_LOOKUP)

    // For bottom action menu
    onMultiBookmarkClicked: (List<Episode>, bookmarked: Boolean) -> Unit,
    // AY -->
    onMultiFillermarkClicked: (List<Episode>, fillermarked: Boolean) -> Unit,
    // <-- AY
    onMultiMarkAsSeenClicked: (List<Episode>, markAsSeen: Boolean) -> Unit,
    onMarkPreviousAsSeenClicked: (Episode) -> Unit,
    onMultiDeleteClicked: (List<Episode>) -> Unit,
    // AM (QUEUE_EPISODE_SELECTION)
    onAddEpisodesToQueue: () -> Unit,

    // For swipe actions
    onEpisodeSwipe: (EpisodeList.Item, LibraryPreferences.EpisodeSwipeAction) -> Unit,

    // Episode selection
    onEpisodeSelected: (EpisodeList.Item, Boolean, Boolean) -> Unit,
    onAllEpisodeSelected: (Boolean) -> Unit,
    onInvertSelection: () -> Unit,
    // AM (EPISODE_NAMES) -->
    onRenameEpisode: () -> Unit,
    onEpisodeRenameRequest: (EpisodeList.Item) -> Unit,
    // <-- AM (EPISODE_NAMES)
    // AM (CUSTOM_EPISODE_ORDER) -->
    reorderActions: EpisodeReorderActions,
    // <-- AM (CUSTOM_EPISODE_ORDER)

    // AY -->
    // Season clicked
    onSeasonClicked: (SeasonAnime) -> Unit,
    // AM (DOUBLE_TAP_QUEUE)
    onSeasonDoubleClicked: ((SeasonAnime) -> Unit)? = null,
    onClickContinueWatching: ((SeasonAnime) -> Unit)?,

    // Related anime clicked
    onRelatedAnimeClicked: (Anime) -> Unit,
    onRelatedAnimeLongClicked: (Anime) -> Unit,
    // AM (DOUBLE_TAP_QUEUE)
    onRelatedAnimeDoubleClicked: ((Anime) -> Unit)? = null,
    relatedAnimeDisplayMode: LibraryDisplayMode,
    // <-- AY
    // AM (TAG_LIMIT) -->
    onMoreTagsClicked: () -> Unit,
    onSetTagsVisible: (tags: Collection<String>, visible: Boolean) -> Unit,
    onUnpinTags: (tags: Collection<String>) -> Unit,
    // AM (TAG_LOCKS)
    onToggleTagLock: () -> Unit,
    // AM (ADULT_NOTIFICATIONS)
    onToggleTagsAdult: () -> Unit,
    // AM (TAG_BLACKLIST)
    onRestoreTags: (tags: Collection<String>) -> Unit,
    onAddTag: (String) -> Unit,
    onDeleteTags: (tags: Collection<String>) -> Unit,
    onDismissTagsDialog: () -> Unit,
    // AM (EPISODE_TAGS)
    onToggleTagsFillermark: () -> Unit,
    // <-- AM (TAG_LIMIT)
) {
    val layoutDirection = LocalLayoutDirection.current
    val density = LocalDensity.current

    val (episodes, seasons, listItem, isAnySelected) = remember(state) {
        StateUIData(
            episodes = state.processedEpisodes,
            seasons = state.processedSeasons,
            listItem = state.episodeListItems,
            isAnySelected = state.isAnySelected,
        )
    }

    // AM (EPISODE_SEARCH) -->
    // AM (PLAYLIST_SEARCH_SCOPE) -->
    // Deliberately NOT seeded from the submitted query - the field opens empty
    // and collapsed every time, as it did before scoping existed. An entry
    // screen that arrived pre-filtered hid episodes with no visible cause, and
    // the submitted query is already shown in the player's episode-list dialog,
    // which is where it is legible while something is playing. Submission still
    // happens on episode tap below, so the dialog stays current with whatever
    // was last filtered here.
    // <-- AM (PLAYLIST_SEARCH_SCOPE)
    var episodeSearchQuery by remember { mutableStateOf("") }
    // AM (TAG_LIMIT) -->
    // Rendered here rather than with the screen's other dialogs because one of the
    // tag actions it offers scopes the episode search, whose field state is local to
    // this composable.
    val tagsDialog = state.dialog
    if (tagsDialog is AnimeViewModel.Dialog.Tags) {
        TagVisibilityDialog(
            // AM (EPISODE_TAGS): pointed at one episode, the split is that
            // episode's - its own tags against the rest of its owner's.
            displayedTags = state.episodeDisplayedTags.takeIf { tagsDialog.episodeId != null }
                ?: state.displayedTags,
            sourceCounts = tagsDialog.sourceCounts,
            // AM (EPISODE_TAGS)
            fillermark = tagsDialog.isFillermarked.takeIf { tagsDialog.episodeId != null },
            onToggleFillermark = onToggleTagsFillermark,
            // AM (TAG_LOCKS)
            locked = state.tagsLocked,
            onToggleLock = onToggleTagLock,
            // AM (ADULT_NOTIFICATIONS)
            adult = tagsDialog.adult,
            onToggleAdult = onToggleTagsAdult,
            // AM (EPISODE_TAGS): the user's own tags in the scope the popout is
            // actually about - the episode's placed rows, or the entry's added
            // tags plus the ones it only has because its episodes carry them.
            deletableTags = tagsDialog.deletableTags,
            // AM (TAG_BLACKLIST)
            blacklistedTags = tagsDialog.blacklistedTags,
            onRestoreTags = onRestoreTags,
            canSearchPlaylist = listItem.size >= MIN_EPISODES_FOR_SEARCH,
            onDismissRequest = onDismissTagsDialog,
            onSetTagsVisible = onSetTagsVisible,
            onUnpinTags = onUnpinTags,
            onAddTag = onAddTag,
            onDeleteTags = onDeleteTags,
            onTagSearch = onTagSearch,
            onTagGlobalSearch = onTagGlobalSearch,
            onTagEpisodeSearch = { episodeSearchQuery = it },
            onCopyTagToClipboard = onCopyTagToClipboard,
        )
    }
    // <-- AM (TAG_LIMIT)
    // AM (CUSTOM_EPISODE_ORDER) -->
    // Search is a display layer too: reorder mode edits the whole order.
    val filteredListItem = remember(listItem, episodeSearchQuery, state.isReordering) {
        val query = episodeSearchQuery
        if (query.isBlank() || state.isReordering) {
            // <-- AM (CUSTOM_EPISODE_ORDER)
            listItem
        } else {
            // AM (EPISODE_TAG_SEARCH) -->
            // The library search grammar, matched per episode against the
            // entry it belongs to - the child on a merged entry, so tag: and
            // source: mean that child's tags and source rather than the
            // parent's. Matching displayName rather than episode.name also
            // makes a renamed episode, or a single-episode source showing its
            // source's title, findable by the only name the list shows it
            // under.
            val queryNode = QueryNode.from(query)
            listItem.filterIsInstance<EpisodeList.Item>().filter { item ->
                queryNode.matches(
                    item.toSearchFields(
                        state.anime,
                        state.source.name,
                        // AM (EPISODE_TAGS)
                        state.episodeTags.byEpisodeId,
                    ),
                )
            }
            // <-- AM (EPISODE_TAG_SEARCH)
        }
    }
    // <-- AM (EPISODE_SEARCH)

    // AM (NOW_PLAYING_INDICATOR) -->
    val nowPlaying = rememberNowPlaying(state.anime.id)
    // <-- AM (NOW_PLAYING_INDICATOR)

    val insetPadding = WindowInsets.systemBars.only(WindowInsetsSides.Horizontal).asPaddingValues()
    var topBarHeight by remember { mutableIntStateOf(0) }
    // AY -->
    val offsetGridPaddingPx = with(density) { GRID_PADDING.roundToPx() }
    val gridSize = remember(state.anime) { state.anime.seasonDisplayGridSize }

    val itemListState = rememberLazyGridState()
    // <-- AY

    // AM (CUSTOM_EPISODE_ORDER) -->
    val reorderUi = rememberEpisodeReorder(
        enabled = state.isReordering,
        gridState = itemListState,
        items = remember(filteredListItem) { filteredListItem.filterIsInstance<EpisodeList.Item>() },
        selectedIds = remember(state.selectedEpisodes) { state.selectedEpisodes.mapTo(HashSet()) { it.id } },
        mirrored = state.anime.sortDescending(),
        seasonOf = { id ->
            state.activeSeasonNumber ?: state.episodeSeasonById[id] ?: MERGE_DEFAULT_SEASON_NUMBER
        },
        onMove = reorderActions.onMove,
    )
    // <-- AM (CUSTOM_EPISODE_ORDER)

    // AM (CUSTOM_EPISODE_ORDER) -->
    BackHandler(enabled = isAnySelected || state.isReordering) {
        if (state.isReordering) reorderActions.onExit() else onAllEpisodeSelected(false)
    }
    // <-- AM (CUSTOM_EPISODE_ORDER)

    // AM (ENTRY_SCROLLER) -->
    // The episode feed's own state, built only while the entry is in scroller
    // view: in the other two views nothing here holds a player or starts
    // anything. Reorder mode falls back to rows - dragging a card that is
    // playing is not a gesture this view has.
    val scrollerItems = remember(filteredListItem) { filteredListItem.filterIsInstance<EpisodeList.Item>() }
    val episodeScroller = rememberEpisodeScrollerState(
        enabled = state.anime.fetchType == FetchType.Episodes &&
            state.anime.episodeViewMode() == EpisodeViewMode.SCROLLER &&
            !state.isReordering,
        anime = state.anime,
        source = state.source,
        gridState = itemListState,
    )
    if (episodeScroller != null) {
        EpisodeScrollerActiveCardEffect(
            state = episodeScroller,
            gridState = itemListState,
            items = scrollerItems,
        )
    }
    // <-- AM (ENTRY_SCROLLER)

    // AY -->
    BoxWithConstraints {
        val density = LocalDensity.current
        val containerHeightPx = with(density) { this@BoxWithConstraints.maxHeight.roundToPx() }
        // <-- AY
        Scaffold(
            topBar = {
                // AM (CUSTOM_EPISODE_ORDER) -->
                val selectedEpisodeCount = state.selectedEpisodes.size
                // <-- AM (CUSTOM_EPISODE_ORDER)
                AnimeToolbar(
                    modifier = Modifier.onSizeChanged { topBarHeight = it.height },
                    title = state.anime.title,
                    hasFilters = state.filterActive,
                    navigateUp = navigateUp,
                    onClickFilter = onFilterButtonClicked,
                    onClickShare = onShareClicked,
                    onClickDownload = onDownloadActionClicked,
                    onClickEditCategory = onEditCategoryClicked,
                    onClickRefresh = onRefresh,
                    onClickMigrate = onMigrateClicked,
                    // AY -->
                    onClickSettings = onSettingsClicked,
                    onClickSkipIntro = onSkipIntroClicked,
                    // <-- AY
                    // AM (CUSTOM_INFORMATION) -->
                    onClickClearAnime = onClearAnimeClicked,
                    onClickEditInfo = onEditInfoClicked.takeIf { state.anime.favorite },
                    // AM (MERGE_SEASONS) -->
                    onClickMergeSettings = onMergeSettingsClicked.takeIf {
                        state.anime.source == MERGED_SOURCE_ID
                    },
                    // <-- AM (MERGE_SEASONS)
                    // <-- AM (CUSTOM_INFORMATION)
                    // AM (ENCRYPT_ONE)
                    animeId = state.anime.id,
                    onClickEditNotes = onEditNotesClicked,
                    // AM (LOCAL_THUMBNAIL_LOOKUP) -->
                    episodeViewMode = state.anime.episodeViewMode(),
                    onEpisodeViewModeSelected = onEpisodeViewModeSelected,
                    // <-- AM (LOCAL_THUMBNAIL_LOOKUP)
                    // AM (CUSTOM_EPISODE_ORDER) -->
                    onCancelActionMode = {
                        if (state.isReordering) reorderActions.onExit() else onAllEpisodeSelected(false)
                    },
                    // <-- AM (CUSTOM_EPISODE_ORDER)
                    actionModeCounter = selectedEpisodeCount,
                    onSelectAll = { onAllEpisodeSelected(true) },
                    onInvertSelection = { onInvertSelection() },
                    // AM (CUSTOM_EPISODE_ORDER) -->
                    isReordering = state.isReordering,
                    onToggleReorder = {
                        if (state.isReordering) reorderActions.onLeave() else reorderActions.onEnter()
                    }.takeIf { state.canReorder },
                    // <-- AM (CUSTOM_EPISODE_ORDER)
                    // AM (EPISODE_SEARCH) -->
                    episodeSearchQuery = episodeSearchQuery,
                    // AM (PLAYLIST_SEARCH_SCOPE) -->
                    // Emptying the field unscopes the playlist without waiting
                    // for an episode tap. Back and the X both route through
                    // here, so closing the search and clearing it unfilter by
                    // the same path rather than needing a case each.
                    //
                    // The transition gate the closed state needed is gone with
                    // it: nothing sends "" to mean "opened empty" any more, so
                    // an empty value here is always the user having emptied it.
                    //
                    // No rebuild is kicked off from here: changeEpisode already
                    // compares the stored query against the one the playlist
                    // was built from, so the next episode change picks this up.
                    // Doing it with a collector instead is what was racing the
                    // load and anchoring the index on whichever won.
                    onEpisodeSearchQueryChange = { query ->
                        episodeSearchQuery = query
                        if (query.isEmpty()) {
                            PlaylistSearchScope.clearFor(state.anime.id)
                        }
                    },
                    // <-- AM (PLAYLIST_SEARCH_SCOPE)
                    // AM (EPISODE_SEARCH_MIN_COUNT) -->
                    // listItem, not the filtered list: filtering down to a handful
                    // of results must not make the control that did the filtering
                    // disappear.
                    episodeCount = listItem.size,
                    // <-- AM (EPISODE_SEARCH_MIN_COUNT)
                    // <-- AM (EPISODE_SEARCH)
                    titleAlphaProvider = { 1f },
                    backgroundAlphaProvider = { 1f },
                )
            },
            bottomBar = {
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.BottomEnd,
                ) {
                    // AM (CUSTOM_EPISODE_ORDER) -->
                    val selectedEpisodes = state.selectedEpisodes
                    // <-- AM (CUSTOM_EPISODE_ORDER)
                    SharedAnimeBottomActionMenu(
                        selected = selectedEpisodes,
                        // AM (ENCRYPT_ONE)
                        onClearSelection = { onAllEpisodeSelected(false) },
                        // AY -->
                        onEpisodeClicked = onEpisodeClicked,
                        alwaysUseExternalPlayer = alwaysUseExternalPlayer,
                        // <-- AY
                        onMultiBookmarkClicked = onMultiBookmarkClicked,
                        // AY -->
                        onMultiFillermarkClicked = onMultiFillermarkClicked,
                        // <-- AY
                        onMultiMarkAsSeenClicked = onMultiMarkAsSeenClicked,
                        onMarkPreviousAsSeenClicked = onMarkPreviousAsSeenClicked,
                        onDownloadEpisode = onDownloadEpisode,
                        onMultiDeleteClicked = onMultiDeleteClicked,
                        onAddEpisodesToQueue = onAddEpisodesToQueue,
                        // AM (EPISODE_NAMES) -->
                        onRenameEpisode = onRenameEpisode,
                        // <-- AM (EPISODE_NAMES)
                        // AM (CUSTOM_EPISODE_ORDER)
                        onChangeSeason = reorderActions.onChangeSeason,
                        fillFraction = 0.5f,
                    )
                }
            },
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            floatingActionButton = {
                val isFABVisible = remember(episodes, state.isReordering) {
                    episodes.fastAny { !it.episode.seen } && !isAnySelected && !state.isReordering
                }
                SmallExtendedFloatingActionButton(
                    text = {
                        val isWatching = remember(state.episodes) {
                            state.episodes.fastAny { it.episode.seen }
                        }
                        Text(
                            text = stringResource(
                                if (isWatching) MR.strings.action_resume else MR.strings.action_start,
                            ),
                        )
                    },
                    icon = { Icon(imageVector = Icons.Filled.PlayArrow, contentDescription = null) },
                    onClick = onContinueWatching,
                    expanded = itemListState.shouldExpandFAB(),
                    modifier = Modifier.animateFloatingActionButton(
                        // AM (A_FEED_BEING_WATCHED_HAS_NO_CONTINUE_BUTTON)
                        visible = isFABVisible && episodeScroller?.hidesContinueButton(itemListState) != true,
                        alignment = Alignment.BottomEnd,
                    ),
                )
            },
        ) { contentPadding ->
            PullRefresh(
                refreshing = state.isRefreshingData,
                onRefresh = onRefresh,
                enabled = !isAnySelected,
                indicatorPadding = PaddingValues(
                    start = insetPadding.calculateStartPadding(layoutDirection),
                    top = with(density) { topBarHeight.toDp() },
                    end = insetPadding.calculateEndPadding(layoutDirection),
                ),
            ) {
                TwoPanelBox(
                    modifier = Modifier.padding(
                        start = contentPadding.calculateStartPadding(layoutDirection),
                        end = contentPadding.calculateEndPadding(layoutDirection),
                    ),
                    startContent = {
                        Column(
                            modifier = Modifier
                                .verticalScroll(rememberScrollState())
                                .padding(bottom = contentPadding.calculateBottomPadding()),
                        ) {
                            AnimeInfoBox(
                                isTabletUi = true,
                                appBarPadding = contentPadding.calculateTopPadding(),
                                anime = state.anime,
                                sourceName = remember { state.source.getNameForAnimeInfo() },
                                isStubSource = remember { state.source is StubSource },
                                onCoverClick = onCoverClicked,
                                doSearch = onSearch,
                            )
                            AnimeActionRow(
                                favorite = state.anime.favorite,
                                trackingCount = state.trackingCount,
                                nextUpdate = nextUpdate,
                                isUserIntervalMode = state.anime.fetchInterval < 0,
                                // AM -->
                                isSyncingTrackers = state.isSyncingTrackers,
                                // <-- AM
                                onAddToLibraryClicked = onAddToLibraryClicked,
                                // AM (HEART_OPENS_CATEGORIES)
                                onLongClickFavorite = onLongClickFavorite,
                                onWebViewClicked = onWebViewClicked,
                                onWebViewLongClicked = onWebViewLongClicked,
                                onTrackingClicked = onTrackingClicked,
                                onEditIntervalClicked = onEditIntervalClicked,
                            )
                            ExpandableAnimeDescription(
                                defaultExpandState = true,
                                description = state.anime.description,
                                // AM (TAG_LIMIT) -->
                                displayedTags = state.displayedTags,
                                onMoreTagsClicked = onMoreTagsClicked,
                                // <-- AM (TAG_LIMIT)
                                notes = state.anime.notes,
                                onTagSearch = onTagSearch,
                                // AM (TAG_SEARCH_MENU) -->
                                // The tag goes in as plain text. The field is a plain search
                                // field, and putting query syntax in it would show the user a
                                // format they never typed and have to understand to edit.
                                onTagEpisodeSearch = { episodeSearchQuery = it },
                                onTagGlobalSearch = onTagGlobalSearch,
                                canSearchPlaylist = listItem.size >= MIN_EPISODES_FOR_SEARCH,
                                // <-- AM (TAG_SEARCH_MENU)
                                onCopyTagToClipboard = onCopyTagToClipboard,
                                onEditNotes = onEditNotesClicked,
                                // AY -->
                                relations = state.relatedAnime,
                                onRelatedClick = onRelatedAnimeClicked,
                                onRelatedLongClick = onRelatedAnimeLongClicked,
                                // AM (DOUBLE_TAP_QUEUE)
                                onRelatedDoubleClick = onRelatedAnimeDoubleClicked,
                                relatedDisplayMode = relatedAnimeDisplayMode,
                                // <-- AY
                            )
                        }
                    },
                    endContent = {
                        // AY -->
                        FastScrollIrregularLazyVerticalGrid(
                            // AM (ENTRY_SCROLLER): the scroll deltas the grid
                            // consumed are what the feed's speed gate reads.
                            modifier = Modifier
                                .fillMaxHeight()
                                .then(episodeScroller?.let { Modifier.nestedScroll(it.speed) } ?: Modifier),
                            state = itemListState,
                            columns = if (gridSize == 0) GridCells.Adaptive(128.dp) else GridCells.Fixed(gridSize),
                            contentPadding = PaddingValues(
                                start = GRID_PADDING,
                                end = GRID_PADDING,
                                top = contentPadding.calculateTopPadding(),
                                bottom = contentPadding.calculateBottomPadding(),
                            ),
                            topContentPadding = contentPadding.calculateTopPadding(),
                        ) {
                            // <-- AY
                            item(
                                key = EXACT_HEIGHT_KEY_PREFIX + AnimeScreenItem.EPISODE_HEADER,
                                contentType = AnimeScreenItem.EPISODE_HEADER,
                                // AY -->
                                span = { GridItemSpan(maxLineSpan) },
                                // <-- AY
                            ) {
                                val missingEpisodeCount = remember(episodes) {
                                    episodes.map { it.episode.episodeNumber }.missingEntriesCount()
                                }
                                // AY -->
                                val missingSeasonsCount = remember(seasons) {
                                    seasons.map { it.seasonAnime.anime.seasonNumber }.missingEntriesCount()
                                }
                                ItemHeader(
                                    enabled = !isAnySelected,
                                    itemCount = when (state.anime.fetchType) {
                                        FetchType.Seasons -> seasons.size
                                        // AM (PLAYLIST_SEARCH_SCOPE) -->
                                        FetchType.Episodes ->
                                            filteredListItem.count { it is EpisodeList.Item }
                                        // <-- AM (PLAYLIST_SEARCH_SCOPE)
                                    },
                                    missingItemsCount = if (state.hideMissingEpisodes) {
                                        0
                                    } else {
                                        when (state.anime.fetchType) {
                                            FetchType.Seasons -> missingSeasonsCount
                                            FetchType.Episodes -> missingEpisodeCount
                                        }
                                    },
                                    onClick = onFilterButtonClicked,
                                    fetchType = state.anime.fetchType,
                                    isShuffleEnabled = state.isShuffleEnabled,
                                    onShuffleClick = onShuffleClicked,
                                    modifier = Modifier.ignorePadding(offsetGridPaddingPx),
                                )
                                // <-- AY
                            }

                            // AY -->
                            when (state.anime.fetchType) {
                                FetchType.Seasons -> {
                                    sharedSeasons(
                                        anime = state.anime,
                                        seasons = seasons,
                                        containerHeight = containerHeightPx - topBarHeight,
                                        onSeasonClicked = onSeasonClicked,
                                        // AM (DOUBLE_TAP_QUEUE)
                                        onSeasonDoubleClicked = onSeasonDoubleClicked,
                                        onClickContinueWatching = onClickContinueWatching,
                                        listItemModifier = Modifier.ignorePadding(offsetGridPaddingPx),
                                    )
                                }
                                // <-- AY
                                FetchType.Episodes -> {
                                    // AM (CUSTOM_EPISODE_ORDER) -->
                                    if (state.hasSeasonSwitcher) {
                                        item(
                                            // Exact-height: keeps this row out of the fast scroller's
                                            // average episode-row height, like the airing-time row.
                                            key = EXACT_HEIGHT_KEY_PREFIX + AnimeScreenItem.SEASON_SWITCHER,
                                            contentType = AnimeScreenItem.SEASON_SWITCHER,
                                        ) {
                                            EpisodeSeasonSwitcher(
                                                seasons = state.entrySeasons,
                                                seasonNumbers = state.seasonNumbers,
                                                activeSeasonNumber = state.activeSeasonNumber,
                                                onSeasonSelected = onSeasonSelected,
                                                modifier = Modifier.ignorePadding(offsetGridPaddingPx),
                                            )
                                        }
                                    }
                                    // <-- AM (CUSTOM_EPISODE_ORDER)
                                    // AY -->
                                    if (state.airingTime > 0L) {
                                        item(
                                            key = EXACT_HEIGHT_KEY_PREFIX + AnimeScreenItem.AIRING_TIME,
                                            contentType = AnimeScreenItem.AIRING_TIME,
                                        ) {
                                            // Handles the second by second countdown
                                            var timer by remember { mutableLongStateOf(state.airingTime) }
                                            LaunchedEffect(key1 = timer) {
                                                if (timer > 0L) {
                                                    delay(1.seconds)
                                                    timer -= 1000L
                                                }
                                            }
                                            if (timer > 0L &&
                                                showNextEpisodeAirTime &&
                                                state.anime.status.toInt() != SAnime.COMPLETED
                                            ) {
                                                NextEpisodeAiringListItem(
                                                    title = stringResource(
                                                        AYMR.strings.display_mode_episode,
                                                        formatEpisodeNumber(state.airingEpisodeNumber),
                                                    ),
                                                    date = formatTime(state.airingTime, useDayFormat = true),
                                                    modifier = Modifier.ignorePadding(offsetGridPaddingPx),
                                                )
                                            }
                                        }
                                    }
                                    // <-- AY

                                    // AM (ENTRY_SCROLLER) -->
                                    if (episodeScroller != null) {
                                        episodeScrollerItems(
                                            state = episodeScroller,
                                            items = scrollerItems,
                                            anime = state.anime,
                                            isAnyEpisodeSelected = state.isAnySelected,
                                            onEpisodeClicked = onEpisodeClicked,
                                            onEpisodeSelected = onEpisodeSelected,
                                            onDownloadEpisode = onDownloadEpisode,
                                            onEpisodeRenameRequest = onEpisodeRenameRequest,
                                            onSubmitEpisodeSearch = {
                                                PlaylistSearchScope.submit(state.anime.id, episodeSearchQuery)
                                            },
                                            // AM (SCROLLER_CARD_ACTIONS_ROW)
                                            onWebViewClick = onEpisodeWebViewClicked,
                                            isDialogOpen = state.dialog != null,
                                            horizontalInset = GRID_PADDING,
                                        )
                                    } else {
                                        sharedEpisodeItems(
                                            anime = state.anime,
                                            // AM (FILE_SIZE) -->
                                            source = state.source,
                                            showFileSize = showFileSize,
                                            // <-- AM (FILE_SIZE)
                                            // AM (MINIMAL_EPISODE_LIST) -->
                                            // <-- AM (MINIMAL_EPISODE_LIST)
                                            // AM (CUSTOM_EPISODE_ORDER) -->
                                            episodes = if (reorderUi.row != null) reorderUi.items else filteredListItem,
                                            // <-- AM (CUSTOM_EPISODE_ORDER)
                                            // AM (CUSTOM_EPISODE_ORDER) -->
                                            // Reorder mode: a tap always selects, even with nothing selected yet.
                                            isAnyEpisodeSelected = state.isAnySelected || state.isReordering,
                                            // <-- AM (CUSTOM_EPISODE_ORDER)
                                            // AY -->
                                            showSummaries = state.showSummaries,
                                            showPreviews = state.showPreviews,
                                            // <-- AY
                                            // AM (NOW_PLAYING_INDICATOR) -->
                                            nowPlaying = nowPlaying,
                                            // <-- AM (NOW_PLAYING_INDICATOR)
                                            // AM (CUSTOM_EPISODE_ORDER) -->
                                            episodeSwipeStartAction = if (state.isReordering) {
                                                LibraryPreferences.EpisodeSwipeAction.Disabled
                                            } else {
                                                episodeSwipeStartAction
                                            },
                                            episodeSwipeEndAction = if (state.isReordering) {
                                                LibraryPreferences.EpisodeSwipeAction.Disabled
                                            } else {
                                                episodeSwipeEndAction
                                            },
                                            reorder = reorderUi.row,
                                            // <-- AM (CUSTOM_EPISODE_ORDER)
                                            onEpisodeClicked = onEpisodeClicked,
                                            onDownloadEpisode = onDownloadEpisode,
                                            onEpisodeSelected = onEpisodeSelected,
                                            onEpisodeSwipe = onEpisodeSwipe,
                                            // AM (EPISODE_NAMES) -->
                                            onEpisodeRenameRequest = onEpisodeRenameRequest,
                                            isDialogOpen = state.dialog != null,
                                            // <-- AM (EPISODE_NAMES)
                                            // AM (PLAYLIST_SEARCH_SCOPE) -->
                                            onSubmitEpisodeSearch = {
                                                PlaylistSearchScope.submit(state.anime.id, episodeSearchQuery)
                                            },
                                            // <-- AM (PLAYLIST_SEARCH_SCOPE)
                                            // AY -->
                                            itemModifier = Modifier.ignorePadding(offsetGridPaddingPx),
                                            // <-- AY
                                        )
                                    }
                                    // <-- AM (ENTRY_SCROLLER)
                                }
                            }
                        }
                    },
                )
            }
        }

        // AM (ENTRY_SCROLLER) -->
        // Hosted here rather than by a card: a card is an item in a lazy grid
        // and can be scrolled out of composition, which would take the
        // expanded view down with it.
        if (episodeScroller != null) {
            EpisodeScrollerFullscreenHost(
                state = episodeScroller,
                items = scrollerItems,
                gridState = itemListState,
            )
        }
        // <-- AM (ENTRY_SCROLLER)
    }
}

@Composable
private fun SharedAnimeBottomActionMenu(
    selected: List<EpisodeList.Item>,
    // AY -->
    onEpisodeClicked: (Episode, Boolean) -> Unit,
    alwaysUseExternalPlayer: Boolean,
    // <-- AY
    onMultiBookmarkClicked: (List<Episode>, bookmarked: Boolean) -> Unit,
    // AY -->
    onMultiFillermarkClicked: (List<Episode>, fillermarked: Boolean) -> Unit,
    // <-- AY
    onMultiMarkAsSeenClicked: (List<Episode>, markAsSeen: Boolean) -> Unit,
    onMarkPreviousAsSeenClicked: (Episode) -> Unit,
    onDownloadEpisode: ((List<EpisodeList.Item>, EpisodeDownloadAction) -> Unit)?,
    onMultiDeleteClicked: (List<Episode>) -> Unit,
    // AM (QUEUE_EPISODE_SELECTION)
    onAddEpisodesToQueue: () -> Unit,
    // AM (EPISODE_NAMES) -->
    onRenameEpisode: () -> Unit,
    // <-- AM (EPISODE_NAMES)
    // AM (CUSTOM_EPISODE_ORDER) -->
    onChangeSeason: () -> Unit,
    // <-- AM (CUSTOM_EPISODE_ORDER)
    // AM (ENCRYPT_ONE)
    onClearSelection: () -> Unit,
    fillFraction: Float,
    modifier: Modifier = Modifier,
) {
    // AM (ENCRYPT_ONE)
    val encryptionOptions = encryptionOptionsOf(selected.fastMap { it.episode.id })
    // AM (ENCRYPTED_DOWNLOADS): which no other app can open.
    val downloadManager = LocalContext.current.appGraph.downloadManager
    val getAnime = LocalContext.current.appGraph.getAnime
    val single = selected.singleOrNull()?.episode
    val isEncrypted by produceState(false, single?.id) {
        value = single != null && withIOContext {
            getAnime.await(single.animeId)?.let { downloadManager.isEncrypted(it.source, single.url) } == true
        }
    }
    AnimeBottomActionMenu(
        visible = selected.isNotEmpty(),
        modifier = modifier.fillMaxWidth(fillFraction),
        onBookmarkClicked = {
            onMultiBookmarkClicked.invoke(selected.fastMap { it.episode }, true)
        }.takeIf { selected.fastAny { !it.episode.bookmark } },
        onRemoveBookmarkClicked = {
            onMultiBookmarkClicked.invoke(selected.fastMap { it.episode }, false)
        }.takeIf { selected.fastAll { it.episode.bookmark } },
        // AY -->
        onFillermarkClicked = {
            onMultiFillermarkClicked.invoke(selected.fastMap { it.episode }, true)
        }.takeIf { selected.fastAny { !it.episode.fillermark } },
        onRemoveFillermarkClicked = {
            onMultiFillermarkClicked.invoke(selected.fastMap { it.episode }, false)
        }.takeIf { selected.fastAll { it.episode.fillermark } },
        // <-- AY
        onMarkAsSeenClicked = {
            onMultiMarkAsSeenClicked(selected.fastMap { it.episode }, true)
        }.takeIf { selected.fastAny { !it.episode.seen } },
        onMarkAsUnseenClicked = {
            onMultiMarkAsSeenClicked(selected.fastMap { it.episode }, false)
        }.takeIf { selected.fastAny { it.episode.seen || it.episode.lastSecondSeen > 0L } },
        onMarkPreviousAsSeenClicked = {
            onMarkPreviousAsSeenClicked(selected[0].episode)
        }.takeIf { selected.size == 1 },
        onDownloadClicked = {
            onDownloadEpisode!!(selected.toList(), EpisodeDownloadAction.START)
        }.takeIf {
            onDownloadEpisode != null && selected.fastAny { it.downloadState != Download.State.DOWNLOADED }
        },
        onDeleteClicked = {
            onMultiDeleteClicked(selected.fastMap { it.episode })
        }.takeIf {
            selected.fastAny { it.downloadState == Download.State.DOWNLOADED }
        },
        // AY -->
        onExternalClicked = {
            onEpisodeClicked(selected.fastMap { it.episode }.first(), true)
        }.takeIf { !alwaysUseExternalPlayer && selected.size == 1 && !isEncrypted },
        onInternalClicked = {
            onEpisodeClicked(selected.fastMap { it.episode }.first(), true)
        }.takeIf { alwaysUseExternalPlayer && selected.size == 1 },
        // <-- AY
        // AM (EPISODE_NAMES) -->
        // One name, one episode: the view model ignores the call for any other
        // selection size, so don't offer it.
        onRenameClicked = onRenameEpisode.takeIf { selected.size == 1 },
        // <-- AM (EPISODE_NAMES)
        // AM (CUSTOM_EPISODE_ORDER)
        onChangeSeasonClicked = onChangeSeason.takeIf { selected.isNotEmpty() },
        // AM (QUEUE_EPISODE_SELECTION)
        onAddToQueueClicked = onAddEpisodesToQueue,
        // AM (ENCRYPT_ONE)
        encryptionOptions = encryptionOptions,
        onEncryptionChosen = { isToEncrypt ->
            downloadManager.encryption.apply(selected.map { it.episode.id }, isToEncrypt)
            onClearSelection()
        },
    )
}

// AY -->
// AM (NOW_PLAYING_INDICATOR) -->
/**
 * The episode ID currently playing in the background player (via
 * [PlayerMediaHolder]), scoped to [animeId] - null whenever no session is
 * live, or the live session belongs to a different anime.
 *
 * AM (NOW_PLAYING_INDICATOR_DISMISSED_FIX) -->
 * A live holder alone is NOT sufficient for the indicator: the holder
 * deliberately outlives the UI showing it. Dismissing the dummy pip (its
 * close button, or the swipe-down dismiss - see PlayerHostScreen's
 * DummyPipActions.onDismiss) pauses playback and drops
 * hasExternalScreenConsumer, but intentionally keeps the holder, Service
 * and notification alive so the session can be resumed. Keying purely off
 * holder.state.episodeId, as this did, left the episode highlighted
 * indefinitely after that - nothing was playing and nothing was on screen.
 *
 * What the highlight actually means differs by whether a screen consumer
 * is live, so both inputs are needed:
 *  - A live consumer (fullscreen player, or the dummy pip visibly up):
 *    highlight regardless of pause state. A paused-but-visible player is
 *    still the episode the user is on, and blinking the indicator off on
 *    every pause would be wrong.
 *  - No live consumer (dismissed, or backgrounded via the headphones
 *    action): highlight only while actually playing. That's the one signal
 *    left that distinguishes "still listening in the background" from
 *    "dismissed, session merely retained for resume."
 *
 * Reads hasExternalScreenConsumerFlow, not the plain Boolean property, for
 * the same reason DUMMY_PIP_NOT_OBSERVABLE_FIX converted isDummyPipActive:
 * currentFlow only re-emits when the holder INSTANCE changes, so a plain
 * field mutated on the same still-current holder would never recompose
 * this.
 * <-- AM (NOW_PLAYING_INDICATOR_DISMISSED_FIX)
 */
@Composable
private fun rememberNowPlaying(animeId: Long): NowPlayingEpisode? {
    val nowPlaying by produceState<NowPlayingEpisode?>(
        initialValue = null,
        key1 = Unit,
    ) {
        PlayerMediaHolder.currentFlow
            .flatMapLatest { holder ->
                if (holder == null) {
                    flowOf(null)
                } else {
                    combine(
                        holder.state,
                        holder.hasExternalScreenConsumerFlow,
                        // AM (PLAYLIST_PROGRESS): the position comes from the
                        // holder's own 1s sampler, not from state.positionMs -
                        // that one follows the 15s MediaSession timer, which is
                        // fine for the system controls (they extrapolate) but
                        // would make a mm:ss label jump in 15s steps. Collected
                        // only while this screen is composed.
                        holder.livePositionMs,
                    ) { mediaState, hasScreenConsumer, _ ->
                        if (!hasScreenConsumer && mediaState.paused) {
                            null
                        } else {
                            // AM (PLAYLIST_PROGRESS_LOAD_GUARD) -->
                            // state.episodeId moves to the new episode the
                            // moment a switch is requested, but the player is
                            // still on - often still displaying - the OLD file
                            // until the load finishes. Two stale reads made
                            // the new row flash the old timestamp: the
                            // position (livePositionMs's cached value is up to
                            // a second old, and this lambda re-runs on state
                            // emissions mid-load, replaying it) and the
                            // loading flag itself. Both are now read FRESH at
                            // attribution time: 0 while a load is in flight
                            // (the consumer's >0 filter then falls back to the
                            // episode's own stored progress), otherwise a
                            // just-taken mpv sample. livePositionMs is still
                            // collected above purely as the 1s recomposition
                            // trigger for this label.
                            val loading = holder.viewModel?.uiData?.value?.isLoadingEpisode == true
                            val positionMs = if (loading) {
                                0L
                            } else {
                                holder.samplePositionMs() ?: 0L
                            }
                            // <-- AM (PLAYLIST_PROGRESS_LOAD_GUARD)
                            NowPlayingEpisode(
                                animeId = mediaState.animeId,
                                episodeId = mediaState.episodeId,
                                positionMs = positionMs,
                                durationMs = mediaState.durationMs.toLong(),
                            )
                        }
                    }
                }
            }
            // livePositionMs samples whole seconds, so this only drops repeats -
            // a paused player re-emitting the same second, say.
            .distinctUntilChanged()
            .collect { value = it }
    }
    return nowPlaying?.takeIf { it.animeId == animeId }
}

// AM (PLAYLIST_PROGRESS) -->
/**
 * The episode playing right now, with its live position - which is the only
 * place that position exists once the episode counts as seen: every mark-seen
 * path wipes `last_second_seen`, and the player stops writing it (see
 * PlayerViewModel.onSecondReached and preserveWatchingPosition), so a row being
 * watched past the seen threshold has nothing in the database to show.
 *
 * [positionMs] comes from PlayerMediaHolder.livePositionMs, so it follows
 * playback by the second rather than by the database's 5s write cadence.
 */
private data class NowPlayingEpisode(
    val animeId: Long?,
    val episodeId: Long?,
    val positionMs: Long,
    val durationMs: Long,
)
// <-- AM (PLAYLIST_PROGRESS)
// <-- AM (NOW_PLAYING_INDICATOR)

private fun LazyGridScope.sharedSeasons(
    anime: Anime,
    seasons: List<AnimeSeasonItem>,
    containerHeight: Int,
    onSeasonClicked: (SeasonAnime) -> Unit,
    // AM (DOUBLE_TAP_QUEUE)
    onSeasonDoubleClicked: ((SeasonAnime) -> Unit)? = null,
    onClickContinueWatching: ((SeasonAnime) -> Unit)?,
    listItemModifier: Modifier = Modifier,
) {
    items(
        items = seasons,
        key = { season -> season.seasonAnime.anime },
        span = { GridItemSpan(if (anime.seasonDisplayGridMode == SeasonDisplayMode.List) maxLineSpan else 1) },
    ) { item ->
        AnimeSeasonListItem(
            anime = anime,
            item = item,
            containerHeight = containerHeight,
            onSeasonClicked = onSeasonClicked,
            // AM (DOUBLE_TAP_QUEUE)
            onSeasonDoubleClicked = onSeasonDoubleClicked,
            onClickContinueWatching = onClickContinueWatching,
            listItemModifier = listItemModifier,
        )
    }
}

private fun LazyGridScope.sharedEpisodeItems(
    // <-- AY
    anime: Anime,
    // AM (FILE_SIZE) -->
    source: AnimeSource,
    showFileSize: Boolean,
    // <-- AM (FILE_SIZE)
    episodes: List<EpisodeList>,
    isAnyEpisodeSelected: Boolean,
    // AY -->
    showSummaries: Boolean,
    showPreviews: Boolean,
    // <-- AY
    // AM (NOW_PLAYING_INDICATOR) -->
    nowPlaying: NowPlayingEpisode?,
    // <-- AM (NOW_PLAYING_INDICATOR)
    episodeSwipeStartAction: LibraryPreferences.EpisodeSwipeAction,
    episodeSwipeEndAction: LibraryPreferences.EpisodeSwipeAction,
    // AY -->
    onEpisodeClicked: (Episode, Boolean) -> Unit,
    // <-- AY
    onDownloadEpisode: ((List<EpisodeList.Item>, EpisodeDownloadAction) -> Unit)?,
    onEpisodeSelected: (EpisodeList.Item, Boolean, Boolean) -> Unit,
    onEpisodeSwipe: (EpisodeList.Item, LibraryPreferences.EpisodeSwipeAction) -> Unit,
    // AM (EPISODE_NAMES) -->
    onEpisodeRenameRequest: (EpisodeList.Item) -> Unit,
    // A tap that lands while a dialog is opening was already captured by
    // this row's gesture detector, so the dialog's own window never sees
    // it - the row has to decline it itself.
    isDialogOpen: Boolean,
    // <-- AM (EPISODE_NAMES)
    // AM (PLAYLIST_SEARCH_SCOPE) -->
    /** Confirms the current search as what the playlist is built from. */
    onSubmitEpisodeSearch: () -> Unit,
    // <-- AM (PLAYLIST_SEARCH_SCOPE)
    // AY -->
    itemModifier: Modifier = Modifier,
    // <-- AY
    // AM (CUSTOM_EPISODE_ORDER) -->
    reorder: EpisodeReorderRow? = null,
    // <-- AM (CUSTOM_EPISODE_ORDER)
) {
    items(
        items = episodes,
        key = { item ->
            when (item) {
                is EpisodeList.MissingCount -> "missing-count-${item.id}"
                is EpisodeList.Item -> "episode-${item.id}"
            }
        },
        contentType = { AnimeScreenItem.EPISODE },
        // AY -->
        span = { GridItemSpan(maxLineSpan) },
        // <-- AY
    ) { item ->
        val context = LocalContext.current
        val haptic = LocalHapticFeedback.current
        val downloadProvider = remember { context.appGraph.downloadProvider }

        when (item) {
            is EpisodeList.MissingCount -> {
                MissingEpisodeCountListItem(
                    count = item.count,
                    // AY -->
                    modifier = itemModifier,
                    // <-- AY
                )
            }
            is EpisodeList.Item -> {
                // AM (FILE_SIZE) -->
                var fileSizeAsync: Long? by remember { mutableStateOf(item.fileSize) }
                val isEpisodeDownloaded = item.downloadState == Download.State.DOWNLOADED
                if (isEpisodeDownloaded && showFileSize && fileSizeAsync == null) {
                    LaunchedEffect(item, Unit) {
                        fileSizeAsync = withIOContext {
                            downloadProvider.getEpisodeFileSize(
                                item.episode.name,
                                item.episode.url,
                                item.episode.scanlator,
                                // AM (CUSTOM_INFORMATION) -->
                                anime.ogTitle,
                                // <-- AM (CUSTOM_INFORMATION)
                                source,
                            )
                        }
                        item.fileSize = fileSizeAsync
                    }
                }
                // <-- AM (FILE_SIZE)
                // AM (PLAYLIST_PROGRESS) -->
                // Progress shows whenever there is a position to show, seen or not.
                // Two things used to hide it: the row ignored any episode marked
                // seen, and an episode is marked seen BEFORE it ends, so a row lost
                // its progress while still being watched.
                //
                // For the episode playing right now the position comes from the
                // player rather than the database: once an episode counts as seen
                // every mark-seen path wipes last_second_seen and the player stops
                // writing it (see PlayerViewModel.onSecondReached and
                // preserveWatchingPosition), so the database has nothing left to
                // show. Every other row reads its stored position, which a finished
                // episode no longer has - so no row gains a stray "0:00".
                val isCurrentlyPlaying = item.episode.id == nowPlaying?.episodeId
                val progressMs = nowPlaying?.positionMs?.takeIf { isCurrentlyPlaying && it > 0L }
                    ?: item.episode.lastSecondSeen.takeIf { it > 0L }
                val progressTotalMs = nowPlaying?.durationMs?.takeIf { isCurrentlyPlaying && it > 0L }
                    ?: item.episode.totalSeconds
                val watchProgressText = progressMs?.let {
                    // AY -->
                    if (progressTotalMs > 0L) {
                        stringResource(AYMR.strings.episode_progress, formatTime(it), formatTime(progressTotalMs))
                    } else {
                        // A position with no known length - watched before the
                        // episode's duration was recorded.
                        stringResource(AYMR.strings.episode_progress_no_total, formatTime(it))
                    }
                    // <-- AY
                }
                // <-- AM (PLAYLIST_PROGRESS)
                // AM (CUSTOM_EPISODE_ORDER) -->
                // Local so reorder mode can wrap it with a drag handle without
                // duplicating the call.
                val episodeRow: @Composable (Modifier) -> Unit = { rowModifier ->
                // <-- AM (CUSTOM_EPISODE_ORDER)
                AnimeEpisodeListItem(
                    title = if (anime.displayMode == Anime.EPISODE_DISPLAY_NUMBER) {
                        stringResource(
                            AYMR.strings.display_mode_episode,
                            formatEpisodeNumber(item.episode.episodeNumber),
                        )
                    } else {
                        // AM (EPISODE_NAMES) -->
                        item.displayName
                        // <-- AM (EPISODE_NAMES)
                    },
                    date = relativeDateText(item.episode.dateUpload),
                    // AM (PLAYLIST_PROGRESS)
                    watchProgress = watchProgressText,
                    scanlator = item.episode.scanlator.takeIf { !it.isNullOrBlank() },
                    // AY -->
                    summary = item.episode.summary.takeIf { !it.isNullOrBlank() && showSummaries },
                    // AM (SINGLE_EPISODE_THUMBNAIL) -->
                    // The source's cover first: for a single-episode source it IS
                    // this episode's thumbnail, and it is set for nothing else.
                    // <-- AM (SINGLE_EPISODE_THUMBNAIL)
                    // A single-episode source follows the single-episode rule
                    // for every source type alike: its thumbnail is the rule's
                    // own (the source's cover on a merged entry) or nothing.
                    // Falling through to the episode's previewUrl there is what
                    // let local/torrent one-file entries show a row thumbnail
                    // where extension entries correctly show none.
                    previewUrl = (
                        // AM (THUMBNAIL_ON_DEMAND)
                        // AM (DOWNLOADS_HAVE_THEIR_PICTURES): that of a download first,
                        // as it needs no fetching.
                        if (item.singleEpisodeSource) {
                            // Of one in a merge, also where its source has no cover.
                            item.downloadFrameUrl
                                .takeIf { item.sourcePictureUrl != null || anime.source == MERGED_SOURCE_ID }
                                ?: item.sourcePictureUrl
                        } else {
                            item.downloadFrameUrl ?: item.sourcePictureUrl
                        }
                        )
                        .takeIf { !it.isNullOrBlank() && showPreviews },
                    otherPreviewUrl = item.sourcePictureUrl.takeIf { item.downloadFrameUrl != null },
                    // <-- AY
                    seen = item.episode.seen,
                    bookmark = item.episode.bookmark,
                    // AY -->
                    fillermark = item.episode.fillermark,
                    // <-- AY
                    selected = item.selected,
                    // AY -->
                    isAnyEpisodeSelected = isAnyEpisodeSelected,
                    // <-- AY
                    // AM (TRASH): a local entry's indicator is live now. It was
                    // disabled because its only action is Delete and deleting a
                    // local episode was not something the app did - the file is
                    // the episode, and there was no way back from removing it.
                    // Deletion goes through the trash, so the indicator does
                    // for a local episode what it does for a downloaded one.
                    downloadIndicatorEnabled = !isAnyEpisodeSelected,
                    downloadStateProvider = { item.downloadState },
                    downloadProgressProvider = { item.downloadProgress },
                    episodeSwipeStartAction = episodeSwipeStartAction,
                    episodeSwipeEndAction = episodeSwipeEndAction,
                    onLongClick = {
                        // AM (EPISODE_NAMES) -->
                        if (!isDialogOpen) {
                            onEpisodeSelected(item, !item.selected, true)
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        }
                        // <-- AM (EPISODE_NAMES)
                    },
                    onClick = {
                        // AM (EPISODE_NAMES) -->
                        // The third tap of a triple tap: taps one and two
                        // fired the rename dialog, and this one was already
                        // in flight behind it, landing as a fresh single tap
                        // a double-tap timeout later. Checked here rather
                        // than debounced - by the time this runs the dialog
                        // is in state, so it is an ordinary state test, not
                        // a guess about timing.
                        if (!isDialogOpen) {
                            onEpisodeItemClick(
                                episodeItem = item,
                                isAnyEpisodeSelected = isAnyEpisodeSelected,
                                onToggleSelection = { onEpisodeSelected(item, !item.selected, false) },
                                // AM (PLAYLIST_SEARCH_SCOPE) -->
                                // Submitted before playback starts, so the
                                // session builds its playlist from the list
                                // that was on screen when this was tapped.
                                // Only on the play branch: toggling a
                                // selection is not a confirmation.
                                onEpisodeClicked = { episode, alt ->
                                    onSubmitEpisodeSearch()
                                    onEpisodeClicked(episode, alt)
                                },
                                // <-- AM (PLAYLIST_SEARCH_SCOPE)
                            )
                        }
                        // <-- AM (EPISODE_NAMES)
                    },
                    // AM (EPISODE_NAMES) -->
                    // Targets the row it landed on, not the selection - so it
                    // works with nothing selected, which is the point of it.
                    //
                    // Null once anything is selected (which includes reorder
                    // mode). A non-null onDoubleClick makes detectTapGestures
                    // hold every tap for the double-tap timeout before it can
                    // commit to onClick, and in selection mode that tap is a
                    // checkbox toggle - 300ms of lag on the one gesture that
                    // gets repeated the most. Renaming is reachable from
                    // browse mode, where the same delay buys the gesture.
                    onDoubleClick = if (isAnyEpisodeSelected) {
                        null
                    } else {
                        { onEpisodeRenameRequest(item) }
                    },
                    onDoubleClickLabel = stringResource(AMMR.strings.am_action_rename_episode),
                    // <-- AM (EPISODE_NAMES)
                    onDownloadClick = if (onDownloadEpisode != null) {
                        { onDownloadEpisode(listOf(item), it) }
                    } else {
                        null
                    },
                    onEpisodeSwipe = {
                        onEpisodeSwipe(item, it)
                    },
                    // AM (FILE_SIZE) -->
                    fileSize = fileSizeAsync,
                    // <-- AM (FILE_SIZE)
                    // AM (TRASH)
                    trashed = item.trashed,
                    // AM (REDOWNLOAD): a local entry's file came off the
                    // device, so there is no hoster to pick another quality
                    // from and holding the indicator offers nothing.
                    canRedownload = !anime.isLocal(),
                    // AM (ENCRYPT_ONE)
                    encryption = fileEncryptionOf(item.episode.id),
                    // AM (MINIMAL_EPISODE_LIST) -->
                    // AM (EPISODE_VIEW_MODE) -->
                    minimalView = anime.showPreviews(),
                    // <-- AM (EPISODE_VIEW_MODE)
                    // <-- AM (MINIMAL_EPISODE_LIST)
                    // AM (NOW_PLAYING_INDICATOR) -->
                    isCurrentlyPlaying = isCurrentlyPlaying,
                    // <-- AM (NOW_PLAYING_INDICATOR)
                    // AM (CUSTOM_EPISODE_ORDER) -->
                    modifier = rowModifier,
                    // <-- AM (CUSTOM_EPISODE_ORDER)
                )
                // AM (CUSTOM_EPISODE_ORDER) -->
                }

                if (reorder == null) {
                    episodeRow(itemModifier)
                } else {
                    ReorderableItem(reorder.state, key = "episode-${item.id}") { isDragging ->
                        // Handle on the leading edge, sharing the row's selected
                        // highlight. Long-press on the row itself stays
                        // range-select; only the handle drags.
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = itemModifier.selectedBackground(item.selected),
                        ) {
                            BadgedBox(
                                badge = {
                                    // How many episodes this drag carries, once
                                    // the rest of the selection has folded into
                                    // the dragged row.
                                    if (isDragging && reorder.draggingGroupSize > 1) {
                                        Badge { Text(reorder.draggingGroupSize.toString()) }
                                    }
                                },
                                modifier = Modifier
                                    .draggableHandle(
                                        onDragStarted = { reorder.onDragStarted(item.id) },
                                        onDragStopped = { reorder.onDragStopped(item.id) },
                                    )
                                    .padding(start = 12.dp, top = 16.dp, bottom = 16.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.DragHandle,
                                    contentDescription = stringResource(AMMR.strings.am_episode_drag_handle),
                                )
                            }
                            episodeRow(Modifier.weight(1f))
                        }
                    }
                }
                // <-- AM (CUSTOM_EPISODE_ORDER)
            }
        }
    }
}

private fun onEpisodeItemClick(
    episodeItem: EpisodeList.Item,
    isAnyEpisodeSelected: Boolean,
    onToggleSelection: (Boolean) -> Unit,
    // AY -->
    onEpisodeClicked: (Episode, Boolean) -> Unit,
    // <-- AY
) {
    when {
        episodeItem.selected -> onToggleSelection(false)
        isAnyEpisodeSelected -> onToggleSelection(true)
        else -> onEpisodeClicked(episodeItem.episode, false)
    }
}

// AY -->
private data class StateUIData(
    val episodes: List<EpisodeList.Item>,
    val seasons: List<AnimeSeasonItem>,
    val listItem: List<EpisodeList>,
    val isAnySelected: Boolean,
)

private fun formatTime(milliseconds: Long, useDayFormat: Boolean = false): String {
    val dur = milliseconds.milliseconds

    return if (useDayFormat) {
        dur.toComponents { days, hours, minutes, seconds, _ ->
            "Airing in %02dd %02dh %02dm %02ds".format(days, hours, minutes, seconds)
        }
    } else if (milliseconds > 3600000L) {
        dur.toComponents { _, hours, minutes, seconds, _ ->
            "%d:%02d:%02d".format(hours, minutes, seconds)
        }
    } else {
        dur.toComponents { _, _, minutes, seconds, _ ->
            "%d:%02d".format(minutes, seconds)
        }
    }
}

private val GRID_PADDING = 14.dp
private fun Modifier.ignorePadding(gridPadding: Int) = layout { measurable, constraints ->
    val looseConstraints = constraints.offset(gridPadding * 2, 0)
    val placeable = measurable.measure(looseConstraints)

    layout(placeable.width, placeable.height) {
        placeable.placeRelative(0, 0)
    }
}
// <-- AY

// AM (EPISODE_TAG_SEARCH) -->
/**
 * [fallbackAnime] and [fallbackSourceName] cover an ordinary entry, whose
 * episodes have no separate owner to resolve - they belong to the entry being
 * displayed.
 */
private fun EpisodeList.Item.toSearchFields(
    fallbackAnime: Anime,
    fallbackSourceName: String,
    // AM (EPISODE_TAGS): the resolved tags per episode id - manual rows over
    // what the owner lends, with the tags every episode would carry left out.
    // Falls back to the owner's own tags for an episode the resolution has not
    // reached, which is what every episode used to match on.
    episodeTags: Map<Long, List<String>> = emptyMap(),
): EpisodeSearchFields {
    val anime = owner ?: fallbackAnime
    return EpisodeSearchFields(
        displayName = displayName,
        episodeNumber = episode.episodeNumber,
        scanlator = episode.scanlator,
        anime = anime,
        sourceName = ownerSourceName.ifEmpty { fallbackSourceName },
        tags = episodeTags[episode.id] ?: anime.genre.orEmpty(),
    )
}
// <-- AM (EPISODE_TAG_SEARCH)
