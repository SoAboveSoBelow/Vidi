package eu.kanade.tachiyomi.ui.anime

import android.content.Context
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Immutable
import androidx.compose.ui.util.fastAny
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import animiru.domain.anime.interactor.GetDisplayedTags
import animiru.domain.download.model.DownloadKey
// AM (TRASH)
import animiru.domain.trash.model.TrashedItem
import animiru.domain.episode.interactor.GetEpisodeTags
import animiru.domain.episode.interactor.SetEpisodeTags
import animiru.domain.episode.model.EpisodeTag
import animiru.domain.episode.model.EpisodeTagResolution
import animiru.domain.episode.repository.EpisodeTagRepository
import animiru.domain.anime.interactor.GetTagSourceCounts
import animiru.domain.anime.interactor.SetTagVisibility
import animiru.domain.anime.model.DisplayedTags
import animiru.domain.anime.repository.AdultContentRepository
import animiru.domain.anime.repository.TagVisibilityRepository
import animiru.domain.player.service.GesturePreferences
import animiru.domain.player.service.PlayerPreferences
import aniyomi.core.common.torrent.TorrentPreferences
import aniyomi.core.common.torrent.TorrentServerUtils
import aniyomi.domain.anime.interactor.GetRelatedAnime
import aniyomi.domain.anime.model.AnimeRelationGroup
import aniyomi.domain.anime.model.SeasonAnime
import aniyomi.domain.anime.model.SeasonDisplayMode
// AM (MERGED_SOURCES) -->
import aniyomi.domain.episode.repository.EpisodeNameRepository
import aniyomi.domain.queue.interactor.AddToQueue
import aniyomi.domain.queue.interactor.AddToQueue.QueueSource
import aniyomi.domain.merge.interactor.GetRemovedMergeEpisodes
import aniyomi.domain.merge.interactor.RemoveEpisodeFromMerge
import aniyomi.domain.merge.interactor.RemoveFromMerge
import aniyomi.domain.merge.interactor.SyncMergedEntryInfo
import aniyomi.domain.merge.interactor.TransferMergeEpisodeMarks
import aniyomi.domain.merge.model.DedupeMode
import aniyomi.domain.merge.model.MERGE_DEFAULT_SEASON_NUMBER
import aniyomi.domain.merge.model.MergeSettings
import aniyomi.domain.merge.model.RemovedMergeEpisode
import aniyomi.domain.merge.model.MERGED_SOURCE_ID
import aniyomi.domain.merge.repository.MergeChildRepository
import aniyomi.domain.merge.repository.MergeEpisodeExclusionRepository
// <-- AM (MERGED_SOURCES)
// AM (CUSTOM_EPISODE_ORDER) -->
import aniyomi.domain.merge.repository.MergeSettingsRepository
import aniyomi.domain.order.interactor.GetEpisodeOrder
import aniyomi.domain.order.interactor.MoveEpisodesInOrder
import aniyomi.domain.order.model.ResolvedEpisodeOrder
import aniyomi.domain.order.repository.EpisodeOrderRepository
import aniyomi.domain.season.interactor.ManageEntrySeasons
import aniyomi.domain.season.model.EntrySeason
import aniyomi.domain.season.model.isProvisionalSeason
// <-- AM (CUSTOM_EPISODE_ORDER)
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import eu.kanade.core.util.addOrRemove
import eu.kanade.core.util.insertSeparators
import eu.kanade.domain.anime.interactor.GetExcludedScanlators
import eu.kanade.domain.anime.interactor.IsAdultContent
import eu.kanade.domain.anime.interactor.SetAnimeViewerFlags
import eu.kanade.domain.anime.interactor.SetExcludedScanlators
import eu.kanade.domain.anime.interactor.SyncRelatedAnimeWithSource
import eu.kanade.domain.anime.interactor.UpdateAnime
import eu.kanade.domain.anime.model.downloadedFilter
import eu.kanade.domain.anime.model.episodesFiltered
import eu.kanade.domain.anime.model.seasonDownloadedFilter
import eu.kanade.domain.anime.model.seasonsFiltered
import eu.kanade.domain.anime.model.toSAnime
import eu.kanade.domain.episode.interactor.GetAvailableScanlators
import eu.kanade.domain.episode.interactor.SetSeenStatus
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.track.interactor.AddTracks
import eu.kanade.domain.track.interactor.RefreshResult
import eu.kanade.domain.track.interactor.RefreshTracks
import eu.kanade.domain.track.interactor.TrackEpisode
import eu.kanade.domain.track.model.AutoTrackState
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.presentation.anime.DownloadAction
import eu.kanade.presentation.anime.components.EpisodeDownloadAction
import eu.kanade.presentation.util.formattedMessage
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.UnmeteredSource
import eu.kanade.tachiyomi.animesource.model.FetchType
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.DownloadManager
// AM (TRASH)
import eu.kanade.tachiyomi.data.trash.TrashManager
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.data.torrent.service.TorrentServerService
import eu.kanade.tachiyomi.data.track.EnhancedTracker
import eu.kanade.tachiyomi.data.track.TrackerManager
// AM (MERGED_SOURCES) -->
import eu.kanade.tachiyomi.ui.player.PlayerMediaHolder
import eu.kanade.tachiyomi.source.MergedSource
// <-- AM (MERGED_SOURCES)
import eu.kanade.tachiyomi.source.isSourceForTorrents
import eu.kanade.tachiyomi.ui.anime.merged.MergeSettingsResult
import eu.kanade.tachiyomi.ui.anime.track.TrackItem
import eu.kanade.tachiyomi.util.AniChartApi
import eu.kanade.tachiyomi.util.episode.getNextUnseen
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.trimOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.domain.episode.interactor.FilterEpisodesForDownload
import mihon.domain.source.interactor.UpdateAnimeFromRemote
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.preference.CheckboxState
import tachiyomi.core.common.preference.TriState
import tachiyomi.core.common.preference.mapAsCheckboxState
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.launchNonCancellable
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.anime.interactor.GetAnime
import tachiyomi.domain.anime.interactor.GetAnimeWithEpisodesAndSeasons
import tachiyomi.domain.anime.interactor.GetCustomAnimeInfo
import tachiyomi.domain.anime.interactor.GetDuplicateLibraryAnime
import tachiyomi.domain.anime.interactor.SetAnimeEpisodeFlags
import tachiyomi.domain.anime.interactor.SetAnimeSeasonFlags
import tachiyomi.domain.anime.interactor.SetCustomAnimeInfo
import tachiyomi.domain.anime.model.Anime
import tachiyomi.domain.anime.model.AnimeUpdate
import tachiyomi.domain.anime.model.AnimeWithEpisodeCount
import tachiyomi.domain.anime.model.CustomAnimeInfo
import tachiyomi.domain.anime.model.EpisodeViewMode
import tachiyomi.domain.anime.model.NoSeasonsException
import tachiyomi.domain.anime.model.applyFilter
import tachiyomi.domain.anime.repository.AnimeRepository
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.GetDefaultCategories
import tachiyomi.domain.category.interactor.SetAnimeCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.episode.interactor.GetEpisodesByAnimeId
import tachiyomi.domain.episode.interactor.SetAnimeDefaultEpisodeFlags
import tachiyomi.domain.episode.interactor.UpdateEpisode
import tachiyomi.domain.episode.model.Episode
import tachiyomi.domain.episode.model.EpisodeUpdate
import tachiyomi.domain.episode.model.NoEpisodesException
import tachiyomi.domain.episode.repository.EpisodeRepository
import tachiyomi.domain.episode.service.calculateEpisodeGap
import tachiyomi.domain.episode.service.getEpisodeSort
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.season.interactor.SetAnimeDefaultSeasonFlags
import tachiyomi.domain.season.service.getSeasonSortComparator
import tachiyomi.domain.season.service.seasonSortAlphabetically
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.storage.service.StoragePreferences
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.i18n.MR
import tachiyomi.i18n.animiru.AMMR
import tachiyomi.i18n.aniyomi.AYMR
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.image.VideoFrameUrl
import tachiyomi.source.local.isLocal
import java.util.Calendar
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.floor

@AssistedInject
class AnimeViewModel(
    @Assisted private val animeId: Long,
    @Assisted private val isFromSource: Boolean,
    private val context: Context,
    private val libraryPreferences: LibraryPreferences,
    private val episodeShufflePreferences: EpisodeShufflePreferences,
    private val trackPreferences: TrackPreferences,
    // AY -->
    downloadPreferences: DownloadPreferences,
    private val torrentPreferences: TorrentPreferences,
    private val sourcePreferences: SourcePreferences,
    internal val playerPreferences: PlayerPreferences,
    internal val gesturePreferences: GesturePreferences,
    internal val setAnimeViewerFlags: SetAnimeViewerFlags,
    // <-- AY
    private val trackerManager: TrackerManager,
    private val trackEpisode: TrackEpisode,
    private val downloadManager: DownloadManager,
    // AM (TRASH)
    private val trashManager: TrashManager,
    private val downloadCache: DownloadCache,
    // AY -->
    private val getAnimeAndEpisodesAndSeasons: GetAnimeWithEpisodesAndSeasons,
    // AM (TAG_LIMIT) -->
    private val getAnime: GetAnime,
    // <-- AM (TAG_LIMIT)
    // <-- AY
    private val getDuplicateLibraryAnime: GetDuplicateLibraryAnime,
    private val getAvailableScanlators: GetAvailableScanlators,
    private val getExcludedScanlators: GetExcludedScanlators,
    private val setExcludedScanlators: SetExcludedScanlators,
    private val setAnimeEpisodeFlags: SetAnimeEpisodeFlags,
    private val setAnimeDefaultEpisodeFlags: SetAnimeDefaultEpisodeFlags,
    // AY -->
    private val setAnimeSeasonFlags: SetAnimeSeasonFlags,
    private val setAnimeDefaultSeasonFlags: SetAnimeDefaultSeasonFlags,
    private val getRelatedAnime: GetRelatedAnime,
    private val syncRelatedAnimeWithSource: SyncRelatedAnimeWithSource,
    // <-- AY
    private val setSeenStatus: SetSeenStatus,
    private val updateEpisode: UpdateEpisode,
    private val updateAnime: UpdateAnime,
    private val getCategories: GetCategories,
    // AM (DEFAULT_CATEGORIES)
    private val getDefaultCategories: GetDefaultCategories,
    private val getTracks: GetTracks,
    private val addTracks: AddTracks,
    private val setAnimeCategories: SetAnimeCategories,
    private val animeRepository: AnimeRepository,
    // AM (MERGED_SOURCES) -->
    private val mergeChildRepository: MergeChildRepository,
    // <-- AM (MERGED_SOURCES)
    // AM (DOUBLE_TAP_QUEUE)
    private val addToQueue: AddToQueue,
    // AM (CUSTOM_EPISODE_ORDER) -->
    private val getEpisodeOrder: GetEpisodeOrder,
    private val moveEpisodesInOrder: MoveEpisodesInOrder,
    private val episodeOrderRepository: EpisodeOrderRepository,
    // <-- AM (CUSTOM_EPISODE_ORDER)
    // AM (NAMED_SEASONS) -->
    private val manageEntrySeasons: ManageEntrySeasons,
    // <-- AM (NAMED_SEASONS)
    // AM (MERGE_MARK_TRANSFER) -->
    private val transferMergeEpisodeMarks: TransferMergeEpisodeMarks,
    // <-- AM (MERGE_MARK_TRANSFER)
    // AM (EPISODE_NAMES) -->
    private val episodeNameRepository: EpisodeNameRepository,
    // <-- AM (EPISODE_NAMES)
    // AM (MERGE_SETTINGS) -->
    private val mergeSettingsRepository: MergeSettingsRepository,
    private val syncMergedEntryInfo: SyncMergedEntryInfo,
    // AM (TAG_LIMIT) -->
    private val getDisplayedTags: GetDisplayedTags,
    // AM (EPISODE_TAGS) -->
    private val getEpisodeTags: GetEpisodeTags,
    private val setEpisodeTags: SetEpisodeTags,
    private val episodeTagRepository: EpisodeTagRepository,
    // <-- AM (EPISODE_TAGS)
    private val setTagVisibility: SetTagVisibility,
    // AM (TAG_LOCKS)
    private val tagVisibilityRepository: TagVisibilityRepository,
    private val getTagSourceCounts: GetTagSourceCounts,
    // <-- AM (TAG_LIMIT)
    private val removeFromMerge: RemoveFromMerge,
    // AM (MERGE_EPISODE_EXCLUSION) -->
    private val removeEpisodeFromMerge: RemoveEpisodeFromMerge,
    private val getRemovedMergeEpisodes: GetRemovedMergeEpisodes,
    private val mergeEpisodeExclusionRepository: MergeEpisodeExclusionRepository,
    // <-- AM (MERGE_EPISODE_EXCLUSION)
    // <-- AM (MERGE_SETTINGS)
    // AY -->
    private val getEpisodesByAnimeId: GetEpisodesByAnimeId,
    private val torrentServerUtils: TorrentServerUtils,
    // <-- AY
    // AM (CLEAR_ANIME) -->
    private val episodeRepository: EpisodeRepository,
    // <-- AM (CLEAR_ANIME)
    private val filterEpisodesForDownload: FilterEpisodesForDownload,
    private val updateAnimeFromRemote: UpdateAnimeFromRemote,
    private val sourceManager: SourceManager,
    private val refreshTracks: RefreshTracks,
    private val coverCache: CoverCache,
    // AM (FILE_SIZE) -->
    storagePreferences: StoragePreferences,
    // <-- AM (FILE_SIZE)
    // AM (CUSTOM_INFORMATION) -->
    private val setCustomAnimeInfo: SetCustomAnimeInfo,
    private val getCustomAnimeInfo: GetCustomAnimeInfo,
    // <-- AM (CUSTOM_INFORMATION)
    // AM (ADULT_NOTIFICATIONS) -->
    private val isAdultContent: IsAdultContent,
    private val adultContentRepository: AdultContentRepository,
    // <-- AM (ADULT_NOTIFICATIONS)
) : ViewModel() {

    val state: StateFlow<AnimeViewModel.State>
        field = MutableStateFlow<AnimeViewModel.State>(State.Loading)

    @AssistedFactory
    @ManualViewModelAssistedFactoryKey
    @ContributesIntoMap(AppScope::class)
    interface Factory : ManualViewModelAssistedFactory {
        fun create(animeId: Long, isFromSource: Boolean): AnimeViewModel
    }

    val snackbarHostState: SnackbarHostState = SnackbarHostState()

    private val successState: State.Success?
        get() = state.value as? State.Success

    val anime: Anime?
        get() = successState?.anime

    val source: AnimeSource?
        get() = successState?.source

    private val isFavorited: Boolean
        get() = anime?.favorite ?: false

    private val allEpisodes: List<EpisodeList.Item>?
        get() = successState?.episodes

    private val filteredEpisodes: List<EpisodeList.Item>?
        get() = successState?.processedEpisodes

    val episodeSwipeStartAction = libraryPreferences.swipeToEndAction.get()
    val episodeSwipeEndAction = libraryPreferences.swipeToStartAction.get()
    var autoTrackState = trackPreferences.autoUpdateTrackOnMarkSeen.get()

    val isUpdateIntervalEnabled =
        LibraryPreferences.ANIME_OUTSIDE_RELEASE_PERIOD in libraryPreferences.autoUpdateAnimeRestrictions.get()

    private val selectedPositions: Array<Int> = arrayOf(-1, -1) // first and last selected index in list
    private val selectedEpisodeIds: HashSet<Long> = HashSet()

    // AM (MERGED_SOURCES) -->
    /**
     * Child ids of the currently displayed merged entry, cached for
     * [observeDownloads]' non-suspending filter. Empty for normal entries.
     */
    private var mergedChildIds: Set<Long> = emptySet()

    /**
     * Merged entries display their children's episodes, but downloads live
     * under each child's own source/title folder - so download state, the
     * downloaded filter, and live download updates all need the episode's
     * real owner child, not the merged parent. Empty map for normal entries.
     */
    private suspend fun mergedChildrenById(anime: Anime): Map<Long, Anime> {
        if (anime.source != MergedSource.ID) return emptyMap()
        val children = mergeChildRepository.getChildrenByMergeParentId(anime.id)
        mergedChildIds = children.mapTo(HashSet()) { it.id }
        return children.associateBy { it.id }
    }

    /** An owning entry and the subset of [episodesByOwner]'s input that belongs to it. */
    private data class EpisodeOwner(
        val anime: Anime,
        val source: AnimeSource,
        val episodes: List<Episode>,
    )

    /**
     * Splits [episodes] by the entry that actually owns them, which is what
     * every download-manager call has to be dispatched against.
     *
     * The merge parent is not a usable target: downloads are stored under the
     * owning entry's own source/title directory, and Downloader.queueEpisodes
     * resolves the source with `as? AnimeHttpSource ?: return`, which
     * MergedSource is not - so queueing against the parent silently does
     * nothing and deleting looks in a directory that never exists.
     *
     * A normal entry yields exactly one group (itself), so callers need no
     * branch of their own. Episodes with no resolvable owner are dropped
     * rather than falling back to the parent, since the parent target is
     * precisely what's broken.
     */
    private suspend fun episodesByOwner(episodes: List<Episode>): List<EpisodeOwner> {
        val state = successState ?: return emptyList()
        if (state.anime.source != MergedSource.ID) {
            return listOf(EpisodeOwner(state.anime, state.source, episodes))
        }
        val childrenById = mergedChildrenById(state.anime)
        return episodes
            .groupBy { childrenById[it.animeId] }
            .mapNotNull { (owner, owned) ->
                if (owner == null) {
                    null
                } else {
                    EpisodeOwner(owner, sourceManager.getOrStub(owner.source), owned)
                }
            }
    }
    // <-- AM (MERGED_SOURCES)

    // AY -->
    val showNextEpisodeAirTime = trackPreferences.showNextEpisodeAiringTime.get()
    val alwaysUseExternalPlayer = playerPreferences.alwaysUseExternalPlayer.get()
    val useExternalDownloader = downloadPreferences.useExternalDownloader.get()

    // AM (BROWSE_SCROLLER): the related rows are horizontal strips, so they
    // take the standard layout even when browse is set to the scroller.
    val relatedAnimeDisplayMode = sourcePreferences.sourceDisplayMode.get().standard

    internal var isFromChangeCategory: Boolean = false

    internal val autoOpenTrack: Boolean
        get() = successState?.hasLoggedInTrackers == true && trackPreferences.trackOnAddingToLibrary.get()
    // <-- AY

    // AM (FILE_SIZE) -->
    val showFileSize = storagePreferences.showEpisodeFileSize.get()
    // <-- AM (FILE_SIZE)

    /**
     * Helper function to update the UI state only if it's currently in success state
     */
    private inline fun updateSuccessState(func: (State.Success) -> State.Success) {
        state.update {
            when (it) {
                State.Loading -> it
                is State.Success -> func(it)
            }
        }
    }

    init {
        // AM (MERGED_SOURCES) -->
        // One subscription feeds both the first draw and every update after it.
        // Opening used to resolve the whole order twice at once - a one-shot
        // resolve to draw the screen, and this subscription racing it for the
        // database - and on a large merge each was a full pass over every
        // source. The first draw now waits for this one's first emission.
        val animeAndOrder = flow {
            emitAll(getAnimeAndEpisodesAndSeasons.subscribe(animeId, applyScanlatorFilter = true))
        }
            .distinctUntilChanged()
            .flowOn(Dispatchers.IO)
            .shareIn(viewModelScope, SharingStarted.Eagerly, replay = 1)
        // <-- AM (MERGED_SOURCES)

        viewModelScope.launchIO {
            // AM (MERGED_SOURCES): applied only once the screen is drawn - before
            // that the update below has no state to apply to and would drop the
            // emission. The replay hands over the latest one on arrival.
            state.first { it is State.Success }
            combine(
                animeAndOrder,
                downloadCache.changes,
                downloadManager.queueState,
            ) { animeAndEpisodesAndSeasons, _, _ -> animeAndEpisodesAndSeasons }
                .collectLatest { (anime, order, seasons) ->
                    // AM (ENCRYPTED_DOWNLOADS)
                    downloadManager.showing(anime)
                    // AM (CUSTOM_EPISODE_ORDER) -->
                    val mergedChildren = mergedChildrenById(anime)
                    // <-- AM (CUSTOM_EPISODE_ORDER)
                    updateSuccessState {
                        it.copy(
                            anime = anime,
                            episodes = order.episodes.toEpisodeListItems(
                                anime,
                                mergedChildren,
                                order.isPreordered,
                                order.displayNameByEpisodeId,
                                // AM (SINGLE_EPISODE_THUMBNAIL) -->
                                order.thumbnailUrlByEpisodeId,
                                order.singleEpisodeIds,
                                // <-- AM (SINGLE_EPISODE_THUMBNAIL)
                            ),
                            // AM (CUSTOM_EPISODE_ORDER) -->
                            isPreordered = order.isPreordered,
                            hasCustomOrdering = order.hasOverrides,
                            // AM (NAMED_SEASONS) -->
                            // Pickers left open across a trip to the season
                            // manager must offer seasons added there.
                            dialogStack = it.dialogStack.map { open ->
                                when (open) {
                                    is Dialog.MergeSettings -> open.copy(seasons = order.seasons)
                                    is Dialog.ChangeEpisodeSeason -> open.copy(seasons = order.seasons)
                                    else -> open
                                }
                            },
                            // <-- AM (NAMED_SEASONS)
                            episodeSeasonById = order.seasonByEpisodeId,
                            seasonNumbers = order.seasonNumbers,
                            entrySeasons = order.seasons,
                            canonicalEpisodeIds = order.canonicalEpisodes.map { e -> e.id },
                            // <-- AM (CUSTOM_EPISODE_ORDER)
                            // AY -->
                            seasons = seasons.toAnimeSeasonItems(),
                            // <-- AY
                        )
                    }
                }
        }

        // AM (TAG_LIMIT) -->
        viewModelScope.launchIO {
            state.map { (it as? State.Success)?.let { s -> s.tagsTarget?.id ?: s.anime.id } }
                .distinctUntilChanged()
                .collectLatest { id ->
                    if (id == null) return@collectLatest
                    val added = getCustomAnimeInfo.get(id)?.addedGenre.orEmpty()
                    updateSuccessState {
                        it.copy(addedTags = added.mapTo(mutableSetOf(), String::lowercase))
                    }
                }
        }

        viewModelScope.launchIO {
            // Re-subscribed when the popout is pointed at another entry, so a move or
            // a pin redraws live there too rather than only on this screen's own tags.
            state.map { (it as? State.Success)?.tagsTarget?.id }
                .distinctUntilChanged()
                .flatMapLatest { targetId ->
                    getDisplayedTags.subscribe(
                        animeId = targetId ?: animeId,
                        tags = state
                            .map { current ->
                                val success = current as? State.Success ?: return@map null
                                val entry = success.tagsTarget ?: success.anime
                                // AM (EPISODE_TAGS): tags that exist only because
                                // the user put them on episodes are the entry's
                                // too - they rank after its own, most-tagged
                                // first. Only on the entry itself: the popout
                                // pointed at a child shows that child's tags.
                                val episodeOnly = if (success.tagsTarget == null) {
                                    success.episodeTags.episodeOnly
                                } else {
                                    emptyList()
                                }
                                entry.genre.orEmpty() + episodeOnly
                            }
                            .distinctUntilChanged(),
                    )
                }
                .collectLatest { displayedTags ->
                    updateSuccessState { it.copy(displayedTags = displayedTags) }
                }
        }

        // AM (TAG_LOCKS) -->
        viewModelScope.launchIO {
            state.map { (it as? State.Success)?.tagsTarget?.id }
                .distinctUntilChanged()
                .flatMapLatest { targetId ->
                    tagVisibilityRepository.lockedVisibleTagsAsFlow(targetId ?: animeId)
                }
                .collectLatest { lockedVisible ->
                    updateSuccessState { it.copy(tagsLocked = lockedVisible != null) }
                }
        }
        // <-- AM (TAG_LOCKS)
        // <-- AM (TAG_LIMIT)

        // AM (EPISODE_TAGS) -->
        viewModelScope.launchIO {
            val host = getAnime.await(animeId) ?: return@launchIO
            getEpisodeTags.subscribe(host).collectLatest { resolution ->
                updateSuccessState { it.copy(episodeTags = resolution) }
            }
        }
        // <-- AM (EPISODE_TAGS)

        viewModelScope.launchIO {
            getExcludedScanlators.subscribe(animeId)
                .distinctUntilChanged()
                .collectLatest { excludedScanlators ->
                    updateSuccessState {
                        it.copy(excludedScanlators = excludedScanlators)
                    }
                }
        }

        viewModelScope.launchIO {
            getAvailableScanlators.subscribe(animeId)
                .distinctUntilChanged()
                .collectLatest { availableScanlators ->
                    updateSuccessState {
                        it.copy(availableScanlators = availableScanlators)
                    }
                }
        }

        observeDownloads()

        // AM (TRASH)
        observeTrash()

        viewModelScope.launchIO {
            // AY -->
            // AM (MERGED_SOURCES): the subscription's first emission, not a
            // resolve of its own - see animeAndOrder above.
            val (anime, order, subscribedSeasons) = animeAndOrder.first()
            val source = sourceManager.getOrStub(anime.source)

            // AM (CUSTOM_EPISODE_ORDER) -->
            val episodes = order.episodes.toEpisodeListItems(
                anime,
                mergedChildrenById(anime),
                order.isPreordered,
                order.displayNameByEpisodeId,
                // AM (SINGLE_EPISODE_THUMBNAIL) -->
                order.thumbnailUrlByEpisodeId,
                order.singleEpisodeIds,
                // <-- AM (SINGLE_EPISODE_THUMBNAIL)
            )
            // <-- AM (CUSTOM_EPISODE_ORDER)

            val seasons = subscribedSeasons.toAnimeSeasonItems()
            // <-- AY

            if (!anime.favorite) {
                setAnimeDefaultEpisodeFlags.await(anime)
                // AY -->
                setAnimeDefaultSeasonFlags.await(anime)
                // <-- AY
            }

            val needRefreshInfo = !anime.initialized
            // AY -->
            // AM (MERGED_SOURCES): the subscription hides excluded scanlators,
            // so an empty list here can still be an entry that has episodes.
            // Asked unfiltered, and only in that case, so whether an entry is
            // fetched on open is decided exactly as it was.
            val needRefreshEpisode = episodes.isEmpty() &&
                anime.fetchType == FetchType.Episodes &&
                getAnimeAndEpisodesAndSeasons.awaitEpisodes(animeId).isEmpty()
            val needRefreshSeason = seasons.isEmpty() && anime.fetchType == FetchType.Seasons
            // <-- AY

            // Show what we have earlier
            state.update {
                State.Success(
                    anime = anime,
                    source = source,
                    isFromSource = isFromSource,
                    episodes = episodes,
                    availableScanlators = getAvailableScanlators.await(animeId),
                    excludedScanlators = getExcludedScanlators.await(animeId),
                    // AY -->
                    seasons = seasons,
                    isRefreshingData = needRefreshInfo || needRefreshEpisode || needRefreshSeason,
                    // <-- AY
                    dialogStack = emptyList(),
                    hideMissingEpisodes = libraryPreferences.hideMissingEpisodes.get(),
                    // AM (CUSTOM_EPISODE_ORDER) -->
                    isPreordered = order.isPreordered,
                    hasCustomOrdering = order.hasOverrides,
                    episodeSeasonById = order.seasonByEpisodeId,
                    seasonNumbers = order.seasonNumbers,
                    entrySeasons = order.seasons,
                    selectedSeasonNumber = initialSeasonFor(order),
                    canonicalEpisodeIds = order.canonicalEpisodes.map { it.id },
                    // <-- AM (CUSTOM_EPISODE_ORDER)
                    episodeShuffleSeed = episodeShufflePreferences.seed(animeId).get(),
                )
            }

            // Start observe tracking since it only needs animeId
            observeTrackers()

            // AY -->
            observeRelatedAnime()
            syncRelatedAnime()
            // <-- AY

            // Fetch info-episodes when needed
            if (viewModelScope.isActive) {
                val fetchFromSourceTasks = listOf(
                    // AM -->
                    async { syncTrackers() },
                    // <-- AM
                    async {
                        if (needRefreshInfo || needRefreshEpisode || needRefreshSeason) {
                            fetchAllFromSource(
                                manualFetch = false,
                                fetchDetails = needRefreshInfo,
                                fetchEpisodes = needRefreshEpisode,
                                fetchSeasons = needRefreshSeason,
                            )
                        }
                    },
                )
                fetchFromSourceTasks.awaitAll()
            }

            // Initial loading finished
            updateSuccessState { it.copy(isRefreshingData = false) }
        }
    }

    fun fetchAllFromSource(manualFetch: Boolean = true) {
        viewModelScope.launch {
            updateSuccessState { it.copy(isRefreshingData = true) }
            val fetchFromSourceTasks = listOf(
                // AM -->
                async { syncTrackers() },
                // <-- AM
                async {
                    fetchAllFromSource(
                        manualFetch = manualFetch,
                        fetchDetails = true,
                        fetchEpisodes = true,
                        fetchSeasons = true,
                    )
                },
            )
            fetchFromSourceTasks.awaitAll()
            updateSuccessState { it.copy(isRefreshingData = false) }
            // AY -->
            successState?.let { updateAiringTime(it.anime, it.trackItems, manualFetch) }
            // <-- AY
        }
    }

    // AM -->
    private suspend fun syncTrackers() {
        if (!trackPreferences.syncEnhancedTrackers.get()) return
        val state = successState ?: return
        if (state.source is StubSource) return

        updateSuccessState { it.copy(isSyncingTrackers = true) }

        when (state.anime.fetchType) {
            FetchType.Seasons -> {
                if (trackPreferences.smartTrackerSync.get()) {
                    seasons@ for (s in state.seasons) {
                        refreshTrackers(animeId = s.seasonAnime.id, enhancedOnly = true, skipCompleted = true)
                            .filterIsInstance<RefreshResult.Success>()
                            .onEach {
                                if (it.track.lastEpisodeSeen.toLong() != it.track.totalEpisodes) {
                                    break@seasons
                                }
                            }
                    }
                } else {
                    state.seasons.chunked(5).forEach { s ->
                        supervisorScope {
                            s.map { season ->
                                async { refreshTrackers(animeId = season.seasonAnime.id, enhancedOnly = true) }
                            }.awaitAll()
                        }
                    }
                }
            }
            FetchType.Episodes -> {
                refreshTrackers(enhancedOnly = true)
            }
        }

        updateSuccessState { it.copy(isSyncingTrackers = false) }
    }
    // <-- AM

    private suspend fun fetchAllFromSource(
        manualFetch: Boolean,
        fetchDetails: Boolean,
        fetchEpisodes: Boolean,
        fetchSeasons: Boolean,
    ) {
        val state = successState ?: return

        // AM (MERGED_SOURCES) -->
        if (state.anime.source == MergedSource.ID) {
            refreshMergeChildren(state.anime.id, manualFetch)
            return
        }
        // <-- AM (MERGED_SOURCES)

        // AY -->
        startTorrentServer(state.source)

        if (fetchDetails) {
            syncRelatedAnime(forceRefresh = true)
        }
        // <-- AY

        try {
            withUIContext {
                when (state.anime.fetchType) {
                    FetchType.Episodes -> {
                        val update = updateAnimeFromRemote.awaitEpisodesUpdate(
                            source = state.source,
                            anime = state.anime,
                            fetchDetails = fetchDetails,
                            fetchEpisodes = fetchEpisodes,
                            manualFetch = manualFetch,
                        )
                            .getOrThrow()

                        if (manualFetch) {
                            downloadNewEpisodes(update.newEpisodes)
                        }
                    }
                    FetchType.Seasons -> {
                        val update = updateAnimeFromRemote.awaitSeasonsUpdate(
                            source = state.source,
                            anime = state.anime,
                            fetchDetails = fetchDetails,
                            fetchSeasons = fetchSeasons,
                            manualFetch = manualFetch,
                        )
                            .getOrThrow()

                        if (libraryPreferences.updateSeasonOnRefresh.get()) {
                            fetchEpisodesFromSeasons(update.newSeasons, manualFetch)
                        }
                    }
                }
            }
        } catch (_: CancellationException) {
            // ignore
        } catch (e: Exception) {
            val message = when (e) {
                is NoEpisodesException -> {
                    context.stringResource(AYMR.strings.no_episodes_error)
                }
                is NoSeasonsException -> {
                    context.stringResource(AYMR.strings.no_seasons_error)
                }
                else -> {
                    logcat(LogPriority.ERROR, e)
                    with(context) { e.formattedMessage }
                }
            }
            viewModelScope.launch {
                snackbarHostState.showSnackbar(message = message)
            }
        }
    }

    // AM (MERGED_SOURCES) -->
    /**
     * "Refresh from source" for a merged entry means refreshing each
     * contributing child from its own real source instead - the merge parent
     * itself is MergedSource, which has nothing to fetch (see its doc
     * comment). Each child keeps its own fetchType (episodes vs seasons), same
     * as any normal entry. One child failing doesn't stop the others.
     */
    private suspend fun refreshMergeChildren(mergeParentId: Long, manualFetch: Boolean) {
        val children = mergeChildRepository.getChildrenByMergeParentId(mergeParentId)
        withUIContext {
            // AM (MERGE_REFRESH_SKIP_COMPLETED) -->
            // Was every child, unconditionally - an 8-child merge meant 8 full
            // details+episodes round trips on every refresh, including for
            // children that have finished airing and will never gain an episode.
            // fetchEpisodesFromSeasons() already applies exactly this rule to
            // seasons (completed AND fetched at least once = skip); merge
            // children are the same shape of fan-out and had no rule at all.
            // A manual refresh still fetches everything - that's the user
            // explicitly asking for it.
            // <-- AM (MERGE_REFRESH_SKIP_COMPLETED)
            children.filter { child ->
                manualFetch || child.lastUpdate == 0L || child.status.toInt() != SAnime.COMPLETED
            }.forEach { child ->
                when (child.fetchType) {
                    FetchType.Episodes -> {
                        updateAnimeFromRemote.awaitEpisodesUpdate(
                            anime = child,
                            fetchDetails = true,
                            fetchEpisodes = true,
                            manualFetch = manualFetch,
                        )
                    }
                    FetchType.Seasons -> {
                        updateAnimeFromRemote.awaitSeasonsUpdate(
                            anime = child,
                            fetchDetails = true,
                            fetchSeasons = true,
                            manualFetch = manualFetch,
                        )
                    }
                }
            }
        }
        // AM (MERGE_SETTINGS) -->
        // Sources' details may have changed on refresh; the merged entry's
        // come from them.
        syncMergedEntryInfo.await(mergeParentId)
        // <-- AM (MERGE_SETTINGS)
    }
    // <-- AM (MERGED_SOURCES)

    // Anime info - start

    // AM (CUSTOM_INFORMATION) -->
    fun updateAnimeInfo(
        title: String?,
        author: String?,
        artist: String?,
        description: String?,
        status: Long?,
    ) {
        val state = successState ?: return
        var anime = state.anime
        if (state.anime.isLocal()) {
            val newTitle = if (title.isNullOrBlank()) anime.url else title.trim()
            val newAuthor = author?.trimOrNull()
            val newArtist = artist?.trimOrNull()
            val newDesc = description?.trimOrNull()
            anime = anime.copy(
                ogTitle = newTitle,
                ogAuthor = author?.trimOrNull(),
                ogArtist = artist?.trimOrNull(),
                ogDescription = description?.trimOrNull(),
                ogStatus = status ?: 0,
                lastUpdate = anime.lastUpdate + 1,
            )
            (sourceManager.get(LocalSource.ID) as LocalSource).updateAnimeInfo(anime.toSAnime())
            viewModelScope.launchNonCancellable {
                updateAnime.await(
                    AnimeUpdate(
                        anime.id,
                        title = newTitle,
                        author = newAuthor,
                        artist = newArtist,
                        description = newDesc,
                        status = status,
                    ),
                )
            }
        } else {
            // AM (TAG_LIMIT) -->
            // Tags are edited in the tag popout now, so this leaves both tag fields
            // exactly as they were: dropping them here would wipe a user's added
            // tags every time they edited the title.
            val custom = getCustomAnimeInfo.get(state.anime.id)
            setCustomAnimeInfo.set(
                CustomAnimeInfo(
                    id = state.anime.id,
                    title = title?.trimOrNull(),
                    author = author?.trimOrNull(),
                    artist = artist?.trimOrNull(),
                    description = description?.trimOrNull(),
                    genre = custom?.genre,
                    addedGenre = custom?.addedGenre,
                    // AM (TAG_BLACKLIST)
                    blacklistedGenre = custom?.blacklistedGenre,
                    status = status.takeUnless { it == state.anime.ogStatus },
                ),
            )
            // <-- AM (TAG_LIMIT)
            anime = anime.copy(lastUpdate = anime.lastUpdate + 1)
        }

        updateSuccessState { successState ->
            successState.copy(anime = anime)
        }
    }
    // <-- AM (CUSTOM_INFORMATION)

    fun toggleFavorite() {
        toggleFavorite(onRemoved = ::offerToDeleteDownloads)
    }

    // AM (HEART_OPENS_CATEGORIES) -->
    /** The offer that follows any removal from the library, wherever it was made. */
    private fun offerToDeleteDownloads() {
        viewModelScope.launch {
            if (!hasDownloads()) return@launch
            val result = snackbarHostState.showSnackbar(
                message = context.stringResource(AYMR.strings.delete_downloads_for_anime),
                actionLabel = context.stringResource(MR.strings.action_delete),
                withDismissAction = true,
            )
            if (result == SnackbarResult.ActionPerformed) {
                deleteDownloads()
            }
        }
    }

    /**
     * The heart's LONG PRESS: ask instead of acting. Opens the categories
     * dialog, whose checked set decides library membership - at least one
     * category means in the library, none means out of it - and nothing is
     * written until it is confirmed.
     *
     * A tap is the plain add/remove again ([toggleFavorite]), which is also
     * what this falls back to when there are no categories to choose from:
     * the dialog would otherwise be an empty list with no way to add.
     *
     * [checkDuplicate] is off when the duplicate dialog has already been
     * answered, which re-enters here rather than adding outright - the long
     * press asked for the categories dialog, so that is what it gets.
     */
    fun showFavoriteCategoriesDialog(checkDuplicate: Boolean = true) {
        val anime = successState?.anime ?: return
        viewModelScope.launchIO {
            val allCategories = getCategories()
            if (allCategories.isEmpty()) {
                toggleFavorite()
                return@launchIO
            }
            if (!anime.favorite && checkDuplicate) {
                val duplicates = getDuplicateLibraryAnime(anime)
                if (duplicates.isNotEmpty()) {
                    updateSuccessState {
                        it.copy(
                            dialogStack = listOf(
                                Dialog.DuplicateAnime(
                                    anime = anime,
                                    duplicates = duplicates,
                                    fromCategoriesPrompt = true,
                                ),
                            ),
                        )
                    }
                    return@launchIO
                }
            }
            // Whatever the entry is already filed under, which outlives a
            // removal - so adding something back offers the categories it
            // had. An entry that has none falls back to the default, if
            // there is one, so the common case is one tap on OK.
            // AM (DEFAULT_CATEGORIES): all of the defaults now, not the one id
            // the preference used to hold.
            val checked = getAnimeCategoryIds(anime).ifEmpty {
                getDefaultCategories.storedIds().toList()
            }
            updateSuccessState {
                it.copy(
                    dialogStack = listOf(
                        Dialog.ChangeCategory(
                            anime = anime,
                            initialSelection = allCategories.mapAsCheckboxState { category ->
                                category.id in checked
                            },
                            removeOnEmpty = true,
                        ),
                    ),
                )
            }
        }
    }

    /**
     * The heart's categories dialog confirm. The checked set is the entry's
     * library membership: at least one category puts it in (and sets them),
     * none takes it out. Nothing else in the dialog writes anything, so Cancel
     * leaves the entry exactly as it was.
     */
    fun applyFavoriteCategories(anime: Anime, categoryIds: List<Long>) {
        viewModelScope.launchIO {
            if (categoryIds.isEmpty()) {
                // Never in the library: nothing was asked for and nothing is done.
                if (!anime.favorite) return@launchIO
                if (!updateAnime.awaitUpdateFavorite(anime.id, false)) return@launchIO
                // The category rows are deliberately left alone, like the merge
                // data and custom art an unfavourite also survives: they are
                // what the dialog offers back if the entry is added again, so
                // clearing them would make a removal lose the choice as well.
                withUIContext { offerToDeleteDownloads() }
                return@launchIO
            }
            setAnimeCategories.await(anime.id, categoryIds)
            if (anime.favorite) return@launchIO
            if (!updateAnime.awaitUpdateFavorite(anime.id, true)) return@launchIO
            val source = successState?.source ?: return@launchIO
            addTracks.bindEnhancedTrackers(anime, source)
            // AY -->
            if (autoOpenTrack && anime.fetchType == FetchType.Episodes) {
                showTrackDialog()
            }
            // <-- AY
        }
    }
    // <-- AM (HEART_OPENS_CATEGORIES)

    /**
     * Update favorite status of anime, (removes / adds) anime (to / from) library.
     */
    fun toggleFavorite(
        onRemoved: () -> Unit,
        checkDuplicate: Boolean = true,
    ) {
        val state = successState ?: return
        viewModelScope.launchIO {
            val anime = state.anime

            if (isFavorited) {
                // Remove from library
                if (updateAnime.awaitUpdateFavorite(anime.id, false)) {
                    // AM (MERGED_SOURCES) -->
                    // Merge membership and episode overrides deliberately
                    // SURVIVE unfavoriting: the anime row itself survives, so
                    // a misclicked "remove from library" must be undoable by
                    // simply re-adding the entry. Merge data is destroyed only
                    // when the row is - the merge_children /
                    // merged_episode_overrides foreign keys cascade on delete,
                    // so Settings > Advanced > Clear database (the app's only
                    // row-deleting cleanup) is what actually reaps it.
                    // <-- AM (MERGED_SOURCES)
                    // AM (ART_SURVIVES_UNFAVORITE) -->
                    // Was removeCovers(coverCache) here, deleting a hand-set
                    // cover the instant this ran. Custom art now follows the
                    // same rule as the merge data described just above, for
                    // the same reason - see removeCovers' own doc comment.
                    // <-- AM (ART_SURVIVES_UNFAVORITE)
                    withUIContext { onRemoved() }
                }
            } else {
                // Add to library
                // First, check if duplicate exists if callback is provided
                if (checkDuplicate) {
                    val duplicates = getDuplicateLibraryAnime(anime)

                    if (duplicates.isNotEmpty()) {
                        updateSuccessState { it.copy(dialogStack = listOf(Dialog.DuplicateAnime(anime, duplicates))) }
                        return@launchIO
                    }
                }

                // Now check if user previously set categories, when available
                val categories = getCategories()
                // AM (DEFAULT_CATEGORIES)
                val defaultCategories = getDefaultCategories.resolve(categories)
                when {
                    // Default categories set
                    defaultCategories.isNotEmpty() -> {
                        val result = updateAnime.awaitUpdateFavorite(anime.id, true)
                        if (!result) return@launchIO
                        moveAnimeToCategories(defaultCategories)
                    }

                    // Nothing to choose from
                    categories.isEmpty() -> {
                        val result = updateAnime.awaitUpdateFavorite(anime.id, true)
                        if (!result) return@launchIO
                        moveAnimeToCategory(null)
                    }

                    // Choose a category
                    else -> {
                        // AY -->
                        isFromChangeCategory = true
                        // <-- AY
                        showChangeCategoryDialog()
                    }
                }

                // Finally match with enhanced tracking when available
                addTracks.bindEnhancedTrackers(anime, state.source)
                // AY -->
                if (!isFromChangeCategory && autoOpenTrack && anime.fetchType == FetchType.Episodes) {
                    showTrackDialog()
                }
                // <-- AY
            }
        }
    }

    fun showChangeCategoryDialog() {
        val anime = successState?.anime ?: return
        viewModelScope.launch {
            val categories = getCategories()
            val selection = getAnimeCategoryIds(anime)
            updateSuccessState { successState ->
                successState.copy(
                    dialogStack = listOf(
                        Dialog.ChangeCategory(
                            anime = anime,
                            initialSelection = categories.mapAsCheckboxState { it.id in selection },
                        ),
                    ),
                )
            }
        }
    }

    fun showSetFetchIntervalDialog() {
        val anime = successState?.anime ?: return
        updateSuccessState {
            it.copy(dialogStack = listOf(Dialog.SetFetchInterval(anime)))
        }
    }

    fun setFetchInterval(anime: Anime, interval: Int) {
        viewModelScope.launchIO {
            if (
                updateAnime.awaitUpdateFetchInterval(
                    // Custom intervals are negative
                    anime.copy(fetchInterval = -interval),
                )
            ) {
                val updatedAnime = animeRepository.getAnimeById(anime.id)
                updateSuccessState { it.copy(anime = updatedAnime) }
            }
        }
    }

    /**
     * Returns true if the anime has any downloads.
     */
    private fun hasDownloads(): Boolean {
        val anime = successState?.anime ?: return false
        // AM (LOCAL_ENTRIES_HAVE_NO_DOWNLOADS)
        return downloadManager.hasDeletableDownloads(anime)
    }

    /**
     * Deletes all the downloads for the anime.
     */
    private fun deleteDownloads() {
        val state = successState ?: return
        downloadManager.deleteAnime(state.anime, state.source)
    }

    // AM (CLEAR_ANIME) -->
    fun showClearAnimeDialog() {
        updateSuccessState { it.copy(dialogStack = listOf(Dialog.ClearAnime)) }
    }

    /**
     * Removes the anime's episodes from the database only - nothing on disk is touched,
     * and downloads are left alone entirely (deleting those is a separate, already-existing
     * action). Useful for clearing out a stale/broken episode list so the next Refresh
     * rebuilds it from scratch, without losing anything from the source itself.
     */
    fun clearAnime() {
        val anime = successState?.anime ?: return
        viewModelScope.launchNonCancellable {
            try {
                val episodeIds = getEpisodesByAnimeId.await(anime.id).map { it.id }
                if (episodeIds.isNotEmpty()) {
                    episodeRepository.removeEpisodesWithIds(episodeIds)
                }
            } catch (e: Throwable) {
                logcat(LogPriority.ERROR, e)
            }
        }
    }
    // <-- AM (CLEAR_ANIME)

    /**
     * Get user categories.
     *
     * @return List of categories, not including the default category
     */
    suspend fun getCategories(): List<Category> {
        return getCategories.await().filterNot { it.isSystemCategory }
    }

    /**
     * Gets the category id's the anime is in, if the anime is not in a category, returns the default id.
     *
     * @param anime the anime to get categories from.
     * @return Array of category ids the anime is in, if none returns default id
     */
    private suspend fun getAnimeCategoryIds(anime: Anime): List<Long> {
        return getCategories.await(anime.id)
            .map { it.id }
    }

    fun moveAnimeToCategoriesAndAddToLibrary(anime: Anime, categories: List<Long>) {
        moveAnimeToCategory(categories)
        if (anime.favorite) return

        viewModelScope.launchIO {
            updateAnime.awaitUpdateFavorite(anime.id, true)
        }
    }

    /**
     * Move the given anime to categories.
     *
     * @param categories the selected categories.
     */
    private fun moveAnimeToCategories(categories: List<Category>) {
        val categoryIds = categories.map { it.id }
        moveAnimeToCategory(categoryIds)
    }

    private fun moveAnimeToCategory(categoryIds: List<Long>) {
        viewModelScope.launchIO {
            setAnimeCategories.await(animeId, categoryIds)
        }
    }

    /**
     * Move the given anime to the category.
     *
     * @param category the selected category, or null for default category.
     */
    private fun moveAnimeToCategory(category: Category?) {
        moveAnimeToCategories(listOfNotNull(category))
    }

    // Anime info - end

    // Episodes list - start

    private fun observeDownloads() {
        viewModelScope.launchIO {
            downloadManager.statusFlow()
                // AM (MERGED_SOURCES) -->
                // A merged entry's episodes belong to its children - download
                // events carry the child's anime, so match those ids too.
                .filter {
                    val anime = successState?.anime
                    it.anime.id == anime?.id ||
                        (anime?.source == MergedSource.ID && it.anime.id in mergedChildIds)
                }
                // <-- AM (MERGED_SOURCES)
                .catch { error -> logcat(LogPriority.ERROR, error) }
                .collect {
                    withUIContext {
                        updateDownloadState(it)
                    }
                }
        }

        viewModelScope.launchIO {
            downloadManager.progressFlow()
                // AM (MERGED_SOURCES) -->
                .filter {
                    val anime = successState?.anime
                    it.anime.id == anime?.id ||
                        (anime?.source == MergedSource.ID && it.anime.id in mergedChildIds)
                }
                // <-- AM (MERGED_SOURCES)
                .catch { error -> logcat(LogPriority.ERROR, error) }
                .collect {
                    withUIContext {
                        updateDownloadState(it)
                    }
                }
        }
    }

    // AM (TRASH) -->
    /**
     * Keeps the rows' trashed marks current.
     *
     * The episode list is built once and then patched in place - by
     * [updateDownloadState] for the queue, and by this for the trash. Trashing
     * or restoring changes nothing the episode flow or the download queue
     * emits, so without this a deleted episode would keep its old mark until
     * the screen was left and reopened.
     */
    private fun observeTrash() {
        viewModelScope.launchIO {
            trashManager.changes.collect {
                updateSuccessState { state ->
                    val episodes = state.episodes.map { item ->
                        val owner = item.owner ?: state.anime
                        val trashed = downloadManager.isEpisodeTrashed(
                            item.episode,
                            owner,
                            sourceManager.getOrStub(owner.source),
                        )
                        if (trashed == item.trashed) {
                            item
                        } else {
                            item.copy(
                                trashed = trashed,
                                // A restored copy is downloaded again, and a
                                // trashed one stops being - the mark and the
                                // state have to move together or the row shows
                                // a tick on something that is in the trash.
                                downloadState = if (trashed) {
                                    Download.State.NOT_DOWNLOADED
                                } else {
                                    Download.State.DOWNLOADED
                                },
                            )
                        }
                    }
                    state.copy(episodes = episodes)
                }
            }
        }
    }

    /** The trash row for [item]'s copy, or null when there is not one. */
    private suspend fun trashRowFor(item: EpisodeList.Item): TrashedItem? {
        val state = successState ?: return null
        val owner = item.owner ?: state.anime
        return trashManager.trashRowFor(item.episode, owner, sourceManager.getOrStub(owner.source))
    }
    // <-- AM (TRASH)

    private fun updateDownloadState(download: Download) {
        updateSuccessState { successState ->
            val modifiedIndex = successState.episodes.indexOfFirst { it.id == download.episode.id }
            if (modifiedIndex < 0) return@updateSuccessState successState

            val newEpisodes = successState.episodes.toMutableList().apply {
                val item = removeAt(modifiedIndex)
                    .copy(downloadState = download.status, downloadProgress = download.progress)
                add(modifiedIndex, item)
            }
            successState.copy(episodes = newEpisodes)
        }
    }

    // AM (MERGED_SOURCES) -->
    // mergedChildrenById: owner lookup for merged entries - downloads are
    // stored under each child's own source/title, never the merged parent's.
    // <-- AM (MERGED_SOURCES)
    private fun List<Episode>.toEpisodeListItems(
        anime: Anime,
        mergedChildrenById: Map<Long, Anime> = emptyMap(),
        // AM (CUSTOM_EPISODE_ORDER) -->
        isPreordered: Boolean = false,
        // <-- AM (CUSTOM_EPISODE_ORDER)
        // AM (EPISODE_NAMES) -->
        displayNames: Map<Long, String> = emptyMap(),
        // <-- AM (EPISODE_NAMES)
        // AM (SINGLE_EPISODE_THUMBNAIL) -->
        thumbnailUrls: Map<Long, String> = emptyMap(),
        singleEpisodeIds: Set<Long> = emptySet(),
        // <-- AM (SINGLE_EPISODE_THUMBNAIL)
    ): List<EpisodeList.Item> {
        // AM (EPISODE_TAG_SEARCH) -->
        // One stub lookup per source rather than per episode - a merged entry
        // has few children and many episodes.
        val sourceNameCache = mutableMapOf<Long, String>()
        // <-- AM (EPISODE_TAG_SEARCH)
        // AM (MERGED_SOURCES): the source and the custom cover belong to the
        // owning child, not the episode, so each is looked up once per child -
        // the cover check is a hash and a file stat, and a merge of
        // one-episode sources made one per card on every rebuild.
        val sourceCache = mutableMapOf<Long, AnimeSource>()
        val customCoverCache = mutableMapOf<Long, String?>()
        return map { episode ->
            // AM (MERGED_SOURCES) -->
            val owner = mergedChildrenById[episode.animeId] ?: anime
            val isLocal = owner.isLocal()
            // <-- AM (MERGED_SOURCES)
            // AM (EPISODE_TAG_SEARCH) -->
            val ownerSource = sourceCache.getOrPut(owner.source) { sourceManager.getOrStub(owner.source) }
            val ownerSourceName = sourceNameCache.getOrPut(owner.source) { ownerSource.name }
            // <-- AM (EPISODE_TAG_SEARCH)
            val activeDownload = if (isLocal) {
                null
            } else {
                downloadManager.getQueuedDownloadOrNull(episode.id)
            }
            val downloaded = if (isLocal) {
                // AM (A_TRASHED_LOCAL_FILE_IS_NOT_DOWNLOADED): was a flat true,
                // which a trashed file passed with everything else.
                downloadManager.isLocalEpisodeDownloaded(episode.url)
            } else {
                downloadManager.isEpisodeDownloaded(
                    episode.name,
                    episode.scanlator,
                    episode.url,
                    // AM (CUSTOM_INFORMATION) -->
                    owner.ogTitle,
                    // <-- AM (CUSTOM_INFORMATION)
                    owner.source,
                )
            }
            // AM (TRASH) -->
            val trashed = downloadManager.isEpisodeTrashed(
                episode,
                owner,
                ownerSource,
            )
            val downloadState = when {
                activeDownload != null -> activeDownload.status
                // A local episode's file IS the episode, so a local entry
                // reports every episode as downloaded - except the ones whose
                // file is in the trash.
                downloaded && !trashed -> Download.State.DOWNLOADED
                else -> Download.State.NOT_DOWNLOADED
            }
            // <-- AM (TRASH)

            EpisodeList.Item(
                episode = episode,
                // AM (TRASH)
                trashed = trashed,
                // AM (EPISODE_NAMES) -->
                displayName = displayNames[episode.id] ?: episode.name,
                // <-- AM (EPISODE_NAMES)
                // AM (SINGLE_EPISODE_THUMBNAIL) -->
                thumbnailUrl = thumbnailUrls[episode.id]?.let { url ->
                    // A custom cover lives in CoverCache under the child's id, not
                    // at its thumbnailUrl, so the stored url would show the SOURCE's
                    // cover for a child the user had given one. Resolved here rather
                    // than in GetEpisodeOrder because the cache is an app-module
                    // concern the domain layer has no access to. The row loads a
                    // plain string, and a local file path is one - the full
                    // AnimeCover treatment (coverLastModified-based invalidation)
                    // would mean changing what the row accepts.
                    customCoverCache.getOrPut(episode.animeId) {
                        coverCache.getCustomCoverFile(episode.animeId).takeIf { it.exists() }?.path
                    } ?: url
                },
                singleEpisodeSource = episode.id in singleEpisodeIds,
                // <-- AM (SINGLE_EPISODE_THUMBNAIL)
                // AM (EPISODE_TAG_SEARCH) -->
                owner = owner,
                ownerSourceName = ownerSourceName,
                // <-- AM (EPISODE_TAG_SEARCH)
                downloadState = downloadState,
                downloadProgress = activeDownload?.progress ?: 0,
                selected = episode.id in selectedEpisodeIds,
            )
        }
            // AM (CUSTOM_EPISODE_ORDER) -->
            // A preordered list arrives in watch order; apply the descending
            // toggle here at ingestion instead of in applyFilters. A reversal
            // inside applyFilters isn't idempotent - toggleSelection writes the
            // processed list back into `episodes`, so it would flip the order
            // on every selection.
            .let { items ->
                if (isPreordered && anime.sortDescending()) items.asReversed() else items
            }
            // <-- AM (CUSTOM_EPISODE_ORDER)
    }

    // AY -->
    private fun List<SeasonAnime>.toAnimeSeasonItems(): List<AnimeSeasonItem> {
        return map { seasonAnime ->
            val downloadCount = downloadManager.getDownloadCount(seasonAnime.anime)
            AnimeSeasonItem(
                seasonAnime = seasonAnime,
                downloadCount = downloadCount.toLong(),
                unseenCount = seasonAnime.unseenCount,
                isLocal = seasonAnime.anime.isLocal(),
                // AM (A_TRASHED_LOCAL_FILE_IS_NOT_DOWNLOADED)
                isDownloaded = if (seasonAnime.anime.isLocal()) {
                    downloadManager.isLocalAnimeDownloaded(seasonAnime.anime.url)
                } else {
                    downloadCount > 0
                },
                sourceLanguage = sourceManager.getOrStub(seasonAnime.anime.source).lang,
                showContinueOverlay = false,
            )
        }
    }

    fun isTorrentEnabled(): Boolean {
        return torrentPreferences.torrServerEnable.get()
    }

    private suspend fun startTorrentServer(source: AnimeSource?) {
        if (isTorrentEnabled() && source.isSourceForTorrents()) {
            TorrentServerService.start(context)
            TorrentServerService.wait(context, 10)
            torrentServerUtils.setTrackersList()
        }
    }

    /**
     * Fetch episodes from all seasons of an anime.
     */
    private suspend fun CoroutineScope.fetchEpisodesFromSeasons(seasons: List<Anime>, manualFetch: Boolean) {
        val state = successState ?: return

        val fetch: suspend (Anime) -> Unit = { s ->
            // Only fetch seasons with `Episodes` fetch type and only for non completed, unless they
            // haven't been fetched at all.
            if (s.fetchType === FetchType.Episodes && (s.lastUpdate == 0L || s.status.toInt() != SAnime.COMPLETED)) {
                try {
                    updateAnimeFromRemote.awaitEpisodesUpdate(
                        source = state.source,
                        anime = s,
                        fetchEpisodes = true,
                        manualFetch = manualFetch,
                    )
                } catch (e: Throwable) {
                    logcat(LogPriority.ERROR, e)
                }
            }
        }

        if (state.source is UnmeteredSource) {
            seasons.map { s ->
                async(Dispatchers.IO) {
                    fetch(s)
                }
            }.awaitAll()
        } else {
            seasons.forEach { s ->
                ensureActive()
                fetch(s)
            }
        }
    }
    // <-- AY

    /**
     * @throws IllegalStateException if the swipe action is [LibraryPreferences.EpisodeSwipeAction.Disabled]
     */
    fun episodeSwipe(episodeItem: EpisodeList.Item, swipeAction: LibraryPreferences.EpisodeSwipeAction) {
        viewModelScope.launch {
            executeEpisodeSwipeAction(episodeItem, swipeAction)
        }
    }

    /**
     * @throws IllegalStateException if the swipe action is [LibraryPreferences.EpisodeSwipeAction.Disabled]
     */
    private fun executeEpisodeSwipeAction(
        episodeItem: EpisodeList.Item,
        swipeAction: LibraryPreferences.EpisodeSwipeAction,
    ) {
        val episode = episodeItem.episode
        when (swipeAction) {
            LibraryPreferences.EpisodeSwipeAction.ToggleSeen -> {
                markEpisodesSeen(listOf(episode), !episode.seen)
            }
            LibraryPreferences.EpisodeSwipeAction.ToggleBookmark -> {
                bookmarkEpisodes(listOf(episode), !episode.bookmark)
            }
            // AY -->
            LibraryPreferences.EpisodeSwipeAction.ToggleFillermark -> {
                fillermarkEpisodes(listOf(episode), !episode.fillermark)
            }
            // <-- AY
            LibraryPreferences.EpisodeSwipeAction.Download -> {
                val downloadAction: EpisodeDownloadAction = when (episodeItem.downloadState) {
                    Download.State.ERROR,
                    Download.State.NOT_DOWNLOADED,
                    -> EpisodeDownloadAction.START_NOW
                    Download.State.QUEUE,
                    Download.State.DOWNLOADING,
                    -> EpisodeDownloadAction.CANCEL
                    Download.State.DOWNLOADED -> EpisodeDownloadAction.DELETE
                }
                runEpisodeDownloadActions(
                    items = listOf(episodeItem),
                    action = downloadAction,
                )
            }
            LibraryPreferences.EpisodeSwipeAction.Disabled -> throw IllegalStateException()
        }
    }

    // AY -->

    // AM (DOUBLE_TAP_QUEUE) -->
    /**
     * Queues one entry - a season of this one, or a related result - as a
     * double tap on it does.
     *
     * [onRequestFill] starts the fill worker, because either can be an entry
     * nothing has fetched episodes for yet; AddToQueue records a block as
     * pending in that case and the worker completes it. Non-cancellable so the
     * write survives the screen being left straight afterwards.
     */
    fun addAnimeToQueue(
        anime: Anime,
        onRequestFill: () -> Unit,
        unwatchedOnly: Boolean? = null,
    ) {
        viewModelScope.launchNonCancellable {
            // AM (QUEUE_WATCH_FILTER) -->
            // AM (QUEUE_RESOLVE_ONCE)
            val source = addToQueue.resolve(anime)
            if (unwatchedOnly == null && source.hasMixedWatchState) {
                updateSuccessState { it.copy(dialogStack = it.dialogStack + Dialog.AddToQueue(source)) }
                return@launchNonCancellable
            }
            addToQueue.await(
                source = source,
                unwatchedOnly = unwatchedOnly ?: false,
                currentEpisodeId = PlayerMediaHolder.current?.viewModel?.stateData?.value?.currentEpisode?.id,
            )
            // <-- AM (QUEUE_WATCH_FILTER)
            withContext(Dispatchers.Main) { onRequestFill() }
        }
    }

    // AM (QUEUE_EPISODE_SELECTION) -->
    /**
     * Queues an episode selection as source blocks rather than one flat run.
     *
     * A merged entry is one queue source, so its children do not split the
     * selection into separate blocks. Ordinary multi-source selections still
     * become one block per owning source in display order.
     */
    fun addEpisodesToQueue(items: List<EpisodeList.Item>) {
        if (items.isEmpty()) return
        val host = successState?.anime ?: return
        toggleAllSelection(false)
        viewModelScope.launchNonCancellable {
            items.groupBy { item ->
                if (host.source == MERGED_SOURCE_ID) host else item.owner ?: host
            }.forEach { (owner, selected) ->
                addToQueue.await(owner, selected.map { it.episode })
            }
        }
    }
    // <-- AM (QUEUE_EPISODE_SELECTION)
    // <-- AM (DOUBLE_TAP_QUEUE)
    suspend fun getNextUnseenEpisode(anime: Anime): Episode? {
        return getEpisodesByAnimeId.await(anime.id).getNextUnseen(anime, downloadManager)
    }
    // <-- AY

    /**
     * Returns the next unseen episode or null if everything is seen.
     * If episode shuffle is active, uses the shuffled display order
     * (episodeListItems) instead of the normal persisted sort, so
     * "Continue" picks up wherever the shuffled sequence actually is.
     */
    // AM (MERGED_SOURCES) -->
    // suspend: the merged branch below queries the union.
    // <-- AM (MERGED_SOURCES)
    suspend fun getNextUnseenEpisode(): Episode? {
        val successState = successState ?: return null
        // AM (MERGED_SOURCES) -->
        // A merge parent has no episodes of its own - continue picks the next
        // unseen from the merged union, keeping the union's watch order (the
        // shared getNextUnseen util would number-sort and interleave children,
        // and its downloaded check would look under the parent's nonexistent
        // download folder).
        if (successState.anime.source == MergedSource.ID) {
            val anime = successState.anime
            val childrenById = mergedChildrenById(anime)
            val episodes = getEpisodeOrder.await(anime)
                .filter { episode -> applyFilter(anime.unseenFilter) { !episode.seen } }
                .filter { episode -> applyFilter(anime.bookmarkedFilter) { episode.bookmark } }
                .filter { episode -> applyFilter(anime.fillermarkedFilter) { episode.fillermark } }
                .filter { episode ->
                    applyFilter(anime.downloadedFilter) {
                        val owner = childrenById[episode.animeId] ?: anime
                        // AM (A_TRASHED_LOCAL_FILE_IS_NOT_DOWNLOADED): was
                        // `owner.isLocal() ||`, which let a trashed local file
                        // through as downloaded.
                        if (owner.isLocal()) {
                            downloadManager.isLocalEpisodeDownloaded(episode.url)
                        } else {
                            downloadManager.isEpisodeDownloaded(
                                episode.name,
                                episode.scanlator,
                                episode.url,
                                owner.ogTitle,
                                owner.source,
                            )
                        }
                    }
                }
            // AM (EPISODE_SHUFFLE_MERGED_FIX) -->
            // This branch returns before the shuffled path below, so Continue
            // on a merged entry picked the next unseen in union watch order
            // while the list and the player both built a shuffled order around
            // it - press Continue and playback started somewhere the playlist
            // did not agree was next.
            //
            // Same seed and same key function as both of those, so all three
            // land on the same episode. AM (SHUFFLE_SORT_DIRECTION):
            // sortDescending is passed through rather than ignored - it now
            // mirrors the scramble within each season, so Continue has to read
            // the flipped order or it starts where the list says it ends.
            if (successState.isShuffleEnabled) {
                // AM (SEASON_SCOPED_SHUFFLE) -->
                // Kept in step with the list and the playlist deliberately.
                // All three derive the order independently from one seed, so
                // changing what shuffled means in two of them and not the
                // third leaves Continue starting outside the order the player
                // then builds around it.
                val seasonRankByNumber = successState.seasonNumbers.withIndex()
                    .associate { (rank, number) -> number to rank }
                return episodes.shuffledWithinSeasons(
                    seed = successState.episodeShuffleSeed,
                    idOf = { it.id },
                    seasonRankOf = { successState.episodeSeasonById[it.id]?.let(seasonRankByNumber::get) },
                    descending = anime.sortDescending(),
                ).find { !it.seen }
                // <-- AM (SEASON_SCOPED_SHUFFLE)
            }
            // <-- AM (EPISODE_SHUFFLE_MERGED_FIX)
            return if (anime.sortDescending()) {
                episodes.findLast { !it.seen }
            } else {
                episodes.find { !it.seen }
            }
        }
        // <-- AM (MERGED_SOURCES)
        return if (successState.isShuffleEnabled) {
            successState.episodeListItems
                .filterIsInstance<EpisodeList.Item>()
                .find { !it.episode.seen }
                ?.episode
        } else {
            successState.episodes.getNextUnseen(successState.anime)
        }
    }

    // AM (CUSTOM_EPISODE_ORDER) -->
    /**
     * A preordered entry's whole episode list in ascending WATCH order, or null
     * for an entry that isn't preordered.
     *
     * For episode-set actions that aren't driven by a selection - "download
     * next N", "mark previous as seen" - the season switcher only changes what
     * is listed, not what comes next: the playlist runs across seasons, so
     * these must too. Reading the visible list would make "mark previous as
     * seen" on a season-2 episode skip every earlier season.
     *
     * `episodes` for a preordered entry was reversed at ingestion when the
     * descending toggle is on (see toEpisodeListItems), so it is flipped back
     * here. Reading it un-flipped is the bug this also fixes: "download next 5"
     * on a descending merged entry used to take the last five in watch order.
     *
     * Only preordered entries can be season-scoped (a split needs either a
     * merge or season overrides, both of which make an entry preordered), so
     * everything else keeps its existing filtered-list behaviour unchanged.
     */
    private fun preorderedWatchOrder(): List<EpisodeList.Item>? {
        val state = successState ?: return null
        if (!state.isPreordered) return null
        return if (state.anime.sortDescending()) state.episodes.asReversed() else state.episodes
    }
    // <-- AM (CUSTOM_EPISODE_ORDER)

    private fun getUnseenEpisodes(): List<Episode> {
        // AM (CUSTOM_EPISODE_ORDER) -->
        return (preorderedWatchOrder() ?: filteredEpisodes.orEmpty())
            // <-- AM (CUSTOM_EPISODE_ORDER)
            .filter { (episode, dlStatus) -> !episode.seen && dlStatus == Download.State.NOT_DOWNLOADED }
            .map { it.episode }
    }

    private fun getUnseenEpisodesSorted(): List<Episode> {
        val anime = successState?.anime ?: return emptyList()
        // AM (CUSTOM_EPISODE_ORDER) -->
        // Already in ascending watch order - see preorderedWatchOrder.
        if (successState?.isPreordered == true) return getUnseenEpisodes()
        // <-- AM (CUSTOM_EPISODE_ORDER)
        val episodesSorted = getUnseenEpisodes().sortedWith(getEpisodeSort(anime))
        return if (anime.sortDescending()) episodesSorted.reversed() else episodesSorted
    }

    private fun getBookmarkedEpisodes(): List<Episode> {
        // AM (CUSTOM_EPISODE_ORDER) -->
        return (preorderedWatchOrder() ?: filteredEpisodes.orEmpty())
            // <-- AM (CUSTOM_EPISODE_ORDER)
            .filter { (episode, dlStatus) -> episode.bookmark && dlStatus == Download.State.NOT_DOWNLOADED }
            .map { it.episode }
    }

    private fun startDownload(
        episodes: List<Episode>,
        startNow: Boolean,
        // AY -->
        video: Video? = null,
        // <-- AY
    ) {
        val successState = successState ?: return

        viewModelScope.launchNonCancellable {
            if (startNow) {
                val episodeId = episodes.singleOrNull()?.id ?: return@launchNonCancellable
                downloadManager.startDownloadNow(episodeId)
            } else {
                downloadEpisodes(episodes, false, video)
            }

            if (!isFavorited && !successState.hasPromptedToAddBefore) {
                updateSuccessState { state ->
                    state.copy(hasPromptedToAddBefore = true)
                }
                val result = snackbarHostState.showSnackbar(
                    message = context.stringResource(MR.strings.snack_add_to_library),
                    actionLabel = context.stringResource(MR.strings.action_add),
                    withDismissAction = true,
                )
                if (result == SnackbarResult.ActionPerformed && !isFavorited) {
                    toggleFavorite()
                }
            }
        }
    }

    fun runEpisodeDownloadActions(
        items: List<EpisodeList.Item>,
        action: EpisodeDownloadAction,
    ) {
        when (action) {
            EpisodeDownloadAction.START -> {
                startDownload(items.map { it.episode }, false)
                if (items.any { it.downloadState == Download.State.ERROR }) {
                    downloadManager.startDownloads()
                }
            }
            EpisodeDownloadAction.START_NOW -> {
                val episode = items.singleOrNull()?.episode ?: return
                startDownload(listOf(episode), true)
            }
            EpisodeDownloadAction.CANCEL -> {
                val episodeId = items.singleOrNull()?.id ?: return
                cancelDownload(episodeId)
            }
            // AM (PLANNED_DOWNLOADS)
            EpisodeDownloadAction.HOLD -> {
                val episodeId = items.singleOrNull()?.id ?: return
                holdDownload(episodeId)
            }
            EpisodeDownloadAction.DELETE -> {
                deleteEpisodes(items.map { it.episode })
            }
            // AY -->
            EpisodeDownloadAction.SHOW_QUALITIES -> {
                val item = items.singleOrNull() ?: return
                // AM (REDOWNLOAD): the same sheet, told whether what it starts
                // is a replacement - which it is whenever a copy is already
                // here, downloaded or trashed.
                showQualitiesDialog(
                    // AM (MERGED_SOURCES): a merged entry's episode is its
                    // child's, and so are the qualities it comes in.
                    owner = item.owner,
                    episode = item.episode,
                    replaceExisting = item.trashed || item.isDownloaded,
                )
            }
            // <-- AY
            // AM (TRASH) -->
            EpisodeDownloadAction.RESTORE -> {
                val item = items.singleOrNull() ?: return
                viewModelScope.launchIO {
                    val row = trashRowFor(item) ?: return@launchIO
                    if (!trashManager.restore(row)) {
                        withUIContext {
                            snackbarHostState.showSnackbar(
                                context.stringResource(AMMR.strings.am_trash_restore_failed),
                            )
                        }
                    }
                }
            }
            EpisodeDownloadAction.DELETE_PERMANENTLY -> {
                val item = items.singleOrNull() ?: return
                updateSuccessState { it.copy(dialogStack = listOf(Dialog.ConfirmPurge(item))) }
            }
            // <-- AM (TRASH)
        }
    }

    fun runDownloadAction(action: DownloadAction) {
        val episodesToDownload = when (action) {
            DownloadAction.NEXT_1_EPISODE -> getUnseenEpisodesSorted().take(1)
            DownloadAction.NEXT_5_EPISODES -> getUnseenEpisodesSorted().take(5)
            DownloadAction.NEXT_10_EPISODES -> getUnseenEpisodesSorted().take(10)
            DownloadAction.NEXT_25_EPISODES -> getUnseenEpisodesSorted().take(25)
            DownloadAction.UNSEEN_EPISODES -> getUnseenEpisodes()
            DownloadAction.BOOKMARKED_EPISODES -> getBookmarkedEpisodes()
        }
        if (episodesToDownload.isNotEmpty()) {
            startDownload(episodesToDownload, false)
        }
    }

    private fun cancelDownload(episodeId: Long) {
        val activeDownload = downloadManager.getQueuedDownloadOrNull(episodeId) ?: return
        downloadManager.cancelQueuedDownloads(listOf(activeDownload))
        updateDownloadState(activeDownload.apply { status = Download.State.NOT_DOWNLOADED })
    }

    // AM (PLANNED_DOWNLOADS)
    private fun holdDownload(episodeId: Long) {
        val activeDownload = downloadManager.getQueuedDownloadOrNull(episodeId) ?: return
        downloadManager.holdQueuedDownloads(listOf(activeDownload))
        updateDownloadState(activeDownload.apply { status = Download.State.NOT_DOWNLOADED })
    }

    fun markPreviousEpisodeSeen(pointer: Episode) {
        val anime = successState?.anime ?: return
        // AM (CUSTOM_EPISODE_ORDER) -->
        // "Previous" is previous in the watch order, across seasons.
        preorderedWatchOrder()?.let { watchOrder ->
            val ordered = watchOrder.map { it.episode }
            val pointerPos = ordered.indexOf(pointer)
            if (pointerPos != -1) markEpisodesSeen(ordered.take(pointerPos), true)
            return
        }
        // <-- AM (CUSTOM_EPISODE_ORDER)
        val episodes = filteredEpisodes.orEmpty().map { it.episode }
        val prevEpisodes = if (anime.sortDescending()) episodes.asReversed() else episodes
        val pointerPos = prevEpisodes.indexOf(pointer)
        if (pointerPos != -1) markEpisodesSeen(prevEpisodes.take(pointerPos), true)
    }

    /**
     * Mark the selected episode list as seen/unseen.
     * @param episodes the list of selected episodes.
     * @param seen whether to mark episodes as seen or unseen.
     */
    fun markEpisodesSeen(episodes: List<Episode>, seen: Boolean) {
        toggleAllSelection(false)
        if (episodes.isEmpty()) return
        viewModelScope.launchIO {
            setSeenStatus.await(
                seen = seen,
                episodes = episodes.toTypedArray(),
            )

            if (!seen || successState?.hasLoggedInTrackers == false || autoTrackState == AutoTrackState.NEVER) {
                return@launchIO
            }

            refreshTrackers()

            val tracks = getTracks.await(animeId)
            val maxEpisodeNumber = episodes.maxOf { it.episodeNumber }
            val shouldPromptTrackingUpdate = tracks.any { track -> maxEpisodeNumber > track.lastEpisodeSeen }

            if (!shouldPromptTrackingUpdate) return@launchIO
            if (autoTrackState == AutoTrackState.ALWAYS) {
                trackEpisode.await(context, animeId, maxEpisodeNumber)
                withUIContext {
                    context.toast(
                        context.stringResource(AYMR.strings.trackers_updated_summary_anime, maxEpisodeNumber.toInt()),
                    )
                }
                return@launchIO
            }

            val result = snackbarHostState.showSnackbar(
                message = context.stringResource(AYMR.strings.confirm_tracker_update_anime, maxEpisodeNumber.toInt()),
                actionLabel = context.stringResource(MR.strings.action_ok),
                duration = SnackbarDuration.Short,
                withDismissAction = true,
            )

            if (result == SnackbarResult.ActionPerformed) {
                trackEpisode.await(context, animeId, maxEpisodeNumber)
            }
        }
    }

    private suspend fun refreshTrackers(
        // AM -->
        enhancedOnly: Boolean = false,
        skipCompleted: Boolean = false,
        // <-- AM
    ): List<RefreshResult> {
        return refreshTrackers(
            animeId = animeId,
            enhancedOnly = enhancedOnly,
            skipCompleted = skipCompleted,
        )
    }

    // AM -->
    private suspend fun refreshTrackers(
        animeId: Long,
        enhancedOnly: Boolean = false,
        skipCompleted: Boolean = false,
    ): List<RefreshResult> {
        return refreshTracks.await(animeId, enhancedOnly, skipCompleted)
            .onEach {
                val (track, e) = it as? RefreshResult.Failure ?: return@onEach
                logcat(LogPriority.ERROR, e) {
                    "Failed to refresh track data animeId=$animeId for service ${track.id}"
                }
                withUIContext {
                    context.toast(
                        context.stringResource(
                            MR.strings.track_error,
                            track.name,
                            e.message ?: "",
                        ),
                    )
                }
            }
    }
    // <-- AM

    /**
     * Downloads the given list of episodes with the manager.
     * @param episodes the list of episodes to download.
     */
    // AM (MERGED_SOURCES) -->
    // Now suspend, and dispatches per owning entry (see episodesByOwner).
    // Both callers already run inside launchNonCancellable.
    // <-- AM (MERGED_SOURCES)
    private suspend fun downloadEpisodes(
        episodes: List<Episode>,
        // AY -->
        alt: Boolean = false,
        video: Video? = null,
        // <-- AY
    ) {
        // AM (MERGED_SOURCES) -->
        episodesByOwner(episodes).forEach { owner ->
            downloadManager.downloadEpisodes(owner.anime, owner.episodes, true, alt, video)
        }
        // <-- AM (MERGED_SOURCES)
        toggleAllSelection(false)
    }

    /**
     * Bookmarks the given list of episodes.
     * @param episodes the list of episodes to bookmark.
     */
    fun bookmarkEpisodes(episodes: List<Episode>, bookmarked: Boolean) {
        viewModelScope.launchIO {
            episodes
                .filterNot { it.bookmark == bookmarked }
                .map { EpisodeUpdate(id = it.id, bookmark = bookmarked) }
                .let { updateEpisode.awaitAll(it) }
        }
        toggleAllSelection(false)
    }

    // AY -->

    /**
     * Fillermarks the given list of episodes.
     * @param episodes the list of episodes to fillermark.
     */
    fun fillermarkEpisodes(episodes: List<Episode>, fillermarked: Boolean) {
        viewModelScope.launchIO {
            episodes
                .filterNot { it.fillermark == fillermarked }
                .map { EpisodeUpdate(id = it.id, fillermark = fillermarked) }
                .let { updateEpisode.awaitAll(it) }
        }
        toggleAllSelection(false)
    }
    // <-- AY

    /**
     * Deletes the given list of episode.
     *
     * @param episodes the list of episodes to delete.
     */
    fun deleteEpisodes(episodes: List<Episode>) {
        viewModelScope.launchNonCancellable {
            try {
                // AM (MERGED_SOURCES) -->
                episodesByOwner(episodes).forEach { owner ->
                    downloadManager.deleteEpisodes(
                        owner.episodes,
                        owner.anime,
                        owner.source,
                    )
                }
                // <-- AM (MERGED_SOURCES)
            } catch (e: Throwable) {
                logcat(LogPriority.ERROR, e)
            }
        }
    }

    private fun downloadNewEpisodes(episodes: List<Episode>) {
        viewModelScope.launchNonCancellable {
            val anime = successState?.anime ?: return@launchNonCancellable
            val episodesToDownload = filterEpisodesForDownload.await(anime, episodes)

            if (episodesToDownload.isNotEmpty()) {
                downloadEpisodes(episodesToDownload)
            }
        }
    }

    /**
     * Sets the seen filter and requests an UI update.
     * @param state whether to display only unseen episodes or all episodes.
     */
    fun setUnseenFilter(state: TriState) {
        val anime = successState?.anime ?: return

        val flag = when (state) {
            TriState.DISABLED -> Anime.SHOW_ALL
            TriState.ENABLED_IS -> Anime.EPISODE_SHOW_UNSEEN
            TriState.ENABLED_NOT -> Anime.EPISODE_SHOW_SEEN
        }
        viewModelScope.launchNonCancellable {
            setAnimeEpisodeFlags.awaitSetUnseenFilter(anime, flag)
        }
    }

    /**
     * Sets the download filter and requests an UI update.
     * @param state whether to display only downloaded episodes or all episodes.
     */
    fun setDownloadedFilter(state: TriState) {
        val anime = successState?.anime ?: return

        val flag = when (state) {
            TriState.DISABLED -> Anime.SHOW_ALL
            TriState.ENABLED_IS -> Anime.EPISODE_SHOW_DOWNLOADED
            TriState.ENABLED_NOT -> Anime.EPISODE_SHOW_NOT_DOWNLOADED
        }

        viewModelScope.launchNonCancellable {
            setAnimeEpisodeFlags.awaitSetDownloadedFilter(anime, flag)
        }
    }

    /**
     * Sets the bookmark filter and requests an UI update.
     * @param state whether to display only bookmarked episodes or all episodes.
     */
    fun setBookmarkedFilter(state: TriState) {
        val anime = successState?.anime ?: return

        val flag = when (state) {
            TriState.DISABLED -> Anime.SHOW_ALL
            TriState.ENABLED_IS -> Anime.EPISODE_SHOW_BOOKMARKED
            TriState.ENABLED_NOT -> Anime.EPISODE_SHOW_NOT_BOOKMARKED
        }

        viewModelScope.launchNonCancellable {
            setAnimeEpisodeFlags.awaitSetBookmarkFilter(anime, flag)
        }
    }

    // AY -->

    /**
     * Sets the fillermark filter and requests an UI update.
     * @param state whether to display only fillermarked episodes or all episodes.
     */
    fun setFillermarkedFilter(state: TriState) {
        val anime = successState?.anime ?: return

        val flag = when (state) {
            TriState.DISABLED -> Anime.SHOW_ALL
            TriState.ENABLED_IS -> Anime.EPISODE_SHOW_FILLERMARKED
            TriState.ENABLED_NOT -> Anime.EPISODE_SHOW_NOT_FILLERMARKED
        }

        viewModelScope.launchNonCancellable {
            setAnimeEpisodeFlags.awaitSetFillermarkFilter(anime, flag)
        }
    }
    // <-- AY

    /**
     * Sets the active display mode.
     * @param mode the mode to set.
     */
    fun setDisplayMode(mode: Long) {
        val anime = successState?.anime ?: return

        viewModelScope.launchNonCancellable {
            setAnimeEpisodeFlags.awaitSetDisplayMode(anime, mode)
        }
    }

    /**
     * Sets the sorting method and requests an UI update.
     * @param sort the sorting mode.
     */
    fun setSorting(sort: Long) {
        val anime = successState?.anime ?: return

        viewModelScope.launchNonCancellable {
            setAnimeEpisodeFlags.awaitSetSortingModeOrFlipOrder(anime, sort)
        }
    }

    // AY -->

    /**
     * Sets whether previews are to be shown or not.
     * @param flag to show previews.
     */
    fun showEpisodePreviews(flag: Long) {
        val anime = successState?.anime ?: return

        viewModelScope.launchNonCancellable {
            setAnimeEpisodeFlags.awaitShowEpisodePreviews(anime, flag)
        }
    }

    /**
     * Sets whether summaries are to be shown or not.
     * @param flag to show summaries.
     */
    fun showEpisodeSummaries(flag: Long) {
        val anime = successState?.anime ?: return

        viewModelScope.launchNonCancellable {
            setAnimeEpisodeFlags.awaitShowEpisodeSummaries(anime, flag)
        }
    }
    // <-- AY

    // AM (EPISODE_VIEW_MODE) -->

    /**
     * Applies one of the 2 named episode view modes (Simplified/Preview)
     * for the current anime. Switching into a mode that shows thumbnails from
     * Simplified also triggers a refresh, since episodes synced while Simplified
     * never had their thumbnails looked up/generated.
     */
    fun setEpisodeViewMode(viewMode: EpisodeViewMode) {
        val anime = successState?.anime ?: return
        // AM (VIEW_MODE_REFRESH_LOCAL_ONLY) -->
        // The refresh only exists to populate thumbnails, and the only sync that
        // gives an episode one is LocalSource's (see VideoFrameUrl), for rows
        // stored before it did. A remote source can only ever return a
        // preview_url it chose to publish, which almost none do - so for remote
        // entries this was a full episode-list fetch, every toggle, for nothing.
        //
        // And it isn't one call: fetchAllFromSource() on a merged entry goes to
        // refreshMergeChildren(), one details+episodes update per child with no
        // skip conditions; on a seasons entry it can fan out per season; and it
        // runs syncTrackers() plus a forced syncRelatedAnime() either way. A
        // cosmetic toggle shouldn't reach any of that.
        // <-- AM (VIEW_MODE_REFRESH_LOCAL_ONLY)
        val switchingToThumbnails = anime.isLocal() &&
            !anime.showPreviews() &&
            viewMode != EpisodeViewMode.SIMPLIFIED

        viewModelScope.launchNonCancellable {
            setAnimeEpisodeFlags.awaitSetEpisodeViewMode(anime, viewMode)
        }
        if (switchingToThumbnails) {
            fetchAllFromSource(manualFetch = false)
        }
    }
    // <-- AM (EPISODE_VIEW_MODE)

    fun setCurrentSettingsAsDefault(applyToExisting: Boolean) {
        val anime = successState?.anime ?: return
        viewModelScope.launchNonCancellable {
            libraryPreferences.setEpisodeSettingsDefault(anime)
            if (applyToExisting) {
                setAnimeDefaultEpisodeFlags.awaitAll()
            }
            snackbarHostState.showSnackbar(message = context.stringResource(AYMR.strings.episode_settings_updated))
        }
    }

    // AY -->

    /**
     * Sets the season download filter and requests an UI update.
     * @param state whether to display only downloaded seasons or all seasons.
     */
    fun setSeasonDownloadedFilter(state: TriState) {
        val anime = successState?.anime ?: return

        val flag = when (state) {
            TriState.DISABLED -> Anime.SHOW_ALL
            TriState.ENABLED_IS -> Anime.SEASON_SHOW_DOWNLOADED
            TriState.ENABLED_NOT -> Anime.SEASON_SHOW_NOT_DOWNLOADED
        }

        viewModelScope.launchNonCancellable {
            setAnimeSeasonFlags.awaitSetDownloadedFilter(anime, flag)
        }
    }

    /**
     * Sets the season seen filter and requests an UI update.
     * @param state whether to display only unseen seasons or all seasons.
     */
    fun setSeasonUnseenFilter(state: TriState) {
        val anime = successState?.anime ?: return

        val flag = when (state) {
            TriState.DISABLED -> Anime.SHOW_ALL
            TriState.ENABLED_IS -> Anime.SEASON_SHOW_UNSEEN
            TriState.ENABLED_NOT -> Anime.SEASON_SHOW_SEEN
        }

        viewModelScope.launchNonCancellable {
            setAnimeSeasonFlags.awaitSetUnseenFilter(anime, flag)
        }
    }

    /**
     * Sets the season started filter and requests an UI update.
     * @param state whether to display only started seasons or all seasons.
     */
    fun setSeasonStartedFilter(state: TriState) {
        val anime = successState?.anime ?: return

        val flag = when (state) {
            TriState.DISABLED -> Anime.SHOW_ALL
            TriState.ENABLED_IS -> Anime.SEASON_SHOW_STARTED
            TriState.ENABLED_NOT -> Anime.SEASON_SHOW_NOT_STARTED
        }

        viewModelScope.launchNonCancellable {
            setAnimeSeasonFlags.awaitSetStartedFilter(anime, flag)
        }
    }

    /**
     * Sets the season bookmarked filter and requests an UI update.
     * @param state whether to display only bookmarked seasons or all seasons.
     */
    fun setSeasonBookmarkedFilter(state: TriState) {
        val anime = successState?.anime ?: return

        val flag = when (state) {
            TriState.DISABLED -> Anime.SHOW_ALL
            TriState.ENABLED_IS -> Anime.SEASON_SHOW_BOOKMARKED
            TriState.ENABLED_NOT -> Anime.SEASON_SHOW_NOT_BOOKMARKED
        }

        viewModelScope.launchNonCancellable {
            setAnimeSeasonFlags.awaitSetBookmarkedFilter(anime, flag)
        }
    }

    // AY -->

    /**
     * Sets the season fillermarked filter and requests an UI update.
     * @param state whether to display only fillermarked seasons or all seasons.
     */
    fun setSeasonFillermarkedFilter(state: TriState) {
        val anime = successState?.anime ?: return

        val flag = when (state) {
            TriState.DISABLED -> Anime.SHOW_ALL
            TriState.ENABLED_IS -> Anime.SEASON_SHOW_FILLERMARKED
            TriState.ENABLED_NOT -> Anime.SEASON_SHOW_NOT_FILLERMARKED
        }

        viewModelScope.launchNonCancellable {
            setAnimeSeasonFlags.awaitSetFillermarkedFilter(anime, flag)
        }
    }
    // <-- AY

    /**
     * Sets the season completed filter and requests an UI update.
     * @param state whether to display only completed seasons or all seasons.
     */
    fun setSeasonCompletedFilter(state: TriState) {
        val anime = successState?.anime ?: return

        val flag = when (state) {
            TriState.DISABLED -> Anime.SHOW_ALL
            TriState.ENABLED_IS -> Anime.SEASON_SHOW_COMPLETED
            TriState.ENABLED_NOT -> Anime.SEASON_SHOW_NOT_COMPLETED
        }

        viewModelScope.launchNonCancellable {
            setAnimeSeasonFlags.awaitSetCompletedFilter(anime, flag)
        }
    }

    /**
     * Sets the season sorting method and requests an UI update.
     * @param sort the sorting mode.
     */
    fun setSeasonSorting(sort: Long) {
        val anime = successState?.anime ?: return

        viewModelScope.launchNonCancellable {
            setAnimeSeasonFlags.awaitSetSortingModeOrFlipOrder(anime, sort)
        }
    }

    /**
     * Sets the season grid display method and requests an UI update.
     * @param mode the display mode.
     */
    fun setSeasonDisplayGridMode(mode: SeasonDisplayMode) {
        val anime = successState?.anime ?: return

        viewModelScope.launchNonCancellable {
            setAnimeSeasonFlags.awaitSetGridMode(anime, mode)
        }
    }

    /**
     * Sets the season grid size and requests an UI update.
     * @param size the size.
     */
    fun setSeasonDisplayGridSize(size: Int) {
        val anime = successState?.anime ?: return

        viewModelScope.launchNonCancellable {
            setAnimeSeasonFlags.awaitSetGridSize(anime, size)
        }
    }

    /**
     * Sets the season download overlay and requests an UI update.
     * @param visible the visibility.
     */
    fun setSeasonDownloadOverlay(visible: Boolean) {
        val anime = successState?.anime ?: return

        viewModelScope.launchNonCancellable {
            setAnimeSeasonFlags.awaitSetDownloadedOverlay(anime, visible)
        }
    }

    /**
     * Sets the season unseen overlay and requests an UI update.
     * @param visible the visibility.
     */
    fun setSeasonUnseenOverlay(visible: Boolean) {
        val anime = successState?.anime ?: return

        viewModelScope.launchNonCancellable {
            setAnimeSeasonFlags.awaitSetUnseenOverlay(anime, visible)
        }
    }

    /**
     * Sets the season local overlay and requests an UI update.
     * @param visible the visibility.
     */
    fun setSeasonLocalOverlay(visible: Boolean) {
        val anime = successState?.anime ?: return

        viewModelScope.launchNonCancellable {
            setAnimeSeasonFlags.awaitSetLocalOverlay(anime, visible)
        }
    }

    /**
     * Sets the season lang overlay and requests an UI update.
     * @param visible the visibility.
     */
    fun setSeasonLangOverlay(visible: Boolean) {
        val anime = successState?.anime ?: return

        viewModelScope.launchNonCancellable {
            setAnimeSeasonFlags.awaitSetLangOverlay(anime, visible)
        }
    }

    /**
     * Sets the season continue overlay and requests an UI update.
     * @param visible the visibility.
     */
    fun setSeasonContinueOverlay(visible: Boolean) {
        val anime = successState?.anime ?: return

        viewModelScope.launchNonCancellable {
            setAnimeSeasonFlags.awaitSetContinueOverlay(anime, visible)
        }
    }

    /**
     * Sets the active season display mode.
     * @param mode the mode to set.
     */
    fun setSeasonDisplayMode(mode: Long) {
        val anime = successState?.anime ?: return

        viewModelScope.launchNonCancellable {
            setAnimeSeasonFlags.awaitSetDisplayMode(anime, mode)
        }
    }

    fun setSeasonCurrentSettingsAsDefault(applyToExisting: Boolean) {
        val anime = successState?.anime ?: return

        viewModelScope.launchNonCancellable {
            libraryPreferences.setSeasonSettingsDefault(anime)
            if (applyToExisting) {
                setAnimeDefaultSeasonFlags.awaitAll()
            }
            snackbarHostState.showSnackbar(
                message = context.stringResource(AYMR.strings.season_settings_updated),
            )
        }
    }
    // <-- AY

    fun resetToDefaultSettings() {
        val anime = successState?.anime ?: return
        viewModelScope.launchNonCancellable {
            setAnimeDefaultEpisodeFlags.await(anime)
        }
    }

    // AM (CUSTOM_EPISODE_ORDER) -->
    /**
     * Throws away this entry's stored custom order for good.
     *
     * Switching off by-source sort only makes the order dormant - it comes back
     * untouched when by-source comes back - so this is the one way to be rid of
     * it. Nothing else is affected: season assignments live in the same rows'
     * other column and go with them, which is what "delete custom ordering"
     * means for an entry whose episodes were moved between seasons by hand.
     */
    fun deleteCustomOrdering() {
        val anime = successState?.anime ?: return
        viewModelScope.launchNonCancellable {
            episodeOrderRepository.deleteByHostAnimeId(anime.id)
        }
    }
    // <-- AM (CUSTOM_EPISODE_ORDER)

    fun toggleSelection(
        item: EpisodeList.Item,
        selected: Boolean,
        fromLongPress: Boolean = false,
    ) {
        updateSuccessState { successState ->
            // AM (SELECTION_WRITEBACK_FIX) -->
            // Range-select below works on positions in the VISIBLE list, so it
            // still operates on processedEpisodes - but the result is merged
            // back into the full list by id rather than replacing it. This used
            // to write the filtered list straight into `episodes`, silently
            // dropping every episode the current filters hide (e.g. all seen
            // episodes under the unseen filter) until the next DB emission
            // happened to refill them. The season switcher filters too, so
            // left as-is it would have erased every other season on one tap.
            val visibleEpisodes = successState.processedEpisodes.toMutableList().apply {
            // <-- AM (SELECTION_WRITEBACK_FIX)
                val selectedIndex = successState.processedEpisodes.indexOfFirst { it.id == item.episode.id }
                if (selectedIndex < 0) return@apply

                val selectedItem = get(selectedIndex)
                if ((selectedItem.selected && selected) || (!selectedItem.selected && !selected)) return@apply

                val firstSelection = none { it.selected }
                set(selectedIndex, selectedItem.copy(selected = selected))
                selectedEpisodeIds.addOrRemove(item.id, selected)

                if (selected && fromLongPress) {
                    if (firstSelection) {
                        selectedPositions[0] = selectedIndex
                        selectedPositions[1] = selectedIndex
                    } else {
                        // Try to select the items in-between when possible
                        val range: IntRange
                        if (selectedIndex < selectedPositions[0]) {
                            range = selectedIndex + 1..<selectedPositions[0]
                            selectedPositions[0] = selectedIndex
                        } else if (selectedIndex > selectedPositions[1]) {
                            range = (selectedPositions[1] + 1)..<selectedIndex
                            selectedPositions[1] = selectedIndex
                        } else {
                            // Just select itself
                            range = IntRange.EMPTY
                        }

                        range.forEach {
                            val inbetweenItem = get(it)
                            if (!inbetweenItem.selected) {
                                selectedEpisodeIds.add(inbetweenItem.id)
                                set(it, inbetweenItem.copy(selected = true))
                            }
                        }
                    }
                } else if (!fromLongPress) {
                    if (!selected) {
                        if (selectedIndex == selectedPositions[0]) {
                            selectedPositions[0] = indexOfFirst { it.selected }
                        } else if (selectedIndex == selectedPositions[1]) {
                            selectedPositions[1] = indexOfLast { it.selected }
                        }
                    } else {
                        if (selectedIndex < selectedPositions[0]) {
                            selectedPositions[0] = selectedIndex
                        } else if (selectedIndex > selectedPositions[1]) {
                            selectedPositions[1] = selectedIndex
                        }
                    }
                }
            }
            // AM (SELECTION_WRITEBACK_FIX) -->
            val selectedById = visibleEpisodes.associate { it.id to it.selected }
            val newEpisodes = successState.episodes.map { episode ->
                val selected = selectedById[episode.id]
                if (selected == null || selected == episode.selected) episode else episode.copy(selected = selected)
            }
            // <-- AM (SELECTION_WRITEBACK_FIX)
            successState.copy(episodes = newEpisodes)
        }
    }

    fun toggleAllSelection(selected: Boolean) {
        updateSuccessState { successState ->
            // AM (SELECTION_WRITEBACK_FIX) -->
            // Select-all means everything VISIBLE - hidden episodes (filtered,
            // or in another season) must not ride along into a bulk action the
            // user can't see. Deselect-all still clears everything, which is
            // always safe and is what the post-action cleanups rely on.
            val visibleIds = successState.processedEpisodes.mapTo(HashSet()) { it.id }
            val newEpisodes = successState.episodes.map {
                if (selected && it.id !in visibleIds) return@map it
                // <-- AM (SELECTION_WRITEBACK_FIX)
                selectedEpisodeIds.addOrRemove(it.id, selected)
                it.copy(selected = selected)
            }
            selectedPositions[0] = -1
            selectedPositions[1] = -1
            successState.copy(episodes = newEpisodes)
        }
    }

    fun invertSelection() {
        updateSuccessState { successState ->
            // AM (SELECTION_WRITEBACK_FIX) -->
            // Visible only, for the same reason as toggleAllSelection.
            val visibleIds = successState.processedEpisodes.mapTo(HashSet()) { it.id }
            val newEpisodes = successState.episodes.map {
                if (it.id !in visibleIds) return@map it
                // <-- AM (SELECTION_WRITEBACK_FIX)
                selectedEpisodeIds.addOrRemove(it.id, !it.selected)
                it.copy(selected = !it.selected)
            }
            selectedPositions[0] = -1
            selectedPositions[1] = -1
            successState.copy(episodes = newEpisodes)
        }
    }

    // Episodes list - end

    // AY -->
    // Related anime - start

    private fun observeRelatedAnime() {
        viewModelScope.launchIO {
            getRelatedAnime.subscribe(animeId)
                .distinctUntilChanged()
                .collectLatest { relations ->
                    updateSuccessState { it.copy(relatedAnime = relations) }
                }
        }
    }

    fun syncRelatedAnime(forceRefresh: Boolean = false) {
        val state = successState ?: return
        if (!state.source.supportsRelatedAnime) return

        viewModelScope.launchIO {
            updateSuccessState { it.copy(isLoadingRelatedAnime = true) }
            try {
                syncRelatedAnimeWithSource.await(state.anime, forceRefresh)
            } catch (e: Throwable) {
                logcat(LogPriority.ERROR, e) { "Failed to fetch related anime" }
            } finally {
                updateSuccessState { it.copy(isLoadingRelatedAnime = false) }
            }
        }
    }

    // Related anime - end
    // <-- AY

    // Track sheet - start

    private fun observeTrackers() {
        val anime = successState?.anime ?: return

        viewModelScope.launchIO {
            combine(
                getTracks.subscribe(anime.id).catch { logcat(LogPriority.ERROR, it) },
                trackerManager.loggedInTrackersFlow(),
            ) { animeTracks, loggedInTrackers ->
                // Show only if the service supports this anime's source
                val supportedTrackers = loggedInTrackers.filter { (it as? EnhancedTracker)?.accept(source!!) ?: true }
                    // AM -->
                    // For now, only enhanced trackers supports season tracking to sync the seasons.
                    // This could probably be fleshed out later.
                    .filter { anime.fetchType == FetchType.Episodes || it is EnhancedTracker }
                // <-- AM
                val supportedTrackerIds = supportedTrackers.map { it.id }.toHashSet()
                val supportedTrackerTracks = animeTracks.filter { it.trackerId in supportedTrackerIds }
                supportedTrackerTracks.size to supportedTrackers.isNotEmpty()
            }
                .distinctUntilChanged()
                .collectLatest { (trackingCount, hasLoggedInTrackers) ->
                    updateSuccessState {
                        it.copy(
                            trackingCount = trackingCount,
                            hasLoggedInTrackers = hasLoggedInTrackers,
                        )
                    }
                }
        }

        // AY -->
        viewModelScope.launchIO {
            combine(
                getTracks.subscribe(anime.id).catch { logcat(LogPriority.ERROR, it) },
                trackerManager.loggedInTrackersFlow(),
            ) { animeTracks, loggedInTrackers ->
                loggedInTrackers
                    .map { service -> TrackItem(animeTracks.find { it.trackerId == service.id }, service) }
            }
                .distinctUntilChanged()
                .collectLatest { trackItems ->
                    updateAiringTime(anime, trackItems, manualFetch = false)
                }
        }
        // <-- AY
    }

    // AY -->
    private suspend fun updateAiringTime(
        anime: Anime,
        trackItems: List<TrackItem>,
        manualFetch: Boolean,
    ) {
        val airingEpisodeData = AniChartApi().loadAiringTime(anime, trackItems, manualFetch)
        setAnimeViewerFlags.awaitSetNextEpisodeAiring(anime.id, airingEpisodeData)
        updateSuccessState { it.copy(nextAiringEpisode = airingEpisodeData) }
    }
    // <-- AY

    // Track sheet - end

    sealed interface Dialog {
        data class ChangeCategory(
            val anime: Anime,
            val initialSelection: List<CheckboxState<Category>>,
            // AM (HEART_OPENS_CATEGORIES) -->
            /**
             * Whether confirming with nothing checked takes the entry out of
             * the library. True when the heart opened this - there the checked
             * set IS library membership - and false for "Set categories" on an
             * entry already in it, which only ever moves it between them.
             */
            val removeOnEmpty: Boolean = false,
            // <-- AM (HEART_OPENS_CATEGORIES)
        ) : Dialog
        data class DeleteEpisodes(val episodes: List<Episode>) : Dialog
        // AM (QUEUE_WATCH_FILTER)
        // AM (QUEUE_RESOLVE_ONCE)
        data class AddToQueue(val source: QueueSource) : Dialog
        data class DuplicateAnime(
            val anime: Anime,
            val duplicates: List<AnimeWithEpisodeCount>,
            // AM (HEART_OPENS_CATEGORIES) -->
            /**
             * Whether the heart's long press raised this. Confirming then
             * goes back to the categories dialog it was on its way to,
             * rather than adding the entry outright as a tap would.
             */
            val fromCategoriesPrompt: Boolean = false,
            // <-- AM (HEART_OPENS_CATEGORIES)
        ) : Dialog
        data class Migrate(val target: Anime, val current: Anime) : Dialog
        data class SetFetchInterval(val anime: Anime) : Dialog

        // AY -->
        data class ShowQualities(
            val episode: Episode,
            val anime: Anime,
            val source: AnimeSource,
            // AM (REDOWNLOAD)
            val replaceExisting: Boolean = false,
        ) : Dialog

        // AM (TRASH)
        data class ConfirmPurge(val item: EpisodeList.Item) : Dialog
        // <-- AY

        // AM (CUSTOM_INFORMATION) -->
        data class EditAnimeInfo(val anime: Anime) : Dialog

        // <-- AM (CUSTOM_INFORMATION)
        data object ChangeAnimeSkipIntro : Dialog

        // AY -->
        data object EpisodeSettingsSheet : Dialog
        data object SeasonSettingsSheet : Dialog

        // <-- AY
        data object TrackSheet : Dialog
        data object FullImages : Dialog

        // AM (CLEAR_ANIME) -->
        data object ClearAnime : Dialog
        // <-- AM (CLEAR_ANIME)

        // AM (TAG_LIMIT) -->
        /**
         * The tag popout. [sourceCounts] is loaded when it opens and is empty for
         * anything but a multi-source merge; the split itself is read live from
         * state so a move redraws without reopening.
         */
        data class Tags(
            val sourceCounts: Map<String, Int>,
            // AM (EPISODE_TAGS) -->
            /**
             * The lowercased tags this popout may delete, fixed when it opens so
             * it can never answer for a scope it is not about.
             */
            val deletableTags: Set<String> = emptySet(),
            // AM (TAG_BLACKLIST)
            /** Tags thrown away on this entry, shown in their own section. */
            val blacklistedTags: List<String> = emptyList(),
            /** The episode whose tags these are, or null for the entry's own. */
            val episodeId: Long? = null,
            /** Shown as a chip that is not a tag - see the fillermark note in the dialog. */
            val isFillermarked: Boolean = false,
            // <-- AM (EPISODE_TAGS)
            // AM (ADULT_NOTIFICATIONS) -->
            /**
             * Whether the entry counts as 18+ (see IsAdultContent), shown as the
             * header's 18+ toggle. Null on an episode, which takes its entry's.
             */
            val adult: Boolean? = null,
            // <-- AM (ADULT_NOTIFICATIONS)
        ) : Dialog
        // <-- AM (TAG_LIMIT)

        // AM (MERGE_SETTINGS) -->
        /** Merge settings' loaded data; edits are staged in MergeSettingsState until Save. */
        data class MergeSettings(
            val sources: List<MergeSource>,
            val dedupeMode: DedupeMode,
            val infoAnimeId: Long?,
            val seasons: List<EntrySeason>,
            // AM (MERGE_EPISODE_EXCLUSION) -->
            /**
             * Episodes removed from this merge one at a time, listed so the
             * removal stays visible and reversible. Empty for a merge nobody has
             * removed episodes from, where the section is not shown at all.
             */
            val removedEpisodes: List<RemovedMergeEpisode> = emptyList(),
            // <-- AM (MERGE_EPISODE_EXCLUSION)
        ) : Dialog
        // <-- AM (MERGE_SETTINGS)

        // AM (EPISODE_NAMES) -->
        data class RenameEpisode(
            val episodeId: Long,
            val currentName: String,
            // AM (TAG_LIMIT) -->
            /**
             * The entry that owns the episode - the child on a merged entry, so Edit
             * tags and Open entry act on the source the episode actually came from
             * rather than on the merge.
             */
            val ownerAnimeId: Long,
            // <-- AM (TAG_LIMIT)
            // AM (MERGE_EPISODE_EXCLUSION) -->
            /**
             * Whether Remove from merge is offered. False on an ordinary entry,
             * where there is no merge to remove the episode from.
             */
            val isMerged: Boolean = false,
            // <-- AM (MERGE_EPISODE_EXCLUSION)
            // AM (ICON_ACTION_LABELS) -->
            /** Drives which way the fillermark button reads; kept live while the dialog is open. */
            val isFillermarked: Boolean = false,
            /** The season the episode is in now, marked as current in the season picker. */
            val seasonNumber: Long? = null,
            // <-- AM (ICON_ACTION_LABELS)
        ) : Dialog
        // <-- AM (EPISODE_NAMES)

        // AM (CUSTOM_EPISODE_ORDER) -->
        /** [seasons] every season in display order; new ones are added in the season manager. */
        data class ChangeEpisodeSeason(
            val seasons: List<EntrySeason>,
            // AM (ICON_ACTION_LABELS) -->
            /**
             * The one episode being moved, when the picker was opened from the
             * quick-edit dialog. Null means the reorder selection, as before.
             */
            val episodeId: Long? = null,
            /** Marked as current. Null for a selection, which may span seasons. */
            val selectedSeason: Long? = null,
            // <-- AM (ICON_ACTION_LABELS)
        ) : Dialog

        // AM (ICON_ACTION_LABELS) -->
        /**
         * Asks before taking an episode out of a merged entry's order.
         *
         * The action became an icon, which is easier to hit by accident than the
         * text button it replaced, and it is the only thing in that strip that
         * changes the entry rather than flipping a flag. Declining comes back to
         * the strip it was asked from.
         */
        data class ConfirmRemoveEpisodeFromMerge(val episodeId: Long) : Dialog
        // <-- AM (ICON_ACTION_LABELS)
        // <-- AM (CUSTOM_EPISODE_ORDER)
    }

    // AM (CUSTOM_EPISODE_ORDER) -->
    /**
     * An open reorder mode. Edits are written through as they're made, so
     * nothing here needs saving and nothing is kept to restore: undoing a
     * custom order is "delete custom ordering" in the episode settings
     * overflow, not an action inside the selection bar.
     */
    data class ReorderSession(
        // AM (NAMED_SEASONS) -->
        /**
         * Seasons this session moved episodes out of OR into. Checked for
         * emptiness when the mode is left, so a season the quick-add created
         * does not linger unnamed and empty once its episodes move on again -
         * including when discarding the changes empties it.
         */
        val touchedSeasons: Set<Long> = emptySet(),
        // <-- AM (NAMED_SEASONS)
    )
    // <-- AM (CUSTOM_EPISODE_ORDER)

    // AM (MERGE_SETTINGS) -->
    /** One source of a merged entry, in priority order. */
    data class MergeSource(val anime: Anime, val sourceName: String, val seasonNumber: Long)
    // <-- AM (MERGE_SETTINGS)

    fun dismissDialog() {
        // AM (TAG_LIMIT) -->
        updateSuccessState { it.copy(tagsTarget = null, episodeDisplayedTags = null) }
        // <-- AM (TAG_LIMIT)
        // AM (ICON_ACTION_LABELS): pops the top only - a dialog opened over
        // another leaves that one on screen, where it already was.
        updateSuccessState { it.copy(dialogStack = it.dialogStack.dropLast(1)) }
    }

    // AM (ICON_ACTION_LABELS) -->
    /** Closes every open dialog - what an action finishing does, unlike backing out of one. */
    private fun dismissAllDialogs() {
        updateSuccessState { it.copy(tagsTarget = null, episodeDisplayedTags = null, dialogStack = emptyList()) }
    }
    // <-- AM (ICON_ACTION_LABELS)

    // AM (CUSTOM_EPISODE_ORDER) -->
    /**
     * Where the list opens when an entry spans several seasons: the season
     * holding the next unseen episode, so it lands on where you are in the
     * watch rather than always on season 1. Null when there's nothing to
     * switch between.
     */
    private fun initialSeasonFor(order: ResolvedEpisodeOrder): Long? {
        if (order.seasonNumbers.size <= 1) return null
        val nextUnseen = order.episodes.firstOrNull { !it.seen }
        return nextUnseen?.let { order.seasonByEpisodeId[it.id] } ?: order.seasonNumbers.first()
    }

    fun selectSeason(seasonNumber: Long) {
        // Selection deliberately survives the switch - it is owned by the full
        // list and shown whole by the action bar (see State.selectedEpisodes).
        // What must NOT survive are the long-press range anchors - see
        // resetRangeAnchors.
        resetRangeAnchors()
        updateSuccessState { it.copy(selectedSeasonNumber = seasonNumber) }
    }

    /**
     * Long-press range anchors are indices into the VISIBLE list. Anything
     * that replaces or rearranges that list - switching seasons, entering or
     * leaving reorder mode, moving episodes - leaves them pointing at
     * different episodes, so a later range-select would span the wrong ones.
     */
    private fun resetRangeAnchors() {
        selectedPositions[0] = -1
        selectedPositions[1] = -1
    }
    // <-- AM (CUSTOM_EPISODE_ORDER)

    // AM (CUSTOM_EPISODE_ORDER) -->
    /**
     * Enters reorder mode, keeping the current selection. The session carries
     * nothing but the seasons it touches: every edit is written through
     * immediately, so leaving - by X, back, or the screen simply going away -
     * never has anything left to save.
     */
    fun enterReorderMode() {
        if (successState?.isReordering == true) return
        // AM (CUSTOM_EPISODE_ORDER): nothing is written to anime.sorting here.
        // processedEpisodes already shows canonicalEpisodeIds while the mode is
        // open, so the list reads in the by-source order being edited for as
        // long as that lasts and goes back to the user's own sort on the way
        // out - a view, not a setting.
        resetRangeAnchors()
        updateSuccessState { it.copy(reorderSession = ReorderSession()) }
    }

    /**
     * Turns reorder mode off but stays in selection mode, keeping the
     * selection - the toggle's "off". Leaving entirely is exitReorderMode (X
     * or back). With nothing selected, selection mode simply ends too.
     */
    fun leaveReorderMode() {
        resetRangeAnchors()
        // AM (NAMED_SEASONS)
        val touched = successState?.reorderSession?.touchedSeasons.orEmpty()
        updateSuccessState { it.copy(reorderSession = null) }
        pruneTouchedSeasons(touched)
    }

    fun exitReorderMode() {
        // Clear the selection first: with the session still set, the action
        // bar stays up at zero selected, so this ends the mode in one step.
        toggleAllSelection(false)
        resetRangeAnchors()
        // AM (NAMED_SEASONS)
        val touched = successState?.reorderSession?.touchedSeasons.orEmpty()
        updateSuccessState { it.copy(reorderSession = null) }
        pruneTouchedSeasons(touched)
    }

    /** Moves [episodeIds] as a group - see MoveEpisodesInOrder. No-op outside reorder mode. */
    fun moveEpisodes(episodeIds: List<Long>, targetSeason: Long, placement: MoveEpisodesInOrder.Placement) {
        val anime = successState?.anime ?: return
        if (successState?.isReordering != true || episodeIds.isEmpty()) return
        // AM (NAMED_SEASONS): both sides of the move, remembered so an unnamed
        // season left empty can be pruned when the mode is left. The target is
        // included because discarding the changes is what empties it.
        val moved = episodeIds.toHashSet()
        val touched = successState?.episodeSeasonById.orEmpty()
            .filterKeys { it in moved }
            .values
            .toSet() + targetSeason
        viewModelScope.launchIO {
            moveEpisodesInOrder.await(anime, episodeIds, targetSeason, placement)
            markReorderChanged(touched)
            // AM (NAMED_SEASONS): a season this move emptied goes now rather
            // than when the mode is left - it would otherwise keep showing in
            // the season pickers with nothing in it. The target is excluded:
            // it just received these episodes, and it is only discarding the
            // changes that can empty it, which prunes on its own.
            manageEntrySeasons.pruneEmpty(anime, touched - targetSeason)
        }
    }

    fun showChangeEpisodeSeasonDialog() {
        val state = successState ?: return
        // AM (CUSTOM_EPISODE_ORDER): a selection is all this needs. Moving
        // episodes between seasons is a bulk action like marking them seen, not
        // something reorder mode owns, so it no longer waits on that mode.
        if (state.selectedEpisodes.isEmpty()) return
        updateSuccessState { it.copy(dialogStack = listOf(Dialog.ChangeEpisodeSeason(seasons = state.entrySeasons))) }
    }

    // AM (ICON_ACTION_LABELS) -->
    /**
     * The same picker for one episode, from the quick-edit dialog - so moving a
     * single episode between seasons no longer means entering reorder mode and
     * selecting it first.
     */
    fun showChangeEpisodeSeasonDialog(episodeId: Long) {
        val state = successState ?: return
        updateSuccessState {
            it.copy(
                dialogStack = it.dialogStack + Dialog.ChangeEpisodeSeason(
                    seasons = state.entrySeasons,
                    episodeId = episodeId,
                    selectedSeason = state.episodeSeasonById[episodeId],
                ),
            )
        }
    }

    /**
     * Moves one episode to the end of [targetSeason].
     *
     * Inside reorder mode this goes through [moveEpisodes], so the move joins
     * that session and "discard changes" still undoes it. Outside it - which is
     * where the quick-edit dialog lives - there is no session to join, so the
     * move is written straight through and is undone by moving the episode back.
     */
    fun moveEpisodeToSeason(episodeId: Long, targetSeason: Long) {
        val state = successState ?: return
        // The picker's own dismiss ran first and popped just the picker;
        // picking a season finishes the task, so the strip under it goes too.
        dismissAllDialogs()
        if (state.isReordering) {
            moveEpisodes(listOf(episodeId), targetSeason, MoveEpisodesInOrder.Placement.AtEnd)
            return
        }
        viewModelScope.launchIO { awaitMoveEpisode(state, episodeId, targetSeason) }
    }

    private suspend fun awaitMoveEpisode(state: State.Success, episodeId: Long, targetSeason: Long) {
        val anime = state.anime
        val from = state.episodeSeasonById[episodeId]
        moveEpisodesInOrder.await(anime, listOf(episodeId), targetSeason, MoveEpisodesInOrder.Placement.AtEnd)
        // The season it left may now be empty, and an unnamed empty season
        // would otherwise keep showing in every picker with nothing in it.
        if (from != null && from != targetSeason) {
            manageEntrySeasons.pruneEmpty(anime, setOf(from))
        }
    }

    /**
     * Creates the season the picker offered and moves one episode into it - the
     * single-episode twin of [moveSelectionToNextSeason], sharing its guard
     * against a second tap landing before the first write.
     */
    fun moveEpisodeToNextSeason(episodeId: Long) {
        val state = successState ?: return
        if (!isCreatingSeason.compareAndSet(false, true)) return
        dismissAllDialogs()
        viewModelScope.launchIO {
            try {
                val number = manageEntrySeasons.create(state.anime, name = null)
                awaitMoveEpisode(state, episodeId, number)
            } finally {
                isCreatingSeason.set(false)
            }
        }
    }
    // <-- AM (ICON_ACTION_LABELS)

    /**
     * Moves the whole selection - across every season it spans - to the end
     * of [targetSeason], keeping its relative order.
     *
     * The selection ends with the move: the ids are captured first, so clearing
     * it costs the move nothing, and leaving a selection of episodes that are
     * no longer where the user selected them only means the next bulk action
     * lands somewhere unexpected.
     */
    fun moveSelectionToSeason(targetSeason: Long) {
        val state = successState ?: return
        val ids = state.selectedEpisodes.map { it.id }
        if (ids.isEmpty()) return
        toggleAllSelection(false)
        // AM (CUSTOM_EPISODE_ORDER): inside reorder mode the move joins that
        // session, which is what prunes a season it empties. Outside it there is
        // no session to join, so it is written straight through - the same split
        // moveEpisodeToSeason makes for the quick-edit dialog.
        if (state.isReordering) {
            moveEpisodes(ids, targetSeason, MoveEpisodesInOrder.Placement.AtEnd)
            return
        }
        viewModelScope.launchIO {
            val from = ids.mapNotNullTo(HashSet()) { state.episodeSeasonById[it] } - targetSeason
            moveEpisodesInOrder.await(state.anime, ids, targetSeason, MoveEpisodesInOrder.Placement.AtEnd)
            manageEntrySeasons.pruneEmpty(state.anime, from)
        }
    }

    // AM (NAMED_SEASONS) -->
    /** Guards the quick-add against a double tap - see [moveSelectionToNextSeason]. */
    private val isCreatingSeason = AtomicBoolean(false)

    /**
     * Creates the season the dialog offered and moves the selection into it.
     *
     * Immediate, unlike the merge picker's staged quick-add: this dialog has no
     * Save - every reorder edit is written through and "discard changes" is the
     * undo. That undo returns the episodes and leaves the season behind, exactly
     * as if it had been made in the season manager.
     */
    fun moveSelectionToNextSeason() {
        val state = successState ?: return
        if (state.selectedEpisodes.isEmpty()) return
        // create is read-modify-write on IO, so a second tap landing before the
        // first write does would make two seasons out of one gesture.
        if (!isCreatingSeason.compareAndSet(false, true)) return
        val ids = state.selectedEpisodes.map { it.id }
        // Same as [moveSelectionToSeason]: the move has its ids, and the
        // selection has nothing left to act on.
        toggleAllSelection(false)
        viewModelScope.launchIO {
            try {
                val number = manageEntrySeasons.create(state.anime, name = null)
                // AM (CUSTOM_EPISODE_ORDER): same split as moveSelectionToSeason -
                // the new season is empty, so nothing needs pruning either way.
                if (state.isReordering) {
                    moveEpisodes(ids, number, MoveEpisodesInOrder.Placement.AtEnd)
                } else {
                    moveEpisodesInOrder.await(state.anime, ids, number, MoveEpisodesInOrder.Placement.AtEnd)
                }
            } finally {
                isCreatingSeason.set(false)
            }
        }
    }
    // <-- AM (NAMED_SEASONS)

    private fun markReorderChanged(touched: Set<Long> = emptySet()) {
        resetRangeAnchors()
        updateSuccessState { state ->
            state.reorderSession?.let {
                state.copy(
                    // AM (NAMED_SEASONS)
                    reorderSession = it.copy(touchedSeasons = it.touchedSeasons + touched),
                )
            } ?: state
        }
    }

    // AM (NAMED_SEASONS) -->
    /**
     * Deletes any of [touched] that is now empty and unnamed - see
     * ManageEntrySeasons.pruneEmpty for why only these and not every empty
     * season.
     */
    private fun pruneTouchedSeasons(touched: Set<Long>) {
        val anime = successState?.anime ?: return
        if (touched.isEmpty()) return
        viewModelScope.launchIO { manageEntrySeasons.pruneEmpty(anime, touched) }
    }
    // <-- AM (NAMED_SEASONS)
    // <-- AM (CUSTOM_EPISODE_ORDER)

    // AM (EPISODE_NAMES) -->
    /** Only meaningful for a single episode, so the action is offered only then. */
    fun showRenameEpisodeDialog() {
        val state = successState ?: return
        val selected = state.selectedEpisodes.singleOrNull() ?: return
        val owner = state.episodes.firstOrNull { it.episode.id == selected.id }?.owner
        showRenameEpisodeDialog(selected.id, selected.displayName, owner?.id ?: state.anime.id)
    }

    /**
     * Names one episode directly rather than through the selection. The
     * double-tap gesture targets the row it landed on, which is not
     * necessarily the selection - and may be no selection at all.
     */
    fun showRenameEpisodeDialog(episodeId: Long, currentName: String, ownerAnimeId: Long) {
        updateSuccessState {
            it.copy(
                dialogStack = listOf(
                    Dialog.RenameEpisode(
                        episodeId = episodeId,
                        currentName = currentName,
                        ownerAnimeId = ownerAnimeId,
                        // AM (MERGE_EPISODE_EXCLUSION) -->
                        isMerged = it.anime.source == MergedSource.ID,
                        // <-- AM (MERGE_EPISODE_EXCLUSION)
                        // AM (ICON_ACTION_LABELS) -->
                        isFillermarked = it.episodes
                            .firstOrNull { item -> item.episode.id == episodeId }
                            ?.episode
                            ?.fillermark == true,
                        seasonNumber = it.episodeSeasonById[episodeId],
                        // <-- AM (ICON_ACTION_LABELS)
                    ),
                ),
            )
        }
    }

    // AM (ICON_ACTION_LABELS) -->
    /**
     * Flips one episode's fillermark from the quick-edit dialog, which stays
     * open - the button reading the other way is the confirmation that it
     * landed, so the dialog's own copy of the flag moves with it rather than
     * waiting for the episode list to come back round.
     */
    fun toggleEpisodeFillermark(episodeId: Long) {
        val state = successState ?: return
        val episode = state.episodes.firstOrNull { it.episode.id == episodeId }?.episode ?: return
        fillermarkEpisodes(listOf(episode), !episode.fillermark)
        updateSuccessState {
            val dialog = it.dialog
            if (dialog is Dialog.RenameEpisode && dialog.episodeId == episodeId) {
                it.withTopDialog(dialog.copy(isFillermarked = !episode.fillermark))
            } else {
                it
            }
        }
    }
    // <-- AM (ICON_ACTION_LABELS)

    /**
     * Sets an episode's display name, or clears it when blank. Global to the
     * episode, so it reads the same in every entry it appears in and in the
     * player; episodes.name is untouched, so downloads keep resolving.
     */
    fun renameEpisode(episodeId: Long, name: String?) {
        viewModelScope.launchIO {
            episodeNameRepository.set(episodeId, name)
            toggleAllSelection(false)
        }
    }
    // <-- AM (EPISODE_NAMES)

    // AM (MERGE_EPISODE_EXCLUSION) -->
    /**
     * Takes one episode out of this merged entry's order. The episode list is
     * driven by GetEpisodeOrder.subscribe, which watches the removals, so the
     * row disappears without this having to touch the list.
     */
    // AM (ICON_ACTION_LABELS) -->
    /** Asks first; [removeEpisodeFromMerge] is what the confirmation calls. */
    fun showRemoveEpisodeFromMergeDialog(episodeId: Long) {
        val state = successState ?: return
        if (state.anime.source != MergedSource.ID) return
        updateSuccessState {
            it.copy(
                dialogStack = it.dialogStack + Dialog.ConfirmRemoveEpisodeFromMerge(episodeId),
            )
        }
    }
    // <-- AM (ICON_ACTION_LABELS)

    fun removeEpisodeFromMerge(episodeId: Long) {
        val anime = successState?.anime ?: return
        if (anime.source != MergedSource.ID) return
        // AM (ICON_ACTION_LABELS): confirmed, so the strip this was asked from
        // closes with it rather than being left behind.
        dismissAllDialogs()
        viewModelScope.launchIO {
            val result = removeEpisodeFromMerge.await(anime.id, episodeId)
            val message = when (result) {
                is RemoveEpisodeFromMerge.Result.EpisodeRemoved ->
                    context.stringResource(AMMR.strings.am_episode_removed_from_merge)
                is RemoveEpisodeFromMerge.Result.SourceRemoved ->
                    context.stringResource(AMMR.strings.am_source_removed_from_merge, result.childTitle)
                RemoveEpisodeFromMerge.Result.NotApplicable -> null
            }
            message?.let { snackbarHostState.showSnackbar(it) }
            toggleAllSelection(false)
        }
    }

    /** Puts a removed episode back into the merge's order, from merge settings. */
    fun restoreEpisodeToMerge(episodeId: Long) {
        val anime = successState?.anime ?: return
        viewModelScope.launchIO {
            mergeEpisodeExclusionRepository.remove(anime.id, episodeId)
            val removedEpisodes = getRemovedMergeEpisodes.await(anime.id)
            updateSuccessState { state ->
                val dialog = state.dialog as? Dialog.MergeSettings ?: return@updateSuccessState state
                state.withTopDialog(dialog.copy(removedEpisodes = removedEpisodes))
            }
        }
    }
    // <-- AM (MERGE_EPISODE_EXCLUSION)

    // AM (MERGE_SETTINGS) -->
    // AM (TAG_LIMIT) -->
    /**
     * Opens the popout for this entry, or for [ownerAnimeId] when that is a different
     * one - the child that owns an episode, reached from the rename dialog.
     */
    fun showTagsDialog(ownerAnimeId: Long? = null) {
        val state = successState ?: return
        viewModelScope.launchIO {
            // Read fresh rather than reused from the episode list. An Anime caches its
            // custom info when it is constructed, and the list's owner instances were
            // built when the list was - so a tag added or deleted since would show the
            // state from before the edit. That was the reason a deleted tag came back
            // on reopening while the delete action, which reads the store directly,
            // correctly said there was nothing left to delete.
            val target = ownerAnimeId
                ?.takeIf { it != state.anime.id }
                ?.let { getAnime.await(it) }
            val id = target?.id ?: state.anime.id
            // AM (EPISODE_TAGS): source counts are empty for an ordinary entry
            // and for a single-source merge, which is exactly where the episode
            // count is the number worth showing - so one falls back to the other
            // rather than the chip trying to carry both.
            val counts = getTagSourceCounts.await(id).ifEmpty { state.episodeTags.counts }
            val added = getCustomAnimeInfo.get(id)?.addedGenre.orEmpty()
            // AM (ADULT_NOTIFICATIONS)
            val adult = isAdultContent.await(id)
            updateSuccessState {
                it.copy(
                    tagsTarget = target,
                    addedTags = added.mapTo(mutableSetOf(), String::lowercase),
                    dialogStack = it.dialogStack + Dialog.Tags(
                        sourceCounts = counts,
                        // AM (EPISODE_TAGS)
                        // AM (TAG_BLACKLIST): any of the entry's tags can go in
                        // the bin - the user's own are removed, a source's are
                        // blacklisted - so this is no longer a subset.
                        deletableTags = (it.displayedTags.visible + it.displayedTags.hidden)
                            .mapTo(HashSet(), String::lowercase),
                        blacklistedTags = getCustomAnimeInfo.get(id)?.blacklistedGenre.orEmpty(),
                        // AM (ADULT_NOTIFICATIONS)
                        adult = adult,
                    ),
                )
            }
        }
    }

    // AM (EPISODE_TAGS) -->
    /**
     * Opens the popout for one EPISODE rather than for an entry.
     *
     * It lists everything the owning entry has, not only what the episode shows:
     * Visible is what this episode actually carries, Hidden is the rest of the
     * owner's tags - the ones hidden by default because every episode would
     * carry them, and the ones the user took off this episode. A tag cannot be
     * put back if it is not on screen to put back.
     *
     * Pinned marks the tags this episode has a row of its own for, which is what
     * separates a tag the user placed or removed here from one it merely
     * inherits.
     */
    fun showEpisodeTagsDialog(episodeId: Long, ownerAnimeId: Long) {
        val state = successState ?: return
        viewModelScope.launchIO {
            val owner = getAnime.await(ownerAnimeId) ?: return@launchIO
            val episode = state.episodes.firstOrNull { it.episode.id == episodeId }?.episode
            val visible = state.episodeTags.byEpisodeId[episodeId].orEmpty()
            val shown = visible.mapTo(HashSet(), String::lowercase)
            val hidden = owner.genre.orEmpty().filterNot { it.lowercase() in shown }
            val rows = episodeTagRepository.getByEpisodeId(episodeId)
            updateSuccessState {
                it.copy(
                    episodeDisplayedTags = DisplayedTags(
                        visible = visible,
                        hidden = hidden,
                        pinned = rows.mapTo(HashSet()) { row -> row.tag.lowercase() },
                    ),
                    addedTags = rows.filter { row -> row.visible }
                        .mapTo(mutableSetOf()) { row -> row.tag.lowercase() },
                    dialogStack = it.dialogStack + Dialog.Tags(
                        sourceCounts = it.episodeTags.counts,
                        deletableTags = deletableEpisodeTags(rows, owner),
                        episodeId = episodeId,
                        isFillermarked = episode?.fillermark == true,
                    ),
                )
            }
        }
    }

    /**
     * The tags on an episode that deleting would actually remove: the ones the
     * user typed in, which exist nowhere else.
     *
     * A tag the owner lists is never deletable from an episode, even once that
     * episode has a row of its own for it - the row says this episode carries
     * it, not that the user invented it, and a bin next to a source's tag
     * promises something it cannot do. Taking it off the episode is Hide.
     */
    private fun deletableEpisodeTags(rows: List<EpisodeTag>, owner: Anime): Set<String> {
        val inherited = owner.genre.orEmpty().mapTo(HashSet()) { it.lowercase() }
        return rows.asSequence()
            .filter { it.visible && it.tag.lowercase() !in inherited }
            .mapTo(HashSet()) { it.tag.lowercase() }
    }

    /** The episode the popout is about, if it is about one. */
    private val State.Success.tagsEpisodeId: Long?
        get() = (dialog as? Dialog.Tags)?.episodeId

    /** Re-reads the popout's split after an edit to one episode's rows. */
    private suspend fun refreshEpisodeTags(episodeId: Long) {
        val state = successState ?: return
        val owner = state.episodes.firstOrNull { it.episode.id == episodeId }?.owner ?: state.anime
        val resolution = getEpisodeTags.await(state.anime)
        val visible = resolution.byEpisodeId[episodeId].orEmpty()
        val shown = visible.mapTo(HashSet(), String::lowercase)
        val hidden = owner.genre.orEmpty().filterNot { it.lowercase() in shown }
        val rows = episodeTagRepository.getByEpisodeId(episodeId)
        updateSuccessState {
            it.copy(
                episodeTags = resolution,
                episodeDisplayedTags = DisplayedTags(
                    visible = visible,
                    hidden = hidden,
                    pinned = rows.mapTo(HashSet()) { row -> row.tag.lowercase() },
                ),
                addedTags = rows.filter { row -> row.visible }
                    .mapTo(mutableSetOf()) { row -> row.tag.lowercase() },
            ).let { updated ->
                // AM (EPISODE_TAGS): the open popout's own copy moves with the rows.
                val dialog = updated.dialog as? Dialog.Tags
                if (dialog?.episodeId == episodeId) {
                    updated.withTopDialog(dialog.copy(deletableTags = deletableEpisodeTags(rows, owner)))
                } else {
                    updated
                }
            }
        }
    }

    /** Puts a tag on the open popout's episode, or takes it off this one episode. */
    private fun setEpisodeTagsVisible(episodeId: Long, tags: Collection<String>, visible: Boolean) {
        val state = successState ?: return
        // Written against what the episode would carry on its own, so putting a
        // tag back where it started clears the row instead of storing agreement.
        val default = state.episodeTags.defaultByEpisodeId[episodeId].orEmpty()
        viewModelScope.launchIO {
            setEpisodeTags.set(episodeId, tags, carried = visible, default = default)
            refreshEpisodeTags(episodeId)
        }
    }

    /** Clears this episode's own rows for [tags], handing them back to what it inherits. */
    private fun resetEpisodeTags(episodeId: Long, tags: Collection<String>) {
        viewModelScope.launchIO {
            setEpisodeTags.reset(episodeId, tags)
            refreshEpisodeTags(episodeId)
        }
    }

    /** Flips the fillermark from the popout's own chip, which is not a tag. */
    fun toggleTagsFillermark() {
        val episodeId = successState?.tagsEpisodeId ?: return
        toggleEpisodeFillermark(episodeId)
        updateSuccessState {
            val dialog = it.dialog as? Dialog.Tags ?: return@updateSuccessState it
            it.withTopDialog(dialog.copy(isFillermarked = !dialog.isFillermarked))
        }
    }
    // <-- AM (EPISODE_TAGS)

    /**
     * Re-ranks any merge this entry is a source of, so a tag added to or deleted from a
     * child reaches the merges that list it.
     *
     * A merged entry's tags are written from its children by SyncMergedEntryInfo, which
     * otherwise only runs on merge events - so without this a tag added to a source sat
     * on that source alone until the merge happened to be refreshed. The child's own
     * added tags are part of its genre, so the re-rank picks them up like any source
     * tag, counting towards the popularity order.
     */
    private suspend fun syncMergesOf(animeId: Long) {
        mergeChildRepository.getMergeParentsByAnimeId(animeId)
            .forEach { syncMergedEntryInfo.await(it.id) }
    }

    /**
     * Rebuilds whichever entry the popout is editing so its tags are read again.
     *
     * An Anime caches its custom info when it is constructed, so the instance in state
     * still has the tag list from before the write - copy() runs the constructor again
     * and picks the new one up. It has to be the TARGET that is rebuilt: refreshing
     * only this screen's entry left a popout pointed at a child showing stale tags.
     */
    private fun refreshTagsAnime(update: (Set<String>) -> Set<String>) {
        updateSuccessState { state ->
            val target = state.tagsTarget
            val added = update(state.addedTags)
            if (target != null) {
                state.copy(
                    tagsTarget = target.copy(lastUpdate = target.lastUpdate + 1),
                    addedTags = added,
                )
            } else {
                state.copy(
                    anime = state.anime.copy(lastUpdate = state.anime.lastUpdate + 1),
                    addedTags = added,
                )
            }
        }
    }

    // AM (TAG_BLACKLIST) -->
    /** Takes tags back out of the blacklist, so the entry picks them up again. */
    fun restoreTags(tags: Collection<String>) {
        val state = successState ?: return
        val target = state.tagsAnime
        val custom = getCustomAnimeInfo.get(target.id) ?: return
        val blacklisted = custom.blacklistedGenre.orEmpty()
        if (blacklisted.isEmpty()) return
        viewModelScope.launchIO {
            setCustomAnimeInfo.set(
                custom.copy(
                    blacklistedGenre = blacklisted
                        .filterNot { kept -> tags.any { it.equals(kept, ignoreCase = true) } }
                        .ifEmpty { null },
                ),
            )
            syncMergesOf(target.id)
            refreshTagsAnime { it }
            refreshBlacklist(target.id)
        }
    }
    // <-- AM (TAG_BLACKLIST)

    /** The entry the popout is editing: the target if it has one, else this screen's. */
    private val State.Success.tagsAnime: Anime get() = tagsTarget ?: anime

    /** Moves a selection of tags together. The popout stays open. */
    fun setTagsVisible(tags: Collection<String>, visible: Boolean) {
        val state = successState ?: return
        // AM (EPISODE_TAGS): on an episode this is not a display split at all -
        // moving a tag to Visible puts it on the episode, moving it to Hidden
        // takes it off this one episode and leaves the owner's others alone.
        state.tagsEpisodeId?.let { return setEpisodeTagsVisible(it, tags, visible) }
        val anime = state.tagsAnime
        viewModelScope.launchIO {
            setTagVisibility.awaitAll(anime, tags, visible)
        }
    }

    /**
     * Adds a tag of the user's own to this entry and pins it visible.
     *
     * It goes in `CustomAnimeInfo.addedGenre`, which is unioned onto the entry's
     * own tags rather than replacing them, so a merged entry keeps picking up and
     * re-ranking its sources' tags. It is pinned because the user just asked for
     * it: on an entry already at the cap an unpinned one would be added and
     * immediately hidden.
     *
     * A tag the entry already has - from a source, or added before - is not added
     * twice; it is only pinned visible, which is the visible half of what the user
     * asked for anyway.
     */
    fun addTag(tag: String) {
        val trimmed = tag.trim()
        if (trimmed.isEmpty()) return
        val state = successState ?: return
        // AM (EPISODE_TAGS): a tag typed into the episode's popout goes on that
        // episode, not on the entry - and so stops the owner's other episodes
        // inheriting it, which is the whole point of placing it here.
        state.tagsEpisodeId?.let { return setEpisodeTagsVisible(it, listOf(trimmed), visible = true) }
        val target = state.tagsAnime
        viewModelScope.launchIO {
            val existing = target.genre.orEmpty()
            if (existing.none { it.equals(trimmed, ignoreCase = true) }) {
                val custom = getCustomAnimeInfo.get(target.id)
                setCustomAnimeInfo.set(
                    CustomAnimeInfo(
                        id = target.id,
                        title = custom?.title,
                        author = custom?.author,
                        artist = custom?.artist,
                        description = custom?.description,
                        genre = custom?.genre,
                        addedGenre = custom?.addedGenre.orEmpty() + trimmed,
                        // AM (TAG_BLACKLIST): adding a tag by hand takes it back
                        // out of the bin, which is what typing it again means.
                        blacklistedGenre = custom?.blacklistedGenre
                            ?.filterNot { it.equals(trimmed, ignoreCase = true) }
                            ?.ifEmpty { null },
                        status = custom?.status,
                    ),
                )
            }
            setTagVisibility.pinNew(target.id, trimmed, visible = true)
            syncMergesOf(target.id)
            refreshTagsAnime { it + trimmed.lowercase() }
        }
    }

    /**
     * Deletes the user's own tags from a selection, ignoring the rest.
     *
     * Only added tags can go: a source's tag would return on the next refresh, and
     * suppressing it instead would mean either a third list of deleted tags or an
     * entry that stops taking new tags - hiding already says "not on this entry"
     * without either.
     */
    fun deleteAddedTags(tags: Collection<String>) {
        val state = successState ?: return
        // AM (EPISODE_TAGS): deleting on an episode clears that episode's own
        // rows, so it goes back to inheriting whatever the owner has.
        state.tagsEpisodeId?.let { return resetEpisodeTags(it, tags) }
        val target = state.tagsAnime
        val custom = getCustomAnimeInfo.get(target.id)
        val added = custom?.addedGenre.orEmpty()
        val doomed = tags.filter { it.isNotBlank() }
        if (doomed.isEmpty()) return
        // AM (TAG_BLACKLIST): the bin takes any tag now, and what it does
        // depends on where the tag came from. One the user typed is simply
        // removed. One the source supplies cannot be - the next refresh brings
        // it straight back - so it is blacklisted instead, which drops it
        // everywhere the entry's tags are read and keeps it out of a merge's
        // ranking. The Blacklist section is how it is seen and taken back.
        val isOwn = { tag: String -> added.any { it.equals(tag, ignoreCase = true) } }
        val (own, fromSource) = doomed.partition(isOwn)
        viewModelScope.launchIO {
            val base = custom ?: CustomAnimeInfo(id = target.id, title = null)
            setCustomAnimeInfo.set(
                base.copy(
                    addedGenre = added
                        .filterNot { kept -> own.any { it.equals(kept, ignoreCase = true) } }
                        .ifEmpty { null },
                    blacklistedGenre = (base.blacklistedGenre.orEmpty() + fromSource)
                        .distinctBy(String::lowercase)
                        .ifEmpty { null },
                ),
            )
            // The pins would otherwise outlive the tags they were placed on.
            setTagVisibility.unpinAll(target, doomed)
            // AM (EPISODE_TAGS): a chip that is only on the entry because its
            // episodes carry it comes off those episodes too - deleting it from
            // the entry is deleting it, not hiding it.
            doomed.forEach { setEpisodeTags.deleteFromEntry(target.id, it) }
            syncMergesOf(target.id)
            val gone = doomed.mapTo(mutableSetOf(), String::lowercase)
            refreshTagsAnime { it - gone }
            // AM (TAG_BLACKLIST): the open popout carries its own copy, so it
            // has to be told - the section would otherwise stay as it was until
            // the sheet was closed and opened again.
            refreshBlacklist(target.id)
        }
    }

    // AM (TAG_BLACKLIST) -->
    /** Re-reads the blacklist into the open popout, if one is open on this entry. */
    private fun refreshBlacklist(animeId: Long) {
        val blacklisted = getCustomAnimeInfo.get(animeId)?.blacklistedGenre.orEmpty()
        updateSuccessState {
            val dialog = it.dialog as? Dialog.Tags ?: return@updateSuccessState it
            val blacklistedKeys = blacklisted.mapTo(HashSet(), String::lowercase)
            it.withTopDialog(
                dialog.copy(
                    blacklistedTags = blacklisted,
                    // A blacklisted tag is no longer one of the entry's, so the
                    // bin stops offering it and Restore takes its place; one
                    // brought back rejoins the entry's tags and the bin again.
                    deletableTags = (it.displayedTags.visible + it.displayedTags.hidden)
                        .mapTo(HashSet(), String::lowercase)
                        .minus(blacklistedKeys),
                ),
            )
        }
    }
    // <-- AM (TAG_BLACKLIST)

    /**
     * Pins a selection where it already sits, so the global setting changing no
     * longer moves it. The current placement is read from state rather than passed
     * in: state is what the popout is showing, so the two cannot disagree.
     */
    // AM (TAG_LOCKS) -->
    /**
     * Flips the entry's tag lock.
     *
     * Writes nothing per tag and moves nothing: locked only means a tag with no
     * stored side takes Hidden rather than competing for the cap's slots, so
     * neither a refresh nor a new tag can push an existing one out of the row.
     */
    fun toggleTagLock() {
        val state = successState ?: return
        if (state.tagsEpisodeId != null) return
        val anime = state.tagsAnime
        // Locking records the row as it looks right now, so everything showing
        // keeps showing; unlocking drops the record and hands the entry back to
        // the cap. Neither touches the user's own per-tag choices.
        val snapshot = state.displayedTags.visible.takeUnless { state.tagsLocked }
        viewModelScope.launchIO {
            tagVisibilityRepository.setLocked(anime.id, snapshot)
        }
    }
    // <-- AM (TAG_LOCKS)

    // AM (ADULT_NOTIFICATIONS) -->
    /**
     * Flips the entry's 18+ status.
     *
     * Stores an override only while it disagrees with what the entry resolves to
     * on its own (tracker, then source): flipping back to that answer deletes the
     * row, so a toggle the user puts back leaves the entry automatic, and a
     * tracker or source change later still reaches it.
     */
    fun toggleTagsAdult() {
        val state = successState ?: return
        val dialog = state.dialog as? Dialog.Tags ?: return
        val current = dialog.adult ?: return
        val anime = state.tagsAnime
        val wanted = !current
        viewModelScope.launchIO {
            val automatic = isAdultContent.automatic(anime.id)
            adultContentRepository.setOverride(anime.id, wanted.takeIf { it != automatic })
            // Read back rather than assumed: inside an 18+ merge the entry stays
            // 18+ whatever it is set to, and the icon says so.
            val adult = isAdultContent.await(anime.id)
            updateSuccessState { s ->
                s.copy(
                    dialogStack = s.dialogStack.map { open ->
                        if (open is Dialog.Tags && open.episodeId == null) open.copy(adult = adult) else open
                    },
                )
            }
        }
    }
    // <-- AM (ADULT_NOTIFICATIONS)

    /** Returns a selection of tags to the global cap. */
    fun unpinTags(tags: Collection<String>) {
        val state = successState ?: return
        // AM (EPISODE_TAGS)
        state.tagsEpisodeId?.let { return resetEpisodeTags(it, tags) }
        val anime = state.tagsAnime
        viewModelScope.launchIO {
            setTagVisibility.unpinAll(anime, tags)
        }
    }

    // <-- AM (TAG_LIMIT)

    /**
     * The merge's sources as merge settings shows them, in stored order.
     *
     * AM (MERGE_SETTINGS_STAY_OPEN): shared with removeSourceFromMerge, which
     * rebuilds this list for the dialog it leaves open.
     */
    private suspend fun mergeSourcesOf(mergeParentId: Long): List<MergeSource> {
        val seasonById = mergeChildRepository.getChildOrderingByMergeParentId(mergeParentId)
            .associate { it.animeId to it.seasonNumber }
        return mergeChildRepository.getChildrenByMergeParentId(mergeParentId).map {
            MergeSource(
                anime = it,
                sourceName = sourceManager.getOrStub(it.source).name,
                seasonNumber = seasonById[it.id] ?: MERGE_DEFAULT_SEASON_NUMBER,
            )
        }
    }

    fun showMergeSettingsDialog() {
        val anime = successState?.anime ?: return
        if (anime.source != MergedSource.ID) return
        viewModelScope.launchIO {
            val sources = mergeSourcesOf(anime.id)
            val settings = mergeSettingsRepository.get(anime.id)
            // AM (MERGE_EPISODE_EXCLUSION) -->
            val removedEpisodes = getRemovedMergeEpisodes.await(anime.id)
            // <-- AM (MERGE_EPISODE_EXCLUSION)
            updateSuccessState { state ->
                state.copy(
                    dialogStack = listOf(
                        Dialog.MergeSettings(
                            sources = sources,
                            dedupeMode = settings.dedupeMode,
                            infoAnimeId = settings.infoAnimeId,
                            seasons = state.entrySeasons,
                            // AM (MERGE_EPISODE_EXCLUSION) -->
                            removedEpisodes = removedEpisodes,
                            // <-- AM (MERGE_EPISODE_EXCLUSION)
                        ),
                    ),
                )
            }
        }
    }

    /**
     * Applies merge settings' Save, writing only what changed. A season deleted
     * in the season manager while the dialog was open falls back to the default
     * instead of resurrecting it. Details are resynced when anything that feeds
     * them changed.
     *
     * AM (NAMED_SEASONS): seasons the picker's quick-add staged are created here
     * too - they carry provisional numbers until this point, so Save is the
     * first moment they exist.
     */
    fun applyMergeSettings(result: MergeSettingsResult) {
        val anime = successState?.anime ?: return
        val dialog = successState?.dialog as? Dialog.MergeSettings ?: return
        val savedOrder = dialog.sources.map { it.anime.id }
        val savedSeasons = dialog.sources.associate { it.anime.id to it.seasonNumber }
        updateSuccessState { it.copy(dialogStack = emptyList()) }
        viewModelScope.launchIO {
            if (result.order != savedOrder) {
                // AM (CUSTOM_EPISODE_ORDER): this is all the episode relayout
                // needs - a merge's default keys are banded by merge position,
                // so the new source order IS the new episode order.
                mergeChildRepository.setPriorities(anime.id, result.order)
            }
            val existingSeasons = successState?.entrySeasons.orEmpty().mapTo(HashSet()) { it.number }
            // AM (NAMED_SEASONS) -->
            // Create the staged seasons, in the order they were staged, and swap
            // their provisional numbers for the real ones. Only those a source
            // still points at are created - one the user picked away from again
            // was never wanted.
            val realByProvisional = result.seasonByChild.values
                .filter { it.isProvisionalSeason() }
                .distinct()
                .sortedDescending()
                .associateWith { manageEntrySeasons.create(anime, name = null) }
            // <-- AM (NAMED_SEASONS)
            // AM (NAMED_SEASONS): the seasons sources moved off, so an unnamed
            // one left holding nothing can be pruned below.
            val vacated = mutableSetOf<Long>()
            result.seasonByChild.forEach { (childId, staged) ->
                if (staged == savedSeasons[childId]) return@forEach
                // AM (NAMED_SEASONS) -->
                val season = realByProvisional[staged] ?: staged
                val target = when {
                    // Just created, so it exists however stale the cached list is.
                    staged.isProvisionalSeason() -> season
                    season in existingSeasons -> season
                    else -> MERGE_DEFAULT_SEASON_NUMBER
                }
                savedSeasons[childId]?.let(vacated::add)
                // <-- AM (NAMED_SEASONS)
                mergeChildRepository.setSeasonNumber(anime.id, childId, target)
            }
            // AM (NAMED_SEASONS)
            manageEntrySeasons.pruneEmpty(anime, vacated)
            if (result.dedupeMode != dialog.dedupeMode || result.infoAnimeId != dialog.infoAnimeId) {
                mergeSettingsRepository.set(
                    anime.id,
                    MergeSettings(dedupeMode = result.dedupeMode, infoAnimeId = result.infoAnimeId),
                )
            }
            // AM (MERGE_MARK_TRANSFER) -->
            // A new dedupe mode hides a different set of episodes, so marks on
            // the ones it now hides move onto the ones it shows. After the
            // settings write, which it reads.
            if (result.dedupeMode != dialog.dedupeMode) {
                transferMergeEpisodeMarks.await(anime.id)
            }
            // <-- AM (MERGE_MARK_TRANSFER)
            if (result.infoAnimeId != dialog.infoAnimeId || result.order != savedOrder) {
                syncMergedEntryInfo.await(anime.id)
            }
        }
    }

    /** Immediate, not staged, and closes the dialog - as in Komikku. */
    /**
     * Takes one source out of the merge, from merge settings.
     *
     * AM (MERGE_SETTINGS_STAY_OPEN): the dialog is left open and refreshed in
     * place rather than closed, the way restoring a removed episode already
     * works. Closing it threw away every other staged edit - a reorder, the
     * dedupe mode, seasons picked for the remaining rows - for an action that
     * only concerns one row, and made removing two sources a matter of
     * reopening the dialog in between.
     *
     * RemoveFromMerge refuses to take the last source out, so there is no case
     * where this empties the list and the dialog has to go.
     */
    fun removeSourceFromMerge(child: Anime) {
        val anime = successState?.anime ?: return
        viewModelScope.launchIO {
            // AM (NAMED_SEASONS): read before the removal - afterwards there is
            // no row left to say which season the source held.
            val vacated = mergeChildRepository.getChildSeasonsByMergeParentId(anime.id)[child.id]
            if (!removeFromMerge.await(anime.id, child)) return@launchIO
            manageEntrySeasons.pruneEmpty(anime, setOfNotNull(vacated))
            // Both lists are rebuilt: removing a source also drops the episode
            // exclusions that belonged to it (see RemoveFromMerge).
            val sources = mergeSourcesOf(anime.id)
            val removedEpisodes = getRemovedMergeEpisodes.await(anime.id)
            updateSuccessState { state ->
                val dialog = state.dialog as? Dialog.MergeSettings ?: return@updateSuccessState state
                state.withTopDialog(dialog.copy(sources = sources, removedEpisodes = removedEpisodes))
            }
        }
    }
    // <-- AM (MERGE_SETTINGS)

    fun showDeleteEpisodeDialog(episodes: List<Episode>) {
        updateSuccessState { it.copy(dialogStack = listOf(Dialog.DeleteEpisodes(episodes))) }
    }

    fun showSettingsDialog() {
        updateSuccessState {
            // AY -->
            when (it.anime.fetchType) {
                FetchType.Seasons -> it.copy(dialogStack = listOf(Dialog.SeasonSettingsSheet))
                FetchType.Episodes -> it.copy(dialogStack = listOf(Dialog.EpisodeSettingsSheet))
            }
            // <-- AY
        }
    }

    fun showTrackDialog() {
        updateSuccessState { it.copy(dialogStack = listOf(Dialog.TrackSheet)) }
    }

    fun showImagesDialog() {
        updateSuccessState { it.copy(dialogStack = listOf(Dialog.FullImages)) }
    }

    fun showMigrateDialog(duplicate: Anime) {
        val anime = successState?.anime ?: return
        updateSuccessState { it.copy(dialogStack = listOf(Dialog.Migrate(target = anime, current = duplicate))) }
    }

    fun setExcludedScanlators(excludedScanlators: Set<String>) {
        viewModelScope.launchIO {
            setExcludedScanlators.await(animeId, excludedScanlators)
        }
    }

    // AY -->
    fun showAnimeSkipIntroDialog() {
        updateSuccessState { it.copy(dialogStack = listOf(Dialog.ChangeAnimeSkipIntro)) }
    }

    // AM (MERGED_SOURCES)
    private fun showQualitiesDialog(owner: Anime?, episode: Episode, replaceExisting: Boolean = false) {
        updateSuccessState {
            // AM (MERGED_SOURCES)
            val anime = owner ?: it.anime
            val source = if (anime.id == it.anime.id) it.source else sourceManager.getOrStub(anime.source)
            // AM (REDOWNLOAD)
            it.copy(dialogStack = listOf(Dialog.ShowQualities(episode, anime, source, replaceExisting)))
        }
    }

    // AM (TRASH) -->
    /** Deletes [item]'s trashed copy for good. Confirmed, because nothing follows it. */
    fun purgeTrashedEpisode(item: EpisodeList.Item) {
        viewModelScope.launchIO {
            val row = trashRowFor(item) ?: return@launchIO
            trashManager.purge(row)
        }
    }
    // <-- AM (TRASH)
    // <-- AY

    // AM (CUSTOM_INFORMATION) -->
    fun showEditAnimeInfoDialog() {
        updateSuccessState { it.copy(dialogStack = listOf(Dialog.EditAnimeInfo(it.anime))) }
    }
    // <-- AM (CUSTOM_INFORMATION)

    /**
     * Toggles episode shuffle for this anime. Persisted as a small per-anime
     * seed (see EpisodeShufflePreferences), the same way anime.sorting is
     * persisted on the Anime record itself - so the player independently
     * reads the same seed and produces an identical order, with no explicit
     * wiring between this screen and the player.
     */
    fun toggleEpisodeShuffle() {
        val animeId = successState?.anime?.id ?: return
        episodeShufflePreferences.toggleShuffle(animeId)
        updateSuccessState {
            it.copy(episodeShuffleSeed = episodeShufflePreferences.seed(animeId).get())
        }
    }

    sealed interface State {
        @Immutable
        data object Loading : State

        @Immutable
        data class Success(
            val anime: Anime,
            val source: AnimeSource,
            val isFromSource: Boolean,
            val episodes: List<EpisodeList.Item>,
            // AY -->
            val seasons: List<AnimeSeasonItem>,
            // <-- AY
            val availableScanlators: Set<String>,
            val excludedScanlators: Set<String>,
            val trackingCount: Int = 0,
            val hasLoggedInTrackers: Boolean = false,
            // AY -->
            val relatedAnime: List<AnimeRelationGroup> = emptyList(),
            val isLoadingRelatedAnime: Boolean = false,
            // <-- AY
            // AM -->
            val isSyncingTrackers: Boolean = false,
            // <-- AM
            val isRefreshingData: Boolean = false,
            // AM (ICON_ACTION_LABELS) -->
            /**
             * The open dialogs, oldest first.
             *
             * A stack rather than one slot because the quick-edit dialog opens
             * others over itself - tags, seasons, the removal confirmation -
             * and the one underneath should still be on screen, drawn under the
             * new one, rather than being torn down and rebuilt when the top
             * closes. AppDialogHost already draws every entry in the order it
             * was opened, so stacking needs nothing more than composing them
             * all; [dialog] stays as the top of the stack for everything that
             * only cares which dialog is frontmost.
             */
            val dialogStack: List<Dialog> = emptyList(),
            // <-- AM (ICON_ACTION_LABELS)
            val hasPromptedToAddBefore: Boolean = false,
            val hideMissingEpisodes: Boolean = false,
            // AM (TAG_LIMIT) -->
            /**
             * The tags split into shown and hidden - see GetDisplayedTags - for
             * whichever entry the popout is currently about: this one, or the child
             * that owns an episode when it was opened from the rename dialog.
             */
            val displayedTags: DisplayedTags = DisplayedTags.Empty,
            // AM (TAG_LOCKS)
            /** Whether the entry's tag row is frozen - see anime_tag_lock.sq. */
            val tagsLocked: Boolean = false,
            // AM (EPISODE_TAGS) -->
            /** What each of this host's episodes is tagged with - see resolveEpisodeTags. */
            val episodeTags: EpisodeTagResolution = EpisodeTagResolution.Empty,
            /**
             * The split the popout shows while it is pointed at one EPISODE rather
             * than an entry. Null the rest of the time, when [displayedTags] is
             * what it shows. Separate rather than overwriting that one so the
             * entry's own split is still there underneath, unrecomputed, when the
             * episode popout closes.
             */
            val episodeDisplayedTags: DisplayedTags? = null,
            // <-- AM (EPISODE_TAGS)
            // AM (TAG_LIMIT) -->
            /**
             * The entry the popout is editing, when that is not the one on screen.
             * Every tag action reads this first, so one set of actions serves both.
             */
            val tagsTarget: Anime? = null,
            // <-- AM (TAG_LIMIT)
            /**
             * Lowercased tags the user added themselves, which are the only ones
             * that can be deleted: a source's tag would come straight back on the
             * next refresh, so hiding is what removing one means.
             */
            val addedTags: Set<String> = emptySet(),
            // <-- AM (TAG_LIMIT)
            // AM (CUSTOM_EPISODE_ORDER) -->
            /**
             * The episode list arrived already ordered by GetEpisodeOrder and
             * must not be re-sorted here - true for a merged entry, whose
             * union order re-sorting would destroy, and for any entry the user
             * has given a custom order. Carried in state because the ordering
             * decision is a suspending query and these are pure computed
             * properties. Shuffle still layers on top of it.
             */
            val isPreordered: Boolean = false,
            /** Whether a stored custom order exists, dormant or not - gates "delete custom ordering". */
            val hasCustomOrdering: Boolean = false,
            /** Each episode's resolved season (see GetEpisodeOrder). */
            val episodeSeasonById: Map<Long, Long> = emptyMap(),
            /** Seasons holding episodes, in display order - what the switcher offers. */
            val seasonNumbers: List<Long> = emptyList(),
            // AM (NAMED_SEASONS) -->
            /** Every season in display order, empty ones included - what labels and pickers use. */
            val entrySeasons: List<EntrySeason> = emptyList(),
            // <-- AM (NAMED_SEASONS)
            /**
             * The season the list is scoped to. Only a preference: see
             * [activeSeasonNumber] for what is actually shown, which survives
             * this season disappearing (its last child moved elsewhere).
             */
            val selectedSeasonNumber: Long? = null,
            /** The stored order, unaffected by display layers - see ResolvedEpisodeOrder.canonicalEpisodes. */
            val canonicalEpisodeIds: List<Long> = emptyList(),
            /** Non-null while in reorder mode. */
            val reorderSession: ReorderSession? = null,
            // <-- AM (CUSTOM_EPISODE_ORDER)
            val episodeShuffleSeed: Long = 0L,
            // AY -->
            val trackItems: List<TrackItem> = emptyList(),
            val nextAiringEpisode: Pair<Int, Long> = Pair(
                anime.nextEpisodeToAir,
                anime.nextEpisodeAiringAt,
            ),
            // <-- AY
        ) : State {
            // AY -->
            val processedSeasons by lazy {
                seasons.applySeasonFilters(anime).toList()
            }
            // <-- AY

            // AM (CUSTOM_EPISODE_ORDER) -->
            /** The switcher only exists once an entry actually spans more than one season. */
            val hasSeasonSwitcher: Boolean
                get() = seasonNumbers.size > 1

            /**
             * The season the episode list is scoped to, or null for no scoping.
             * Falls back to the first season when the selected one no longer
             * exists, so the list never goes blank because a season emptied out
             * under it.
             */
            val activeSeasonNumber: Long?
                get() = if (!hasSeasonSwitcher) {
                    null
                } else {
                    selectedSeasonNumber?.takeIf { it in seasonNumbers } ?: seasonNumbers.first()
                }
            // <-- AM (CUSTOM_EPISODE_ORDER)

            // AM (CUSTOM_EPISODE_ORDER) -->
            val isReordering: Boolean
                get() = reorderSession != null
            // <-- AM (CUSTOM_EPISODE_ORDER)

            // AM (ICON_ACTION_LABELS) -->
            /** The frontmost open dialog, for callers that only care which one that is. */
            val dialog: Dialog?
                get() = dialogStack.lastOrNull()

            /**
             * Swaps the frontmost dialog for an updated copy of itself, leaving
             * anything underneath it alone - what a dialog redrawing with new
             * contents does, as opposed to one opening or closing.
             */
            fun withTopDialog(dialog: Dialog): Success =
                copy(dialogStack = dialogStack.dropLast(1) + dialog)
            // <-- AM (ICON_ACTION_LABELS)

            val processedEpisodes by lazy {
                // AM (CUSTOM_EPISODE_ORDER) -->
                // Reorder mode edits the STORED order, so the layers that
                // change what or which episodes are shown come off: filters
                // and, in episodeListItems, shuffle. Descending stays - it is
                // a pure mirror of the same order, so dragging in a mirrored
                // list is still unambiguous (see rememberEpisodeReorder) and
                // entering the mode doesn't flip the list under the user. The
                // season scope stays too: seasons are part of the order.
                if (isReordering) {
                    val byId = episodes.associateBy { it.id }
                    val activeSeason = activeSeasonNumber
                    val ordered = canonicalEpisodeIds
                        .mapNotNull { byId[it] }
                        .filter { activeSeason == null || episodeSeasonById[it.id] == activeSeason }
                    return@lazy if (anime.sortDescending()) ordered.asReversed() else ordered
                }
                // <-- AM (CUSTOM_EPISODE_ORDER)
                episodes.applyFilters(anime, isPreordered).toList()
            }

            val isAnySelected by lazy {
                episodes.fastAny { it.selected }
            }

            // AM (EPISODE_NAMES) -->
            /**
             * The name each episode is listed under - what alphabetical order
             * has to sort on. Off the full list, not the visible one, so it
             * covers every episode a sort can reach.
             */
            private val displayNamesById by lazy {
                episodes.associate { it.id to it.displayName }
            }
            // <-- AM (EPISODE_NAMES)

            // AM (CUSTOM_EPISODE_ORDER) -->
            /**
             * Every selected episode, from the FULL list rather than the
             * visible one. Selection survives switching seasons (and changing
             * filters), so the counter, the bottom action bar and bulk actions
             * all have to see the whole selection - reading the visible list
             * would leave selected episodes uncounted and silently skipped.
             */
            val selectedEpisodes by lazy {
                episodes.filter { it.selected }
            }
            // <-- AM (CUSTOM_EPISODE_ORDER)

            val isShuffleEnabled: Boolean
                get() = episodeShuffleSeed != 0L

            // AM (CUSTOM_EPISODE_ORDER) -->
            /**
             * Whether the action bar offers reorder mode at all.
             *
             * Not gated on the sort: a custom order only exists in the by-source
             * order, and the mode simply shows that order rather than hiding the
             * button under every other sort and leaving the feature invisible -
             * the mode shows canonicalEpisodeIds while it is open and the
             * entry's own sort returns on the way out. It IS gated on
             * shuffle, which is the one case where entering would rearrange the
             * list under the user: a shuffled view has no stored order to drag
             * against, so until shuffle gets an order of its own there is
             * nothing honest for the button to do. Seasons are fetched per
             * season rather than as one list, so they are excluded as they
             * always were.
             */
            val canReorder: Boolean
                get() = anime.fetchType == FetchType.Episodes && !isShuffleEnabled
            // <-- AM (CUSTOM_EPISODE_ORDER)

            val episodeListItems by lazy {
                // AM (CUSTOM_EPISODE_ORDER) -->
                // Ahead of shuffle: a shuffled view is not what's being edited.
                if (isReordering) return@lazy processedEpisodes
                // <-- AM (CUSTOM_EPISODE_ORDER)
                // AM (SEASON_SCOPED_SHUFFLE) -->
                // Constant season term while the switcher scopes the list to
                // one season, so this only changes the "all seasons" view -
                // which previously interleaved every season at random.
                if (isShuffleEnabled) {
                    val seasonRankByNumber = seasonNumbers.withIndex()
                        .associate { (rank, number) -> number to rank }
                    return@lazy processedEpisodes.shuffledWithinSeasons(
                        seed = episodeShuffleSeed,
                        idOf = { it.id },
                        seasonRankOf = { episodeSeasonById[it.id]?.let(seasonRankByNumber::get) },
                        // AM (SHUFFLE_SORT_DIRECTION): the sort mode is what
                        // shuffle replaces, but its direction still reads as a
                        // mirror of whatever order is shown - so the toggle
                        // flips the scramble instead of doing nothing.
                        descending = anime.sortDescending(),
                    )
                }
                // <-- AM (SEASON_SCOPED_SHUFFLE)

                if (hideMissingEpisodes) {
                    return@lazy processedEpisodes
                }

                // AM (MERGED_SOURCES) -->
                // Merged entries legitimately repeat/restart episode numbers
                // across children - gap separators computed from numbers would
                // be nonsense, and the union list is already in watch order.
                if (isPreordered) {
                    return@lazy processedEpisodes
                }
                // <-- AM (MERGED_SOURCES)

                processedEpisodes.insertSeparators { before, after ->
                    val (lowerEpisode, higherEpisode) = if (anime.sortDescending()) {
                        after to before
                    } else {
                        before to after
                    }
                    if (higherEpisode == null) return@insertSeparators null

                    if (lowerEpisode == null) {
                        floor(higherEpisode.episode.episodeNumber)
                            .toInt()
                            .minus(1)
                            .coerceAtLeast(0)
                    } else {
                        calculateEpisodeGap(higherEpisode.episode, lowerEpisode.episode)
                    }
                        .takeIf { it > 0 }
                        ?.let { missingCount ->
                            EpisodeList.MissingCount(
                                id = "${lowerEpisode?.id}-${higherEpisode.id}",
                                count = missingCount,
                            )
                        }
                }
            }

            // AY -->
            val trackingAvailable: Boolean
                get() = trackItems.isNotEmpty()

            val airingEpisodeNumber: Double
                get() = nextAiringEpisode.first.toDouble()

            val airingTime: Long
                get() = nextAiringEpisode.second.times(1000L).minus(
                    Calendar.getInstance().timeInMillis,
                )
            val showPreviews: Boolean
                get() = anime.showPreviews()

            val showSummaries: Boolean
                get() = anime.showSummaries()
            // <-- AY

            val scanlatorFilterActive: Boolean
                get() = excludedScanlators.intersect(availableScanlators).isNotEmpty()

            val filterActive: Boolean
                // AY -->
                get() = scanlatorFilterActive || when (anime.fetchType) {
                    FetchType.Episodes -> anime.episodesFiltered()
                    FetchType.Seasons -> anime.seasonsFiltered()
                }
            // <-- AY

            /**
             * Applies the view filters to the list of episodes obtained from the database.
             * @return an observable of the list of episodes filtered and sorted.
             */
            // AM (CUSTOM_EPISODE_ORDER) -->
            private fun List<EpisodeList.Item>.applyFilters(
                anime: Anime,
                isPreordered: Boolean,
            ): Sequence<EpisodeList.Item> {
            // <-- AM (CUSTOM_EPISODE_ORDER)
                val unseenFilter = anime.unseenFilter
                val downloadedFilter = anime.downloadedFilter
                val bookmarkedFilter = anime.bookmarkedFilter
                // AY -->
                val fillermarkedFilter = anime.fillermarkedFilter
                // <-- AY
                // AM (CUSTOM_EPISODE_ORDER) -->
                val activeSeason = activeSeasonNumber
                // <-- AM (CUSTOM_EPISODE_ORDER)
                return asSequence()
                    // AM (CUSTOM_EPISODE_ORDER) -->
                    // Seasons are a view over one host's order, not separate
                    // entries: this scopes what's LISTED, while the playlist
                    // still runs across season boundaries.
                    .filter { activeSeason == null || episodeSeasonById[it.id] == activeSeason }
                    // <-- AM (CUSTOM_EPISODE_ORDER)
                    .filter { (episode) -> applyFilter(unseenFilter) { !episode.seen } }
                    .filter { (episode) -> applyFilter(bookmarkedFilter) { episode.bookmark } }
                    // AY -->
                    .filter { (episode) -> applyFilter(fillermarkedFilter) { episode.fillermark } }
                    // <-- AY
                    // AM (A_TRASHED_LOCAL_FILE_IS_NOT_DOWNLOADED): isDownloaded
                    // now answers for a local episode too, trash included, so
                    // the blanket local override that sat beside it is gone.
                    .filter { applyFilter(downloadedFilter) { it.isDownloaded } }
                    // AM (MERGED_SOURCES) -->
                    // Merged unions are already in watch order (season -> merge
                    // order -> episode number, descending applied at ingestion
                    // in toEpisodeListItems). Sorting by number would
                    // interleave children, and reversing here would flip the
                    // order every selection (see toEpisodeListItems).
                    .let { items ->
                        if (isPreordered) {
                            items
                        } else {
                            // AM (EPISODE_NAMES) -->
                            // Alphabetical order is computed against the name
                            // on the row, not episode.name - on a merged entry
                            // those differ wherever a custom name or a
                            // single-episode source's title was substituted,
                            // and sorting by the hidden one looks like no sort
                            // at all. Built once rather than per comparison.
                            val sort = getEpisodeSort(anime) { displayNamesById[it.id] ?: it.name }
                            items.sortedWith { (episode1), (episode2) -> sort.invoke(episode1, episode2) }
                            // <-- AM (EPISODE_NAMES)
                        }
                    }
                    // <-- AM (MERGED_SOURCES)
            }

            // AY -->
            private fun List<AnimeSeasonItem>.applySeasonFilters(anime: Anime): Sequence<AnimeSeasonItem> {
                val unseenFilter = anime.seasonUnseenFilter
                val downloadedFilter = anime.seasonDownloadedFilter
                val startedFilter = anime.seasonStartedFilter
                val completedFilter = anime.seasonCompletedFilter
                val bookmarkedFilter = anime.seasonBookmarkedFilter
                val fillermarkedFilter = anime.seasonFillermarkedFilter

                val comparator = getSeasonSortComparator(anime)
                    .let { if (anime.seasonSortDescending()) it.reversed() else it }
                    .thenComparator(seasonSortAlphabetically)

                return asSequence()
                    .filter { (season) -> applyFilter(unseenFilter) { !season.seen } }
                    .filter { (season) -> applyFilter(startedFilter) { season.hasStarted } }
                    .filter { (season) ->
                        applyFilter(completedFilter) { season.anime.status.toInt() == SAnime.COMPLETED }
                    }
                    .filter { (season) -> applyFilter(bookmarkedFilter) { season.hasBookmarks } }
                    .filter { (season) -> applyFilter(fillermarkedFilter) { season.hasFillermarks } }
                    // AM (A_TRASHED_LOCAL_FILE_IS_NOT_DOWNLOADED): was
                    // `downloadCount > 0 || isLocal()`, which counted a local
                    // entry sitting in the trash as downloaded.
                    .filter { applyFilter(downloadedFilter) { it.isDownloaded } }
                    .sortedWith(compareBy(comparator) { it.seasonAnime })
                    .map {
                        val itemAnime = it.seasonAnime.anime
                        AnimeSeasonItem(
                            seasonAnime = it.seasonAnime,
                            downloadCount = if (anime.seasonDownloadedOverlay) it.downloadCount else -1L,
                            unseenCount = if (anime.seasonUnseenOverlay) it.unseenCount else -1L,
                            isLocal = anime.seasonLocalOverlay && it.isLocal,
                            // AM (A_TRASHED_LOCAL_FILE_IS_NOT_DOWNLOADED)
                            isDownloaded = it.isDownloaded,
                            sourceLanguage = if (anime.seasonLangOverlay) it.sourceLanguage else "",
                            showContinueOverlay =
                            anime.seasonContinueOverlay &&
                                it.unseenCount > 0 &&
                                itemAnime.fetchType == FetchType.Episodes,
                        )
                    }
            }
            // <-- AY
        }
    }
}

@Immutable
sealed class EpisodeList {
    @Immutable
    data class MissingCount(
        val id: String,
        val count: Int,
    ) : EpisodeList()

    @Immutable
    data class Item(
        val episode: Episode,
        val downloadState: Download.State,
        val downloadProgress: Int,
        // AM (EPISODE_NAMES) -->
        /** What to show as the episode's name - see ResolvedEpisodeOrder.displayNameByEpisodeId. */
        val displayName: String = episode.name,
        // <-- AM (EPISODE_NAMES)
        // AM (SINGLE_EPISODE_THUMBNAIL) -->
        /** Cover to draw for a single-episode source - see ResolvedEpisodeOrder.thumbnailUrlByEpisodeId. */
        val thumbnailUrl: String? = null,
        /**
         * This episode is its source's only one - see
         * ResolvedEpisodeOrder.singleEpisodeIds. Display uses it to apply the
         * single-episode rule to every source type alike: the rule's thumbnail
         * (the source's cover, merged entries only) or none, never the
         * episode's own previewUrl.
         */
        val singleEpisodeSource: Boolean = false,
        // <-- AM (SINGLE_EPISODE_THUMBNAIL)
        // AM (EPISODE_TAG_SEARCH) -->
        /**
         * The entry this episode belongs to - the child on a merged entry -
         * and its source's name. Resolved where the owner already is, so
         * search can match the episode's own tags rather than the parent's.
         */
        val owner: Anime? = null,
        val ownerSourceName: String = "",
        // <-- AM (EPISODE_TAG_SEARCH)
        // AM (FILE_SIZE) -->
        var fileSize: Long? = null,
        // <-- AM (FILE_SIZE)
        // AM (TRASH) -->
        /**
         * The copy of this episode is in the trash - deleted, still on the
         * device, one tap from being back.
         *
         * Kept beside [downloadState] rather than inside it: that is the state
         * of a download job, and a file somebody deleted is not one.
         */
        val trashed: Boolean = false,
        // <-- AM (TRASH)
        val selected: Boolean = false,
    ) : EpisodeList() {
        val id = episode.id
        val isDownloaded = downloadState == Download.State.DOWNLOADED

        // AM (THUMBNAIL_ON_DEMAND) -->
        /**
         * A frame of this episode's download, which is on the phone while what the
         * source publishes is to be fetched. A local episode's previewUrl already is one.
         */
        val downloadFrameUrl: String?
            get() = owner
                ?.takeIf { isDownloaded && !it.isLocal() }
                ?.let { VideoFrameUrl.ofDownload(it.source, DownloadKey.of(episode.url)) }
        // <-- AM (THUMBNAIL_ON_DEMAND)

        // AM (DOWNLOADS_HAVE_THEIR_PICTURES)
        /** What the source has to show for this episode, which has to be fetched. */
        val sourcePictureUrl: String?
            get() = thumbnailUrl ?: episode.previewUrl?.takeIf { it.isNotBlank() && !singleEpisodeSource }
    }
}
