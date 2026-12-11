package eu.kanade.tachiyomi.ui.player

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import android.view.KeyEvent
import android.view.WindowManager
import androidx.compose.runtime.Stable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import com.hippo.unifile.UniFile
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import animiru.domain.player.interactor.TrackSelect
import animiru.domain.player.model.ArtType
import animiru.domain.player.model.ControlAction
import animiru.domain.player.model.ControlAnchor
import animiru.domain.player.model.ControlInput
import animiru.domain.player.model.ControlSurface
import animiru.domain.player.model.PlayerOrientation
import animiru.domain.player.model.QueueCleaning
import animiru.domain.player.model.SetAsArt
import animiru.domain.player.model.VideoAspect
import animiru.domain.player.model.VideoAspectOverride
import animiru.domain.player.service.AudioPreferences
import animiru.domain.player.service.ControlBindingPreferences
import animiru.domain.player.service.DecoderPreferences
import animiru.domain.player.service.GesturePreferences
import animiru.domain.player.service.PlayerPreferences
import animiru.domain.player.service.SubtitlePreferences
import animiru.feature.cast.CastProxyServerService
import aniyomi.core.common.torrent.TorrentPreferences
import aniyomi.core.common.torrent.TorrentServerApi
import aniyomi.core.common.torrent.TorrentServerUtils
// AM (MERGED_SOURCES) -->
import aniyomi.domain.episode.repository.EpisodeNameRepository
// <-- AM (MERGED_SOURCES)
// AM (CUSTOM_EPISODE_ORDER) -->
import aniyomi.domain.order.interactor.GetEpisodeOrder
import aniyomi.domain.queue.interactor.AddToQueue
import aniyomi.domain.queue.interactor.TrimQueue
import aniyomi.domain.queue.repository.QueueRepository
import aniyomi.domain.season.model.EntrySeason
// <-- AM (CUSTOM_EPISODE_ORDER)
// AM (CLIP_PLAYBACK)
import aniyomi.player.clip.ClipPlayback
import aniyomi.player.clip.ClipVideoResolver
import com.yubyf.truetypeparser.TTFFile
import dev.icerock.moko.resources.StringResource
import dev.vivvvek.seeker.Segment
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactoryKey
import eu.kanade.domain.anime.interactor.SetAnimeViewerFlags
import eu.kanade.domain.anime.interactor.UpdateAnime
import eu.kanade.domain.base.BasePreferences
// AM (PLAYLIST_ADD_TO_LIBRARY)
import eu.kanade.domain.category.interactor.GetCategorySelection
import eu.kanade.domain.connection.SyncPreferences
import eu.kanade.domain.episode.model.toDbEpisode
import eu.kanade.domain.source.interactor.GetIncognitoState
import eu.kanade.domain.track.interactor.AddTracks
import eu.kanade.domain.track.interactor.TrackEpisode
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.ChapterType
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.HttpServer
import eu.kanade.tachiyomi.animesource.model.SerializableHoster.Companion.toHosterList
import eu.kanade.tachiyomi.animesource.model.ThumbnailInfo
import eu.kanade.tachiyomi.animesource.model.TileInfo
import eu.kanade.tachiyomi.animesource.model.TimeStamp
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.data.media.MediaCache
import eu.kanade.tachiyomi.data.media.ResolvedVideoCache
import eu.kanade.tachiyomi.data.media.MediaProxyServer
import eu.kanade.tachiyomi.data.media.Mp4Index
import eu.kanade.tachiyomi.data.media.RenditionTimeline
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.data.cache.BackgroundCache
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.connection.syncmiru.SyncDataJob
import eu.kanade.tachiyomi.data.database.models.Episode
import eu.kanade.tachiyomi.data.database.models.isRecognizedNumber
import eu.kanade.tachiyomi.data.database.models.toDomainEpisode
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.data.download.Downloader
import eu.kanade.domain.episode.interactor.SetSeenStatus
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.data.download.model.LocalSourceTarget
import eu.kanade.tachiyomi.data.player.service.HttpServerService
import eu.kanade.tachiyomi.data.saver.Image
import eu.kanade.tachiyomi.data.saver.ImageSaver
import eu.kanade.tachiyomi.data.saver.Location
import eu.kanade.tachiyomi.data.torrent.service.TorrentServerService
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.data.track.anilist.Anilist
import eu.kanade.tachiyomi.data.track.myanimelist.MyAnimeList
// AM (MERGED_SOURCES) -->
import eu.kanade.tachiyomi.source.ExternalStreamSource
import eu.kanade.tachiyomi.source.MergedSource
// <-- AM (MERGED_SOURCES)
import eu.kanade.tachiyomi.ui.anime.EpisodeShufflePreferences
import eu.kanade.tachiyomi.ui.anime.shuffledWithinSeasons
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.player.cast.CastDialog
import eu.kanade.tachiyomi.ui.player.cast.CastSheet
import eu.kanade.tachiyomi.ui.player.cast.CastUiData
import eu.kanade.tachiyomi.ui.player.components.HosterState
import eu.kanade.tachiyomi.ui.player.components.MAX_BRIGHTNESS
import eu.kanade.tachiyomi.ui.player.components.MIN_BRIGHTNESS
import eu.kanade.tachiyomi.ui.player.components.PlaylistSeasons
import eu.kanade.tachiyomi.ui.player.components.getChangedAt
import eu.kanade.tachiyomi.ui.player.controls.components.IndexedSegment
import eu.kanade.tachiyomi.ui.player.domain.AudioManager
import eu.kanade.tachiyomi.ui.player.domain.BrightnessManager
import eu.kanade.tachiyomi.ui.player.domain.VideoZoomState
import eu.kanade.tachiyomi.ui.player.loader.EpisodeLoader
import eu.kanade.tachiyomi.ui.player.loader.HosterLoader
import eu.kanade.tachiyomi.ui.player.mpv.ChapterNode
import eu.kanade.tachiyomi.ui.player.mpv.MPVPlayer
import eu.kanade.tachiyomi.ui.player.mpv.MpvInstancePool
import eu.kanade.tachiyomi.ui.player.mpv.MpvVideoTrack
import eu.kanade.tachiyomi.ui.player.mpv.TrackNode
import eu.kanade.tachiyomi.ui.player.mpv.TrackState
import eu.kanade.tachiyomi.ui.player.mpv.loadFileWithHwdecGuard
import eu.kanade.tachiyomi.ui.player.utils.AniSkipApi
import eu.kanade.tachiyomi.ui.player.utils.ChapterUtils
import eu.kanade.tachiyomi.ui.player.utils.ChapterUtils.Companion.getStringRes
import eu.kanade.tachiyomi.util.editBackground
import eu.kanade.tachiyomi.util.editCover
import eu.kanade.tachiyomi.util.editThumbnail
import eu.kanade.tachiyomi.util.episode.filterDownloaded
import eu.kanade.tachiyomi.util.lang.byteSize
import eu.kanade.tachiyomi.util.lang.takeBytes
import eu.kanade.tachiyomi.util.storage.DiskUtil
import eu.kanade.tachiyomi.util.storage.cacheImageDir
import eu.kanade.tachiyomi.util.system.getWanIp
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.system.workManager
import `is`.xyz.mpv.MPVNode
import `is`.xyz.mpv.Utils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import logcat.LogPriority
import mihon.core.common.extensions.EMPTY
import mihon.domain.anime.model.toDomainAnime
import mihon.domain.source.interactor.UpdateAnimeFromRemote
import mihon.domain.library.model.search.QueryNode
import mihon.feature.library.matches
import animiru.domain.episode.interactor.GetEpisodeTags
import mihon.feature.library.EpisodeSearchFields
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import tachiyomi.cast.CastEvent
import tachiyomi.cast.CastManager
import tachiyomi.cast.CastManagerEvent
import tachiyomi.cast.domain.TrackInformation
import tachiyomi.cast.domain.VideoInformation
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.preference.mapAsCheckboxState
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.launchNonCancellable
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.anime.interactor.GetAnime
import tachiyomi.domain.anime.interactor.GetAnimeByUrlAndSourceId
import tachiyomi.domain.anime.interactor.GetFavorites
import tachiyomi.domain.anime.interactor.NetworkToLocalAnime
import tachiyomi.domain.anime.interactor.GetDuplicateLibraryAnime
import tachiyomi.domain.anime.model.Anime
import tachiyomi.domain.anime.model.AnimeUpdate
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.GetDefaultCategories
// AM (PLAYLIST_ADD_TO_LIBRARY)
import tachiyomi.domain.category.interactor.GetVisibleCategories
import tachiyomi.domain.category.interactor.SetAnimeCategories
import tachiyomi.domain.custombutton.interactor.GetCustomButtons
import tachiyomi.domain.custombutton.model.CustomButton
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.episode.interactor.GetEpisode
import tachiyomi.domain.episode.interactor.GetEpisodesByAnimeId
import tachiyomi.domain.episode.interactor.UpdateEpisode
import tachiyomi.domain.episode.model.Episode as DomainEpisode
import tachiyomi.domain.episode.model.EpisodeUpdate
import tachiyomi.domain.episode.service.getEpisodeSort
import tachiyomi.domain.history.interactor.GetNextEpisodes
import tachiyomi.domain.history.interactor.UpsertHistory
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.domain.storage.service.StoragePreferences
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.i18n.animiru.AMMR
import tachiyomi.i18n.aniyomi.AYMR
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.io.LocalSourceFileSystem
import tachiyomi.source.local.image.LocalBackgroundManager
import tachiyomi.source.local.image.LocalCoverManager
import tachiyomi.source.local.image.LocalEpisodeThumbnailManager
import tachiyomi.source.local.isLocal
import java.io.File
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.time.Duration.Companion.seconds

@AssistedInject
class PlayerViewModel(
    @Assisted private val savedState: SavedStateHandle,
    private val context: Context,
    private val json: Json,
    private val mpvFactory: MPVPlayer.Factory,

    private val getAnime: GetAnime,
    private val getNextEpisodes: GetNextEpisodes,
    private val getEpisodesByAnimeId: GetEpisodesByAnimeId,
    // AM (EXTERNAL_PREFERS_LIBRARY) -->
    private val getAnimeByUrlAndSourceId: GetAnimeByUrlAndSourceId,
    private val getFavorites: GetFavorites,
    private val downloadProvider: DownloadProvider,
    // <-- AM (EXTERNAL_PREFERS_LIBRARY)
    // AM (PLAYBACK_QUEUE): mergeChildRepository was here only to re-derive the
    // playlist's owning entries, which GetEpisodeOrder now reports itself.
    // AM (CUSTOM_EPISODE_ORDER) -->
    private val getEpisodeOrder: GetEpisodeOrder,
    // AM (EPISODE_TAGS)
    private val getEpisodeTags: GetEpisodeTags,
    // <-- AM (CUSTOM_EPISODE_ORDER)
    private val getCategories: GetCategories,
    // AM (DEFAULT_CATEGORIES)
    private val getDefaultCategories: GetDefaultCategories,
    // AM (PLAYLIST_ADD_TO_LIBRARY)
    private val getVisibleCategories: GetVisibleCategories,
    private val getCategorySelection: GetCategorySelection,
    private val getTracks: GetTracks,
    private val getIncognitoState: GetIncognitoState,

    private val updateAnime: UpdateAnime,
    // AM (PLAYER_ADD_TO_LIBRARY) -->
    private val setAnimeCategories: SetAnimeCategories,
    private val addTracks: AddTracks,
    private val getDuplicateLibraryAnime: GetDuplicateLibraryAnime,
    // <-- AM (PLAYER_ADD_TO_LIBRARY)
    // AM (LIVE_EPISODE_NAMES)
    private val episodeNameRepository: EpisodeNameRepository,
    private val upsertHistory: UpsertHistory,
    private val updateEpisode: UpdateEpisode,
    // AM (PLAYLIST_SWIPE_ACTIONS)
    private val setSeenStatus: SetSeenStatus,
    // AM (RECENT_EPISODE_POSITIONS) -->
    private val getEpisode: GetEpisode,
    // AM (PLAYBACK_QUEUE) -->
    private val queueRepository: QueueRepository,
    private val addToQueue: AddToQueue,
    private val trimQueue: TrimQueue,
    // <-- AM (PLAYBACK_QUEUE)
    // <-- AM (RECENT_EPISODE_POSITIONS)
    private val trackEpisode: TrackEpisode,
    private val setAnimeViewerFlags: SetAnimeViewerFlags,
    private val downloadCache: DownloadCache,
    private val coverCache: CoverCache,
    private val backgroundCache: BackgroundCache,

    private val imageSaver: ImageSaver,
    private val downloadManager: DownloadManager,
    // AM (MEDIA_CACHE) -->
    private val networkService: NetworkHelper,
    // <-- AM (MEDIA_CACHE)
    private val sourceManager: SourceManager,
    private val storageManager: StorageManager,
    private val trackerManager: TrackerManager,
    private val episodeLoader: EpisodeLoader,
    private val hosterLoader: HosterLoader,
    private val aniSkipApi: AniSkipApi,

    private val torrentServerApi: TorrentServerApi,
    private val torrentServerUtils: TorrentServerUtils,
    private val torrentPreferences: TorrentPreferences,

    private val basePreferences: BasePreferences,
    private val episodeShufflePreferences: EpisodeShufflePreferences,
    private val libraryPreferences: LibraryPreferences,
    private val downloadPreferences: DownloadPreferences,
    private val trackPreferences: TrackPreferences,
    private val playerPreferences: PlayerPreferences,
    decoderPreferences: DecoderPreferences,
    private val gesturePreferences: GesturePreferences,
    // AM (CONTROL_BINDINGS)
    private val controlBindingPreferences: ControlBindingPreferences,
    private val audioPreferences: AudioPreferences,
    private val subtitlePreferences: SubtitlePreferences,
    private val getCustomButtons: GetCustomButtons,
    private val trackSelect: TrackSelect,
    private val audioManager: AudioManager,
    brightnessManager: BrightnessManager,
    private val coverManager: LocalCoverManager,
    private val backgroundManager: LocalBackgroundManager,
    private val thumbnailManager: LocalEpisodeThumbnailManager,
    // AM (SYNC) -->
    private val syncPreferences: SyncPreferences,
    // <-- AM (SYNC)
    // AM --> (CAST)
    internal val castManager: CastManager,
    private val videoInformation: VideoInformation,
    // <-- AM (CAST)
    // AM (RECENT_EPISODE_POSITIONS_PERSISTED) -->
    private val recentPositionManager: RecentPositionManager,
    // <-- AM (RECENT_EPISODE_POSITIONS_PERSISTED)
    // AM (EXTERNAL_FOLDER_GRANT) -->
    // Registering a granted folder as a local source entry is the whole point of
    // the grant, so these are the local source's own two persistence steps - the
    // same ones a library refresh uses - rather than anything player-specific.
    private val storagePreferences: StoragePreferences,
    private val localSourceFileSystem: LocalSourceFileSystem,
    private val networkToLocalAnime: NetworkToLocalAnime,
    private val updateAnimeFromRemote: UpdateAnimeFromRemote,
    // <-- AM (EXTERNAL_FOLDER_GRANT)
) : ViewModel() {

    @AssistedFactory
    @ViewModelAssistedFactoryKey(PlayerViewModel::class)
    @ContributesIntoMap(AppScope::class)
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): PlayerViewModel {
            return create(extras.createSavedStateHandle())
        }

        fun create(@Assisted savedState: SavedStateHandle): PlayerViewModel
    }

    val videoOutput = if (decoderPreferences.gpuNext.get()) "gpu-next" else "gpu"

    // AM (SYNCHRONOUS_HOLDER_LOOKUP_FIX) -->
    // Check the same-process holder synchronously before constructing a new
    // MPVPlayer at all - see PlayerMediaHolder's class doc comment for the full
    // reasoning. If a live holder already has an adopted (canonical) player, this
    // reuses that exact object instead of building a brand-new native mpv context
    // that bindToService()'s adopt() call would just discard as an orphan moments
    // later. Falls back to constructing a genuinely new MPVPlayer, exactly as
    // before, whenever no live holder/adopted player exists yet - a true fresh
    // session, where there's nothing to reuse.
    private val reusableHolder = PlayerMediaHolder.current?.takeIf { it.hasAdoptedPlayer }
    private var _player = reusableHolder?.player ?: mpvFactory.create(videoOutput, audioOnly = false)
    // AM (REUSED_PLAYER_SYNC_FIX) -->
    // Exposed for PlayerActivity.onNewIntent() to check: this fresh ViewModel's
    // own local bookkeeping (currentPlaylist, etc.) starts empty regardless of
    // whether the underlying player object was reused - needsInit() still
    // correctly says "this ViewModel needs initializing" in that case. But if the
    // reused player's own holder already reports the same target anime/episode,
    // the actual video content is already correct and playing - only the DB-
    // derived bookkeeping needs syncing, not a full mpv reload. See
    // syncSessionStateFromDb().
    // AM (REUSED_PLAYER_TARGET_MISMATCH_FIX) -->
    // var, not val: init() below can correct this to false once the actual
    // target anime/episode is known and turns out not to match what was reused -
    // see that fix for why.
    var wasPlayerReusedFromLiveHolder = reusableHolder != null
    // <-- AM (REUSED_PLAYER_TARGET_MISMATCH_FIX)
    // <-- AM (REUSED_PLAYER_SYNC_FIX)
    // <-- AM (SYNCHRONOUS_HOLDER_LOOKUP_FIX)
    val player get() = _player
    val mpv get() = _player.mpv

    // AM (SEAMLESS_QUALITY_SWITCH) -->
    inner class QualitySwitch(
        val player: MPVPlayer,
        val video: Video,
        val episodeId: Long?,
        var syncPosition: Double,
        val previousQualityIndex: Pair<Int, Int>,
        val previousVideo: Video?,
        // AM (PREPARED_EPISODE_SWITCH) -->
        /**
         * True when this prepares a DIFFERENT episode rather than another
         * quality of the one playing.
         *
         * [syncPosition] then means "where the new episode resumes", not "the
         * timestamp at which the two files must meet": there is no shared
         * timeline to line up, so the swap happens the moment the incoming
         * instance is ready and the outgoing one's position is irrelevant.
         */
        val resumeOnly: Boolean = false,
        // <-- AM (PREPARED_EPISODE_SWITCH)
    ) {
        // AM (PREPARED_EPISODE_SWITCH) -->
        /**
         * Whether this load went through ClipPlayback rather than a plain
         * loadfile, which decides whether [clipPlayback]'s gate has anything to
         * say about readiness.
         *
         * ClipPlayback sets videoReady only inside its OWN load (see
         * awaitStreamsOpen), so for a plain loadfile isReady is false for the
         * life of the switch - and it was part of the readiness condition
         * regardless, which is why an ordinary quality switch could not satisfy
         * it. It also decides whether the clip may drive the pause state after
         * promotion, since applyPlaybackState() forces pause while videoReady
         * is false.
         */
        var clipLoad: Boolean = false
        // <-- AM (PREPARED_EPISODE_SWITCH)
        val surfaceAttached = MutableStateFlow(false)
        val clipPlayback = ClipPlayback(
            video = player,
            // AM (COMPANION_BUILT_AHEAD)
            audioFactory = { takeCompanion() },
            onEntryEnded = { eofReached(true, combinedTimelineEnded = true) },
            // AM (A_AN_ENTRY_ENDS_WITH_ITS_SHORTER_STREAM)
            onTimelineReady = { publishClipDuration() },
            // AM (A_AN_ENTRY_WITH_NO_SOUND_HAS_NOT_LOADED)
            onAudioLoadFailed = { audioStreamFailed() },
            // AM (A_PAIRS_BUFFER_IS_BOTH_HALVES)
            onBufferChanged = { publishBufferSignals() },
        )
        var attempts = 0
        var fileLoaded = false

        // AM (A_CLEAN_FRAME_IS_THE_READINESS) -->
        /**
         * Whether mpv has completed its playback restart for this file.
         *
         * MPV_EVENT_PLAYBACK_RESTART is "the seek finished and a correct frame
         * is ready to display". video-params/w, which this used to be judged
         * by, only says the decoder has reported dimensions - true of the first
         * frame it emits, which after an hr-seek to a resume point is a frame
         * still being reconstructed from its keyframe. Promoting on that put
         * half-decoded macroblocks on screen for the opening moment of every
         * switch.
         */
        var restarted = false
        // <-- AM (A_CLEAN_FRAME_IS_THE_READINESS)
    }

    private val _qualitySwitch = MutableStateFlow<QualitySwitch?>(null)
    val qualitySwitch = _qualitySwitch.asStateFlow()
    private var qualitySwitchJob: Job? = null

    private fun qualityProxyOwner(player: MPVPlayer): String =
        "player-${System.identityHashCode(player)}"

    // AM (ADAPTIVE_TIMELINE) -->
    /**
     * Owner names of the extra proxy registrations a timeline load makes, one
     * per rendition past the one being played directly.
     *
     * Each part of the timeline is its own upstream, so each needs a
     * registration of its own: registering them under the player's single owner
     * would make every part replace the one before it, and the timeline would
     * be left pointing at dead keys.
     */
    private val timelineProxyOwners = mutableSetOf<String>()

    private fun timelineProxyOwner(player: MPVPlayer, index: Int): String =
        "${qualityProxyOwner(player)}-timeline$index"
    // <-- AM (ADAPTIVE_TIMELINE)

    /** Drops every proxy registration [player] holds. */
    private fun releaseProxyOwner(player: MPVPlayer) {
        MediaProxyServer.releaseOwner(qualityProxyOwner(player))
        // AM (A_PAIRS_AUDIO_IS_CACHED_TOO): and its pair's audio half, which is
        // registered under an owner of its own - see cacheableAudioUrl.
        MediaProxyServer.releaseOwner(ClipVideoResolver.audioOwner(qualityProxyOwner(player)))
        // AM (ADAPTIVE_TIMELINE): only this player's own timeline parts. They
        // used to all be dropped here whatever player was being released, which
        // killed the URLs a RUNNING timeline was still pointing at.
        val timelinePrefix = "${qualityProxyOwner(player)}-timeline"
        timelineProxyOwners.filter { it.startsWith(timelinePrefix) }.forEach {
            MediaProxyServer.releaseOwner(it)
            timelineProxyOwners.remove(it)
        }
        if (player == this.player) {
            timelineActive = false
            timelineParts = emptyList()
            // AM (ADAPTIVE_QUALITY): the content keys outlive the registrations,
            // so they have to be dropped here too or the next timeline starts
            // with the previous episode's renditions as its candidates.
            timelineRenditions = emptyList()
            timelineSwitchNote = null
            timelineAheadJob?.cancel()
            timelineAheadJob = null
            MediaProxyServer.cancelFetchAhead()
        }
    }
    // <-- AM (SEAMLESS_QUALITY_SWITCH)

    // AM (CLIP_PLAYBACK) -->
    /**
     * This session's playback, as the same unit the browse feed plays entries
     * with - see ClipPlayback, which owns the loop, the clip buffer, the
     * separate audio stream and the gate that keeps the two in step.
     *
     * The video instance is this session's own, not one of its making: it is
     * the object PlayerMediaHolder adopted and MediaSession, PIP, background
     * playback, position tracking and cast all read. The companion audio
     * instance is built on demand and only for an entry that has a separate
     * stream, so an ordinary episode costs nothing.
     *
     * A getter over _player rather than a stored instance: the player itself
     * can be replaced mid-session (see the reuse and reinit paths above), and
     * a ClipPlayback holding the previous one would drive an instance nothing
     * else is reading any more.
     */
    // AM (POOLED_PLAYER_INSTANCES) -->
    /**
     * The session's instance pool, once there is a session to hold it.
     *
     * Null only before this view model has bound to a holder, which is also
     * before anything it lends instances to can run - the quality switch below
     * needs a holder to promote through at all. Callers fall back to building
     * an instance directly in that window rather than standing up a pool whose
     * lifetime nothing owns.
     */
    private val instancePool: MpvInstancePool?
        get() = mediaHolder?.instancePool { MpvInstancePool(mpvFactory, videoOutput) }
    // <-- AM (POOLED_PLAYER_INSTANCES)

    // AM (A_LOOPING_IS_THE_USERS_CALL) -->
    /**
     * Whether the player repeats what it is playing. Off until the viewer says
     * otherwise, and then for the rest of the session - across episodes and
     * across quality switches, the way auto-play persists once set.
     *
     * AM (A_A_LOOP_IS_A_BUTTON_NOT_A_PROPERTY): nothing about the entry feeds
     * into it. Two earlier versions of this let the content decide and both
     * produced an episode that could not be made to advance: first any entry
     * with a separate audio stream looped because it HAD two streams, then any
     * entry whose listing carried a loops flag looped because the listing said
     * so. A source describing its clip as a loop is describing how it was cut,
     * not asking the player to never move on, and the feed - the surface those
     * entries are meant to repeat in - prepares its own cards with looping on
     * regardless of this.
     */
    private var loopEnabled: Boolean = false

    private val loopCurrentEntry: Boolean get() = loopEnabled

    /**
     * Flips the loop for what is playing and for everything after it.
     *
     * Applied to the live playback as well as recorded, so it takes effect on
     * the entry in hand rather than at the next load.
     */
    private fun toggleLoop() {
        val enabled = !loopEnabled
        loopEnabled = enabled
        _clipPlayback?.setLoopEnabled(enabled)
        updateUiData {
            it.copy(
                playerUpdate = PlayerUpdates.ShowTextResource(
                    if (enabled) AMMR.strings.am_player_loop_on else AMMR.strings.am_player_loop_off,
                ),
            )
        }
    }
    // <-- AM (A_LOOPING_IS_THE_USERS_CALL)

    private var _clipPlayback: ClipPlayback? = null
    private val clipPlayback: ClipPlayback
        get() = _clipPlayback?.takeIf { it.video === _player }
            ?: ClipPlayback(
                video = _player,
                // AM (COMPANION_BUILT_AHEAD)
                audioFactory = { takeCompanion() },
                onEntryEnded = { eofReached(true, combinedTimelineEnded = true) },
                // AM (A_AN_ENTRY_ENDS_WITH_ITS_SHORTER_STREAM)
                onTimelineReady = { publishClipDuration() },
                // AM (A_AN_ENTRY_WITH_NO_SOUND_HAS_NOT_LOADED)
                onAudioLoadFailed = { audioStreamFailed() },
                // AM (A_PAIRS_BUFFER_IS_BOTH_HALVES)
                onBufferChanged = { publishBufferSignals() },
            )
                .also {
                    _clipPlayback?.releaseCompanion()
                    _clipPlayback = it
                    mediaHolder?.setClipPlayback(it)
                }
    // <-- AM (CLIP_PLAYBACK)

    // AM (COMPANION_BUILT_AHEAD) -->
    /**
     * An audio instance built ahead of the pair that will need it.
     *
     * A pair's companion was created at its load, on the main thread, inside
     * the wait for the first frame: the config files written, mpv created and
     * initialised, every option set - for each entry, since each new clip
     * session brings its own. None of that depends on the file, so it is done
     * here, off the main thread, while the entry before is still playing.
     *
     * Not cancelled with the view model: a creation in flight cannot be
     * stopped part way, so its result is released once it lands instead.
     */
    private var spareCompanion: Deferred<MPVPlayer>? = null

    private val companionBuilder = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun buildSpareCompanion() {
        if (spareCompanion != null) return
        spareCompanion = companionBuilder.async { mpvFactory.create(videoOutput, audioOnly = true) }
    }

    /**
     * The spare when there is one, waiting for it if it is still being built -
     * never slower than building one here, which is the fallback.
     */
    private fun takeCompanion(): MPVPlayer {
        val spare = spareCompanion
        spareCompanion = null
        val built = spare?.let {
            runCatching { runBlocking { it.await() } }.getOrNull()
        }
        return built ?: mpvFactory.create(videoOutput, audioOnly = true)
    }

    private fun releaseSpareCompanion() {
        val spare = spareCompanion ?: return
        spareCompanion = null
        companionBuilder.launch { runCatching { spare.await() }.getOrNull()?.release() }
    }
    // <-- AM (COMPANION_BUILT_AHEAD)

    // Prefs
    private val reduceMotion = playerPreferences.reduceMotion.get()
    private val playerTimeToDisappearMs = playerPreferences.playerTimeToDisappear.get()
    private val swapVolumeAndBrightness = gesturePreferences.swapVolumeBrightness.get()
    private val boostCap = audioPreferences.volumeBoostCap.get()
    private val displayVolumeAsPercentage = playerPreferences.displayVolPer.get()
    private val showLoadingCircle = playerPreferences.showLoadingCircle.get()
    private val invertDuration = playerPreferences.invertDuration.get()
    private val smoothSeeking = gesturePreferences.playerSmoothSeek.get()
    private val showChapterIndicator = playerPreferences.showCurrentChapter.get()
    private val enableCast = playerPreferences.enableCast.get()

    private val aniSkipEnabled = playerPreferences.aniSkipEnabled.get()
    private val disableAniSkipOnChapters = playerPreferences.disableAniSkipOnChapters.get()
    private val introSkipEnabled = playerPreferences.enableSkipIntro.get()
    private val autoSkip = playerPreferences.autoSkipIntro.get()
    private val netflixStyle = playerPreferences.enableNetflixStyleIntroSkip.get()
    private val defaultWaitingTime = playerPreferences.waitingTimeIntroSkip.get()
    // AM (CONTROL_BINDINGS) -->
    // Collected rather than read once at construction: the layout is editable from a
    // surface that is itself a player, so a binding changed there has to take effect
    // without the player being torn down and rebuilt first.
    private val controlLayout = controlBindingPreferences.layout(ControlSurface.Player)
        .stateIn(viewModelScope)
    // <-- AM (CONTROL_BINDINGS)
    private val doubleTapToSeekDuration = gesturePreferences.skipLengthPreference.get()
    private val showSeekBar = gesturePreferences.showSeekBar.get()
    private val pipEpisodeToasts = playerPreferences.pipEpisodeToasts.get()
    private val downloadAheadAmount = downloadPreferences.autoDownloadWhileWatching.get()
    private val progress = playerPreferences.progressPreference.get()
    private val castProxy = playerPreferences.castProxy.get()
    private val castProxyPort = playerPreferences.castProxyPort.get().toInt()

    private val fontExtensionRegex = Regex($$""".*\.[ot]tf$""")
    private val maxVolume = audioManager.getMaxVolume()
    private val screenAspectRatio: Double by lazy {
        val metrics = context.resources.displayMetrics
        metrics.widthPixels.toDouble() / metrics.heightPixels.toDouble()
    }

    private val _stateData = MutableStateFlow(
        PlayerStateData(
            maxVolume = maxVolume,
        ),
    )
    val stateData = _stateData.asStateFlow()
    private val _uiData = MutableStateFlow(
        PlayerUiData(
            reduceMotion = reduceMotion,
            playerTimeToDisappearMs = playerTimeToDisappearMs,
            swapVolumeAndBrightness = swapVolumeAndBrightness,
            boostCap = boostCap,
            displayVolumeAsPercentage = displayVolumeAsPercentage,
            showLoadingCircle = showLoadingCircle,
            invertDuration = invertDuration,
            smoothSeeking = smoothSeeking,
            showChapterIndicator = showChapterIndicator,
            enableCast = enableCast,
        ),
    )
    val uiData = _uiData.asStateFlow()
    private val _playbackData = MutableStateFlow(
        PlayerPlaybackData(
            currentVolume = if (playerPreferences.rememberPlayerVolume.get()) {
                playerPreferences.playerVolumeValue.get().takeUnless { it == -1 }
                    ?: audioManager.getVolume()
            } else {
                audioManager.getVolume()
            },
            currentBrightness = if (playerPreferences.rememberPlayerBrightness.get()) {
                playerPreferences.playerBrightnessValue.get()
            } else {
                WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            },
        ),
    )
    val playbackData = _playbackData.asStateFlow()
    private val _castUiData = MutableStateFlow(
        CastUiData(
            invertDurationTimer = invertDuration,
            showChapterIndicator = showChapterIndicator,
        ),
    )
    val castUiData = _castUiData.asStateFlow()

    private val _aspectRatio = MutableStateFlow<Double?>(null)
    val aspectRatio = _aspectRatio.asStateFlow()

    // AM (DUMMY_PIP_REAL_VIDEO_RECT) -->
    // Where mpv is ACTUALLY drawing the video inside the surface right now,
    // straight from its own osd-dimensions rather than derived from the video's
    // dimensions. The dummy pip's entry/exit morph needs this rect to scale the
    // right thing, and every derivation of it is wrong in cases that ship:
    // video-params/w,h are STORAGE dimensions (anamorphic content is drawn at a
    // different shape), rotation metadata turns the rect on its side, and the
    // Crop/Stretch aspect modes set panscan/video-aspect-override so the drawn
    // rect is not the video's aspect at all. mpv already knows the answer after
    // applying all of it, so nothing here recomputes it.
    // <-- AM (DUMMY_PIP_REAL_VIDEO_RECT)
    private val _videoOutputRect = MutableStateFlow<VideoOutputRect?>(null)
    val videoOutputRect = _videoOutputRect.asStateFlow()

    private val _eventFlow = MutableSharedFlow<Event>()
    val eventFlow = _eventFlow.asSharedFlow()

    private var httpServer: HttpServer? = null
    private var timerJob: Job? = null
    private var getHosterVideoLinksJob: Job? = null
    private var episodeToDownload: Download? = null
    private var currentHosterList: List<Hoster>? = null
    private var thumbnailFetchJob: Job? = null
    private val thumbnailTileCache =
        object : LinkedHashMap<Int, Bitmap>(4, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Bitmap>?) = size > 3
        }

    // AM (PREFETCH_FOLLOWS_THE_QUEUE) -->
    // These four live ABOVE init deliberately. Kotlin runs property
    // initializers and init blocks in declaration order, and observeNextEpisode()
    // below starts a collector that reaches prefetchEpisode() as soon as
    // stateData emits - which happened before the initializers further down the
    // file had run, so prefetchAttempt was still null and clearPrefetch() threw
    // NPE on setValue. Declared here, they are initialized before anything in
    // init can observe them. Anything else the prefetch holds as state belongs
    // here too, for the same reason.

    // AM (RESOLVED_EPISODES_KEPT) -->
    /**
     * Completed resolves by episode id, newest last, subject to
     * [PREFETCH_TTL_MS].
     *
     * Was a single slot holding only the NEXT episode, dropped the moment a load
     * took it. Going forward was therefore instant and going BACK re-ran the
     * whole source -> hoster -> extractor chain before mpv saw a byte, even
     * though the bytes themselves were still in the media cache: the wait was
     * never the data, it was re-deriving how to reach it. Keeping the last few
     * resolves makes stepping back and forth across a queue cost nothing, since
     * a resolve is exactly what both directions need and it is the same object
     * the prefetch path already short-circuits on.
     *
     * AM (A_RESOLVE_LASTS_AS_LONG_AS_ITS_QUEUE_ROW): two prune triggers, and no
     * others. [PREFETCH_TTL_MS] decides whether an entry is still usable, which
     * is what keeps a hoster's time-limited url from being replayed into a 403,
     * and leaving the queue is what makes one pointless.
     *
     * It used to be a bounded, access-ordered map as well, capped at a few
     * slots. That was a third trigger with no basis: a resolve is a few hundred
     * bytes of text, it is not governed by the media cache's ceiling, and
     * discarding one that had neither expired nor left the queue meant stepping
     * back across a handful of episodes paid for a fresh round trip against
     * links that were still perfectly good.
     */
    private val resolvedEpisodes = mutableMapOf<Long, PrefetchedEpisode>()

    /** Every access goes through this lock - the prefetch loop runs on IO while
     * episode changes come off the main thread. */
    private fun rememberResolved(resolved: PrefetchedEpisode) {
        synchronized(resolvedEpisodes) { resolvedEpisodes[resolved.episodeId] = resolved }
    }

    /**
     * Stores the playing episode's own resolve before a change clears it.
     *
     * Skipped unless every part of the instant path is present: an episode id, a
     * hoster list, a selection pointing at a READY hoster, and a video at that
     * index. A partial record would be worse than none - the load path checks
     * identity, not validity, so anything stored here is taken as ready to use.
     */
    private fun rememberOutgoingResolve() {
        val state = stateData.value
        val episodeId = state.currentEpisode?.id ?: return
        val hosterList = state.hosterList.takeIf { it.isNotEmpty() } ?: return
        val hosterState = state.hosterState
        val (hosterIndex, videoIndex) = uiData.value.selectedHosterVideoIndex
        if (hosterIndex < 0 || videoIndex < 0) return
        val ready = hosterState.getOrNull(hosterIndex) as? HosterState.Ready ?: return
        if (ready.videoList.getOrNull(videoIndex) == null) return
        rememberResolved(
            PrefetchedEpisode(
                episodeId = episodeId,
                hosterList = hosterList,
                hosterState = hosterState,
                selectedIndex = Pair(hosterIndex, videoIndex),
                fetchedAt = currentResolvedAt.takeIf { it > 0L } ?: System.currentTimeMillis(),
            ),
        )
    }

    /**
     * When the episode now playing was resolved, carried so that leaving it can
     * record it under its real age rather than a fresh one - a url that was
     * issued four minutes ago has a minute of [PREFETCH_TTL_MS] left, not five.
     */
    private var currentResolvedAt: Long = 0L
    // <-- AM (RESOLVED_EPISODES_KEPT)

    /** The loop keeping [prefetchEpisodeId] resolved - see observeNextEpisode(). */
    private var prefetchJob: Job? = null

    /** The episode [prefetchJob] is currently keeping resolved. */
    private var prefetchEpisodeId: Long? = null

    /**
     * The resolve currently in flight, so a transition can JOIN it instead of
     * racing it.
     *
     * Without this there was only the finished result: [prefetchedFor] returned
     * null while the walk was still running, so loadEpisode took the normal path
     * and started the same three round trips against the same hosters while the
     * prefetch kept going beside it. A prefetch that was nearly done at the
     * transition contributed nothing and doubled the requests - and because the
     * only log line is in resolvePrefetch's catch, that case was silent.
     */
    private val prefetchAttempt = MutableStateFlow<Deferred<PrefetchedEpisode?>?>(null)
    // <-- AM (PREFETCH_FOLLOWS_THE_QUEUE)

    init {
        viewModelScope.launchIO {
            getCustomButtons.subscribeAll().collectLatest { buttons ->
                setupCustomButtons(buttons)
            }
        }

        viewModelScope.launchIO {
            subtitlePreferences.subtitleSystemFonts.changes().collectLatest { fonts ->
                updateUiData { it.copy(fontList = fetchFonts(fonts)) }
            }
        }

        // AM (SHUFFLE_FOLLOWS_SEED) -->
        observeShuffleSeed()
        // <-- AM (SHUFFLE_FOLLOWS_SEED)

        // AM (WATCHED_GOES_NEXT) -->
        // The episode on screen goes next in its source's download line. A
        // download of it reads the bytes this player has already fetched rather
        // than fetching them again - which only helps if it runs while those
        // bytes are still held; queued behind others, it waited its turn and
        // by then they could be gone. Keyed on the current episode alone, so
        // every way of arriving at an episode counts once.
        viewModelScope.launchIO {
            stateData.map { it.currentEpisode?.id }
                .distinctUntilChanged()
                .filterNotNull()
                .collect { downloadManager.putNextInLine(it) }
        }
        // <-- AM (WATCHED_GOES_NEXT)

        // AM (PLAYBACK_QUEUE)
        observeQueue()
        // AM (A_QUEUED_ENTRY_IS_WATCHED_NOT_SNAPSHOTTED)
        observePlaylistEntries()
        // AM (PLAYLIST_SWIPE_ACTIONS)
        observePlaylistDownloads()
        // AM (PREFETCH_FOLLOWS_THE_QUEUE)
        observeNextEpisode()
    }

    // AM (PLAYLIST_SEARCH_SCOPE) -->
    // There is deliberately no collector on PlaylistSearchScope. Every way a
    // search gets submitted is followed by starting an episode - from the
    // dialog that is changeEpisode(), from the entry list it is session setup -
    // and both build the playlist from the submitted query themselves. A
    // collector added nothing except a second writer racing them, and it also
    // meant submitting for one entry rebuilt a different entry's playlist
    // unscoped, because queryFor() returned empty for the one still playing.
    // <-- AM (PLAYLIST_SEARCH_SCOPE)

    // AM (SHUFFLE_FOLLOWS_SEED) -->
    /**
     * Keeps the playlist's order following the stored shuffle seed.
     *
     * currentPlaylist has one writer, setupEpisodeList, and it runs when a
     * session starts. Sessions here are service-owned and outlive the player
     * UI, so toggling shuffle from the entry screen while something is playing
     * changed the list - which recomputes from state - and left the playlist
     * built before the toggle. Play order kept following the old order for the
     * rest of the session.
     *
     * Compared against the seed the playlist was actually built with rather
     * than by dropping the first emission: changes() replays the current value
     * on subscribe, and a count-based skip would break the moment this
     * resubscribes or the session changes anime.
     */
    private fun observeShuffleSeed() {
        viewModelScope.launchIO {
            stateData
                .map { it.currentAnime?.id }
                .distinctUntilChanged()
                .collectLatest { animeId ->
                    if (animeId == null) return@collectLatest
                    episodeShufflePreferences.seed(animeId).changes().collectLatest { seed ->
                        if (seed != stateData.value.playlistShuffleSeed) {
                            rebuildPlaylistPreservingCurrent()
                        }
                    }
                }
        }
    }

    /**
     * Rebuilds the playlist under the episode that is playing. Nothing about
     * playback is touched - only which episode comes next changes, so the
     * index is re-anchored on the current episode's id rather than kept.
     */
    private suspend fun rebuildPlaylistPreservingCurrent() {
        val anime = stateData.value.currentAnime ?: return
        val playing = stateData.value.currentEpisode ?: return
        setupEpisodeList(anime)
        // AM (CONTENT_AGNOSTIC_SESSION) -->
        val queue = playbackQueue ?: return
        val playingId = playing.id ?: return
        val index = queue.indexOf(SessionKey.Library(animeId = anime.id, episodeId = playingId))
        if (index == -1) return
        updateStateData {
            it.copy(
                currentPlaylistIndex = index,
                hasPreviousEpisode = queue.hasPrevious(index),
                hasNextEpisode = queue.hasNext(index),
            )
        }
        // <-- AM (CONTENT_AGNOSTIC_SESSION)
    }
    // <-- AM (SHUFFLE_FOLLOWS_SEED)

    // AM (SERVICE_OWNED_PLAYER) -->
    // player/mpv are backed by a mutable field instead of a fixed val, so bindToService()
    // can swap this instance over to the Service's canonical player on the dedup path below -
    // without that, `player`/`mpv` would have stayed pointed at an orphaned, released instance
    // for this ViewModel's entire lifetime whenever a duplicate Activity instance got created
    // (the exact notification-relaunch bug this whole refactor exists to fix).
    private var playerFlowsJob: Job? = null
    private val _playerReady = MutableStateFlow(false)
    val playerReady = _playerReady.asStateFlow()

    // AM (DUPLICATE_ACTIVITY_REINIT_FIX) -->
    // Kept so needsInit() (called from PlayerActivity.onNewIntent, well before this
    // synchronously-later bindToService call in a duplicate-instance reopen) can check
    // whether the Service already has a live session for the requested anime/episode -
    // see needsInit() below for why that matters.
    private var mediaHolder: PlayerMediaHolder? = null
    // <-- AM (DUPLICATE_ACTIVITY_REINIT_FIX)

    /** Called once PlayerActivity's Service connection delivers a live PlayerMediaHolder. */
    fun bindToService(holder: PlayerMediaHolder) {
        mediaHolder = holder
        // AM (SERVICE_OWNED_VIEWMODEL) -->
        // Mirrors adopt(player) just below, one level up: a cold-started instance
        // built its own PlayerViewModel directly (see that property's own removal
        // notes in PlayerActivity), since no holder existed yet to reuse one from.
        // Registers it now that a holder genuinely exists - a no-op if some other
        // instance's ViewModel already got here first (adoptViewModel() only
        // accepts the first one, same as adopt() already does for the player).
        holder.adoptViewModel(this)
        // <-- AM (SERVICE_OWNED_VIEWMODEL)
        // AM (MEDIA_SESSION_UNIFIED_CALLBACK) -->
        // Was setupMediaSessionCallback() in PlayerActivity, swapped away to a
        // separate, simplified fallback implementation whenever no Activity was
        // considered "live" - see buildMediaSessionCallback()'s own doc comment
        // for why that swap (and the fallback it swapped to) is gone entirely now.
        // Installed once, here, the first time this persistent ViewModel binds -
        // never needs reinstalling on Activity onStart()/onStop() the way the old
        // per-instance callback did, since this callback closes over `this`, the
        // same persistent object regardless of which (or whether any) Activity
        // instance is currently attached. A later reattach's own bindToService()
        // call rebuilding an equivalent callback is harmless, redundant work, not
        // incorrect - ensureMediaSession() just re-registers it.
        holder.ensureMediaSession(context, buildMediaSessionCallback()).apply {
            setPlaybackState(
                PlaybackState.Builder()
                    .setActions(
                        PlaybackState.ACTION_PLAY or
                            PlaybackState.ACTION_PAUSE or
                            PlaybackState.ACTION_STOP or
                            PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                            PlaybackState.ACTION_SKIP_TO_NEXT,
                    )
                    .build(),
            )
            isActive = true
        }
        // <-- AM (MEDIA_SESSION_UNIFIED_CALLBACK)
        // AM (AUDIO_FOCUS_ORPHAN_FIX) -->
        // Checked BEFORE adopt() - see PlayerMediaHolder.hasAdoptedPlayer's doc
        // comment for why the ordering matters here.
        val isFirstEverAdoption = !holder.hasAdoptedPlayer
        // <-- AM (AUDIO_FOCUS_ORPHAN_FIX)
        val resolvedPlayer = holder.adopt(player)
        if (resolvedPlayer !== player) {
            // This instance built its own player, but the Service already had one
            // adopted from an earlier instance (e.g. a duplicate Activity spun up by
            // the notification's forced FLAG_ACTIVITY_NEW_TASK). Release our own
            // before it leaks, and switch this instance over to the canonical one -
            // wirePlayerFlows() below runs against whichever player we land on, so
            // nothing ends up wired to the one we're about to discard.
            val orphaned = player
            _player = resolvedPlayer
            orphaned.release()
            logcat(LogPriority.WARN) {
                "PlayerViewModel.bindToService: released orphaned player ($orphaned), " +
                    "switched to holder's canonical player ($resolvedPlayer)"
            }
        } else {
            logcat { "PlayerViewModel.bindToService: holder adopted this player ($player)" }
            // AM (AUDIO_FOCUS_ORPHAN_FIX) -->
            // Only request audio focus for a genuinely first-ever adoption - see
            // MPVPlayer.requestAudioFocus()'s doc comment for the full reasoning. An
            // already-canonical player being reconfirmed here (isFirstEverAdoption
            // false, but still resolvedPlayer === player because there was nothing
            // to discard) already holds focus from when it was originally
            // constructed and must not request it again.
            if (isFirstEverAdoption) {
                player.requestAudioFocus()
            }
            // <-- AM (AUDIO_FOCUS_ORPHAN_FIX)
        }
        holder.setClipPlayback(clipPlayback)
        wirePlayerFlows()
        syncHolderSessionState()
        _playerReady.value = true
    }

    // AM (MEDIA_SESSION_UNIFIED_CALLBACK) -->
    /**
     * Was PlayerActivity.setupMediaSessionCallback()'s inner `callback` object,
     * then this view model's own buildMediaSessionCallback(). The callback
     * itself now lives in MediaSessionTarget.kt and this is the half that was
     * ever specific to the player: which of this session's methods each
     * transport control reaches.
     *
     * AM (SESSION_OWNS_ITS_CONTROLS): the callback used to be an anonymous
     * object closing over `this`, which is what made a PlayerViewModel the only
     * thing able to install one - and the browse feed, which has no view model,
     * unable to answer a notification's buttons at all. Nothing about the
     * callback needed a view model; it needed something that owns playback.
     *
     * Still the only callback this app installs, and still built over the same
     * persistent, Service-owned object regardless of whether any Activity is
     * attached - PlayerMediaHolder's separate fallbackCallback and everything
     * that existed to swap to it remains gone.
     */
    private val mediaSessionTarget = object : MediaSessionTarget {
        override fun play() = unpause()

        override fun pause() = this@PlayerViewModel.pause()

        override fun togglePause() = pauseUnpause()

        override fun seekStep(forward: Boolean) = if (forward) rightSeek() else leftSeek()

        override fun stepItem(next: Boolean) = nextEpisode(next = next)

        override fun keypress(code: String) {
            mpvCommand("keypress", code)
        }

        override fun stopSession() {
            // AM (MEDIASESSION_STOP_SAFETY_FIX) -->
            // An external "stop" transport command (Bluetooth/AVRCP, a system
            // media widget, etc.) reaching this callback is meant to behave
            // like the notification's own Stop button - pause, stop the
            // Service, and end the session for real. context.stopService()
            // works identically via Application context, no Activity needed.
            // finish() on a specific Activity instance is replaced by
            // Event.Finish, per this class's own doc comment.
            // <-- AM (MEDIASESSION_STOP_SAFETY_FIX)
            this@PlayerViewModel.pause()
            context.stopService(PlayerBackgroundPlaybackService.newIntent(context))
            viewModelScope.launch { _eventFlow.emit(Event.Finish) }
        }
    }

    fun buildMediaSessionCallback(): MediaSession.Callback =
        mediaSessionCallbackFor(mediaSessionTarget, controlBindingPreferences)
    // <-- AM (MEDIA_SESSION_UNIFIED_CALLBACK)

    // AM (DUPLICATE_ACTIVITY_REINIT_FIX) -->
    // Publishes this instance's current anime/episode onto the holder so a LATER
    // duplicate instance's needsInit() call can recognize "this exact session is
    // already live" instead of reloading. Called both here (once the holder is known -
    // covers the case where binding finishes after the anime/episode are already set)
    // and from setupEpisode() (every episode switch, not just the initial one - without
    // that, needsInit() would keep matching whatever episode the session originally
    // started on, long after playback has moved past it).
    //
    // AM (MEDIASESSION_SINGLE_WRITER_FIX) -->
    // Also publishes animeTitle/episodeTitle now, not just the ids - this is THE single
    // choke point for every episode switch, live-Activity or not, so it's the correct
    // (and only) place to keep the holder's title fields current. PlayerMediaHolder's own
    // periodic timer and artwork flow are now the sole writers of MediaSession
    // metadata/notification text (see their own MEDIASESSION_SINGLE_WRITER_FIX comments) -
    // this function feeding them fresh titles the instant a switch happens, regardless of
    // whether an Activity exists to notice, is what replaces the several separate
    // Activity-side pushes that used to race against them.
    private fun syncHolderSessionState() {
        val anime = stateData.value.currentAnime ?: return
        val episode = stateData.value.currentEpisode ?: return
        // AM (SHARED_SESSION_SYNC_FIX) -->
        // Was its own separate mediaHolder?.updateState { it.copy(...) } call, built
        // independently from - and once genuinely out of sync with - the equivalent
        // call in PlayerMediaHolder's own performBackgroundSkipLoad(). Both now go
        // through PlayerMediaHolder.syncSessionState() (see its own doc comment) -
        // one place both paths write these fields from, not two.
        //
        // episode.id is nullable here specifically because currentEpisode is the
        // legacy eu.kanade.tachiyomi.data.database.models.Episode type (a
        // pre-insertion DB entity can genuinely lack an id) - the domain Episode
        // type the background path uses doesn't have this nullability at all. A
        // real, currently-playing episode should always have one; bailing out
        // rather than force-unwrapping if it somehow doesn't.
        // <-- AM (SHARED_SESSION_SYNC_FIX)
        val episodeId = episode.id ?: return
        // AM (MERGED_NOTIFICATION_ARTWORK_FIX) -->
        // The artwork fallback follows the EPISODE's owner, not the library
        // entry: on a merged entry currentAnime is the MergedSource parent, so
        // every episode of every child fell back to the parent's cover - one
        // image for the whole playlist, which is exactly what the cover-as-
        // thumbnail complaint was. currentEpisodeAnime is the child the playing
        // episode actually came from (see its own doc comment - thumbnails are
        // named there as one of the things that must read it), so its cover is
        // the right stand-in when the episode has no thumbnail of its own.
        // Titles deliberately stay on the parent: the notification names the
        // library entry the user started, not the child source behind it.
        // <-- AM (MERGED_NOTIFICATION_ARTWORK_FIX)
        val episodeAnime = stateData.value.currentEpisodeAnime ?: anime
        // AM (PLAYLIST_SOURCE_IDENTITY) -->
        // The entry this episode was queued AS, which keeps the rule above
        // intact - a merged entry's episodes still name the parent - while a
        // queued episode of ANOTHER entry names that entry rather than the one
        // the session happened to open on.
        val entryTitle = stateData.value.playlistQueuedEntryByEpisodeId[episodeId]?.title ?: anime.title
        // <-- AM (PLAYLIST_SOURCE_IDENTITY)
        // AM (ONE_DEFINITION_OF_THE_RESUME_POINT) -->
        // Where this episode is ABOUT to resume, so the seekbar and the
        // notification show that from the start of the switch rather than 0
        // until the first tick - which with hoster resolution in between is a
        // second or two of the bar sitting at the beginning and then jumping.
        //
        // Peeked, never consumed: the load that follows is what consumes the
        // temp row, and taking it here would resume that load from the
        // beginning. Same function setVideo uses, so the number shown cannot
        // disagree with the number played.
        val sessionKey = SessionKey.Library(animeId = anime.id, episodeId = episodeId)
        val resumeSeconds = resumeSecondsFor(
            episode = episode,
            tempPosition = recentPositionManager.peek(sessionKey),
            preservePos = playerPreferences.preserveWatchingPosition.get(),
        )
        mediaHolder?.syncSessionState(
            sessionKey = sessionKey,
            animeTitle = entryTitle,
            episodeTitle = displayNameOf(episode),
            animeThumbnailUrl = episodeAnime.thumbnailUrl,
            episodePreviewUrl = episode.preview_url,
            positionMs = (resumeSeconds * 1000L).toInt(),
        )
        // <-- AM (ONE_DEFINITION_OF_THE_RESUME_POINT)
    }
    // <-- AM (MEDIASESSION_SINGLE_WRITER_FIX)
    // <-- AM (DUPLICATE_ACTIVITY_REINIT_FIX)

    /**
     * Wires every reactive subscription that reads from `player`/`mpv`. Deliberately NOT run
     * from init{} - it has to run after [bindToService] has resolved which player this
     * instance actually ends up using, so nothing gets wired up against a player that's
     * about to be discarded as an orphan. Idempotent: bindToService only ever calls this
     * once in practice, but a second call would otherwise double-subscribe everything.
     */
    private fun wirePlayerFlows() {
        playerFlowsJob?.cancel()
        propFlowCache.clear()
        playerFlowsJob = viewModelScope.launch {
            player.eventFlow
                .onEach { handlePlayerFlow(it) }
                .launchIn(this)

            castManager.castEvent
                .onEach { handleCastFlow(it) }
                .launchIn(this)

            playerPreferences.autoplayEnabled.changes()
                .onEach { enabled ->
                    setPropertyString("user-data/aniyomi/auto_play", enabled.toString())
                    updateUiData { it.copy(autoPlayEnabled = enabled) }
                }
                .launchIn(this)

            // Lua can initialize before this collector exists. Replaying the generic
            // toggle cache now prevents those startup writes from being lost.
            mpvCommand("script-message", "sync_button_toggles")

            playerPreferences.playerSpeed.changes()
                .onEach { v -> updateUiData { it.copy(playerSpeedPref = v) } }
                .launchIn(this)

            combine(
                propFlow<Double>("video-params/aspect"),
                propFlow<Int>("video-params/rotate"),
            ) { aspect, rotation -> aspect to rotation }
                .onEach { (aspect, rotation) ->
                    _aspectRatio.update { _ ->
                        aspect?.let {
                            if (it < 0.001) return@update 0.0
                            if ((rotation ?: 0) % 180 == 90) 1.0 / it else it
                        }
                    }
                }
                .launchIn(this)

            // AM (DUMMY_PIP_REAL_VIDEO_RECT) -->
            // osd-dimensions is a node map; its sub-properties are observable
            // individually the same way video-params' are just below. w/h are the
            // surface mpv rendered into, ml/mt/mr/mb the letterbox margins left
            // around the video inside it - so the drawn rect is the surface minus
            // the margins, already accounting for display aspect, rotation,
            // panscan and any aspect override.
            combine(
                propFlow<Int>("osd-dimensions/w"),
                propFlow<Int>("osd-dimensions/h"),
                propFlow<Int>("osd-dimensions/ml"),
                propFlow<Int>("osd-dimensions/mt"),
                propFlow<Int>("osd-dimensions/mr"),
                propFlow<Int>("osd-dimensions/mb"),
            ) { values -> values }
                .onEach { values ->
                    val surfaceWidth = values[0] ?: return@onEach
                    val surfaceHeight = values[1] ?: return@onEach
                    if (surfaceWidth <= 0 || surfaceHeight <= 0) return@onEach
                    _videoOutputRect.value = VideoOutputRect(
                        surfaceWidth = surfaceWidth,
                        surfaceHeight = surfaceHeight,
                        marginLeft = values[2] ?: 0,
                        marginTop = values[3] ?: 0,
                        marginRight = values[4] ?: 0,
                        marginBottom = values[5] ?: 0,
                    )
                }
                .launchIn(this)
            // <-- AM (DUMMY_PIP_REAL_VIDEO_RECT)

            propFlow<Int>("video-params/w")
                .filterNotNull()
                .onEach { v -> updateStateData { it.copy(videoWidth = v) } }
                .launchIn(this)

            propFlow<Int>("video-params/h")
                .filterNotNull()
                .onEach { v -> updateStateData { it.copy(videoHeight = v) } }
                .launchIn(this)

            propFlow<MPVNode>("track-list")
                .filterNotNull()
                .onEach { onTrackListChanged(it) }
                .launchIn(this)

            propFlow<MPVNode>("chapter-list")
                .filterNotNull()
                .onEach { onChapterListChanged(it) }
                .launchIn(this)

            propFlow<Int>("chapter")
                .onEach { onChapterChanged(it) }
                .launchIn(this)

            propFlow<Int>("duration")
                .filterNotNull()
                .onEach { v ->
                    // AM (CLIP_TIMELINE): this instance's own duration is the
                    // video's, which for a two-stream entry is one repetition
                    // rather than the entry - ClipPlayback says how long the
                    // entry is, and the ticker below keeps that published.
                    if (!clipPlayback.isSplit) updatePlaybackData { it.copy(duration = v) }
                }
                .launchIn(this)

            propFlow<Int>("time-pos")
                .filterNotNull()
                .onEach { if (!clipPlayback.isSplit) onSecondReached(it) }
                .launchIn(this)

            // AM (CLIP_TIMELINE) -->
            // A two-stream entry's position cannot come from a property event
            // on one instance: the stream the timeline follows is whichever is
            // longer, and the other one's clock restarts every repetition. The
            // same once-a-second cadence, read from the pair instead.
            launch {
                while (true) {
                    delay(1.seconds)
                    if (!clipPlayback.isSplit) continue
                    // AM (A_AN_ENTRY_ENDS_WITH_ITS_SHORTER_STREAM): published
                    // by onTimelineReady the moment it is known; this is the
                    // backstop, not the mechanism.
                    publishClipDuration()
                    val position = clipPlayback.positionSeconds.toInt()
                    if (position != playbackData.value.position) onSecondReached(position)
                }
            }
            // <-- AM (CLIP_TIMELINE)

            // AM (PLAYING_IS_POSITION_ADVANCING) -->
            // Whether this session is playing is one question with one answer:
            // is the position moving.
            //
            // It was three mpv properties read as proxies for it, and each was
            // wrong somewhere. `core-idle` is true whenever no new frames are
            // being rendered, which includes a file held at its last frame by
            // keep-open and a loop in the instant it turns over - neither of
            // them waiting for anything. `paused-for-cache` is right when it
            // fires but says nothing about a stall that does not reach mpv's
            // cache logic at all, such as one instance of a pair sitting past
            // its own end. Both also had to be special-cased per kind of
            // entry, which is how a UI flag called loopingClip ended up
            // deciding whether a spinner was allowed to appear.
            //
            // The position is the fact underneath all of them, and it is
            // already clip-aware: for a two-stream entry it comes from
            // ClipPlayback's combined timeline, so a repeating video under a
            // longer audio track advances exactly as a single file does. Not
            // moving while nothing is holding it still - not paused by the
            // user, not finished - is what "loading" means, whatever the
            // reason.
            // AM (NO_GRACE_BEFORE_A_FILE_HAS_EVER_PLAYED) -->
            // STALL_AFTER_MS is a grace period against flicker: a dropped frame
            // or a momentary hitch should not flash a spinner. That reasoning
            // only holds for a file that HAS been playing - it is the evidence
            // that a brief stillness is probably noise. A file that has not
            // produced a single advancing position yet has no such evidence, and
            // the delay there is not anti-flicker, it is the cause of flicker:
            // isLoadingEpisode goes false when the load call completes (:4990,
            // :7275), which is before any frame exists, and this watcher then
            // takes STALL_TICK_MS granularity plus STALL_AFTER_MS - up to about
            // 950ms - to pick the spinner back up. That window is the gap where
            // the loader vanishes and returns mid-transition.
            //
            // Tracked by [pendingLoadGeneration], which every loadfile already
            // raises, rather than by a timer or a new flag: "has the position
            // advanced since the file I asked for" has an exact answer, in the
            // same spirit as the generation gate's own doc comment.
            launch {
                var lastPosition = Double.NaN
                var stillSince = 0L
                var advancedGeneration = -1
                while (true) {
                    delay(STALL_TICK_MS)
                    val position = currentPositionSeconds()
                    // Standing still on purpose: paused by the user, stopped,
                    // or played through and held at the last frame. None of
                    // those is waiting for anything.
                    val holding = playbackData.value.paused ||
                        stateData.value.isStopped ||
                        currentFileReachedEof
                    // Nothing has advanced under the current load yet.
                    val neverPlayed = advancedGeneration != pendingLoadGeneration
                    if (holding) {
                        lastPosition = position ?: Double.NaN
                        stillSince = 0L
                        if (playbackData.value.stalled) updatePlaybackData { it.copy(stalled = false) }
                        continue
                    }
                    if (position == null) {
                        // A file that has played before and briefly reports no
                        // position is the hitch case; one that never has is still
                        // opening, and that is exactly what the spinner is for.
                        lastPosition = Double.NaN
                        stillSince = 0L
                        if (neverPlayed != playbackData.value.stalled) {
                            updatePlaybackData { it.copy(stalled = neverPlayed) }
                        }
                        continue
                    }
                    if (position != lastPosition) {
                        lastPosition = position
                        stillSince = 0L
                        advancedGeneration = pendingLoadGeneration
                        if (playbackData.value.stalled) updatePlaybackData { it.copy(stalled = false) }
                        continue
                    }
                    if (stillSince == 0L) stillSince = SystemClock.elapsedRealtime()
                    val stalled = neverPlayed ||
                        SystemClock.elapsedRealtime() - stillSince >= STALL_AFTER_MS
                    if (stalled != playbackData.value.stalled) {
                        updatePlaybackData { it.copy(stalled = stalled) }
                    }
                }
            }
            // <-- AM (NO_GRACE_BEFORE_A_FILE_HAS_EVER_PLAYED)
            // <-- AM (PLAYING_IS_POSITION_ADVANCING)

            // AM (PLAYBACK_STARVED_SIGNAL) -->
            // mpv's own buffering state, published for MediaProxyServer's throttle.
            // "Is a session streaming" was the wrong thing for it to watch: it says
            // the player is using the network, not that the player is in trouble.
            // This one says the player has run dry and is waiting, which is when a
            // download should get out of the way completely.
            // AM (A_PAIRS_BUFFER_IS_BOTH_HALVES): published by one function for
            // both signals, which also answers for a pair - see there.
            propFlow<Boolean>("paused-for-cache")
                .onEach { publishBufferSignals() }
                .launchIn(this)

            // AM (MEASURED_BANDWIDTH_SHARE) -->
            // demuxer-cache-duration is how many seconds ahead the demuxer has
            // read. Against the configured target it becomes a fill fraction,
            // which is what the proxy's rate limiter allocates from. Local
            // playback publishes null - there is no stream to protect.
            //
            // AM (SCROLLER_BUFFER_IS_A_CACHED_RANGE): this read demuxer-cache-time,
            // which is the absolute timestamp of the end of the buffered range,
            // not a duration - so the fraction pinned at 1.0 a few seconds into
            // any file and the limiter stopped allocating to a starving player.
            propFlow<Float>("demuxer-cache-duration")
                .onEach { publishBufferSignals() }
                .launchIn(this)
            // <-- AM (MEASURED_BANDWIDTH_SHARE)
            // <-- AM (PLAYBACK_STARVED_SIGNAL)

            propFlow<Boolean>("pause")
                .filterNotNull()
                .onEach { v ->
                    updatePlaybackData { it.copy(paused = v) }
                    // AM (STREAMING_PLAYBACK_SIGNAL) -->
                    // mpv's own property, so this covers every pause source -
                    // UI, MediaSession, PIP action, the freeze around a switch.
                    publishStreamingPlaybackState()
                    // <-- AM (STREAMING_PLAYBACK_SIGNAL)
                    _eventFlow.emit(Event.UpdateDiscordRPC(v))
                }
                .launchIn(this)

            propFlow<Int>("volume-max")
                .filterNotNull()
                .onEach { v ->
                    updateStateData { it.copy(volumeBoostCap = v) }
                }
                .launchIn(this)

            propFlow<MPVNode>("sid")
                .onEach { onSubtitleTrackSelectChange() }
                .launchIn(this)

            propFlow<MPVNode>("secondary-sid")
                .onEach { onSubtitleTrackSelectChange() }
                .launchIn(this)

            propFlow<MPVNode>("aid")
                .onEach { onAudioTrackSelectChange() }
                .launchIn(this)

            propFlow<Long>("user-data/current-anime/intro-length")
                .filterNotNull()
                .onEach { setAnimeSkipIntroLength(it) }
                .launchIn(this)
        }
    }
    // <-- AM (SERVICE_OWNED_PLAYER)

    fun isPlayerForegroundSuspended(): Boolean {
        return player.isForegroundSuspended
    }

    fun setPlayerForegroundSuspended(value: Boolean) {
        player.isForegroundSuspended = value
    }

    private fun updateStateData(update: (PlayerStateData) -> PlayerStateData) {
        _stateData.update { update(it) }
    }

    private fun updateUiData(update: (PlayerUiData) -> PlayerUiData) {
        _uiData.update { update(it) }
    }

    private fun updatePlaybackData(update: (PlayerPlaybackData) -> PlayerPlaybackData) {
        _playbackData.update { update(it) }
    }

    private fun updateCastUiData(update: (CastUiData) -> CastUiData) {
        _castUiData.update { update(it) }
    }

    // AM (PROP_FLOW_CACHED) -->
    /**
     * One flow per property name, for the life of this ViewModel.
     *
     * All 32 call sites are inside composables and none of them remember the
     * result, so propFlow() ran on every recomposition - and every call went
     * through to the mpv layer to build a new flow and register a new property
     * observer for a property that was already being observed. Playing for a while
     * therefore accumulated observers that nothing ever removes, and every mpv
     * property change had to fan out across all of them: the app getting slower
     * the longer it ran, rather than a single allocation leaking.
     *
     * Cached here rather than by wrapping each call site in remember(), because
     * this fixes every existing call site and every future one, and a composable
     * that forgets the wrapper cannot reintroduce the problem.
     *
     * Safe to key on the name alone: no property in this codebase is requested at
     * two different types, so a cached flow's element type always matches what the
     * caller asks for.
     */
    @PublishedApi
    internal val propFlowCache = java.util.concurrent.ConcurrentHashMap<String, StateFlow<*>>()

    inline fun <reified T> propFlow(name: String): StateFlow<T?> {
        @Suppress("UNCHECKED_CAST")
        return propFlowCache.getOrPut(name) { mpv.propFlow<T>(name) } as StateFlow<T?>
    }
    // <-- AM (PROP_FLOW_CACHED)

    fun setPropertyBoolean(property: String, value: Boolean) {
        mpv.setPropertyBoolean(property, value)
    }

    fun setPropertyInt(property: String, value: Int) {
        mpv.setPropertyInt(property, value)
    }

    fun setPropertyFloat(property: String, value: Float) {
        mpv.setPropertyFloat(property, value)
    }

    fun setPropertyDouble(property: String, value: Double) {
        mpv.setPropertyDouble(property, value)
    }

    fun setPropertyString(property: String, value: String) {
        mpv.setPropertyString(property, value)
    }

    fun setPropertyNode(property: String, value: MPVNode) {
        mpv.setPropertyNode(property, value)
    }

    fun mpvCommand(vararg command: String) {
        // AM (ONE_ENTRY_RULE): a pair's seek is ClipPlayback's to carry out,
        // folded onto both streams, rather than sent to the video and then
        // replayed raw at the companion - see ClipPlayback.seekCommand.
        if (clipPlayback.seekCommand(command)) return
        mpv.command(*command)
    }

    // AM (AUDIO_BLIP_FIX) -->
    // Flips true/false by MpvSurface's attach/detach callbacks (via PlayerScreen.kt).
    // Defaults true since a surface is normally attached when playback starts.
    var isSurfaceAttached: Boolean = true

    /**
     * loadfile, but disables hwdec first if there's currently no attached Surface -
     * MediaCodec hwdec needs one to initialize a decoder session, so loading while
     * backgrounded would otherwise fail. Previously this was handled by
     * unconditionally disabling hwdec on every surface detach (MpvSurface.kt's
     * surfaceDestroyed), which caused an audible blip on every single background
     * transition, not just the (much rarer) case of loading a new episode while
     * already backgrounded. Doing it here, right before the one operation that
     * actually needs it, means the common "just keep playing the same episode in
     * the background" case never touches hwdec at all.
     *
     * AM (AUDIO_BLIP_FIX_2) -->
     * hasAttachedSurface checks player.hasAttachedSurfaceBefore, not just
     * isSurfaceAttached - the player's SurfaceTexture is created once and
     * persists for its whole lifetime (see MPVPlayer.persistentSurfaceTexture),
     * so once a real surface has ever attached, a valid target exists
     * continuously from then on, foreground or backgrounded either way.
     * isSurfaceAttached alone would answer "is a TextureView currently
     * displaying it right now", which isn't the question that matters for
     * hwdec init - hasAttachedSurfaceBefore (a one-way flag, set once and
     * never unset) is. This means loading a new episode while already
     * backgrounded doesn't need to disable hwdec at all, except in the
     * genuinely narrow window before the surface has ever been attached even
     * once (very early cold start, before Compose has rendered the TextureView
     * for the first time).
     *
     * REVERT NOTE: tonight's session briefly changed this to isSurfaceAttached
     * alone, theorizing the surface genuinely goes invalid while backgrounded.
     * A separate, related fix (forcing MpvSurface to re-attach on Compose
     * recomposition) turned out to be actively harmful - confirmed by testing,
     * it froze playback on a static frame after reopening from the
     * notification, because TextureView survives visibility changes by design
     * and that recomposition was never a real detach to begin with. Reverting
     * both together: this flag's original premise (isSurfaceAttached rarely if
     * ever actually goes false during backgrounding, so this line was likely
     * already correct/inert either way) hasn't been disproven, only the separate
     * reattach change has - so restoring the original, unmodified logic here is
     * the safe choice pending an actual confirmed cause for the underlying bug,
     * which is still open.
     * <-- AM (AUDIO_BLIP_FIX_2)
     */
    private fun loadFile(url: String, options: String) {
        // AM (TRACK_LIST_FILE_GENERATION) -->
        noteLoadFileIssued()
        // <-- AM (TRACK_LIST_FILE_GENERATION)
        // AM (SHARED_LOAD_FILE_FIX) -->
        // See loadFileWithHwdecGuard's own doc comment - this used to duplicate that
        // exact logic inline; now both this and PlayerMediaHolder's background-skip
        // equivalent call the same shared function.
        // <-- AM (SHARED_LOAD_FILE_FIX)
        mpv.loadFileWithHwdecGuard(
            url,
            options,
            hasAttachedSurface = isSurfaceAttached || player.hasAttachedSurfaceBefore,
            // AM (ADOPTED_SURFACE_KEEPS_HWDEC)
            hwdec = player.preferredHwdec(),
        )
    }
    // <-- AM (AUDIO_BLIP_FIX)

    fun handlePlayerEvent(event: PlayerEvent) {
        // The layout editor previews the player's controls; it must never operate the
        // session underneath it. Enforce that here as well as at the composables so
        // activity, media-session, and other callers cannot bypass the editor boundary.
        if (PlayerMediaHolder.layoutEditorFlow.value && event != PlayerEvent.ShowEpisodeDialog) return
        when (event) {
            PlayerEvent.ChangeAspect -> {
                cycleAspectRatio()
            }
            is PlayerEvent.ChangeSpeed -> {
                setSpeed(event.value)
            }
            PlayerEvent.CycleRotation -> {
                cycleRotations()
            }
            // AM (A_LOOPING_IS_THE_USERS_CALL)
            PlayerEvent.ToggleLoop -> {
                toggleLoop()
            }
            PlayerEvent.EnterPip -> {
                viewModelScope.launch {
                    _eventFlow.emit(Event.EnterPip)
                }
            }
            PlayerEvent.EnterPipFromBack -> {
                viewModelScope.launch {
                    _eventFlow.emit(Event.EnterPipFromBack)
                }
            }
            is PlayerEvent.ExecuteCustomButton -> {
                uiData.value.primaryButton?.let {
                    if (event.long) {
                        executeLongPressButton(it)
                    } else {
                        executeButton(it)
                    }
                }
            }
            is PlayerEvent.ExecuteCustomButtonById -> {
                uiData.value.customButtons.firstOrNull { it.id == event.id }?.let {
                    executeButton(it, event.input)
                }
            }
            is PlayerEvent.LockControls -> {
                updateUiData { it.copy(isControlsLocked = event.lock) }
            }
            is PlayerEvent.NextEpisode -> {
                // AM (MEDIA_CONTROLS) -->
                if (event.next) handleMediaNext() else handleMediaPrevious()
                // <-- AM (MEDIA_CONTROLS)
            }
            // AM (QUEUE_SOURCE_STEP) -->
            // Straight to the queue step rather than through handleMediaNext:
            // those route the MEDIA buttons through the user's configured
            // gesture (seek, play/pause, a custom keypress), and this gesture
            // is the skip itself - a double tap that seeks because the media
            // button is configured to seek would be nonsense.
            is PlayerEvent.NextSource -> {
                nextSource(next = event.next)
            }
            // <-- AM (QUEUE_SOURCE_STEP)
            PlayerEvent.PlayPause -> {
                // AM (MEDIA_CONTROLS) -->
                handleMediaPlayPause()
                // <-- AM (MEDIA_CONTROLS)
            }
            is PlayerEvent.Seek -> {
                updateSeekPos(event.position.toFloat())
            }
            is PlayerEvent.SeekFinished -> {
                updatePlaybackData { it.copy(isSeeking = false) }
                seekTo(event.position)
            }
            is PlayerEvent.SetAutoPlay -> {
                setAutoPlay(event.value)
            }
            is PlayerEvent.SetPanel -> {
                setPanel(event.panel)
            }
            is PlayerEvent.SetSheet -> {
                setSheet(event.sheet)
            }
            is PlayerEvent.ShowBrightnessSlider -> {
                displayBrightnessSlider(event.show)
            }
            PlayerEvent.ShowEpisodeDialog -> {
                // AM (EXTERNAL_FOLDER_GRANT) -->
                // The folder dialog exists to ask for the grant, so it opens only
                // where the grant is on offer. Routing on externalSource instead
                // sent every external session there, including streams, which
                // have nothing to grant - leaving a dialog with nothing in it and
                // no way through to the list.
                val dialog = if (canGrantExternalFolder()) Dialogs.ExternalFolder else Dialogs.EpisodeList
                updateUiData { it.copy(dialogShown = dialog) }
                // <-- AM (EXTERNAL_FOLDER_GRANT)
            }
            is PlayerEvent.ShowPlayerUpdate -> {
                updateUiData { it.copy(playerUpdate = event.update) }
            }
            is PlayerEvent.ShowVolumeSlider -> {
                displayVolumeSlider(event.show)
            }
            PlayerEvent.SkipIntro -> {
                onSkipIntro()
            }
            PlayerEvent.ToggleDurationTimer -> {
                toggleDurationTimer()
            }
        }
    }

    fun handlePlayerFlow(event: MPVPlayer.Event) {
        when (event) {
            is MPVPlayer.Event.EOF -> eofReached(event.value)
            is MPVPlayer.Event.EndFile -> endFile(event.node)
            MPVPlayer.Event.FileLoaded -> fileLoaded()
            is MPVPlayer.Event.LuaEvent -> handleLuaInvocation(event.property, event.value)
            is MPVPlayer.Event.TrackLoadFailure -> onTrackLoadedFailure(event.url)
            // AM (MEDIASESSION_EVENT_DRIVEN_FIX) -->
            // No-ops here deliberately - PlayerMediaHolder collects these two
            // directly off the same eventFlow itself (see its own
            // MEDIASESSION_EVENT_DRIVEN_FIX) to drive MediaSession pushes. This
            // ViewModel-level dispatcher has no reason to also react to them.
            // <-- AM (MEDIASESSION_EVENT_DRIVEN_FIX)
            is MPVPlayer.Event.PauseChanged -> {}
            MPVPlayer.Event.PlaybackRestart -> {}
            // AM (ONE_ENTRY_RULE): ClipPlayback's, which collects it off the
            // instances directly to tell a pair's wraps apart.
            is MPVPlayer.Event.RemainingFileLoops -> {}
        }
    }

    fun handleCastFlow(event: CastEvent) {
        val castState = castManager.castState.value
        when (event) {
            CastEvent.ConnectionError -> {
                updateStateData {
                    it.copy(
                        isCasting = false,
                        isLoadingCasting = false,
                        isErrorCasting = true,
                    )
                }
                stopHttpServerService()
            }
            CastEvent.ConnectionStart -> {
                updateStateData {
                    it.copy(
                        isCasting = false,
                        isLoadingCasting = true,
                        isErrorCasting = false,
                    )
                }
            }
            CastEvent.Connected -> {
                updateStateData {
                    it.copy(
                        isCasting = castState.isConnected,
                        isLoadingCasting = false,
                        isErrorCasting = false,
                    )
                }

                if (castState.isConnected && !castState.hasLoadedVideo) {
                    val position = playbackData.value.position.toLong()
                    startCasting(startPosition = position)
                }
            }
            is CastEvent.Disconnected -> {
                updateStateData {
                    it.copy(
                        isCasting = false,
                        isLoadingCasting = false,
                        isErrorCasting = false,
                    )
                }

                context.stopService(Intent(context, CastProxyServerService::class.java))
                stopHttpServerService()
            }
            is CastEvent.NextEpisode -> {
                nextEpisode(next = event.next)
            }
            is CastEvent.OnSecondReached -> {
                onSecondReached(position = event.position, isCasting = true)
            }
            is CastEvent.PlaybackError -> {
            }
            is CastEvent.TrackLoadResult -> {
                trackLoaded(event.trackId, event.success, event.isAudio)
            }
            CastEvent.Ready -> {
                updateCastUiData { it.copy(isLoadingEpisode = false) }
            }
            CastEvent.LoadingFailed -> {
                viewModelScope.launch {
                    showMessage(AMMR.strings.cast_server_load_failed)
                }
            }
        }
    }

    // === Setup ===

    /** Restored on process kill. */
    private var episodePosition = savedState.get<Long>("episode_position")
        set(value) {
            savedState["episode_position"] = value
            field = value
        }

    // AM (RECENT_EPISODE_POSITIONS_PERSISTED) -->
    /**
     * Session-local convenience for recently-departed episodes, so an accidental
     * next/previous click doesn't lose your place - even for an already-seen episode we
     * otherwise don't persist rewatch position for. Doesn't cover the currently-open
     * episode; that's already handled by the normal live-tracking/resume path.
     *
     * Backed by [RecentPositionManager] - a single app-process-wide, DB-backed
     * cache shared with PlayerMediaHolder, rather than a ViewModel-local map. See that
     * class's own doc comment for why (persists across process death; no more keeping
     * two independent in-memory copies in sync by hand).
     */

    private fun rememberRecentEpisodePosition() {
        val episode = stateData.value.currentEpisode ?: return
        val episodeId = episode.id ?: return
        // AM (PROGRESS_FOLLOWS_THE_LIVE_TIMELINE) -->
        // episodePosition is the live player's, so the temp row it feeds must be
        // keyed to the episode the live player is playing. changeEpisode calls
        // this before it repoints anything, which is the case this is for and
        // which this leaves untouched; the exits that call it later are the ones
        // that were filing the outgoing position under the incoming episode and
        // handing it back as that episode's resume point.
        if (!stateData.value.isCasting && !livePositionIsCurrentEpisode()) return
        // <-- AM (PROGRESS_FOLLOWS_THE_LIVE_TIMELINE)
        val positionMs = (episodePosition ?: 0L) * 1000L
        val durationMs = playbackData.value.duration.toLong() * 1000L
        // AM (MERGED_SOURCES) -->
        // Keyed on the episode alone - see SessionKey.storageKey.
        val animeId = stateData.value.currentAnime?.id ?: return
        recentPositionManager.remember(
            SessionKey.Library(animeId = animeId, episodeId = episodeId),
            positionMs,
            durationMs,
        )
        // <-- AM (MERGED_SOURCES)
    }
    // <-- AM (RECENT_EPISODE_POSITIONS_PERSISTED)

    /** Restored on process kill. */
    private var qualityIndex = savedState.get<Pair<Int, Int>>("quality_index") ?: Pair(-1, -1)
        set(value) {
            savedState["quality_index"] = value
            field = value
        }

    /** Restored on process kill. */
    private var episodeId = savedState.get<Long>("episode_id") ?: -1L
        set(value) {
            savedState["episode_id"] = value
            field = value
        }

    fun fetchFonts(includeSystemFonts: Boolean): List<String> {
        val fontFiles = mutableListOf<String>()

        storageManager.getFontsDirectory()?.listFiles()?.filter { file ->
            file.name?.lowercase()?.matches(fontExtensionRegex) == true
        }?.mapNotNull {
            try {
                TTFFile.open(it.openInputStream()).families.values.first()
            } catch (_: Exception) {
                null
            }
        }?.let {
            fontFiles.addAll(it)
        }

        if (!includeSystemFonts) {
            return fontFiles.distinct()
        }

        val fontDirectories = listOf(
            "/system/fonts/",
            "/product/fonts/",
        )

        for (directory in fontDirectories) {
            val dir = File(directory)
            if (dir.exists() && dir.isDirectory) {
                val files = dir.listFiles()
                files?.filter { file ->
                    file.isFile && file.name.lowercase().matches(fontExtensionRegex)
                }?.forEach { file ->
                    try {
                        fontFiles.add(
                            TTFFile.open(file.inputStream()).families.values.first(),
                        )
                    } catch (_: Exception) { }
                }
            }
        }

        return fontFiles.distinct()
    }

    // === Initialize ===

    fun updateIsLoadingHosters(value: Boolean) {
        updateUiData { it.copy(isLoadingHosters = value) }
    }

    fun updateIsLoadingEpisode(value: Boolean) {
        updateUiData { it.copy(isLoadingEpisode = value) }
    }

    /**
     * Set when re-initializing after reopening from our own background-playback
     * notification - resumes wherever playback actually was, bypassing the normal
     * "already watched -> start at 0" rule. Consumed and reset by loadVideo().
     */
    var forceResumeFromLastPosition = false

    // AM (CONTENT_AGNOSTIC_SESSION) -->
    // Takes a [SessionKey] rather than two longs. The holder comparison below is
    // pure identity - it asks whether the Service is already holding the session
    // being requested - so it compares keys and never unpacks them. The local
    // comparison still reads currentAnime/currentEpisode because this
    // ViewModel's own bookkeeping is still library-shaped; that is what the
    // PlaybackSource/Queue extraction takes care of next.
    fun needsInit(key: SessionKey): Boolean {
        val local = stateData.value
        if (key is SessionKey.Library &&
            local.currentAnime?.id == key.animeId &&
            local.currentEpisode?.id == key.episodeId
        ) {
            return false
        }
        // AM (DUPLICATE_ACTIVITY_REINIT_FIX) -->
        // This instance has no local state for the requested anime/episode - but if the
        // Service's holder already reports a live session for that exact pair, this is a
        // duplicate PlayerActivity/ViewModel reopened from the notification (its forced
        // FLAG_ACTIVITY_NEW_TASK spins up a fresh instance - see bindToService()), not a
        // genuinely new one. Without this, needsInit() returns true, init() reloads the
        // episode from scratch, and - if it's already marked seen - the "already watched,
        // start at 0" rule in setVideo() restarts playback from the beginning even though
        // the actual (canonical, still-adopted) player was mid-episode the whole time.
        //
        // AM (NEEDSINIT_STALE_HOLDER_FIX) -->
        // That reasoning assumed the ORIGINAL, still-alive instance's ViewModel was the
        // one actually holding real playlist/episode data, with this being a redundant
        // second instance safe to leave uninitialized. That stopped holding once
        // backgrounding started genuinely destroying the Activity (see
        // isBackgroundPlayTransitionFinish) - holder.state's animeId/episodeId (written
        // by syncHolderSessionState(), never cleared except in release()) now survives
        // completely unchanged across that destruction, and the notification's reopen
        // intent is built from that same pair (see
        // PlayerBackgroundPlaybackService.animeId/episodeId). So on the now-common case -
        // a single, genuinely fresh instance reattaching after the old one was fully
        // destroyed - this branch was matching every single time and returning "no init
        // needed" for a ViewModel that had never actually loaded anything: currentPlaylist
        // stayed permanently empty, hosters never loaded, and playback state fell back to
        // stale defaults. Requiring this instance to already have a non-empty playlist
        // restricts the fast path back to its original, genuine intent - skipping
        // redundant reinit only when THIS ViewModel instance has real, already-loaded data
        // to skip reloading - while a truly empty, freshly constructed instance always
        // falls through to a real init(), regardless of what the holder separately
        // remembers from a prior instance's session.
        val holderState = mediaHolder?.state?.value
        if (holderState?.sessionKey == key && local.currentPlaylist.isNotEmpty()) {
            return false
        }
        // <-- AM (NEEDSINIT_STALE_HOLDER_FIX)
        // <-- AM (DUPLICATE_ACTIVITY_REINIT_FIX)
        return true
    }

    // AM (REUSED_PLAYER_SYNC_FIX) -->
    /**
     * Populates local playlist/episode bookkeeping from the DB without touching
     * mpv's loaded file at all - for the case where the underlying player was
     * already reused from a live [PlayerMediaHolder] (see
     * [wasPlayerReusedFromLiveHolder] / SYNCHRONOUS_HOLDER_LOOKUP_FIX) and already
     * has the correct content loaded and playing. Running the full [init]/
     * loadFile() pipeline in that case would needlessly reload an already-correct
     * file from scratch - a genuine `loadfile` mpv command, not a no-op, causing
     * an audible interruption on every reopen after backgrounding even though
     * nothing about the actual video content needed to change.
     *
     * Deliberately duplicates [init]'s DB-bookkeeping steps rather than
     * refactoring that function to share code with this one - [init] is an
     * existing, carefully-hardened function with a lot of accumulated
     * correctness fixes; this avoids any risk of regressing it for the cases it
     * already handles correctly, at the cost of a little duplication.
     *
     * Returns false (safe to fall back to the full [init] pipeline) if anything
     * about the DB state doesn't resolve cleanly - never partially applies state.
     */
    suspend fun syncSessionStateFromDb(animeId: Long, targetEpisodeId: Long): Boolean {
        return try {
            val anime = getAnime.await(animeId) ?: return false
            sourceManager.isInitialized.first { it }
            val source = sourceManager.getOrStub(anime.source)
            val incognito = getIncognitoState.await(anime.source)

            updateStateData { it.copy(currentAnime = anime, currentSource = source, incognitoMode = incognito) }
            updateUiData { it.copy(animeTitle = anime.title) }
            episodeId = targetEpisodeId

            setupTrackers(anime.id)
            setupEpisodeList(anime)

            val episode = stateData.value.currentPlaylist.firstOrNull { it.id == episodeId } ?: return false
            setupEpisode(episode)

            val skipIntroLength = getAnimeSkipIntroLength()
            updateCastUiData { it.copy(skipIntroLength = skipIntroLength.toLong()) }

            val parentTitle = anime.parentId?.let { getAnime.await(it)?.title } ?: ""
            setPropertyString("user-data/current-anime/anime-title", anime.title)
            setPropertyString("user-data/current-anime/parent-title", parentTitle)
            setPropertyInt("user-data/current-anime/intro-length", skipIntroLength)
            setPropertyString(
                "user-data/current-anime/category",
                getCategories.await(anime.id).joinToString { it.name },
            )
            true
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e)
            false
        }
    }
    // <-- AM (REUSED_PLAYER_SYNC_FIX)

    data class InitResult(
        val hosterList: List<Hoster>?,
        val videoIndex: Pair<Int, Int>,
        val position: Long?,
    )

    class ExceptionWithStringResource(
        message: String,
        val stringResource: StringResource,
    ) : Exception(message)

    // AM (LOAD_FAILURE_NOT_FATAL) -->
    /**
     * Writes the mpv `user-data/current-anime` table for [anime]. Reads
     * stateData for the skip-intro length, so currentAnime must already BE
     * [anime] by the time this runs.
     */
    private suspend fun writeAnimeUserData(anime: Anime) {
        val skipIntroLength = getAnimeSkipIntroLength()
        updateCastUiData { it.copy(skipIntroLength = skipIntroLength.toLong()) }

        val parentTitle = anime.parentId?.let { getAnime.await(it)?.title } ?: ""
        setPropertyString("user-data/current-anime/anime-title", anime.title)
        setPropertyString("user-data/current-anime/parent-title", parentTitle)
        setPropertyInt("user-data/current-anime/intro-length", skipIntroLength)
        setPropertyString(
            "user-data/current-anime/category",
            getCategories.await(anime.id).joinToString {
                it.name
            },
        )
    }

    /**
     * Everything a cross-anime switch overwrites that says WHICH session this
     * is. Captured before [switchToAnime] touches anything, so a switch whose
     * load fails can put the live session back as it was instead of leaving it
     * half-switched - the old file still loaded and paused in mpv, wrapped in
     * the new anime's title, playlist, episode and hoster state.
     */
    private data class SessionSnapshot(
        val state: PlayerStateData,
        val ui: PlayerUiData,
        val cast: CastUiData,
        val wasPlaying: Boolean,
        val episodeId: Long,
        val hosterList: List<Hoster>?,
        val qualityIndex: Pair<Int, Int>,
        val episodePosition: Long?,
    )

    private fun captureSession() = SessionSnapshot(
        state = stateData.value,
        ui = uiData.value,
        cast = castUiData.value,
        wasPlaying = !playbackData.value.paused,
        episodeId = episodeId,
        hosterList = currentHosterList,
        qualityIndex = qualityIndex,
        episodePosition = episodePosition,
    )

    /**
     * Rolls the session back to [snapshot] after a failed switch.
     *
     * The state objects go back wholesale rather than field by field. Between
     * the capture and here the only writer is the switch itself - it runs
     * inside episodeChangeJob, with the player paused and no file loading - so
     * everything the snapshot holds is still true of what mpv actually has
     * loaded, and a hand-picked field list would silently stop covering
     * whatever gets added to PlayerStateData next.
     *
     * Not restored: the prefetched next episode, which switchToAnime dropped.
     * It belongs to this playlist and is still valid, but re-prefetching it is
     * cheap and getting it wrong is not.
     */
    private suspend fun restoreSession(snapshot: SessionSnapshot) {
        updateStateData { snapshot.state }
        updateUiData { snapshot.ui.copy(isLoadingEpisode = false, isLoadingHosters = false) }
        updateCastUiData { snapshot.cast.copy(isLoadingEpisode = false) }

        episodeId = snapshot.episodeId
        currentHosterList = snapshot.hosterList
        qualityIndex = snapshot.qualityIndex
        episodePosition = snapshot.episodePosition

        snapshot.state.currentAnime?.let { writeAnimeUserData(it) }
        snapshot.state.currentEpisode?.let {
            setPropertyDouble("user-data/current-anime/episode-number", it.episode_number.toDouble())
        }
        // setupEpisode() pinned the holder to the episode that was being switched
        // to; needsInit() reads that, so leaving it pointing at an episode this
        // session never loaded would make a later request for the restored one
        // no-op.
        syncHolderSessionState()

        if (snapshot.wasPlaying) unpause()
    }

    /**
     * Reports a load failure to the user instead of letting it leave a
     * coroutine through the uncaught handler and take the process with it.
     *
     * With nothing playable behind it (a fresh open) the Activity still
     * finishes - there is nothing to fall back to, which is what
     * setInitialEpisodeError() has always done. On top of a session that is
     * still playing it is reported and no more: destroying a working session
     * over a switch that did not happen is the same over-reaction
     * REOPEN_LOAD_FAILURE_PRESERVE_SESSION_FIX removed from the reopen path.
     *
     * [ExceptionWithStringResource] already names its own reason, so it is
     * shown as-is. Anything else is an opaque failure from the source - the 404
     * a deleted entry's page returns, a timeout, a layout change - and reads as
     * nothing to the user, so it becomes "No source found" and the real
     * exception goes to logcat.
     */
    private suspend fun reportLoadFailure(error: Throwable) {
        logcat(LogPriority.ERROR, error) { "Load failed" }
        showMessage((error as? ExceptionWithStringResource)?.stringResource ?: AMMR.strings.no_source_found)
    }

    /**
     * Shows a message to the user.
     *
     * Deliberately NOT an [Event]. The event channel has exactly one
     * subscriber in the codebase - PlayerActivity.onCreate() - and the
     * single-activity player never builds that Activity, so every message the
     * ViewModel raised was emitted into a MutableSharedFlow with no
     * subscribers, which discards it. Collecting it from the player host
     * would only narrow the hole: that composable exists while a session is
     * on screen, and a failure can land as a session ends or after it has.
     * Toasting on the injected application context depends on no UI being
     * alive at all, which is what "visible in and out of the player" needs.
     *
     * Known limit: Android does not display toasts over a real PIP window, so
     * a failure that lands while in system PIP is still logged and unseen.
     */
    private suspend fun showMessage(resource: StringResource, vararg args: Any) = withUIContext {
        context.toast(
            if (args.isEmpty()) context.stringResource(resource) else context.stringResource(resource, *args),
        )
    }

    private suspend fun showMessage(text: String) = withUIContext { context.toast(text) }
    // <-- AM (LOAD_FAILURE_NOT_FATAL)

    suspend fun init(
        animeId: Long,
        initialEpisodeId: Long,
        hostList: String,
        hostIndex: Int,
        vidIndex: Int,
        // AM (PLAYBACK_QUEUE)
        // See PlaybackRequest.continuesQueue - a resume leaves the queue's
        // order alone, where an open repositions what it opened.
        continuesQueue: Boolean = false,
    ): Pair<InitResult, Result<Boolean>> {
        val defaultResult = InitResult(currentHosterList, qualityIndex, null)
        if (!needsInit(SessionKey.Library(animeId, initialEpisodeId))) {
            return Pair(defaultResult, Result.success(true))
        }

        // AM (REUSED_PLAYER_TARGET_MISMATCH_FIX) -->
        // wasPlayerReusedFromLiveHolder only means "a live holder with an adopted
        // player existed at construction time" - the actual target wasn't known
        // yet then to check against. needsInit() passing above confirms this IS a
        // different anime/episode, so if the player was reused, it's still the
        // OTHER, still-playing session's real player, not a throwaway - sharing it
        // would load new content into a native mpv context that session depends
        // on. Build a genuinely fresh MPVPlayer instead. Must NOT .release() the
        // discarded one - it's still in use elsewhere.
        //
        // This only covers a DIFFERENT ViewModel instance's construction-time
        // reuse. The other case - THIS instance already alive and playing
        // something when a different anime is requested via onNewIntent()
        // redelivery - is handled separately, by a real teardown-and-relaunch in
        // PlayerActivity.onNewIntent() rather than a hot-swap here (swapping
        // _player in that case would leave the Service/holder still wired to the
        // old player object, since PlayerMediaHolder.adopt() only runs its setup
        // once per holder).
        if (wasPlayerReusedFromLiveHolder) {
            val liveState = PlayerMediaHolder.current?.state?.value
            if (liveState?.sessionKey != SessionKey.Library(animeId, initialEpisodeId)) {
                _player = mpvFactory.create(videoOutput, audioOnly = false)
                wasPlayerReusedFromLiveHolder = false
            }
        }
        // <-- AM (REUSED_PLAYER_TARGET_MISMATCH_FIX)

        // AM (NEW_SESSION_AUTOPLAY_FIX) -->
        // This is a genuinely new anime/episode (needsInit passed), not a same-episode
        // hoster/quality switch - so, like changeEpisode(), it should always play once
        // loaded rather than inheriting previousPauseState from whatever was left over
        // by the PREVIOUS unrelated episode's checkFileLoaded()/loadVideo() cycle.
        // Without this, pausing the current episode and then opening a different one
        // (same PlayerViewModel/Activity instance, singleTask) carries that paused=true
        // into loadVideo()'s `it.previousPauseState ?: playbackData.value.paused` capture,
        // so the new video loads and then immediately re-pauses itself.
        updateUiData { it.copy(previousPauseState = false) }
        // <-- AM (NEW_SESSION_AUTOPLAY_FIX)

        return try {
            getAnime.await(animeId)?.let { anime ->
                sourceManager.isInitialized.first { it }
                val source = sourceManager.getOrStub(anime.source)
                val incognito = getIncognitoState.await(anime.source)

                updateStateData { it.copy(currentAnime = anime, currentSource = source, incognitoMode = incognito) }
                updateUiData { it.copy(animeTitle = anime.title) }
                episodeId = initialEpisodeId

                setupTrackers(anime.id)
                // AM (PLAYBACK_QUEUE): opening something is "add it to the
                // queue and skip to it", so its block goes in after whatever
                // is playing - unless this is the queue being resumed, which
                // is the one case where the order is already what the user
                // asked for.
                setupEpisodeList(anime, repositionQueueBlock = !continuesQueue)

                val episode = stateData.value.currentPlaylist.firstOrNull { it.id == episodeId }
                    ?: throw ExceptionWithStringResource("No episode loaded", AYMR.strings.no_episode_loaded)

                // AM (MERGED_SOURCES) -->
                val (episodeAnime, episodeSource) = resolveEpisodeAnimeAndSource(anime, episode)
                    ?: throw ExceptionWithStringResource("No episode loaded", AYMR.strings.no_episode_loaded)
                updateStateData { it.copy(currentEpisodeAnime = episodeAnime, currentEpisodeSource = episodeSource) }
                // <-- AM (MERGED_SOURCES)

                setupEpisode(episode)

                // AM (LOAD_FAILURE_NOT_FATAL) -->
                // Extracted so a failed cross-anime switch can rewrite these for
                // the anime it rolls back to - see restoreSession().
                writeAnimeUserData(anime)
                // <-- AM (LOAD_FAILURE_NOT_FATAL)

                // Load hosters
                if (hostList.isNotBlank()) {
                    currentHosterList = hostList.toHosterList().ifEmpty {
                        currentHosterList = null
                        throw ExceptionWithStringResource(
                            "Hoster selected from empty list",
                            AYMR.strings.select_hoster_from_empty_list,
                        )
                    }
                    qualityIndex = Pair(hostIndex, vidIndex)
                } else {
                    // AM (CONTENT_AGNOSTIC_SESSION) -->
                    // Was a direct episodeLoader.getHosters() call. Same work,
                    // asked of the session's own source instead - MERGED_SOURCES'
                    // episodeAnime/episodeSource (the child, not the merge parent)
                    // are resolved above and handed over at construction, so the
                    // merged case is decided in one place rather than at each
                    // getHosters call site.
                    librarySourceFor(
                        episode = episode,
                        anime = episodeAnime,
                        source = episodeSource,
                        displayAnime = anime,
                    ).resolveStreams()
                    // <-- AM (CONTENT_AGNOSTIC_SESSION)
                        .takeIf { it.isNotEmpty() }
                        ?.also { currentHosterList = it }
                        ?: run {
                            currentHosterList = null
                            throw ExceptionWithStringResource("Hoster list is empty", AYMR.strings.no_hosters)
                        }
                }

                val result = InitResult(
                    hosterList = currentHosterList,
                    videoIndex = qualityIndex,
                    position = episodePosition,
                )

                Pair(result, Result.success(true))
            } ?: Pair(defaultResult, Result.success(false)) // Unlikely but okay
        } catch (e: Throwable) {
            Pair(defaultResult, Result.failure(e))
        }
    }

    private fun setupCustomButtons(buttons: List<CustomButton>) {
        val primaryButton = buttons.firstOrNull { it.isFavorite }

        updateUiData {
            it.copy(
                customButtons = buttons,
                primaryButton = primaryButton ?: it.primaryButton,
                primaryButtonTitle = if (it.primaryButtonTitle.isEmpty() && primaryButton != null) {
                    primaryButton.name
                } else {
                    it.primaryButtonTitle
                },
            )
        }
    }

    // AM (PLAYBACK_QUEUE) -->
    /**
     * Writes [episodes] as [anime]'s block in the queue.
     *
     * [reposition] is an open: the block is placed directly after whatever is
     * playing - or first, when nothing is - through AddToQueue, which also
     * drops its previous position so re-opening moves rather than duplicates. Picking something to watch
     * interrupts the queue, so it goes next and the rest stays ahead of it,
     * rather than being appended behind everything already lined up.
     *
     * Without it the block is rewritten where it already sits, so a rebuild -
     * a shuffle-seed change, the queue changing elsewhere - cannot reorder the
     * queue under the user.
     *
     * [hostsTargetEpisode] is whether the episode this setup is for is one of
     * [anime]'s own. A rebuild of a session that has played on into ANOTHER
     * entry's queued episodes must not put the session's entry back in the
     * queue: it was removed because the user went past it - by the trim window,
     * or by a clear - and re-adding it is what made the first entry watched in
     * a session reappear below the playing one and never go away. Something
     * leaves the queue when the user passes it, and only an open puts it back.
     *
     * The entry whose episode is actually being played is the exception, and
     * the reason this is not simply "never add on a rebuild": what is playing
     * has to be in the play order, so a session rebuilt with its own block gone
     * - a queue cleared from elsewhere while it plays - writes it again.
     */
    private suspend fun syncQueueBlock(
        anime: Anime,
        episodes: List<Episode>,
        reposition: Boolean,
        hostsTargetEpisode: Boolean,
        // AM (QUEUE_REBUILD_READ_ONLY)
        reshuffle: Boolean,
    ) {
        val episodeIds = episodes.mapNotNull { it.id }
        if (episodeIds.isEmpty()) return

        val existing = queueRepository.getBlocks().filter { it.animeId == anime.id }
        if (!reposition && existing.isEmpty() && !hostsTargetEpisode) return
        if (reposition || existing.isEmpty()) {
            // currentEpisode is still the PREVIOUS episode here: the open path
            // sets the playlist up before setupEpisode switches to the new
            // one, which is exactly the anchor wanted. Null on a fresh
            // session, where appending is the only option anyway.
            addToQueue.awaitEpisodeIdsNext(
                anime = anime,
                episodeIds = episodeIds,
                afterEpisodeId = stateData.value.currentEpisode?.id,
            )
            return
        }
        // AM (QUEUE_REBUILD_READ_ONLY) -->
        // A rebuild READS the queue; it must not write it. This used to
        // refreshBlock the session's entry here - delete its queued items and
        // re-insert the entry's whole episode list in one contiguous run -
        // which undid two things the user had done deliberately. Splitting a
        // source by dragging something into it was reassembled, because the
        // re-insert lands at the block's first run; and episodes deliberately
        // left out of the queue came back, because the list re-inserted is the
        // entry's, not the queue's. A rebuild fires on ANY queue change, the
        // user's own drag included, so it was undoing the very edit that
        // triggered it.
        //
        // The one case that legitimately changes a queued run's order is the
        // entry's shuffle seed, and that reorders the items already queued
        // among the positions they hold - so membership, the entry's place in
        // the queue, and anything interleaved between its runs all survive.
        if (!reshuffle) return
        val blockIds = existing.mapTo(mutableSetOf()) { it.id }
        val queued = queueRepository.getItems().filter { it.blockId in blockIds }
        val orderedItemIds = episodeIds.mapNotNull { episodeId ->
            queued.firstOrNull { it.episodeId == episodeId }?.id
        }
        queueRepository.reorderItems(orderedItemIds)
        // <-- AM (QUEUE_REBUILD_READ_ONLY)
    }

    /** The queue, in play order, as playlist entries. */
    private suspend fun queueEpisodes(): List<Episode> {
        return queueRepository.getItems()
            .mapNotNull { it.episodeId }
            .distinct()
            .mapNotNull { getEpisode.await(it)?.toDbEpisode() }
    }

    // AM (PLAYLIST_SOURCE_IDENTITY) -->
    /**
     * The entry each queued episode was queued as - see
     * [PlayerStateData.playlistQueuedEntryByEpisodeId].
     *
     * Resolved from the contributors the order already carries rather than by
     * reading the entries again: every id a queue item can name is either one
     * of them or the session's own host.
     */
    private suspend fun queuedEntriesByEpisodeId(host: Anime, ownerById: Map<Long, Anime>): Map<Long, Anime> {
        return queueRepository.getItems().mapNotNull { item ->
            val episodeId = item.episodeId ?: return@mapNotNull null
            val animeId = item.animeId ?: return@mapNotNull null
            val entry = ownerById[animeId] ?: host.takeIf { it.id == animeId } ?: return@mapNotNull null
            episodeId to entry
        }.toMap()
    }
    // <-- AM (PLAYLIST_SOURCE_IDENTITY)

    /**
     * The entries the queue draws on.
     *
     * Read off the queue rows directly: an item records the entry it was
     * queued as, so this needs no episode lookups.
     */
    private suspend fun queuedOwnerIds(): List<Long> {
        return queueRepository.getItems().mapNotNull { it.animeId }.distinct()
    }

    // AM (QUEUE_BLOCK_SEASONS) -->
    /** Blocks whose season resolve is in flight, so an expand cannot queue a second. */
    private val blockSeasonLoads = mutableSetOf<Long>()

    /**
     * Resolves [blockId]'s seasons, once, when its group is first expanded.
     *
     * Lazy rather than resolved with the playlist: the answer costs a full
     * episode-order resolve per queued entry, and a queue of twenty sources
     * would pay twenty of them on every playlist rebuild to answer a question
     * about groups the user has not opened. A collapsed group needs only its
     * title and its count, both of which the playlist already carries.
     *
     * An entry with one season resolves to [PlaylistSeasons.NONE], which is what
     * makes a source without seasons exactly one layer deep rather than a
     * source containing a single season containing its episodes.
     */
    fun loadBlockSeasons(blockId: Long) {
        val state = stateData.value
        if (state.playlistBlockSeasons.containsKey(blockId)) return
        if (!blockSeasonLoads.add(blockId)) return
        viewModelScope.launchIO {
            try {
                val episodeId = state.playlistBlockByEpisodeId.entries
                    .firstOrNull { it.value == blockId }
                    ?.key
                val entry = episodeId?.let { state.playlistQueuedEntryByEpisodeId[it] }
                val resolved = entry?.let { getEpisodeOrder.awaitResolved(it) }
                val seasons = if (resolved == null || resolved.seasons.size <= 1) {
                    PlaylistSeasons.NONE
                } else {
                    PlaylistSeasons(
                        seasonByEpisodeId = resolved.seasonByEpisodeId,
                        seasons = resolved.seasons,
                    )
                }
                updateStateData { it.copy(playlistBlockSeasons = it.playlistBlockSeasons + (blockId to seasons)) }
            } finally {
                blockSeasonLoads.remove(blockId)
            }
        }
    }
    // <-- AM (QUEUE_BLOCK_SEASONS)

    // AM (QUEUE_REORDER) -->
    // AM (QUEUE_SOURCE_INTERLEAVE) -->
    /**
     * Repositions a source that has no episodes queued yet - the coarse slot a
     * pending block waits in. A source with episodes is moved by
     * [moveQueueEpisodes], which can place it inside another source's run.
     *
     * Never touches the entries' own episode order.
     */
    fun reorderQueueBlocks(orderedBlockIds: List<Long>) {
        viewModelScope.launchNonCancellable {
            // Pending blocks have no episode rows to drag. Keep each one in its
            // existing slot while permuting the visible blocks around it.
            val allBlockIds = queueRepository.getBlocks().map { it.id }
            val visibleIds = orderedBlockIds.toSet()
            if (visibleIds.size != orderedBlockIds.size || !allBlockIds.containsAll(visibleIds)) {
                return@launchNonCancellable
            }
            val visible = orderedBlockIds.iterator()
            queueRepository.setBlockOrder(
                allBlockIds.map { blockId ->
                    if (blockId in visibleIds) visible.next() else blockId
                },
            )
        }
    }

    /** Moves selected queue episodes as one run, after [afterEpisodeId] or at the queue's start. */
    fun moveQueueEpisodes(episodeIds: List<Long>, afterEpisodeId: Long?) {
        viewModelScope.launchNonCancellable {
            val items = queueRepository.getItems()
            val selected = episodeIds.toSet()
            val itemIds = items.filter { item -> item.episodeId?.let(selected::contains) == true }.map { it.id }
            val afterItemId = afterEpisodeId?.let { episodeId ->
                items.firstOrNull { it.episodeId == episodeId }?.id
                    ?: return@launchNonCancellable
            }
            queueRepository.moveItems(itemIds, afterItemId)
        }
    }
    // <-- AM (QUEUE_REORDER)

    // AM (QUEUE_BLOCK_PROGRESS) -->
    /**
     * Records [episodeId] as where the user is in its block.
     *
     * Written on every episode switch, from the same choke point the trim
     * hangs off, so the queue's memory of a source is simply "the last thing
     * of it that played" without anything else having to notice a switch.
     *
     * The state copy is updated alongside the write rather than waiting for
     * the playlist to be rebuilt: a step back out of this block can happen on
     * the next tap, and the rebuild is not guaranteed to have run by then.
     */
    private suspend fun rememberQueueProgress(episodeId: Long) {
        val blockId = stateData.value.playlistBlockByEpisodeId[episodeId]
            ?: queueRepository.getItems().firstOrNull { it.episodeId == episodeId }?.blockId
            ?: return
        queueRepository.setBlockLastPlayedEpisode(blockId, episodeId)
        updateStateData { it.copy(playlistBlockLastPlayed = it.playlistBlockLastPlayed + (blockId to episodeId)) }
    }
    // <-- AM (QUEUE_BLOCK_PROGRESS)

    // AM (QUEUE_BLOCK_PROGRESS) -->
    /** Records that [episodeId] was watched to the threshold, for its block. */
    private suspend fun rememberQueueCompletion(episodeId: Long) {
        val blockId = stateData.value.playlistBlockByEpisodeId[episodeId]
            ?: queueRepository.getItems().firstOrNull { it.episodeId == episodeId }?.blockId
            ?: return
        queueRepository.setBlockLastPlayedCompleted(blockId, episodeId)
    }
    // <-- AM (QUEUE_BLOCK_PROGRESS)

    // AM (QUEUE_BLOCK_STRUCTURE) -->
    /** The queue's grouping, as the player reads it. */
    private data class QueueStructure(
        val blockByEpisodeId: Map<Long, Long>,
        val lastPlayedByBlockId: Map<Long, Long>,
    )

    /**
     * Reads the queue's blocks and which episode sits in which.
     *
     * Both halves come from the same pair of reads so they cannot disagree
     * about a block that was added or pruned between them.
     */
    private suspend fun queueStructure(): QueueStructure {
        val blockByEpisodeId = queueRepository.getItems()
            .mapNotNull { item -> item.episodeId?.let { it to item.blockId } }
            .toMap()
        val lastPlayedByBlockId = queueRepository.getBlocks()
            .mapNotNull { block -> block.lastPlayedEpisodeId?.let { block.id to it } }
            .toMap()
        return QueueStructure(blockByEpisodeId, lastPlayedByBlockId)
    }
    // <-- AM (QUEUE_BLOCK_STRUCTURE)

    /**
     * Keeps the playlist following the queue.
     *
     * The same shape as [observeShuffleSeed], and for the same reason: the
     * playlist is derived from the queue at setup time, sessions are
     * service-owned and outlive the player UI, so queueing something while
     * playback is running left the playlist built before the addition. Compared
     * against the ids the playlist was actually built with rather than by
     * counting emissions - the flow replays its current value on subscribe,
     * and a count-based skip would break the moment this resubscribes or the
     * session changes anime.
     *
     * [rebuildPlaylistPreservingCurrent] re-anchors the index on the episode
     * that is playing, so nothing about playback is touched: only what comes
     * next changes.
     */
    private fun observeQueue() {
        viewModelScope.launchIO {
            queueRepository.getItemsAsFlow()
                .map { items -> items.mapNotNull { it.episodeId }.distinct() }
                .distinctUntilChanged()
                .collectLatest { ids ->
                    // AM (A_RESOLVE_LASTS_AS_LONG_AS_ITS_QUEUE_ROW) -->
                    // Leaving the queue is the other half of a resolve's
                    // lifetime, and the half that did not exist: PREFETCH_TTL_MS
                    // retired one whose urls had aged, a slot cap retired ones
                    // that were neither aged nor gone, and nothing noticed an
                    // episode being removed, played past or trimmed out - the
                    // point at which its resolve can never be used again.
                    //
                    // Here rather than in a collector of its own: this already
                    // watches the queue for exactly these changes, and a second
                    // subscription to the same flow would be the same mechanic
                    // written twice. Ahead of the early return below, because an
                    // emptied session still has resolves to let go of.
                    //
                    // An empty list is ignored - the queue is read before it is
                    // filled, and pruning against that would throw away the
                    // resolve of whatever is playing.
                    if (ids.isNotEmpty()) {
                        synchronized(resolvedEpisodes) {
                            resolvedEpisodes.keys.filterNot { it in ids }
                                .forEach { resolvedEpisodes.remove(it) }
                        }
                    }
                    // <-- AM (A_RESOLVE_LASTS_AS_LONG_AS_ITS_QUEUE_ROW)
                    if (stateData.value.currentAnime == null) return@collectLatest
                    if (ids != stateData.value.playlistQueueIds) {
                        rebuildPlaylistPreservingCurrent()
                    }
                }
        }
    }
    // <-- AM (PLAYBACK_QUEUE)

    // AM (A_QUEUED_ENTRY_IS_WATCHED_NOT_SNAPSHOTTED) -->
    /**
     * Keeps the row behind every entry the playlist names current.
     *
     * Derived rather than re-snapshotted, the same shape as
     * [observePlaylistDownloads] below and for the same reason: the playlist
     * is not rebuilt for a change to an entry, because rebuilding it is what
     * decides play order, so a fact about an entry that the queue DISPLAYS has
     * to reach it some other way. Adding a queued source to the library is the
     * case that made this visible - the badge and the heart both read a
     * snapshot taken when the source was queued, so neither moved.
     *
     * Scoped to the entries the playlist names rather than observing the
     * library: the set is the queue's size, not the library's, so this costs
     * one listener per queued source however large the library grows. The ids
     * come off state, which is where both snapshots already live, so a queue
     * change reaches this through the playlist rebuild it already causes.
     *
     * Published only when it differs, because the recompute reads state and
     * writing unconditionally would feed itself.
     */
    private fun observePlaylistEntries() {
        viewModelScope.launchIO {
            stateData
                .map { state ->
                    buildSet {
                        addAll(state.playlistOwnerByAnimeId.keys)
                        state.playlistQueuedEntryByEpisodeId.values.forEach { add(it.id) }
                        state.currentAnime?.id?.let { add(it) }
                    }
                }
                .distinctUntilChanged()
                .flatMapLatest { ids ->
                    if (ids.isEmpty()) {
                        flowOf(emptyMap<Long, Anime>())
                    } else {
                        combine(ids.map { id -> getAnime.subscribe(id) }) { entries ->
                            entries.associateBy { it.id }
                        }
                    }
                }
                .collectLatest { live ->
                    if (live != stateData.value.playlistLiveEntryByAnimeId) {
                        updateStateData { it.copy(playlistLiveEntryByAnimeId = live) }
                    }
                }
        }
    }
    // <-- AM (A_QUEUED_ENTRY_IS_WATCHED_NOT_SNAPSHOTTED)

    // AM (PLAYLIST_SWIPE_ACTIONS) -->
    /**
     * Keeps the playlist's download states current.
     *
     * Derived rather than stored at setup: a download finishing while the
     * dialog is open has to change the swipe from "download" to "delete", and
     * the playlist is not rebuilt for that. Recomputed when the queue's own
     * downloads change or the playlist itself does, and published only when
     * the result differs - the recompute reads state, so publishing
     * unconditionally would feed itself.
     */
    private fun observePlaylistDownloads() {
        viewModelScope.launchIO {
            combine(
                stateData.map { it.currentPlaylist }.distinctUntilChanged(),
                downloadManager.queueState,
            ) { playlist, _ -> playlist }
                .collectLatest { playlist ->
                    val states = downloadStatesOf(playlist)
                    if (states != stateData.value.playlistDownloadStates) {
                        updateStateData { it.copy(playlistDownloadStates = states) }
                    }
                }
        }
    }

    /**
     * Download state per episode, resolved against each episode's OWN entry -
     * a merged entry's children and anything queued each own their files.
     */
    private fun downloadStatesOf(playlist: List<Episode>): Map<Long, Download.State> {
        val state = stateData.value
        val fallback = state.currentAnime ?: return emptyMap()
        return playlist.mapNotNull { episode ->
            val episodeId = episode.id ?: return@mapNotNull null
            val owner = state.playlistOwnerByAnimeId[episode.anime_id] ?: fallback
            val active = downloadManager.getQueuedDownloadOrNull(episodeId)
            // AM (A_TRASHED_LOCAL_FILE_IS_NOT_DOWNLOADED): was `isLocal() ||`.
            val downloaded = if (owner.isLocal()) {
                downloadManager.isLocalEpisodeDownloaded(episode.url)
            } else {
                downloadManager.isEpisodeDownloaded(
                    episode.name,
                    episode.scanlator,
                    episode.url,
                    // AM (CUSTOM_INFORMATION)
                    owner.ogTitle,
                    owner.source,
                )
            }
            val downloadState = when {
                active != null -> active.status
                downloaded -> Download.State.DOWNLOADED
                else -> Download.State.NOT_DOWNLOADED
            }
            episodeId to downloadState
        }.toMap()
    }
    // <-- AM (PLAYLIST_SWIPE_ACTIONS)

    private suspend fun setupTrackers(animeId: Long) {
        val tracks = getTracks.await(animeId)
        updateStateData { it.copy(hasTrackers = tracks.isNotEmpty()) }
    }

    /**
     * Builds the session's play order.
     *
     * AM (PLAYBACK_QUEUE): the queue IS that order. This entry's own episodes
     * are written into the queue as its block - in the order worked out below,
     * which is the entry's sort, shuffle and filters exactly as before - and
     * the playlist is then read back from the queue so everything already
     * queued plays in one list with it.
     *
     * [repositionQueueBlock] separates opening something from rebuilding the
     * playlist under it. Opening is "add to the queue and skip to it", so the
     * block is placed after whatever is playing; a rebuild (a shuffle-seed
     * change, the queue changing elsewhere) must leave the block where it is
     * and only refresh its contents.
     */
    private suspend fun setupEpisodeList(anime: Anime, repositionQueueBlock: Boolean = false) {
        // AM (CUSTOM_EPISODE_ORDER) -->
        // One source of truth for playlist order - the merged union, an
        // ordinary entry's own episodes, and any custom order the user has
        // set, all resolved in GetEpisodeOrder. The playlist plays what it is
        // handed, in the order it is handed: re-sorting by plain episode
        // number would interleave a merged entry's seasons back together
        // (S1E1, S2E1, ...) and would discard a custom order outright.
        val isMerged = anime.source == MergedSource.ID
        // AM (SHUFFLE_FOLLOWS_SEED) -->
        // Read once and recorded in state below. The playlist is derived from
        // this value, so it has to be possible to tell later whether the
        // playlist still matches the stored seed.
        val shuffleSeed = episodeShufflePreferences.seed(anime.id).get()
        // <-- AM (SHUFFLE_FOLLOWS_SEED)
        // AM (PLAYBACK_QUEUE) -->
        // The queue's other entries are declared as contributors to this
        // resolve, so every per-episode fact it returns - display names and
        // the single-episode rule, covers, custom names, the owning entry
        // itself - already covers them. Nothing about queued episodes is
        // special-cased below or merged in afterwards.
        val resolvedOrder = getEpisodeOrder.awaitResolved(anime, extraOwnerIds = queuedOwnerIds())
        // <-- AM (PLAYBACK_QUEUE)
        val rawEpisodes = resolvedOrder.episodes
        val isPreordered = resolvedOrder.isPreordered
        // Each episode of a merged entry belongs to a child, so download
        // checks must resolve the episode's real entry, not the merge parent.
        // AM (PLAYBACK_QUEUE): from the resolve rather than a second query of
        // the merge children, which is where this came from - and which could
        // never have known about a queued episode's entry.
        val ownerById = resolvedOrder.contributors
        // <-- AM (CUSTOM_EPISODE_ORDER)
        // AM (EPISODE_TAG_SEARCH) -->
        // One stub lookup per source, not per episode. Needed both by the
        // search scope below and by the state it is published into.
        val ownerSourceNames = ownerById.values
            .map { it.source }
            .distinct()
            .associateWith { sourceManager.getOrStub(it).name }
        // <-- AM (EPISODE_TAG_SEARCH)

        val episodes = rawEpisodes
            .let {
                // AM (CUSTOM_EPISODE_ORDER) -->
                // AM (EPISODE_NAMES): alphabetical sorts on the playlist row's
                // own label, the same names the entry screen lists, so the two
                // cannot disagree about what alphabetical means.
                if (isPreordered) {
                    it
                } else {
                    it.sortedWith(
                        getEpisodeSort(anime, sortDescending = false) { episode ->
                            resolvedOrder.displayNameByEpisodeId[episode.id] ?: episode.name
                        },
                    )
                }
                // <-- AM (CUSTOM_EPISODE_ORDER)
            }
            .run {
                if (basePreferences.downloadedOnly.get()) {
                    // AM (MERGED_SOURCES) -->
                    if (isMerged) {
                        filter {
                            val owner = ownerById[it.animeId] ?: anime
                            // AM (A_TRASHED_LOCAL_FILE_IS_NOT_DOWNLOADED)
                            if (owner.isLocal()) {
                                downloadCache.isLocalEpisodeDownloaded(it.url)
                            } else {
                                downloadCache.isEpisodeDownloaded(
                                    it.name,
                                    it.scanlator,
                                    it.url,
                                    // AM (CUSTOM_INFORMATION) -->
                                    owner.ogTitle,
                                    // <-- AM (CUSTOM_INFORMATION)
                                    owner.source,
                                    false,
                                )
                            }
                        }
                    } else {
                        filterDownloaded(anime, downloadCache)
                    }
                    // <-- AM (MERGED_SOURCES)
                } else {
                    this
                }
            }
            .map { it.toDbEpisode() }
            .let { sorted ->
                // Mirrors the episode list screen's shuffle via the same persisted
                // per-anime seed (EpisodeShufflePreferences), no explicit wiring needed.
                val seed = shuffleSeed
                if (seed == 0L) {
                    sorted
                } else {
                    // AM (SEASON_SCOPED_SHUFFLE) -->
                    sorted.shuffledWithinSeasons(
                        seed = seed,
                        idOf = { it.id ?: 0L },
                        seasonRankOf = { episode ->
                            episode.id
                                ?.let(resolvedOrder.seasonByEpisodeId::get)
                                ?.let(resolvedOrder.seasonRankByNumber::get)
                        },
                    )
                    // <-- AM (SEASON_SCOPED_SHUFFLE)
                }
            }

        // AM (PLAYLIST_SEARCH_SCOPE) -->
        // Read here, applied after the user filters below: the search is the
        // last thing that narrows the list, and the dialog needs the list as it
        // stands before it.
        val scopeQuery = PlaylistSearchScope.queryFor(anime.id)
        // <-- AM (PLAYLIST_SEARCH_SCOPE)

        // AM (PLAYBACK_QUEUE) -->
        // The episode this session is being set up for may
        // be a QUEUED one belonging to another entry, and `episodes` holds only
        // this entry's own. Reached by playing into the queue and then anything
        // rebuilding the playlist under it - a queue change, or a shuffle
        // toggle. Null is valid and is handled by the queue tail below. Do not
        // validate it against a queue snapshot: resolving the order above suspends,
        // and the queue can legitimately change before this continuation runs.
        val selectedEpisode = episodes.find { it.id == episodeId }
        // <-- AM (PLAYBACK_QUEUE)

        // AM (A_TRASHED_LOCAL_FILE_IS_NOT_DOWNLOADED): hoisted so the per-episode
        // lookup below is skipped entirely when neither clause can use it - the
        // two `||` clauses used to short-circuit it away by themselves.
        val downloadedFilterActive = anime.downloadedFilterRaw == Anime.EPISODE_SHOW_DOWNLOADED ||
            anime.downloadedFilterRaw == Anime.EPISODE_SHOW_NOT_DOWNLOADED
        val filtered = episodes.filterNot {
            // AM (MERGED_SOURCES) -->
            val owner = ownerById[it.anime_id] ?: anime
            // <-- AM (MERGED_SOURCES)
            // AM (A_TRASHED_LOCAL_FILE_IS_NOT_DOWNLOADED): asked once for both
            // clauses below, and asked in a way the local source can answer -
            // it had no branch of its own here at all, so a local entry
            // answered no to both and the downloaded filter emptied its own
            // playlist.
            val isDownloaded = when {
                !downloadedFilterActive -> false
                owner.isLocal() -> downloadManager.isLocalEpisodeDownloaded(it.url)
                else -> downloadManager.isEpisodeDownloaded(
                    it.name,
                    it.scanlator,
                    it.url,
                    // AM (CUSTOM_INFORMATION)
                    owner.ogTitle,
                    owner.source,
                )
            }
            (anime.unseenFilterRaw == Anime.EPISODE_SHOW_SEEN && !it.seen) ||
                (anime.unseenFilterRaw == Anime.EPISODE_SHOW_UNSEEN && it.seen) ||
                (
                    anime.downloadedFilterRaw == Anime.EPISODE_SHOW_DOWNLOADED &&
                        !isDownloaded
                    ) ||
                (
                    anime.downloadedFilterRaw == Anime.EPISODE_SHOW_NOT_DOWNLOADED &&
                        isDownloaded
                    ) ||
                (
                    anime.bookmarkedFilterRaw == Anime.EPISODE_SHOW_BOOKMARKED &&
                        !it.bookmark
                    ) ||
                (
                    anime.bookmarkedFilterRaw == Anime.EPISODE_SHOW_NOT_BOOKMARKED &&
                        it.bookmark
                    ) ||
                (
                    anime.fillermarkedFilterRaw == Anime.EPISODE_SHOW_FILLERMARKED &&
                        !it.fillermark
                    ) ||
                (
                    anime.fillermarkedFilterRaw == Anime.EPISODE_SHOW_NOT_FILLERMARKED &&
                        it.fillermark
                    )
        }.toMutableList()

        // AM (PLAYBACK_QUEUE): only for an episode of this entry. A queued one
        // is appended by the tail below, and forcing it in here would list it
        // twice and inside the entry's own episodes rather than after them.
        if (selectedEpisode != null && filtered.all { it.id != episodeId }) {
            filtered += listOf(selectedEpisode)
        }

        // AM (EPISODE_TAGS): resolved once for the host, then used both by the
        // scope below and by the playlist dialog's own search.
        val episodeTags = getEpisodeTags.await(anime)

        // AM (PLAYLIST_SEARCH_SCOPE) -->
        // The submitted search, last. Derived here rather than handed a frozen
        // list of ids, so a rehost or the shuffle rebuild re-applies it without
        // knowing it exists.
        //
        // filtered is kept as the unscoped list: the dialog searches that, not
        // the scoped result. Searching what the scope already produced can only
        // narrow further - you could never broaden or change a filter, because
        // the episodes you were trying to reach were not in the list being
        // searched.
        val unscoped = filtered.toList()
        // AM (PLAYBACK_QUEUE) -->
        // This entry's block, then the whole queue as the playlist. The block
        // carries `unscoped` - filters applied, search scope not - so the
        // scope stays a live narrowing of the playlist below rather than
        // something baked into stored rows.
        //
        // Episodes of OTHER entries need no special handling to play: merged
        // entries already put foreign episodes in this list, and
        // resolveEpisodeAnimeAndSource resolves each one's real anime and
        // source from its own anime_id rather than from the session's. The
        // session keeps reporting the entry it was opened on, exactly as it
        // does while playing a merge child.
        // Clear-on-episode-selection empties the queue at exactly this point:
        // the user has picked an episode from an entry (which is what
        // repositionQueueBlock marks), so the queue starts again from it.
        // Navigating the player's own playlist does not come through here.
        if (repositionQueueBlock &&
            playerPreferences.queueCleaning.get() == QueueCleaning.CLEAR_ON_EPISODE_SELECTION
        ) {
            queueRepository.clear()
        }
        syncQueueBlock(
            anime,
            unscoped,
            reposition = repositionQueueBlock,
            hostsTargetEpisode = selectedEpisode != null,
            // AM (QUEUE_REBUILD_READ_ONLY): only a changed shuffle seed asks
            // for a queued run to be reordered - see syncQueueBlock.
            reshuffle = shuffleSeed != stateData.value.playlistShuffleSeed,
        )
        val queuePlaylist = queueEpisodes()
        val playlistIds = queuePlaylist.mapNotNull { it.id }
        // AM (PLAYLIST_SOURCE_IDENTITY)
        val queuedEntryByEpisodeId = queuedEntriesByEpisodeId(anime, ownerById)
        // AM (QUEUE_BLOCK_STRUCTURE)
        val queueStructure = queueStructure()
        // <-- AM (PLAYBACK_QUEUE)
        // AM (PLAYBACK_QUEUE): over the queue playlist, not this entry's own
        // list - the scope narrows what plays, and what plays is the queue.
        val scoped = if (scopeQuery.isBlank()) {
            queuePlaylist
        } else {
            val queryNode = QueryNode.from(scopeQuery)
            val hostSourceName = sourceManager.getOrStub(anime.source).name
            queuePlaylist.filter { episode ->
                val owner = episode.anime_id?.let { ownerById[it] } ?: anime
                queryNode.matches(
                    EpisodeSearchFields(
                        displayName = episode.id
                            ?.let(resolvedOrder.displayNameByEpisodeId::get)
                            ?: episode.name,
                        episodeNumber = episode.episode_number.toDouble(),
                        scanlator = episode.scanlator,
                        anime = owner,
                        sourceName = ownerSourceNames[owner.source] ?: hostSourceName,
                        // AM (EPISODE_TAGS): the same resolved tags the entry
                        // screen matches on, so a playlist scope reads the same
                        // as the episode list it came from.
                        tags = episode.id?.let { episodeTags.byEpisodeId[it] }
                            ?: owner.genre.orEmpty(),
                    ),
                )
            }.let { scopedEpisodes ->
                // AM (PLAYBACK_QUEUE): selectedEpisode is nullable now, for a
                // session playing a QUEUED episode of another entry - see the
                // lookup above. Null means the playing episode is not one of
                // this entry's, so there is nothing for this fallback to
                // rescue from the scope filter: the queue tail carries it.
                when {
                    selectedEpisode == null -> scopedEpisodes
                    scopedEpisodes.any { episode -> episode.id == episodeId } -> scopedEpisodes
                    else -> scopedEpisodes + selectedEpisode
                }
            }
        }
        // <-- AM (PLAYLIST_SEARCH_SCOPE)

        // AM (CUSTOM_EPISODE_ORDER) -->
        // AM (SEASON_SCOPED_SHUFFLE) -->
        // The shuffle exclusion here is gone. It existed because a flat
        // shuffle crossed a season boundary on nearly every step, which would
        // have prompted constantly; shuffledWithinSeasons keeps seasons in
        // sequence and scrambles only within them, so boundaries are
        // monotonic again and the prompt fires once per season as it does
        // unshuffled.
        // <-- AM (SEASON_SCOPED_SHUFFLE)
        val playlistSeasonById = if (resolvedOrder.seasonNumbers.size <= 1) {
            emptyMap()
        } else {
            resolvedOrder.seasonByEpisodeId
        }
        updateStateData {
            it.copy(
                // AM (PLAYBACK_QUEUE) -->
                currentPlaylist = scoped,
                playlistQueueIds = playlistIds,
                // <-- AM (PLAYBACK_QUEUE)
                // AM (PLAYLIST_SEARCH_SCOPE) -->
                // AM (PLAYBACK_QUEUE): the queue before the scope narrows it -
                // the dialog searches this, so it searches everything queued.
                playlistUnscoped = queuePlaylist,
                // <-- AM (PLAYLIST_SEARCH_SCOPE)
                // AM (EPISODE_TAG_SEARCH) -->
                playlistOwnerByAnimeId = ownerById,
                playlistOwnerSourceNames = ownerSourceNames,
                // <-- AM (EPISODE_TAG_SEARCH)
                // AM (PLAYLIST_SOURCE_IDENTITY)
                playlistQueuedEntryByEpisodeId = queuedEntryByEpisodeId,
                // AM (QUEUE_BLOCK_STRUCTURE) -->
                playlistBlockByEpisodeId = queueStructure.blockByEpisodeId,
                playlistBlockLastPlayed = queueStructure.lastPlayedByBlockId,
                // <-- AM (QUEUE_BLOCK_STRUCTURE)
                // AM (SHUFFLE_FOLLOWS_SEED) -->
                playlistShuffleSeed = shuffleSeed,
                // <-- AM (SHUFFLE_FOLLOWS_SEED)
                // AM (PLAYLIST_SEARCH_SCOPE) -->
                playlistSearchQuery = scopeQuery,
                // <-- AM (PLAYLIST_SEARCH_SCOPE)
                playlistSeasonById = playlistSeasonById,
                // AM (NAMED_SEASONS) -->
                playlistSeasons = resolvedOrder.seasons,
                // <-- AM (NAMED_SEASONS)
                // AM (EPISODE_NAMES) -->
                playlistEpisodeNames = resolvedOrder.displayNameByEpisodeId,
                // <-- AM (EPISODE_NAMES)
                // AM (EPISODE_TAGS)
                playlistEpisodeTags = episodeTags.byEpisodeId,
            )
        }
        // AM (LIVE_EPISODE_NAMES)
        observePlaylistNames(resolvedOrder.displayNameByEpisodeId, ownerById.keys.ifEmpty { setOf(anime.id) })
        // <-- AM (CUSTOM_EPISODE_ORDER)
    }

    // AM (CONTENT_AGNOSTIC_SESSION) -->
    // The "is this streaming or a local file" test moved onto PlaybackSource,
    // where it belongs: it is a fact about where the stream comes from, which
    // is the source's whole subject. Still returns null when the session has no
    // resolved episode anime/source yet, exactly as before.
    private fun isEpisodeOnline(episode: Episode): Boolean? {
        val currentState = stateData.value

        // AM (MERGED_SOURCES) -->
        val anime = currentState.currentEpisodeAnime ?: return null
        val source = currentState.currentEpisodeSource ?: return null
        // <-- AM (MERGED_SOURCES)
        val displayAnime = currentState.currentAnime ?: return null
        return librarySourceFor(
            episode = episode,
            anime = anime,
            source = source,
            displayAnime = displayAnime,
        ).isOnline()
    }

    // AM (CONTENT_AGNOSTIC_SESSION) -->
    /**
     * The current session's queue.
     *
     * Derived from state on each read rather than held, so it can never
     * disagree with the playlist the UI is showing - which is rebuilt whenever
     * the shuffle seed changes and re-scoped by playlist search. Returns null
     * before an entry is loaded, where there is no order to speak of.
     */
    private val playbackQueue: PlaybackQueue?
        get() {
            externalQueue?.let { return it }
            val state = stateData.value
            val animeId = state.currentAnime?.id ?: return null
            return LibraryPlaybackQueue(
                animeId = animeId,
                episodeIds = state.currentPlaylist.map { it.id },
                // AM (QUEUE_BLOCK_STRUCTURE)
                blockByEpisodeId = state.playlistBlockByEpisodeId,
            )
        }
    // <-- AM (CONTENT_AGNOSTIC_SESSION)

    // AM (EXTERNAL_PLAYBACK) -->
    /**
     * The externally-opened video this session is playing, or null for an
     * ordinary library session.
     *
     * Deliberately NOT in [PlayerStateData]: every library feature in this
     * ViewModel already guards on `currentAnime`/`currentEpisode` being
     * non-null (there is not one force-unwrap among the 46 reads of
     * currentAnime), so an external session leaving both null makes trackers,
     * history, the episode list, prefetch, season advance and add-to-library
     * no-op on their own, without a single `if (isExternal)` added to any of
     * them. That is the payoff for steps 1-3: external playback is the absence
     * of library state, not a second mode running alongside it.
     */
    private var externalSource: ExternalPlaybackSource? = null

    /** The external session's order - see [playbackQueue]. */
    private var externalQueue: PlaybackQueue? = null

    // AM (EXTERNAL_FOLDER_GRANT) -->
    /** The opened file's own name, for finding it inside a granted folder. */
    private var externalFileName: String? = null

    /**
     * Publishes whether offering folder access would do anything.
     *
     * This was a plain getter read straight from the dialog, which Compose cannot
     * observe: it was evaluated once during composition - before loadExternal had
     * set externalSource - captured false and never recomposed, so the Grant
     * action never appeared and the dialog only ever offered OK. Anything the UI
     * decides on has to live in state that it collects.
     */
    private fun publishCanGrantExternalFolder() {
        // AM (EXTERNAL_FOLDER_GRANT_LOCAL_ONLY) -->
        // Only a file has a folder. The grant exists so the directory holding
        // the opened video can be listed for next/previous and registered as a
        // local source entry - a stream has no directory to pick, the picker
        // would open at nothing (externalFolderPickerStart is null for a
        // remote url, since realFilePath cannot resolve one), and whatever the
        // user chose could not contain the video anyway.
        //
        // isOnline() is the source's own answer to "is mpv reading a network
        // url", already used to drive the streaming-only affordances - so this
        // asks the existing question rather than re-deriving it from the
        // scheme here.
        val canGrant = canGrantExternalFolder()
        updateStateData { it.copy(canGrantExternalFolder = canGrant) }

        // AM (EXTERNAL_FOLDER_GRANT_DISMISS_ON_LEAVE) -->
        // The dialog belongs to the external file that could use the grant. If
        // playback has become a library episode (or the folder is now granted),
        // leaving it open would ask about a source the user is no longer viewing.
        if (!canGrant && uiData.value.dialogShown == Dialogs.ExternalFolder) {
            setDialog(Dialogs.None)
        }
        // <-- AM (EXTERNAL_FOLDER_GRANT_DISMISS_ON_LEAVE)
    }

    /**
     * Whether a folder grant is worth offering for the session in hand.
     *
     * Only a file has a folder to grant. A stream has no directory to pick, and
     * a folder already granted has nothing left to ask for. Both the dialog's
     * Grant action and the choice of which dialog to open ask this, so the two
     * cannot disagree about what an external session is.
     */
    private fun canGrantExternalFolder(): Boolean =
        externalSource?.isOnline() == false && externalQueue !is ExternalFolderQueue
    // <-- AM (EXTERNAL_FOLDER_GRANT_LOCAL_ONLY)

    /**
     * Where the folder picker should open, or null when it cannot be worked out.
     *
     * ACTION_OPEN_DOCUMENT_TREE takes EXTRA_INITIAL_URI, which
     * ActivityResultContracts.OpenDocumentTree passes as its input - so the
     * picker can open already showing the folder the video is in, leaving the
     * user to confirm rather than navigate to a location the app already knows.
     *
     * Captured at load time, like [externalFileName], because deriving it needs
     * the file's real path and the launching app's grant may be gone by the time
     * the dialog is opened.
     */
    private var externalFolderPickerStart: Uri? = null

    /** Read by the UI to open the picker at the right place - see above. */
    val externalFolderPickerStartUri: Uri? get() = externalFolderPickerStart

    /**
     * A storage-provider document URI for [realPath]'s parent directory.
     *
     * The storage provider names a document `<volume>:<path within volume>`, so
     * this is a translation of a path already in hand rather than a lookup -
     * `/storage/emulated/0/Movies/x.mkv` becomes `primary:Movies`, and
     * `/storage/75D7-DC5F/Anime/x.mkv` becomes `75D7-DC5F:Anime`.
     *
     * Only a starting point for the picker: a wrong guess costs the user some
     * navigating, which is exactly what they faced before, so anything
     * unrecognised returns null rather than being forced into a shape.
     */
    private fun folderPickerStartFor(realPath: String): Uri? {
        val docId = parentDocumentIdFor(realPath) ?: return null
        return runCatching {
            DocumentsContract.buildDocumentUri(EXTERNAL_STORAGE_PROVIDER, docId)
        }.getOrNull()
    }

    /** The storage provider's document id for [realPath]'s parent, or null. */
    private fun parentDocumentIdFor(realPath: String): String? {
        val parent = realPath.substringBeforeLast('/', "").takeIf { it.isNotBlank() } ?: return null
        val (volume, relative) = when {
            parent.startsWith(PRIMARY_VOLUME_PATH) ->
                "primary" to parent.removePrefix(PRIMARY_VOLUME_PATH).trim('/')
            parent.startsWith("/storage/") -> {
                val rest = parent.removePrefix("/storage/")
                rest.substringBefore('/') to rest.substringAfter('/', "")
            }
            else -> return null
        }
        if (volume.isBlank()) return null
        return if (relative.isBlank()) "$volume:" else "$volume:$relative"
    }

    /**
     * The already-granted folder containing [realPath], or null when none is.
     *
     * A grant taken through [applyExternalFolderGrant] is persisted, so a later
     * video in the same folder - or anywhere under the same granted tree - needs
     * no second ask. Without this, "persisted" was only true in principle: every
     * load started from a single-item queue and the user had to grant the same
     * folder again.
     *
     * Any persisted READ tree whose document id is the folder's or an ancestor of
     * it counts, which is what makes a grant on a parent directory cover the
     * folders inside it. The app's own storage tree is one of these, so files
     * under it are covered too.
     */
    private fun persistedFolderUriFor(realPath: String): Uri? {
        val parentDocId = parentDocumentIdFor(realPath) ?: return null
        return context.contentResolver.persistedUriPermissions
            .asSequence()
            .filter { it.isReadPermission }
            .mapNotNull { permission ->
                val treeDocId = runCatching {
                    DocumentsContract.getTreeDocumentId(permission.uri)
                }.getOrNull() ?: return@mapNotNull null
                if (parentDocId != treeDocId && !parentDocId.startsWith("$treeDocId/")) {
                    return@mapNotNull null
                }
                runCatching {
                    DocumentsContract.buildDocumentUriUsingTree(permission.uri, parentDocId)
                }.getOrNull()
            }
            .firstOrNull()
    }


    /**
     * Registers a folder the user has just granted as a local source entry.
     *
     * This is what the grant is for. The local source already turns a directory
     * of videos into an entry with episodes, already has a queue dialog for those
     * episodes, and already plays them - so a granted folder becomes one of its
     * entries and every one of those behaviours arrives with it. The session then
     * switches onto the episode the opened file now is, which is why the queue the
     * user sees afterwards is the real episode list and not a second one built for
     * external files.
     *
     * Three steps, in order, each the app's own: persist the tree (the same
     * persisted-tree mechanism the configured storage directory uses, not a new
     * permission), register it in [StoragePreferences.extraLocalFolders] so the
     * local source covers it from now on, and refresh it through
     * [UpdateAnimeFromRemote], which is the one path every other entry in the app
     * is filled by - cover and background extracted from the video, episode list
     * synced, episode thumbnails generated in the background.
     *
     * Falls back to the folder-queue behaviour if any of that does not come off -
     * an unlistable tree, a file that is not in the granted folder - so the grant
     * is never a dead end. next/previous work either way; what the fallback loses
     * is the episode list and everything else a library entry has.
     */
    fun applyExternalFolderGrant(treeUri: Uri) {
        val source = externalSource ?: return
        viewModelScope.launchNonCancellable {
            withIOContext {
                runCatching {
                    // Write as well as read, because a local source entry is
                    // written INTO its own folder: cover.jpg by LocalCoverManager,
                    // the background and the episode thumbnails the same way. The
                    // picker returns both flags, so nothing extra is asked of the
                    // user - a read-only grant just made every one of those writes
                    // fail and the entry came up with no artwork.
                    context.contentResolver.takePersistableUriPermission(
                        treeUri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                    )
                }.onFailure {
                    logcat(LogPriority.INFO, it) { "EXTERNAL_FOLDER could not persist grant for $treeUri" }
                }
            }

            updateUiData { it.copy(dialogShown = Dialogs.None) }

            // The switch is done here rather than inside the registration so that
            // a failure in it cannot land in the fallback below with the session
            // already half moved onto a library entry.
            val registered = registerGrantedFolderAsLocalEntry(
                treeUri = treeUri,
                resumeSeconds = playbackData.value.position.toLong(),
            )
            if (registered != null) {
                val (animeId, episodeId) = registered
                externalSource = null
                externalQueue = null
                publishCanGrantExternalFolder()
                switchToAnime(
                    animeId = animeId,
                    episodeId = episodeId,
                    hostList = "",
                    hostIndex = -1,
                    vidIndex = -1,
                )
                return@launchNonCancellable
            }

            val queue = withIOContext {
                ExternalFolderQueue.create(
                    context = context,
                    treeUri = treeUri,
                    openedUri = source.sessionKey.uri,
                    openedFileName = externalFileName,
                )
            }
            if (queue == null) {
                showMessage(AYMR.strings.no_available_videos)
                return@launchNonCancellable
            }

            externalQueue = queue
            publishCanGrantExternalFolder()
            val index = queue.indexOf(source.sessionKey)
            updateStateData {
                it.copy(
                    currentPlaylistIndex = index,
                    hasPreviousEpisode = queue.hasPrevious(index),
                    hasNextEpisode = queue.hasNext(index),
                )
            }
        }
    }

    /**
     * Scans [treeUri] in as a local source entry, returning its anime and episode.
     *
     * Returns null - leaving nothing registered behind it - whenever the folder
     * does not come out as an entry holding the file being played, which includes
     * the user having picked some other folder entirely.
     *
     * The playing position is written onto the episode row before returning - see
     * the note at that write.
     */
    // AM (EXTERNAL_STREAM_SOURCE) -->
    /**
     * The anime and episode ids now standing for [source], or null if the entry
     * could not be made.
     *
     * The url written on the entry is the stream url, and
     * [ExternalStreamSource.getEpisodeList] gives the entry one episode holding
     * that same url, so the ordinary episode-sync path produces the row and
     * nothing has to be remembered about this session for the episode to resolve
     * later.
     */
    private suspend fun registerStreamAsEntry(
        source: ExternalPlaybackSource,
        resumeSeconds: Long,
    ): Pair<Long, Long>? {
        val streamSource = sourceManager.get(ExternalStreamSource.ID) as? AnimeHttpSource ?: return null
        val entry = networkToLocalAnime(
            SAnime.create().apply {
                url = source.sessionKey.uri.toString()
                title = source.title
            }.toDomainAnime(ExternalStreamSource.ID),
        )
        updateAnimeFromRemote.awaitEpisodesUpdate(
            source = streamSource,
            anime = entry,
            fetchDetails = false,
            fetchEpisodes = true,
            manualFetch = true,
        ).onFailure {
            logcat(LogPriority.INFO, it) { "EXTERNAL_STREAM episode sync failed for ${entry.id}" }
        }

        val episodeId = getEpisodesByAnimeId.await(entry.id).firstOrNull()?.id ?: return null

        // Written onto the row rather than threaded through the switch, for the
        // same reason the folder case does it: setVideo resumes from what the
        // database says, so this is the one resume path every episode uses.
        if (resumeSeconds > 0L) {
            runCatching {
                updateEpisode.await(
                    EpisodeUpdate(
                        id = episodeId,
                        lastSecondSeen = resumeSeconds,
                        totalSeconds = playbackData.value.duration.toLong()
                            .takeIf { it > resumeSeconds } ?: 0L,
                    ),
                )
            }
        }
        return entry.id to episodeId
    }
    // <-- AM (EXTERNAL_STREAM_SOURCE)

    private suspend fun registerGrantedFolderAsLocalEntry(
        treeUri: Uri,
        resumeSeconds: Long,
    ): Pair<Long, Long>? {
        val fileName = externalFileName
        if (fileName.isNullOrBlank()) {
            logcat(LogPriority.INFO) { "EXTERNAL_FOLDER no file name to look for in $treeUri" }
            return null
        }
        val local = sourceManager.get(LocalSource.ID) as? LocalSource ?: return null

        val treeUriString = treeUri.toString()
        val animeUrl = localSourceFileSystem.entryUrlForGrantedFolder(treeUriString)

        // Registered before the scan, not after: resolving animeUrl back to a
        // directory is a membership test against this very preference, so the
        // folder has to be in it for the scan to be able to list anything. Undone
        // again below if the folder turns out not to be what was wanted, so a
        // picked-by-mistake folder does not linger in the local source.
        storagePreferences.extraLocalFolders.set(
            storagePreferences.extraLocalFolders.get() + treeUriString,
        )

        val resolved = try {
            scanGrantedFolderEntry(local, animeUrl, fileName)
        } catch (e: Exception) {
            logcat(LogPriority.INFO, e) { "EXTERNAL_FOLDER could not register $treeUri" }
            null
        }

        if (resolved == null) {
            storagePreferences.extraLocalFolders.set(
                storagePreferences.extraLocalFolders.get() - treeUriString,
            )
            return null
        }

        // Written onto the episode row rather than threaded through the switch:
        // setVideo resumes an episode from what the database says, so this is how
        // the reload lands where the video already is, through the one resume path
        // every other episode uses. Passed in rather than read from playbackData
        // because the two callers mean different things by it - one is interrupting
        // a playing file, the other has not started one yet, where playbackData
        // still describes whatever played last.
        if (resumeSeconds > 0L) {
            runCatching {
                updateEpisode.await(
                    EpisodeUpdate(
                        id = resolved.second,
                        lastSecondSeen = resumeSeconds,
                        totalSeconds = playbackData.value.duration.toLong()
                            .takeIf { it > resumeSeconds } ?: 0L,
                    ),
                )
            }
        }

        logcat(LogPriority.INFO) {
            "EXTERNAL_FOLDER $treeUri registered as local entry ${resolved.first}, " +
                "episode ${resolved.second}"
        }
        return resolved
    }

    /**
     * The anime and episode ids [animeUrl] now addresses, or null when the folder
     * holds no episode named [fileName].
     *
     * Separate from its caller only so that each bail-out can be a plain return
     * while the caller still gets one place to catch from and one place to undo
     * the registration.
     */
    private suspend fun scanGrantedFolderEntry(
        local: LocalSource,
        animeUrl: String,
        fileName: String,
    ): Pair<Long, Long>? {
        val title = withIOContext { localSourceFileSystem.getEntryTitle(animeUrl) }
        if (title.isBlank()) {
            logcat(LogPriority.INFO) { "EXTERNAL_FOLDER $animeUrl resolved to no directory" }
            return null
        }

        // Checked against the directory rather than by scanning it for episodes:
        // the scan belongs to the refresh below, and all this has to decide is
        // whether the folder is the one holding the file being played.
        val holdsFile = withIOContext {
            localSourceFileSystem.getFilesInAnimeDirectory(animeUrl).any { it.name == fileName }
        }
        if (!holdsFile) {
            logcat(LogPriority.INFO) { "EXTERNAL_FOLDER $fileName is not in $animeUrl" }
            return null
        }

        val anime = networkToLocalAnime(
            SAnime.create().apply {
                url = animeUrl
                this.title = title
            }.toDomainAnime(LocalSource.ID),
        )

        // The app's own refresh, not a hand-rolled sync. It runs
        // getAnimeEpisodeUpdate (which extracts the cover and background from the
        // video), writes those onto the entry, syncs the episode list, and kicks
        // off LocalSource.generateMissingThumbnails in the background - every one
        // of which an episode list built here by hand would have skipped, which is
        // exactly why the first version came up with no artwork.
        updateAnimeFromRemote.awaitEpisodesUpdate(
            source = local,
            anime = anime,
            fetchDetails = true,
            fetchEpisodes = true,
            manualFetch = true,
        ).onFailure {
            logcat(LogPriority.INFO, it) { "EXTERNAL_FOLDER refresh failed for $animeUrl" }
        }

        val episodeId = getEpisodesByAnimeId.await(anime.id)
            .firstOrNull { it.url == "$animeUrl/$fileName" }
            ?.id
            ?: return null

        return anime.id to episodeId
    }

    /**
     * Steps to the adjacent file in the granted folder.
     *
     * Runs on episodeChangeJob like every other load, so a rapid next-next
     * cancels the first cleanly instead of racing two loads against one mpv, and
     * calls [loadExternal] rather than [changeToExternal] - which would cancel
     * the very job this runs on.
     *
     * Position starts from zero rather than carrying over: a different file has
     * nothing to do with where this one had got to, which is also why
     * changeEpisode() does not carry one.
     */
    private fun nextExternal(next: Boolean) {
        episodeChangeJob?.cancel()
        episodeChangeJob = viewModelScope.launch {
            val current = externalSource?.sessionKey ?: return@launch
            val queue = externalQueue ?: return@launch
            val index = queue.indexOf(current)
            if (index == -1) return@launch
            val target = queue.keyAt(index + if (next) 1 else -1) as? SessionKey.External
                ?: return@launch
            loadExternal(uri = target.uri, title = null, positionMs = 0L)
        }
    }
    // <-- AM (EXTERNAL_FOLDER_GRANT)

    // AM (EXTERNAL_RESUME_POSITION) -->
    /**
     * Where an external session should start, in milliseconds, pending its load.
     *
     * Deliberately the same shape as RecentPositionManager.consume(): a
     * one-shot value the resume decision takes if it is there. Clearing on read
     * is what makes it one-shot - without that, a later hoster/quality switch on
     * the same file (which also runs through setVideo) would jump back to the
     * position this session originally resumed from.
     */
    private var pendingExternalResumeMs: Long? = null

    private fun consumePendingExternalResume(): Long? {
        val pending = pendingExternalResumeMs ?: return null
        pendingExternalResumeMs = null
        return pending / 1000L
    }
    // <-- AM (EXTERNAL_RESUME_POSITION)

    /**
     * What this session has actually settled on, whatever kind it is.
     *
     * PlayerHostScreen's reconciliation effect needs to record where a load
     * ENDED UP rather than what was asked for (see its recordSettledTarget -
     * a failed load rolls the session back, and writing the request would
     * leave the host reconciling against an entry the ViewModel abandoned).
     * It used to read currentAnime/currentEpisode for that, which an external
     * session has neither of; a key answers for both kinds.
     */
    val settledSessionKey: SessionKey?
        get() {
            externalSource?.let { return it.sessionKey }
            val state = stateData.value
            val animeId = state.currentAnime?.id ?: return null
            val episodeId = state.currentEpisode?.id ?: return null
            return SessionKey.Library(animeId = animeId, episodeId = episodeId)
        }

    // AM (EXTERNAL_PREFERS_LIBRARY) -->
    /**
     * The library episode [uri] already is, or null when it is not one.
     *
     * The local source stores an entry's directory name as `anime.url` and
     * `"<anime.url>/<fileName>"` as `episode.url` (see LocalSource.getEpisodeList
     * and EpisodeLoader.getHostersOnLocal), so a real path under the local source
     * directory identifies both rows with no scan and no new state.
     *
     * Located by the local source directory's NAME inside the resolved path
     * rather than by comparing against that directory's own path, which - being a
     * SAF tree - generally has none. Season subfolders fall out for free:
     * `anime.url` is every segment between the local source directory and the
     * file, which is exactly how LocalSource builds a season entry's url.
     */
    private suspend fun resolveLibraryEpisode(uri: String): Pair<Long, Long>? {
        val realPath = uri.toUri().realFilePath(
            context,
            heldFd = PlayerMediaHolder.heldExternalFd(uri),
        ) ?: return null
        return try {
            resolveLocalSourceEpisode(realPath)
                ?: resolveGrantedFolderEpisode(realPath)
                ?: resolveDownloadedEpisode(realPath)
        } catch (e: Exception) {
            logcat(LogPriority.INFO, e) { "EXTERNAL_PREFERS_LIBRARY lookup failed for $realPath" }
            null
        }
    }

    /** Segments of [realPath] below the directory named [dirName], or null. */
    private fun segmentsUnder(realPath: String, dirName: String?): List<String>? {
        if (dirName.isNullOrBlank()) return null
        val marker = "/$dirName/"
        val markerAt = realPath.indexOf(marker)
        if (markerAt == -1) return null
        return realPath.substring(markerAt + marker.length).split('/')
    }

    private suspend fun resolveLocalSourceEpisode(realPath: String): Pair<Long, Long>? {
        val segments = segmentsUnder(realPath, storageManager.getLocalSourceDirectory()?.name)
            ?: return null
        if (segments.size < 2) return null

        val animeUrl = segments.dropLast(1).joinToString("/")
        val episodeUrl = segments.joinToString("/")

        val anime = getAnimeByUrlAndSourceId.await(animeUrl, LocalSource.ID) ?: return null
        val episodeId = getEpisodesByAnimeId.await(anime.id)
            .firstOrNull { it.url == episodeUrl }
            ?.id
            ?: return null
        return anime.id to episodeId
    }

    /**
     * The granted-folder episode [realPath] is, or null when it is not one.
     *
     * A folder granted through [applyExternalFolderGrant] is a local source entry
     * from then on, so the SECOND video opened from it is a library episode and
     * must resolve as one - without this, every video in a granted folder came up
     * external again and the grant was worth exactly one video.
     *
     * Matched on the storage provider's document id rather than on the path: the
     * entry's url is a percent-encoded tree uri, which no path can be turned into,
     * but the registered tree's document id and the file's parent's document id
     * are the same string for the same directory.
     */
    private suspend fun resolveGrantedFolderEpisode(realPath: String): Pair<Long, Long>? {
        val parentDocId = parentDocumentIdFor(realPath) ?: return null
        val fileName = realPath.substringAfterLast('/').takeIf { it.isNotBlank() } ?: return null

        val animeUrl = storagePreferences.extraLocalFolders.get()
            .firstOrNull { registered -> folderDocumentIdOf(registered) == parentDocId }
            ?.let { localSourceFileSystem.entryUrlForGrantedFolder(it) }
            ?: return null

        val anime = getAnimeByUrlAndSourceId.await(animeUrl, LocalSource.ID) ?: return null
        val episodeId = getEpisodesByAnimeId.await(anime.id)
            .firstOrNull { it.url == "$animeUrl/$fileName" }
            ?.id
            ?: return null
        return anime.id to episodeId
    }

    /**
     * Which directory a registered folder uri names, as a document id.
     *
     * A registered uri is whichever uri the folder was reached by, and those come
     * in two shapes: a tree uri the user picked directly, where the tree document
     * IS the folder, and a document-under-tree uri built from an ancestor grant,
     * where the tree document is the ancestor and the document is the folder. The
     * document id answers for the folder in both, which the tree id does not.
     */
    private fun folderDocumentIdOf(uri: String): String? {
        val parsed = runCatching { Uri.parse(uri) }.getOrNull() ?: return null
        return runCatching { DocumentsContract.getDocumentId(parsed) }.getOrNull()
            ?: runCatching { DocumentsContract.getTreeDocumentId(parsed) }.getOrNull()
    }

    /**
     * The downloaded episode [realPath] is, or null when it is not one.
     *
     * A download lives at `<downloads>/<sourceDir>/<animeDir>/<episodeDir>`, and
     * all three names are sanitised through DiskUtil.buildValidFilename (see
     * DownloadProvider), so the path cannot be reversed into titles. The names
     * are computed FORWARD for candidates instead and compared - which is also
     * how DownloadCache matches them, so the two agree by construction rather
     * than by a second guess at the sanitising rules.
     *
     * Candidates come from the favourites, because a download only exists for a
     * library entry. The episode segment is either `<episodeDir>` (a folder with
     * the video inside) or `<episodeDir>.mkv` (a single file), so both shapes are
     * accepted - see Downloader, which writes either depending on the download.
     */
    private suspend fun resolveDownloadedEpisode(realPath: String): Pair<Long, Long>? {
        val segments = segmentsUnder(realPath, storageManager.getDownloadsDirectory()?.name)
            ?: return null
        if (segments.size < 3) return null

        val sourceDirName = segments[0]
        val animeDirName = segments[1]
        val episodeSegment = segments[2]

        val candidates = getFavorites.await()
            .filter { downloadProvider.getAnimeDirName(it.ogTitle) == animeDirName }
        for (anime in candidates) {
            val source = sourceManager.get(anime.source) ?: continue
            if (downloadProvider.getSourceDirName(source) != sourceDirName) continue

            val episode = getEpisodesByAnimeId.await(anime.id).firstOrNull { ep ->
                val dirName = downloadProvider.getEpisodeDirName(ep.name, ep.scanlator, ep.url)
                dirName.isNotBlank() &&
                    (episodeSegment == dirName || episodeSegment.substringBeforeLast('.') == dirName)
            } ?: continue

            return anime.id to episode.id
        }
        return null
    }
    // <-- AM (EXTERNAL_PREFERS_LIBRARY)

    /**
     * Plays a video handed to us from outside the app.
     *
     * Does NOT go through [loadHosters]/[loadVideo], and that is a correction
     * to what PlaybackSource's own doc comment claims. Those two require a
     * non-null `currentEpisodeSource` - loadHosters throws without one, and
     * loadVideo needs it for `getResolvedVideo` - because their job is to turn
     * a source's hoster into a playable URL. An external URI IS already that
     * URL: there is nothing to resolve, no quality to pick between, no hoster
     * to fail over to. So this seeds the hoster state the UI reads as already
     * READY and goes straight to [setVideo], which (unlike those two) reads
     * the source as `as? AnimeHttpSource` and tolerates its absence.
     *
     * What step 3b's reasoning got right is the STATE shape - one Hoster
     * holding one Video, so the quality sheet and hoster UI render an external
     * file without knowing it is one. What it got wrong was assuming the
     * resolution pipeline came along with that shape. It does not, and forcing
     * it to would have meant inventing a stub AnimeSource for files that have
     * no source - exactly the sentinel-shaped workaround this whole refactor
     * exists to avoid.
     */
    fun changeToExternal(
        uri: String,
        title: String?,
        positionMs: Long = 0L,
        // AM (EXTERNAL_APP_LABEL)
        appLabel: String? = null,
    ) {
        episodeChangeJob?.cancel()
        // AM (EXTERNAL_APP_LABEL)
        // Held for the session rather than passed along: the save that uses it
        // happens long after the load, and after switchToAnime has cleared
        // everything else about where this came from.
        externalAppLabel = appLabel
        episodeChangeJob = viewModelScope.launch {
            loadExternal(uri, title, positionMs)
        }
    }

    // AM (EXTERNAL_APP_LABEL)
    /** The app this session was opened from - see LocalSourceTarget. */
    private var externalAppLabel: String? = null

    // AM (EXTERNAL_FOLDER_GRANT) -->
    /**
     * The load itself, separated from [changeToExternal] so folder navigation
     * can reuse it.
     *
     * [changeToExternal] cancels episodeChangeJob before launching, which is
     * right for a request arriving from outside the app but fatal if called
     * from inside that job - it would cancel the coroutine making the call.
     * Everything that loads an external file goes through this, and exactly one
     * place owns the job.
     */
    private suspend fun loadExternal(uri: String, title: String?, positionMs: Long = 0L) {
        // AM (EXTERNAL_PREFERS_LIBRARY) -->
        // A file handed to us from outside is very often one this app already
        // knows: anything under the local source directory has been scanned
        // into real Anime and Episode rows, so there is nothing external
        // about it except how it arrived. Opening it as the library episode
        // it already is gives the real playlist for next/previous, the stored
        // resume position, history, trackers and artwork - none of which an
        // external session has, and all of which would otherwise be rebuilt
        // beside machinery that already does it.
        //
        // Checked before any external state is set, so the two can never both
        // be half-true, and routed through switchToAnime rather than
        // changeAnime because changeAnime cancels episodeChangeJob - the job
        // this is running on.
        val libraryTarget = resolveLibraryEpisode(uri)
        if (libraryTarget != null) {
            val (animeId, episodeId) = libraryTarget
            logcat(LogPriority.INFO) {
                "EXTERNAL_PREFERS_LIBRARY $uri is local episode $episodeId of anime $animeId"
            }
            externalSource = null
            externalQueue = null
            publishCanGrantExternalFolder()
            switchToAnime(
                animeId = animeId,
                episodeId = episodeId,
                hostList = "",
                hostIndex = -1,
                vidIndex = -1,
            )
            return
        }
        // <-- AM (EXTERNAL_PREFERS_LIBRARY)
        val parsedUri = uri.toUri()
        val source = withIOContext {
            // Touches storage for the display name - see create()'s own note.
            ExternalPlaybackSource.create(context, parsedUri, title)
        }
        externalSource = source
    // AM (EXTERNAL_FOLDER_GRANT) -->
    // Captured now, while the launching app's grant is alive. Matching the
    // file inside a granted folder is by name, and by the time the user
    // grants one the provider may no longer answer for this URI.
        val realPath = withIOContext {
            parsedUri.realFilePath(context, heldFd = PlayerMediaHolder.heldExternalFd(uri))
        }
        externalFileName = withIOContext {
            runCatching { UniFile.fromUri(context, parsedUri)?.name }.getOrNull()
        }
        externalFolderPickerStart = realPath?.let { folderPickerStartFor(it) }

        // A folder this app can already read needs no asking, and asking is the
        // only reason this was ever an external folder queue rather than a local
        // source entry. So when a persisted tree covers the file - a folder
        // granted in an earlier session, or the app's own storage tree - the
        // folder is registered as a local source entry right here and the session
        // becomes the library episode it now is: real episode list, real
        // add-to-library, no dialog at all.
        //
        // Not done when a folder queue is already in hand and still contains this
        // file, because that is this session stepping through a folder it is
        // already playing, and re-registering mid-step would reload the player
        // underneath itself.
        val carriedQueue = (externalQueue as? ExternalFolderQueue)
            ?.takeIf { it.indexOf(source.sessionKey) != -1 }
        if (carriedQueue == null && realPath != null) {
            val coveringTree = withIOContext { persistedFolderUriFor(realPath) }
            val registered = coveringTree?.let {
                registerGrantedFolderAsLocalEntry(treeUri = it, resumeSeconds = positionMs / 1000L)
            }
            if (registered != null) {
                val (animeId, episodeId) = registered
                logcat(LogPriority.INFO) {
                    "EXTERNAL_FOLDER covered by an existing grant, playing as episode $episodeId"
                }
                externalSource = null
                externalQueue = null
                publishCanGrantExternalFolder()
                switchToAnime(
                    animeId = animeId,
                    episodeId = episodeId,
                    hostList = "",
                    hostIndex = -1,
                    vidIndex = -1,
                )
                return
            }
        }

        // AM (EXTERNAL_STREAM_SOURCE) -->
        // A stream has no folder, so the branch above can never cover it. It
        // becomes an ordinary entry of its own instead and the session carries
        // on as an episode - which is what the episode list, downloading and
        // next/previous already know how to work with, so none of them need to
        // learn about external playback. See ExternalStreamSource.
        if (carriedQueue == null && source.isOnline()) {
            val registered = registerStreamAsEntry(source, resumeSeconds = positionMs / 1000L)
            if (registered != null) {
                val (animeId, episodeId) = registered
                logcat(LogPriority.INFO) {
                    "EXTERNAL_STREAM playing as episode $episodeId of entry $animeId"
                }
                externalSource = null
                externalQueue = null
                publishCanGrantExternalFolder()
                switchToAnime(
                    animeId = animeId,
                    episodeId = episodeId,
                    hostList = "",
                    hostIndex = -1,
                    vidIndex = -1,
                )
                return
            }
        }
        // <-- AM (EXTERNAL_STREAM_SOURCE)

        // Falls back to the folder queue when that did not come off, so a folder
        // the local source cannot make an entry of still gets next/previous.
        externalQueue = carriedQueue
            ?: realPath?.let { path ->
                withIOContext {
                    persistedFolderUriFor(path)?.let { folderUri ->
                        ExternalFolderQueue.create(
                            context = context,
                            treeUri = folderUri,
                            openedUri = source.sessionKey.uri,
                            openedFileName = externalFileName,
                        )
                    }
                }
            }
            ?: SingleItemQueue(source.sessionKey)
        // Both halves of what the offer depends on are settled by here, so this
        // is the one place that has to publish it on load.
        publishCanGrantExternalFolder()
        // <-- AM (EXTERNAL_FOLDER_GRANT)
        // AM (EXTERNAL_RESUME_POSITION) -->
        // Stashed rather than applied here: setVideo owns every decision about
        // where a file starts, and routing this through the same expression as
        // the episode case keeps that true. Consumed exactly once - see
        // consumePendingExternalResume.
        pendingExternalResumeMs = positionMs.takeIf { it > 0L }
        // <-- AM (EXTERNAL_RESUME_POSITION)

        // AM (EXTERNAL_FD_OWNERSHIP) -->
        // Claimed here, on the session's first load, because this is the
        // last moment the grant from the launching app is reliably alive -
        // it dies with the task, and a reload after a swipe-away runs with
        // nothing. Idempotent per uri, so the reload itself reuses whatever
        // this already holds instead of asking the provider again. See
        // PlayerMediaHolder.externalFd.
        withIOContext { PlayerMediaHolder.claimExternalFd(context, source.sessionKey.uri) }
        // <-- AM (EXTERNAL_FD_OWNERSHIP)

        updateUiData { it.copy(animeTitle = source.title, isLoadingEpisode = true) }
        // AM (EXTERNAL_FOLDER_GRANT)
        val resolvedQueue = externalQueue ?: SingleItemQueue(source.sessionKey)
        val queueIndex = resolvedQueue.indexOf(source.sessionKey)
        updateStateData {
            // AM (EXTERNAL_FOLDER_GRANT) -->
            // Derived from whatever queue this session ended up with above, so a
            // folder queue enables next/previous and a single file does not.
            it.copy(
                isEpisodeOnline = source.isOnline(),
                currentPlaylistIndex = queueIndex,
                hasPreviousEpisode = resolvedQueue.hasPrevious(queueIndex),
                hasNextEpisode = resolvedQueue.hasNext(queueIndex),
            )
            // <-- AM (EXTERNAL_FOLDER_GRANT)
        }

        // The notification and lock-screen controls read the holder, not
        // this ViewModel, and go through the same one writer a library
        // session does - see PlayerMediaHolder.syncSessionState.
        mediaHolder?.syncSessionState(
            sessionKey = source.sessionKey,
            animeTitle = source.title,
            episodeTitle = "",
            animeThumbnailUrl = null,
            episodePreviewUrl = null,
        )

        val hosters = withIOContext { source.resolveStreams() }
        val video = hosters.firstOrNull()?.videoList?.firstOrNull()
        if (video == null) {
            // resolveStreams() is a pure wrap of the URI, so this means the
            // URI itself was unusable. Clearing the spinner matters: nothing
            // downstream runs to clear it, and the player would buffer
            // forever on a file it never attempted.
            updateUiData { it.copy(isLoadingEpisode = false, isLoadingHosters = false) }
            showMessage(AYMR.strings.no_available_videos)
            return
        }

        updateStateData {
            it.copy(
                hosterList = hosters,
                hosterState = listOf(
                    HosterState.Ready(
                        name = hosters.first().hosterName,
                        videoList = listOf(video),
                        videoState = listOf(Video.State.READY),
                    ),
                ),
                currentVideo = video,
            )
        }
        updateUiData {
            it.copy(
                hosterExpandedList = listOf(true),
                selectedHosterVideoIndex = 0 to 0,
                previousPauseState = false,
            )
        }
        qualityIndex = 0 to 0

        // AM (EXTERNAL_TRACK_SELECTION_FIX) -->
        // loadVideo() does this before every library load and this path did not,
        // which is why an external video sometimes played with no audio at all.
        // setVideo() loads every file with aid=no/sid=no and relies on the
        // track-list event to select tracks afterwards - but onTrackListChanged()
        // only runs that selection when hasLoadedTracks is false, or retries it
        // when hasLoadedAudio/hasLoadedSubs are false. Carrying those flags in
        // still true from the previous file sent it down the already-loaded
        // branch, so nothing ever chose a track and aid stayed off. "Sometimes"
        // because it depended entirely on what the previous session left behind.
        clearTracks()
        // <-- AM (EXTERNAL_TRACK_SELECTION_FIX)

        setVideo(video)
    }
    // <-- AM (EXTERNAL_FOLDER_GRANT)
    // <-- AM (EXTERNAL_PLAYBACK)

    /**
     * A [PlaybackSource] for one episode of the current session.
     *
     * [anime]/[source] are the episode's OWN anime and source (the child, for a
     * merged entry); [displayAnime] is the library entry the session is on,
     * which is what the title names - see MERGED_NOTIFICATION_ARTWORK_FIX for
     * why those two differ and which belongs where.
     */
    private fun librarySourceFor(
        episode: Episode,
        anime: Anime,
        source: AnimeSource,
        displayAnime: Anime,
        prefetched: List<Hoster>? = null,
    ): LibraryPlaybackSource = LibraryPlaybackSource(
        sessionKey = SessionKey.Library(animeId = displayAnime.id, episodeId = episode.id!!),
        title = "${displayAnime.title} - ${displayNameOf(episode)}",
        episode = episode.toDomainEpisode()!!,
        anime = anime,
        source = source,
        episodeLoader = episodeLoader,
        prefetched = prefetched,
    )
    // <-- AM (CONTENT_AGNOSTIC_SESSION)

    // AM (EPISODE_NAMES) -->
    /** The episode's name as the list shows it - see PlayerStateData.displayNameOf. */
    fun displayNameOf(episode: Episode): String = stateData.value.displayNameOf(episode)

    // AM (LIVE_EPISODE_NAMES) -->
    private var playlistNamesJob: Job? = null

    /**
     * Keeps the playlist's names current while the player lives.
     *
     * The playlist is resolved once and never refetched, so an episode renamed
     * afterwards - from its entry screen, while this player sits in the
     * background - kept showing the old name in the episode list dialog until
     * the player was restarted. Custom names are the only part of a name that
     * can change without the playlist itself changing, so watching them is
     * enough: [base] is what the resolve produced (the source's name, or the
     * entry's own for a single-episode source) and a custom name takes
     * precedence over it, exactly as GetEpisodeOrder orders the two.
     */
    private fun observePlaylistNames(base: Map<Long, String>, ownerIds: Set<Long>) {
        playlistNamesJob?.cancel()
        playlistNamesJob = viewModelScope.launchIO {
            episodeNameRepository.getByAnimeIdsAsFlow(ownerIds.toList())
                .distinctUntilChanged()
                .collect { customNames ->
                    updateStateData { it.copy(playlistEpisodeNames = base + customNames) }
                }
        }
    }
    // <-- AM (LIVE_EPISODE_NAMES)
    // <-- AM (EPISODE_NAMES)

    private fun setupEpisode(episode: Episode) {
        // AM (PERSIST_ON_CADENCE) -->
        // Reset the backstop for the new episode. Without this a switch from late
        // in one episode to the start of another leaves the counter far ahead of
        // the new position, and the difference stays negative until playback
        // passes the old timestamp - the first several minutes of the new episode
        // would never reach a backstop write.
        lastPersistedPositionSeconds = 0
        // <-- AM (PERSIST_ON_CADENCE)
        // AM (A_HISTORY_HAS_A_THRESHOLD): a new episode has been watched for
        // none of itself, whatever the one before it accumulated.
        watchedSecondsThisEpisode = 0
        // AM (CUSTOM_EPISODE_ORDER) -->
        // Whatever made this episode current - confirming the prompt, a manual
        // next/previous, picking from the list, a playlist rehost - resolves
        // any pending season prompt; it described a step that no longer
        // applies.
        if (uiData.value.seasonAdvancePrompt != null) {
            updateUiData { it.copy(seasonAdvancePrompt = null) }
        }
        // <-- AM (CUSTOM_EPISODE_ORDER)
        val currentState = stateData.value

        // AM (CONTENT_AGNOSTIC_SESSION) -->
        // Position and the two next/previous facts come from the queue now
        // rather than being recomputed against currentPlaylist here. Same
        // comparisons - see hasNext/hasPrevious, which keep them verbatim,
        // index -1 behaviour included.
        // EmptyPlaybackQueue rather than a null check: with no entry loaded the
        // old inline comparisons ran against an empty currentPlaylist and
        // reported index -1, a previous and no next. An empty queue answers
        // identically, where `?: false` would have quietly changed what the
        // previous button does in that state.
        val queue = playbackQueue ?: EmptyPlaybackQueue
        val currentEpisodeIndex = episode.id
            ?.let { episodeId ->
                currentState.currentAnime?.id?.let { animeId ->
                    queue.indexOf(SessionKey.Library(animeId = animeId, episodeId = episodeId))
                }
            }
            ?: -1

        updateStateData {
            it.copy(
                currentEpisode = episode,
                currentPlaylistIndex = currentEpisodeIndex,
                isEpisodeOnline = isEpisodeOnline(episode) == true,
                hasPreviousEpisode = queue.hasPrevious(currentEpisodeIndex),
                hasNextEpisode = queue.hasNext(currentEpisodeIndex),
            )
        }
        // <-- AM (CONTENT_AGNOSTIC_SESSION)

        setPropertyDouble("user-data/current-anime/episode-number", episode.episode_number.toDouble())

        // AM (DUPLICATE_ACTIVITY_REINIT_FIX) -->
        // setupEpisode() is the single choke point for every episode switch (both the
        // initial init() load and every later changeEpisode()) - without re-syncing here,
        // the holder's episodeId stays pinned to whatever episode the session originally
        // started on. needsInit() then wrongly treats a later request for THAT original
        // episode as "already live" and no-ops, leaving whatever's actually playing
        // untouched instead of switching to it.
        syncHolderSessionState()
        // <-- AM (DUPLICATE_ACTIVITY_REINIT_FIX)

        // AM (PLAYBACK_QUEUE) -->
        // Trimming hangs off the same choke point, for the same reason: this
        // is where every episode switch lands, so progression - the only thing
        // that ever drops a queued entry - is observed here without a second
        // mechanism watching for it.
        // Launched rather than awaited: a switch must not wait on a cleanup,
        // and a trim cut short by the next switch is simply redone from there.
        episode.id?.let { episodeId ->
            viewModelScope.launchIO {
                // AM (QUEUE_BLOCK_PROGRESS) -->
                // Before the trim, which can remove blocks behind this one:
                // recording where the user is in the block they just entered
                // is what a later step back into it reads, and the trim is
                // about blocks they have left.
                rememberQueueProgress(episodeId)
                // <-- AM (QUEUE_BLOCK_PROGRESS)
                trimQueue.await(episodeId, playerPreferences.queueAutoTrim.get())
            }
        }
        // <-- AM (PLAYBACK_QUEUE)
    }

    fun setupPlayerOrientation() {
        if (player.isForegroundSuspended) return
        val orientation = when (playerPreferences.defaultPlayerOrientationType.get()) {
            // AM (FREE_ORIENTATION_FULL_SENSOR_FIX) -->
            // USER: portrait + both landscapes, following the sensor
            // while the phone's auto-rotate is on, and opening in /
            // holding the current orientation when the user has rotation
            // locked - i.e. it respects the PHONE's setting, which plain
            // SENSOR/FULL_SENSOR do not. Not FULL_USER: reverse portrait
            // (phone upside down) is atypical for apps to honor.
            PlayerOrientation.Free -> ActivityInfo.SCREEN_ORIENTATION_USER
            // <-- AM (FREE_ORIENTATION_FULL_SENSOR_FIX)
            PlayerOrientation.Video -> if ((aspectRatio.value ?: 0.0) > 1.0) {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            } else {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            }
            PlayerOrientation.Portrait -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            PlayerOrientation.ReversePortrait -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT
            PlayerOrientation.SensorPortrait -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            PlayerOrientation.Landscape -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            PlayerOrientation.ReverseLandscape -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT
            PlayerOrientation.SensorLandscape -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }

        updatePlaybackData { it.copy(currentOrientation = orientation) }
    }

    private fun cycleRotations() {
        val orientation = when (playbackData.value.currentOrientation) {
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT,
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            -> {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            }
            else -> {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
        }
        updatePlaybackData { it.copy(currentOrientation = orientation) }
    }

    // === Casting ===

    private fun stopHttpServerService() {
        context.stopService(Intent(context, HttpServerService::class.java))
    }

    private fun getProxyUrl(address: String, url: String, headers: Headers, isTorrent: Boolean): String {
        if (isTorrent) return url
        if (url.toHttpUrlOrNull()?.host?.startsWith(address) == true) return url

        return "http://$address:$castProxyPort".toHttpUrl().newBuilder().apply {
            addPathSegment("proxy")
            addQueryParameter("url", url)
            addQueryParameter("header", json.encodeToString(headers.toMap()))
        }.build().toString()
    }

    private fun getLocalUrl(address: String, url: String): String {
        return "http://$address:$castProxyPort".toHttpUrl().newBuilder().apply {
            addPathSegment("local")
            addQueryParameter("url", url)
        }.build().toString()
    }

    private fun String.setToLocal(): String {
        return toHttpUrl().newBuilder().apply {
            host("localhost")
            port(1)
        }.build().toString()
    }

    private fun startCasting(startPosition: Long = 0) {
        var video = stateData.value.currentVideo ?: return
        // AM (MERGED_SOURCES) -->
        val source = stateData.value.currentEpisodeSource ?: return
        val anime = stateData.value.currentEpisodeAnime ?: return
        // <-- AM (MERGED_SOURCES)
        val episode = stateData.value.currentEpisode ?: return

        if (!player.isReleased) {
            mpvCommand("stop")
        }

        pause()
        updatePlaybackData {
            it.copy(currentOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED)
        }
        updateStateData {
            it.copy(
                hasLoadedTracks = false,
                hasLoadedSubs = false,
                hasLoadedAudio = false,
            )
        }

        viewModelScope.launch {
            val address = context.getWanIp() ?: "127.0.0.1"
            val isTorrent = torrentPreferences.torrServerEnable.get() && isTorrent(video)

            // If the video already requires a http server, we need to relaunch it with the service.
            if (httpServer != null) {
                stopHttpServer()
                val (success, port) = MainActivity.startHttpServerService(context, source.id)
                if (!success) {
                    showMessage(AYMR.strings.http_server_start_failure)
                    return@launch
                }

                video = video
                    .copy(
                        videoUrl = video.videoUrl.setToLocal(),
                        subtitleTracks = video.subtitleTracks.map {
                            it.copy(url = it.url.setToLocal())
                        },
                        audioTracks = video.audioTracks.map {
                            it.copy(url = it.url.setToLocal())
                        },
                    )
                    .copyHttpServer(port)
            }

            if (isTorrent) {
                video = withIOContext {
                    TorrentServerService.start(context)
                    val videoUrl = getTorrentUrl(video.videoUrl, video.videoTitle).toHttpUrl().newBuilder()
                        .host(address)
                        .build()
                        .toString()
                    video.copy(
                        videoUrl = videoUrl,
                    )
                }
            } else if (stateData.value.isEpisodeOnline && castProxy) {
                context.startService(
                    Intent(context, CastProxyServerService::class.java)
                        .putExtra(CastProxyServerService.EXTRA_ADDRESS, address),
                )

                val isReady = withTimeoutOrNull(5.seconds) {
                    CastProxyServerService.isRunning.first { it }
                }

                if (isReady != true) {
                    showMessage(AMMR.strings.cast_server_start_failed)
                    stopCasting()
                    return@launch
                }
            }

            val headers = video.headers
                ?: (source as? AnimeHttpSource)?.headers
                ?: Headers.EMPTY

            val codecInformation = withContext(Dispatchers.IO) {
                videoInformation.getVideoInformation(
                    videoUrl = video.videoUrl,
                    headers = headers,
                )
            }

            val videoHeaders = video.headers ?: Headers.EMPTY

            val video = if (!stateData.value.isEpisodeOnline) {
                video.copy(
                    videoUrl = getLocalUrl(address, video.videoUrl),
                )
            } else if (castProxy) {
                video.copy(
                    videoUrl = getProxyUrl(address, video.videoUrl, videoHeaders, isTorrent),
                    subtitleTracks = video.subtitleTracks.map {
                        it.copy(url = getProxyUrl(address, it.url, videoHeaders, isTorrent))
                    },
                    audioTracks = video.audioTracks.map {
                        it.copy(url = getProxyUrl(address, it.url, videoHeaders, isTorrent))
                    },
                )
            } else {
                video
            }

            val maxIndex = codecInformation.tracks.maxByOrNull { it.index }?.index?.plus(1) ?: 1
            val externalSubtitleTracks = video.subtitleTracks.mapIndexed { index, track ->
                TrackInformation(
                    index = maxIndex + index,
                    type = "subtitle",
                    contentType = videoInformation.getSubtitleContentType(track.url),
                    title = track.lang,
                    language = "und",
                    contentId = track.url,
                )
            }
            val externalAudioTracks = video.audioTracks.mapIndexed { index, track ->
                TrackInformation(
                    index = maxIndex + externalSubtitleTracks.size + index,
                    type = "audio",
                    contentType = videoInformation.getAudioContentType(track.url),
                    title = track.lang,
                    language = "und",
                    contentId = track.url,
                )
            }
            val subtitleTracks = codecInformation.tracks.filter { it.type == "subtitle" } + externalSubtitleTracks
            val audioTracks = codecInformation.tracks.filter { it.type == "audio" } + externalAudioTracks
            val preferredSubtitle = trackSelect.getPreferredTrackIndex(subtitleTracks, subtitle = true)
            val preferredAudio = trackSelect.getPreferredTrackIndex(audioTracks, subtitle = false)

            val chapters = ChapterUtils.mergeChapters(
                currentChapters = codecInformation.chapters.sortedBy { it.startTime }.map {
                    IndexedSegment(
                        name = it.name,
                        start = it.startTime.toFloat(),
                    )
                },
                stamps = video.timestamps + stateData.value.aniskipChapters,
                codecInformation.duration?.toInt(),
            ).map { it.toSegment() }

            updateCastUiData {
                it.copy(
                    duration = codecInformation.duration?.toLong() ?: 0L,
                    subTracks = subtitleTracks,
                    audioTracks = audioTracks,
                    currentSubId = preferredSubtitle?.index ?: -1L,
                    currentAudioId = preferredAudio?.index ?: -1L,
                    chapters = chapters,
                )
            }

            loadAniSkip(codecInformation.chapters.size, codecInformation.duration?.toInt())

            castManager.stopRemoteMediaClient()
            castManager.startCasting(
                video = video,
                videoInformation = codecInformation,
                subtitleTracks = subtitleTracks,
                audioTracks = audioTracks,
                subtitleId = preferredSubtitle?.index,
                audioId = preferredAudio?.index,
                anime = anime,
                episodeTitle = displayNameOf(episode),
                startPosition = startPosition,
                playbackRate = mpv.getPropertyDouble("speed") ?: 1.0,
            )

            _eventFlow.emit(Event.UpdateDiscordRPC(false))
        }
    }

    fun stopCasting() {
        castManager.disconnect()
        updateStateData { it.copy(isCasting = false) }
        updateUiData { it.copy(isLoadingEpisode = true) }
        val video = stateData.value.currentVideo
        setVideo(video)
        unpause()
    }

    fun setCastSheet(sheet: CastSheet) {
        updateCastUiData { it.copy(sheetShown = sheet) }
        if (sheet == CastSheet.None) {
            resetDismissSheet()
        }
    }

    fun setCastDialog(dialog: CastDialog) {
        updateCastUiData { it.copy(dialogShown = dialog) }
    }

    fun selectTrack(track: TrackInformation, isAudio: Boolean) {
        if (isAudio) {
            updateCastUiData {
                val index = it.audioTracks.indexOfFirst { t -> track.index == t.index }
                it.copy(
                    audioTracks = it.audioTracks.toMutableList().apply {
                        this[index] = this[index].copy(loading = true, error = false)
                    }.toList(),
                )
            }
        } else {
            updateCastUiData {
                val index = it.subTracks.indexOfFirst { t -> track.index == t.index }
                it.copy(
                    subTracks = it.subTracks.toMutableList().apply {
                        this[index] = this[index].copy(loading = true, error = false)
                    }.toList(),
                )
            }
        }

        castManager.loadTrack(track.index, isAudio)
    }

    private fun trackLoaded(id: Long, success: Boolean, isAudio: Boolean) {
        if (isAudio) {
            updateCastUiData {
                val index = it.audioTracks.indexOfFirst { t -> id == t.index }
                it.copy(
                    audioTracks = it.audioTracks.toMutableList().apply {
                        this[index] = this[index].copy(loading = false, error = !success)
                    }.toList(),
                    currentAudioId = if (success) id else castManager.castState.value.lastLoadedAudioId,
                )
            }
        } else {
            updateCastUiData {
                val index = it.subTracks.indexOfFirst { t -> id == t.index }
                it.copy(
                    subTracks = it.subTracks.toMutableList().apply {
                        this[index] = this[index].copy(loading = false, error = !success)
                    }.toList(),
                    currentSubId = if (success) id else castManager.castState.value.lastLoadedSubId,
                )
            }
        }
    }

    fun castSetSkipIntroLength(value: Long) {
        updateCastUiData { it.copy(skipIntroLength = value) }
        setAnimeSkipIntroLength(value)
    }

    fun castOnSeekIntro() {
        castManager.seekBy(castUiData.value.skipIntroLength)
    }

    fun castSeekTo(value: Long) {
        castManager.seekTo(value)
    }

    fun castStartSeek(position: Float) {
        updateCastUiData {
            it.copy(
                seekPosition = position,
                isSeeking = true,
            )
        }
    }

    fun castEndSeek() {
        castManager.seekTo(castUiData.value.seekPosition.toLong())
        updateCastUiData {
            it.copy(isSeeking = false)
        }
    }

    private fun castOnChapterChanged(chapter: Segment?) {
        updateCastUiData { it.copy(currentChapter = chapter) }
        if (chapter == null) {
            updateCastUiData {
                it.copy(
                    skipIntroText = null,
                    netflixTimeout = null,
                )
            }
            return
        }

        val chapterType = chapter.getChapterType()
        if (chapterType == ChapterType.Other) {
            updateCastUiData {
                it.copy(
                    skipIntroText = null,
                    netflixTimeout = null,
                )
            }
        } else {
            if (netflixStyle) {
                // show a toast with the seconds before the skip
                viewModelScope.launch {
                    showMessage(
                        "Skip Intro: ${context.stringResource(
                            AYMR.strings.player_aniskip_dontskip_toast,
                            chapter.name.substringBeforeLast(ChapterUtils.ANIYOMI_CHAPTER_IDENTIFIER),
                            defaultWaitingTime,
                        )}",
                    )
                }
                updateCastUiData {
                    it.copy(
                        skipIntroText = context.stringResource(AYMR.strings.player_aniskip_dontskip),
                        netflixTimeout = defaultWaitingTime,
                    )
                }
            } else if (autoSkip) {
                castSkipIntro(chapter)
            } else {
                updateSkipIntroButton(chapterType)
            }
        }
    }

    private fun Segment.getChapterType(): ChapterType {
        return name.substringAfterLast(
            delimiter = ChapterUtils.ANIYOMI_CHAPTER_IDENTIFIER,
            missingDelimiterValue = ChapterType.Other.ordinal.toString(),
        ).toInt().let { ChapterType.entries[it] }
    }

    fun castOnSkipIntro() {
        val chapter = castUiData.value.currentChapter ?: return
        if ((castUiData.value.netflixTimeout ?: 0) > 0 && netflixStyle) {
            updateCastUiData { it.copy(netflixTimeout = null) }
            updateSkipIntroButton(chapter.getChapterType())
            return
        }

        updateCastUiData { it.copy(netflixTimeout = null) }
        castSkipIntro(chapter)
    }

    private fun castSkipIntro(chapter: Segment) {
        val nextChapterStart = castUiData.value.chapters.filter { it.start > chapter.start }
            .minByOrNull { it.start }?.start?.toLong()
            ?: castUiData.value.duration
        castManager.seekTo(nextChapterStart)
    }

    // === Load ===

    fun stopHttpServer() {
        httpServer?.stop()
        httpServer = null
    }

    fun cancelHosterVideoLinksJob() {
        getHosterVideoLinksJob?.cancel()
    }

    // AM (NEXT_EPISODE_PREFETCH) -->
    /**
     * A next episode whose hosters and best video have already been resolved, so
     * the transition onto it is a loadfile instead of three sequential network
     * round trips (getHosters -> loadHosterVideos -> resolveVideo) against a
     * frozen frame.
     *
     * [hosterState] holds the chosen video already marked READY, which is what
     * makes loadVideo() skip resolution entirely and go straight to setVideo().
     */
    private data class PrefetchedEpisode(
        val episodeId: Long,
        val hosterList: List<Hoster>,
        val hosterState: List<HosterState>,
        val selectedIndex: Pair<Int, Int>,
        val fetchedAt: Long,
    )

    /** The prefetch for [episodeId], or null if there is none or it has aged out. */
    private fun prefetchedFor(episodeId: Long?): PrefetchedEpisode? {
        // AM (RESOLVED_EPISODES_KEPT): a lookup now, not a single slot.
        if (episodeId == null) return null
        return synchronized(resolvedEpisodes) {
            val prefetch = resolvedEpisodes[episodeId] ?: return@synchronized null
            if (System.currentTimeMillis() - prefetch.fetchedAt > PREFETCH_TTL_MS) {
                resolvedEpisodes.remove(episodeId)
                return@synchronized null
            }
            prefetch
        }
    }

    // AM (PREFETCH_FOLLOWS_THE_QUEUE) -->
    /**
     * [prefetchedFor], but waits for a resolve that is already running.
     *
     * No timeout: the thing being awaited is the identical work the normal path
     * would start, against the same source, so joining is never slower than not
     * joining. A source that hangs hangs either way, and the attempt is replaced
     * on every refresh cycle, so nothing can be waited on indefinitely past its
     * own usefulness.
     */
    private suspend fun awaitPrefetchedFor(episodeId: Long?): PrefetchedEpisode? {
        prefetchedFor(episodeId)?.let { return it }
        if (episodeId == null || prefetchEpisodeId != episodeId) return null
        val attempt = prefetchAttempt.value ?: return null
        val joined = try {
            attempt.await()
        } catch (e: Throwable) {
            // AM (JOINED_CANCELLATION_IS_NOT_OURS) -->
            // A CancellationException out of await() says the ATTEMPT was
            // cancelled. Rethrowing it unconditionally cancelled this loader for
            // something that was never about it. ensureActive asks the question
            // that was actually meant - was I cancelled - and rethrows when the
            // answer is yes. Otherwise there is simply no prefetch to use, and
            // the normal resolve follows, which is what returning null here has
            // always meant.
            currentCoroutineContext().ensureActive()
            null
            // <-- AM (JOINED_CANCELLATION_IS_NOT_OURS)
        } ?: return null
        if (joined.episodeId != episodeId) return null
        rememberResolved(joined)
        return prefetchedFor(episodeId)
    }
    // <-- AM (PREFETCH_FOLLOWS_THE_QUEUE)

    // AM (PREFETCH_FOLLOWS_THE_QUEUE) -->
    /**
     * Notes that a result has been handed to a load, leaving the loop alone.
     *
     * AM (RESOLVED_EPISODES_KEPT): it no longer discards the result. Dropping it
     * was what made coming back to this episode a full re-resolve; keeping it is
     * the whole point, and it cannot be mistaken for a fresh load afterwards
     * because the identity check at the call site compares the list OBJECT - a
     * genuine reload builds a new one and takes the normal path.
     */
    private fun consumePrefetch(resolvedAt: Long) {
        currentResolvedAt = resolvedAt
    }
    // <-- AM (PREFETCH_FOLLOWS_THE_QUEUE)

    // AM (RESOLVED_EPISODES_KEPT) -->
    /**
     * Stops the prefetch loop, keeping what has already been resolved.
     *
     * The retarget path wants exactly this: pointing the loop at another episode
     * says nothing about the resolves already in hand, and wiping them there
     * would have made this whole store empty again on every queue step.
     */
    private fun clearPrefetchLoop() {
        prefetchJob?.cancel()
        prefetchJob = null
        prefetchEpisodeId = null
        prefetchAttempt.value = null
    }
    // <-- AM (RESOLVED_EPISODES_KEPT)

    /** The loop and the resolves - for when the playlist itself no longer applies. */
    private fun clearPrefetch() {
        clearPrefetchLoop()
        // AM (RESOLVED_EPISODES_KEPT)
        synchronized(resolvedEpisodes) { resolvedEpisodes.clear() }
        currentResolvedAt = 0L
    }

    // AM (PREFETCH_FOLLOWS_THE_QUEUE) -->
    /**
     * Keeps the next episode in the play order resolved, for as long as it IS the
     * next episode.
     *
     * The trigger used to be `duration - position <= PREFETCH_LEAD_SECONDS` on the
     * position tick - one attempt, started 30 seconds before the episode ended.
     * The lead was there because resolved hoster links are time-limited, but
     * [PREFETCH_TTL_MS] is the guard for that and it discards a stale result
     * regardless; the lead was a second, blunter copy of the same rule, and what it
     * actually bought was a 30-second budget for three sequential network round
     * trips. A source slower than that budget produced the behaviour this replaces:
     * the episode ended, the prefetch had not landed, the normal path ran from
     * scratch, and the viewer watched a loader for however long the resolve took
     * while the abandoned prefetch finished unused alongside it.
     *
     * Being the next episode is the real condition, so that is what drives it. The
     * loop re-resolves on [PREFETCH_REFRESH_MS], comfortably inside the TTL, which
     * means the result is fresh AT THE TRANSITION rather than merely young when it
     * was taken - the property the lead was reaching for. A failed attempt retries
     * on [PREFETCH_RETRY_MS] instead of latching permanently, which the old
     * prefetchStartedForEpisodeId guard did: one empty hoster list and the episode
     * was never prefetched again.
     *
     * Cost is a few API calls per episode, not media bytes. Nothing here downloads
     * video - [resolvePrefetch] stops at the first video that resolves.
     */
    private fun observeNextEpisode() {
        viewModelScope.launchIO {
            stateData
                .map { nextQueueKey() }
                .distinctUntilChanged()
                .collectLatest { nextKey -> prefetchEpisode(nextKey) }
        }
    }


    /**
     * What the queue says plays after the current item, or null when nothing
     * does.
     *
     * [playbackQueue] is the one definition of order in a session - it is what
     * the next button, the queue UI and the end-of-episode advance all step
     * through, and it answers for an external folder as readily as a library
     * playlist. Indexing `currentPlaylist[currentPlaylistIndex + 1]` instead,
     * as this did, was a second implementation of the same question that could
     * disagree with the first: `currentPlaylistIndex` falls back to -1 for an
     * episode the queue does not hold (`:3793`), and -1 + 1 is a perfectly
     * valid index, so the prefetch resolved the FIRST item in the order and
     * spent the same requests on an episode that was never going to play.
     *
     * Guarded on a real position for that reason, rather than reusing
     * [hasNext], whose documented -1 behaviour ("both a previous and a next")
     * is right for a next button and wrong for deciding what to resolve.
     */
    private fun nextQueueKey(): SessionKey? {
        val state = stateData.value
        val animeId = state.currentAnime?.id ?: return null
        val episodeId = state.currentEpisode?.id ?: return null
        val queue = playbackQueue ?: return null
        val index = queue.indexOf(SessionKey.Library(animeId = animeId, episodeId = episodeId))
        if (index < 0) return null
        return queue.keyAt(index + 1)
    }

    /**
     * Points the prefetch loop at [nextId], or stops it when there is no next
     * episode. Restarting for an id already being kept resolved would throw away a
     * good result to fetch it again, so it is a no-op.
     */
    private fun prefetchEpisode(nextKey: SessionKey?) {
        // A library episode is the only thing there is anything to resolve for -
        // an external item in the order already carries its own uri.
        val nextId = (nextKey as? SessionKey.Library)?.episodeId
        if (nextId != null && nextId == prefetchEpisodeId && prefetchJob?.isActive == true) return
        // AM (RESOLVED_EPISODES_KEPT): the loop only - see clearPrefetchLoop.
        clearPrefetchLoop()
        if (nextId == null) return

        prefetchEpisodeId = nextId
        prefetchJob = viewModelScope.launchIO {
            while (isActive) {
                // AM (PREFETCH_ATTEMPT_OUTLIVES_THE_LOOP) -->
                // Started in viewModelScope rather than as a child of this loop,
                // and it files its own result.
                //
                // This loop keeps the NEXT episode resolved, so it is retargeted
                // the instant the queue advances - which is in the middle of the
                // switch onto the episode it was resolving. clearPrefetchLoop()
                // cancels this job, the attempt died with it as its child, and
                // awaitPrefetchedFor was sitting on that exact Deferred: the
                // CancellationException it raised belonged to the attempt and not
                // to the loader, and it cancelled loadEpisode before it ever
                // reached setVideo. Nothing was logged, isLoadingEpisode stayed
                // true, and the session hung until another switch started a fresh
                // load - which is why stepping back and forward again was what
                // got it playing.
                //
                // An attempt that outlives its loop is not a leak: resolvePrefetch
                // re-checks the queue itself on every attempt and stops at the
                // first video that resolves, and the result is filed under its own
                // episode id, where every reader of it looks.
                val attempt = viewModelScope.async(Dispatchers.IO) {
                    resolvePrefetch(nextId)?.also { rememberResolved(it) }
                }
                // <-- AM (PREFETCH_ATTEMPT_OUTLIVES_THE_LOOP)
                prefetchAttempt.value = attempt
                val result = attempt.await()
                prefetchAttempt.value = null
                delay(if (result == null) PREFETCH_RETRY_MS else PREFETCH_REFRESH_MS)
            }
        }
    }

    // AM (A_STATED_ENTRY_IS_ALREADY_RESOLVED) -->
    /**
     * [episode] as a ready prefetch, where its listing states its streams -
     * paired with what it states - or null where it has to be resolved.
     *
     * The feed plays these entries straight from the listing; the player sent
     * the same entry through the source's hosters, its video list and a url
     * resolve before it reached the substitution in setVideo that played the
     * listing's streams anyway. Every one of those round trips was spent on a
     * result that was then thrown away, and they were the difference between
     * a pair's load and an ordinary video's.
     *
     * A single quality, named for the source: the stated pair is the one
     * thing these entries play, so the sheet offers what is there. Not for a
     * downloaded episode, whose streams are its own files.
     */
    private fun statedPrefetch(
        episode: Episode,
        anime: Anime,
        source: AnimeSource,
    ): Pair<PrefetchedEpisode, ClipVideoResolver.Result.Playable>? {
        val episodeId = episode.id ?: return null
        if (source !is AnimeHttpSource) return null
        val domainEpisode = episode.toDomainEpisode() ?: return null
        if (episodeLoader.isDownload(domainEpisode, anime)) return null
        val stated = ClipVideoResolver.statedBy(anime, source)
            ?.takeIf { !it.audioUrl.isNullOrBlank() }
            ?: return null
        val video = Video(videoUrl = stated.url, videoTitle = source.name, headers = stated.headers)
        // The shape a source with no hoster list hands back, so the sheet
        // shows the one video without a hoster heading over it.
        val hosterList = listOf(
            Hoster(hosterName = Hoster.NO_HOSTER_LIST, videoList = listOf(video), memo = JsonObject.EMPTY),
        )
        val prefetch = PrefetchedEpisode(
            episodeId = episodeId,
            hosterList = hosterList,
            hosterState = listOf(
                HosterState.Ready(
                    name = Hoster.NO_HOSTER_LIST,
                    videoList = listOf(video),
                    videoState = listOf(Video.State.READY),
                ),
            ),
            selectedIndex = 0 to 0,
            fetchedAt = System.currentTimeMillis(),
        )
        return prefetch to stated
    }
    // <-- AM (A_STATED_ENTRY_IS_ALREADY_RESOLVED)

    /**
     * One resolve of [nextId], or null if it could not be resolved.
     *
     * Hosters are walked one at a time and the walk stops at the first video that
     * resolves, rather than fanning out across all of them - this runs while the
     * current episode is still streaming, and the point is to spend as little
     * bandwidth as possible alongside playback.
     *
     * Re-checks against the queue on every attempt rather than closing over a
     * position: the loop outlives any one state snapshot now, and an episode that
     * is no longer the next one must not be resolved on the strength of where it
     * used to sit. The playlist is read only to get the [Episode] itself, by id -
     * order comes from the queue, presentation from the playlist.
     */
    private suspend fun resolvePrefetch(nextId: Long): PrefetchedEpisode? {
        val state = stateData.value
        val displayAnime = state.currentAnime ?: return null
        if ((nextQueueKey() as? SessionKey.Library)?.episodeId != nextId) return null
        val next = state.currentPlaylist.firstOrNull { it.id == nextId } ?: return null

        return try {
            val (episodeAnime, episodeSource) = resolveEpisodeAnimeAndSource(displayAnime, next)
                ?: return null
            // AM (A_STATED_ENTRY_IS_ALREADY_RESOLVED) -->
            // A stated entry is ready as it stands, so its prefetch is the
            // part a resolve never did: the opening bytes of both its files,
            // and an audio instance built ahead for it.
            statedPrefetch(next, episodeAnime, episodeSource)?.let { (prefetch, playable) ->
                buildSpareCompanion()
                ClipVideoResolver.warm(
                    context = context,
                    retainMaxBytes = playerPreferences.retainRecentEpisodeMediaMaxBytes.get(),
                    animeId = next.anime_id ?: episodeAnime.id,
                    playable = playable,
                )
                return prefetch
            }
            // <-- AM (A_STATED_ENTRY_IS_ALREADY_RESOLVED)
            val hosterList = episodeLoader.getHosters(next.toDomainEpisode()!!, episodeAnime, episodeSource)
            if (hosterList.isEmpty()) return null

            val states = MutableList<HosterState>(hosterList.size) { HosterState.Idle(hosterList[it].hosterName) }
            hosterList.forEachIndexed { hosterIdx, hoster ->
                states[hosterIdx] = episodeLoader.loadHosterVideos(episodeSource, hoster)

                val (bestHosterIdx, bestVideoIdx) = hosterLoader.selectBestVideo(states)
                if (bestHosterIdx == -1) return@forEachIndexed

                val ready = states[bestHosterIdx] as? HosterState.Ready ?: return@forEachIndexed
                val video = ready.videoList.getOrNull(bestVideoIdx) ?: return@forEachIndexed
                val resolved = hosterLoader.getResolvedVideo(episodeSource, video)
                if (resolved == null || resolved.videoUrl.isEmpty()) return@forEachIndexed

                states[bestHosterIdx] = ready.getChangedAt(bestVideoIdx, resolved, Video.State.READY)
                // AM (PRELOAD_PLAYLISTS) -->
                // Resolving the url is only half of preloading. Without this the
                // transition still fetches the master, then the variant playlist,
                // then the first segments, with the viewer watching - the url
                // being ready saves the hoster round trips and none of those.
                // Warming them here is kilobytes and moves the whole manifest
                // phase off the transition.
                warmPlaylists(resolved, episodeSource, nextId)
                // <-- AM (PRELOAD_PLAYLISTS)
                return PrefetchedEpisode(
                    episodeId = nextId,
                    hosterList = hosterList,
                    hosterState = states.toList(),
                    selectedIndex = bestHosterIdx to bestVideoIdx,
                    fetchedAt = System.currentTimeMillis(),
                )
            }
            null
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            // A prefetch is an optimisation - a failure just means the normal
            // load path runs, exactly as it did before.
            logcat(LogPriority.INFO, e) { "NEXT_EPISODE_PREFETCH failed for episodeId=$nextId" }
            null
        }
    }
    // <-- AM (PREFETCH_FOLLOWS_THE_QUEUE)

    // AM (PRELOAD_PLAYLISTS) -->
    /**
     * Fetches [video]'s manifests into the proxy's store before it is played.
     *
     * Headers resolve the same way proxyUrlFor's own caller resolves them - the
     * video's if it has any, otherwise the source's - so the warm request is the
     * one the player would have made rather than a second, differently
     * authenticated one. Anything that is not an HLS url MediaProxyServer leaves
     * alone, and a failure is silent: the normal path then fetches as before.
     */
    private fun warmPlaylists(video: Video, source: AnimeSource, episodeId: Long) {
        val url = video.videoUrl
        if (url.isEmpty() || !url.startsWith("http")) return
        val headers = video.headers ?: (source as? AnimeHttpSource)?.headers ?: return
        runCatching {
            MediaProxyServer.warmPlaylists(
                url = url,
                headers = headers,
                httpClient = networkService.client,
                // The same key setVideo will register for this episode, so the
                // segments warmed here are the ones its requests look up.
                cacheKey = MediaProxyServer.cacheKeyFor(episodeId, video.videoTitle),
            )
        }
    }
    // <-- AM (PRELOAD_PLAYLISTS)
    // <-- AM (NEXT_EPISODE_PREFETCH)

    // AM (STOP_RESOLVING_UNUSED_HOSTERS) -->
    /**
     * Raised by the first hoster whose video actually starts playing, to cancel the
     * sibling loads still in flight.
     *
     * Not a CancellationException on purpose: loadHosters()'s own catch treats one
     * of those as "the whole load was abandoned" and resets every hoster to Idle,
     * which would throw away the Ready state of the hoster now playing.
     */
    private class PlaybackStartedEarly : Exception()

    /**
     * Returns every hoster still mid-load to Idle after an early stop. Idle is the
     * state onHosterClicked() already loads on demand (it is what a `lazy` hoster
     * gets), so the quality sheet keeps working - it just resolves a hoster when
     * the user asks for it instead of resolving all of them next to a video that
     * is trying to start.
     */
    private fun markLoadingHostersIdle() {
        updateStateData { data ->
            data.copy(
                hosterState = data.hosterState.map { state ->
                    if (state is HosterState.Loading) HosterState.Idle(state.name) else state
                },
            )
        }
    }
    // <-- AM (STOP_RESOLVING_UNUSED_HOSTERS)

    fun loadHosters(hosterList: List<Hoster>, hosterIndex: Int, videoIndex: Int) {
        val hasFoundPreferredVideo = AtomicBoolean(false)

        updateStateData { it.copy(hosterList = hosterList) }
        updateUiData { it.copy(hosterExpandedList = List(hosterList.size) { true }) }

        // AM (MERGED_SOURCES) -->
        val source = stateData.value.currentEpisodeSource
            ?: throw Exception("No source available")
        // <-- AM (MERGED_SOURCES)

        // AM (NEXT_EPISODE_PREFETCH) -->
        // Identity check, not equality: this list is the one loadEpisode() handed
        // back, which is the prefetched list itself when a prefetch was used. Any
        // other caller (a genuine fresh load, a rehost) takes the normal path.
        val prefetch = prefetchedFor(stateData.value.currentEpisode?.id)
        if (prefetch != null && hosterList === prefetch.hosterList) {
            // AM (PREFETCH_FOLLOWS_THE_QUEUE): consume the result only. A full
            // clearPrefetch() here would cancel the loop, which by this point may
            // already have been pointed at the NEXT next episode by
            // observeNextEpisode() - the queue owns that lifecycle now, not the
            // transition that happens to be consuming an earlier result.
            consumePrefetch(prefetch.fetchedAt)
            updateStateData { it.copy(hosterState = prefetch.hosterState) }

            val (prefetchedHosterIdx, prefetchedVideoIdx) = prefetch.selectedIndex
            val prefetchedVideo = (prefetch.hosterState[prefetchedHosterIdx] as HosterState.Ready)
                .videoList[prefetchedVideoIdx]

            getHosterVideoLinksJob?.cancel()
            getHosterVideoLinksJob = viewModelScope.launchIO {
                // Already READY in the seeded state, so this resolves nothing and
                // goes straight to the loadfile.
                loadVideo(prefetchedVideo, prefetchedHosterIdx, prefetchedVideoIdx)
            }
            return
        }
        // <-- AM (NEXT_EPISODE_PREFETCH)

        // AM (RESOLVED_EPISODES_KEPT): a resolve starting now, so leaving this
        // episode records it with this age rather than the previous one's.
        currentResolvedAt = System.currentTimeMillis()
        getHosterVideoLinksJob?.cancel()
        getHosterVideoLinksJob = viewModelScope.launchIO {
            updateStateData {
                it.copy(
                    hosterState = hosterList.map { hoster ->
                        if (hoster.lazy) {
                            HosterState.Idle(hoster.hosterName)
                        } else if (hoster.videoList == null) {
                            HosterState.Loading(hoster.hosterName)
                        } else {
                            val videoList = hoster.videoList!!
                            HosterState.Ready(
                                hoster.hosterName,
                                videoList,
                                List(videoList.size) { Video.State.QUEUE },
                            )
                        }
                    },
                )
            }

            try {
                coroutineScope {
                    hosterList.mapIndexed { hosterIdx, hoster ->
                        async {
                            val hosterState = episodeLoader.loadHosterVideos(source, hoster)

                            updateHosterStateAt(hosterIdx, hosterState)

                            if (hosterState is HosterState.Ready) {
                                if (hosterIdx == hosterIndex) {
                                    hosterState.videoList.getOrNull(videoIndex)?.let {
                                        hasFoundPreferredVideo.set(true)
                                        val success = loadVideo(it, hosterIndex, videoIndex)
                                        if (!success) {
                                            hasFoundPreferredVideo.set(false)
                                        }
                                        // AM (STOP_RESOLVING_UNUSED_HOSTERS) -->
                                        if (success) throw PlaybackStartedEarly()
                                        // <-- AM (STOP_RESOLVING_UNUSED_HOSTERS)
                                    }
                                }

                                val prefIndex = hosterState.videoList.indexOfFirst { it.preferred }
                                if (prefIndex != -1 && hosterIndex == -1) {
                                    if (hasFoundPreferredVideo.compareAndSet(false, true)) {
                                        if (uiData.value.selectedHosterVideoIndex == Pair(-1, -1)) {
                                            val success =
                                                loadVideo(
                                                    hosterState.videoList[prefIndex],
                                                    hosterIdx,
                                                    prefIndex,
                                                )
                                            if (!success) {
                                                hasFoundPreferredVideo.set(false)
                                            }
                                            // AM (STOP_RESOLVING_UNUSED_HOSTERS) -->
                                            if (success) throw PlaybackStartedEarly()
                                            // <-- AM (STOP_RESOLVING_UNUSED_HOSTERS)
                                        }
                                    }
                                }
                            }
                        }
                    }.awaitAll()

                    if (hasFoundPreferredVideo.compareAndSet(false, true)) {
                        if (uiData.value.selectedHosterVideoIndex == Pair(-1, -1)) {
                            val (hosterIdx, videoIdx) = hosterLoader.selectBestVideo(stateData.value.hosterState)
                            if (hosterIdx == -1) {
                                throw ExceptionWithStringResource(
                                    "No available videos",
                                    AYMR.strings.no_available_videos,
                                )
                            }

                            val video = (stateData.value.hosterState[hosterIdx] as HosterState.Ready)
                                .videoList[videoIdx]
                            loadVideo(video, hosterIdx, videoIdx)
                        }
                    }
                }
            } catch (_: PlaybackStartedEarly) {
                // AM (STOP_RESOLVING_UNUSED_HOSTERS) -->
                // The fan-out above stays parallel - that is what keeps startup
                // latency low when the first hoster is slow or dead. What changes
                // is that it no longer runs to completion: once a video is actually
                // playing, the other hosters' resolution is work whose result
                // nothing reads, competing for bandwidth with the video that just
                // started. Throwing from the winning child cancels its siblings
                // through coroutineScope's own semantics; whatever was still
                // loading goes back to Idle, which onHosterClicked() loads on
                // demand.
                markLoadingHostersIdle()
                // <-- AM (STOP_RESOLVING_UNUSED_HOSTERS)
            } catch (e: CancellationException) {
                updateStateData {
                    it.copy(
                        hosterState = it.hosterList.map { h ->
                            HosterState.Idle(h.hosterName)
                        },
                    )
                }

                throw e
            } catch (e: Throwable) {
                // AM (LOAD_FAILURE_NOT_FATAL) -->
                // Everything that can fail in here used to leave through the
                // coroutine's uncaught handler and kill the process:
                // selectBestVideo() finding nothing (an empty hoster list, or one
                // whose videos have all errored), loadVideo() running out of
                // fallbacks, a hoster resolver throwing. None of those are
                // programming errors - they are the ordinary outcome of a source
                // that no longer has the video - so they get reported, not thrown.
                // Whatever was still resolving goes back to Idle so the quality
                // sheet is usable rather than stuck spinning.
                markLoadingHostersIdle()
                reportLoadFailure(e)
                // <-- AM (LOAD_FAILURE_NOT_FATAL)
            }
        }
    }

    fun loadBestVideo(): Boolean {
        val (hosterIdx, videoIdx) = hosterLoader.selectBestVideo(stateData.value.hosterState)
        if (hosterIdx == -1) return false
        val newVideo = (stateData.value.hosterState[hosterIdx] as HosterState.Ready).videoList[videoIdx]
        viewModelScope.launchIO {
            // AM (VIDEO_SWITCH_KEEPS_POSITION) -->
            // A mid-playback failover to another hoster is the same operation as a
            // manual quality switch as far as position goes: the episode did not
            // change, so playback resumes where it stopped. On an initial load that
            // never started, the live position is 0 anyway.
            loadVideo(newVideo, hosterIdx, videoIdx, keepPosition = true)
            // <-- AM (VIDEO_SWITCH_KEEPS_POSITION)
        }
        return true
    }

    // AM (VIDEO_SWITCH_KEEPS_POSITION) -->
    // keepPosition states the CALLER'S INTENT, which is the only thing that can
    // distinguish the two operations sharing this function: starting an episode
    // (position comes from the resume policy - temp memory, then the DB, then 0)
    // versus swapping the file under an episode that is already playing (position
    // is simply where playback currently is). It is not inferable from
    // isLoadingEpisode, which loadVideo sets true for both.
    // <-- AM (VIDEO_SWITCH_KEEPS_POSITION)
    /** Loads [video]; returns true if successful. */
    private suspend fun loadVideo(
        video: Video,
        hosterIndex: Int,
        videoIndex: Int,
        keepPosition: Boolean = false,
        seamless: Boolean = false,
    ): Boolean {
        // AM (MERGED_SOURCES) -->
        val source = stateData.value.currentEpisodeSource
            ?: throw Exception("No source loaded")
        // <-- AM (MERGED_SOURCES)
        val currentUi = uiData.value
        val previousVideo = stateData.value.currentVideo
        val selectedHosterState = (stateData.value.hosterState[hosterIndex] as? HosterState.Ready)
            ?: return false

        val oldSelectedIndex = currentUi.selectedHosterVideoIndex
        updateUiData {
            it.copy(
                isLoadingEpisode = !seamless,
                selectedHosterVideoIndex = Pair(hosterIndex, videoIndex),
                previousPauseState = it.previousPauseState ?: playbackData.value.paused,
            )
        }
        updateStateData {
            it.copy(
                hosterState = getHosterStateAt(
                    hosters = it.hosterState,
                    index = hosterIndex,
                    state = selectedHosterState.getChangedAt(videoIndex, video, Video.State.LOAD_VIDEO),
                ),
            )
        }

        // Pause until everything has loaded
        // AM (SWITCH_PAUSES_LATE) -->
        // Only freeze up front when the EPISODE is changing: there the old file's
        // audio would otherwise keep playing over the new episode's load. A
        // same-episode swap (quality change, hoster failover) has nothing to hide -
        // the current file is still perfectly playable, and resolving the new URL
        // is a network round trip. Pausing before that turned every quality change
        // into a frozen frame for the length of the resolve; the pause for those
        // moves down to just before the loadfile that actually replaces the file.
        if (!keepPosition) pauseInternal()
        // <-- AM (SWITCH_PAUSES_LATE)

        // AM (LOAD_CLEARS_STALE_PROGRESS) -->
        // The freeze above stops the old file, but playbackData still holds its
        // position/duration - and mpv won't report the new file's until well
        // after loadfile. For that whole window the seek bar shows the OLD
        // video's progress under the new one's loading spinner. Zeroing it
        // here is the honest state (nothing is playing, nowhere is "where we
        // are"), and the new file's own duration/time-pos observers repaint
        // real values as they arrive. keepPosition loads skip this on purpose:
        // the old file keeps playing until the new one's loadfile, so its
        // progress is still live data, and the position carries across by
        // design.
        if (!keepPosition) {
            updatePlaybackData { it.copy(position = 0, duration = 0) }
        }
        // <-- AM (LOAD_CLEARS_STALE_PROGRESS)

        // AM (SHARED_LINK_RESOLUTION) -->
        // A link the downloader already resolved for this episode and quality is
        // the same link this would go and fetch, so take it rather than hitting the
        // hoster a second time.
        val sharedKey = ResolvedVideoCache.key(
            stateData.value.currentEpisode?.id,
            video.videoTitle,
        )
        ResolvedVideoCache.get(sharedKey)?.let { shared ->
            updateHosterStateAt(
                hosterIndex,
                selectedHosterState.getChangedAt(videoIndex, shared, Video.State.READY),
            )
            val previousQualityIndex = qualityIndex
            qualityIndex = Pair(hosterIndex, videoIndex)
            if (seamless) {
                // AM (ADAPTIVE_TIMELINE): the same handover as the resolve path
                // below. Without this, a quality that has been resolved once
                // takes this branch on every later switch and reloads the file,
                // which is why the first switch of a session behaved
                // differently from all the rest.
                if (!replaceTimelineTail(shared)) {
                    startQualitySwitch(shared, oldSelectedIndex, previousQualityIndex, previousVideo)
                }
            } else {
                if (keepPosition) pauseInternal()
                setVideo(shared, keepPosition)
            }
            return true
        }
        // <-- AM (SHARED_LINK_RESOLUTION)

        val resolvedVideo = if (selectedHosterState.videoState[videoIndex] != Video.State.READY) {
            hosterLoader.getResolvedVideo(source, video)
        } else {
            video
        }

        if (resolvedVideo == null || resolvedVideo.videoUrl.isEmpty()) {
            if (stateData.value.currentVideo == null) {
                updateHosterStateAt(hosterIndex, selectedHosterState.getChangedAt(videoIndex, video, Video.State.ERROR))

                val (newHosterIdx, newVideoIdx) = hosterLoader.selectBestVideo(stateData.value.hosterState)
                if (newHosterIdx == -1) {
                    if (stateData.value.hosterState.any { it is HosterState.Loading }) {
                        updateUiData { it.copy(selectedHosterVideoIndex = Pair(-1, -1)) }
                        return false
                    } else {
                        throw ExceptionWithStringResource("No available videos", AYMR.strings.no_available_videos)
                    }
                }

                val newVideo = (stateData.value.hosterState[newHosterIdx] as HosterState.Ready).videoList[newVideoIdx]
                // AM (VIDEO_SWITCH_KEEPS_POSITION) -->
                return loadVideo(newVideo, newHosterIdx, newVideoIdx, keepPosition)
                // <-- AM (VIDEO_SWITCH_KEEPS_POSITION)
            } else {
                updateStateData {
                    it.copy(
                        hosterState = getHosterStateAt(
                            hosters = it.hosterState,
                            index = hosterIndex,
                            state = selectedHosterState.getChangedAt(videoIndex, video, Video.State.ERROR),
                        ),
                    )
                }
                updateUiData {
                    it.copy(
                        isLoadingEpisode = if (seamless) false else it.isLoadingEpisode,
                        selectedHosterVideoIndex = oldSelectedIndex,
                    )
                }
                return false
            }
        }

        updateHosterStateAt(
            index = hosterIndex,
            state = selectedHosterState.getChangedAt(videoIndex, resolvedVideo, Video.State.READY),
        )
        updateStateData { it.copy(currentVideo = resolvedVideo) }

        if (stateData.value.hasLoadedTracks) {
            clearTracks()
        }

        viewModelScope.launchIO {
            loadThumbnails(resolvedVideo, source)
        }

        // AM (SHARED_LINK_RESOLUTION) -->
        ResolvedVideoCache.put(sharedKey, resolvedVideo)
        // <-- AM (SHARED_LINK_RESOLUTION)
        val previousQualityIndex = qualityIndex
        qualityIndex = Pair(hosterIndex, videoIndex)
        if (seamless) {
            // AM (ADAPTIVE_TIMELINE): on a timeline the rendition changes
            // underneath the decoder that is already running; the prepared
            // second instance below is the fallback for everything else.
            if (!replaceTimelineTail(resolvedVideo)) {
                startQualitySwitch(resolvedVideo, oldSelectedIndex, previousQualityIndex, previousVideo)
            }
        } else {
            // AM (SWITCH_PAUSES_LATE) -->
            if (keepPosition) pauseInternal()
            // <-- AM (SWITCH_PAUSES_LATE)
            // AM (VIDEO_SWITCH_KEEPS_POSITION) -->
            setVideo(resolvedVideo, keepPosition)
            // <-- AM (VIDEO_SWITCH_KEEPS_POSITION)
        }
        return true
    }

    // AM (SEAMLESS_QUALITY_SWITCH) -->
    private fun startQualitySwitch(
        video: Video,
        oldSelectedIndex: Pair<Int, Int>,
        previousQualityIndex: Pair<Int, Int>,
        previousVideo: Video?,
        // AM (PREPARED_EPISODE_SWITCH): where a DIFFERENT episode resumes.
        // Present means this is an episode switch - see QualitySwitch.resumeOnly.
        resumeAt: Double? = null,
    ) {
        cancelQualitySwitch()
        val outgoing = player
        val position = currentPositionSeconds() ?: playbackData.value.position.toDouble()
        // AM (SCROLLER_BUFFER_IS_A_CACHED_RANGE): cache-duration, not cache-time -
        // the latter is the absolute end of the buffered range, so this read as
        // "two seconds ahead" from two seconds into any file.
        val readAhead = outgoing.mpv.getPropertyDouble("demuxer-cache-duration") ?: 0.0
        val lead = if (readAhead >= 2.0) 1.0 else 2.0
        // AM (INSTANCE_BUDGET_INCLUDES_THE_SPARE) -->
        // Make room BEFORE asking for a spare.
        //
        // The pool is deliberately uncapped - it creates an instance when none
        // is free, because only the caller knows how many it needs at once - and
        // a retained instance is never handed back, so the pool counts it as in
        // use. Trimming only after the promote meant the third switch to a new
        // episode asked for a spare while two were retained and one was live,
        // and the pool answered by building a FOURTH. Four open files is four
        // decoder sessions, MediaCodec instances are finite, and a decoder that
        // cannot be allocated does not fail loudly - it waits. That wait was
        // the buffering, which is why it began on the third video and why
        // downloaded content was not exempt.
        //
        // Stepping back and forth never reaches this: a retained target is
        // promoted directly and nothing is acquired.
        trimRetainedForPreparation()
        // <-- AM (INSTANCE_BUDGET_INCLUDES_THE_SPARE)
        // AM (POOLED_PLAYER_INSTANCES): a free instance where there is one. The
        // switch is the one place this session routinely wants a second live
        // instance, so it is also the place that keeps producing one to close.
        val replacement = instancePool?.acquire() ?: mpvFactory.create(videoOutput, audioOnly = false)
        val pending = QualitySwitch(
            player = replacement,
            video = video,
            // Already the TARGET on an episode switch: the episode bookkeeping
            // runs in loadEpisode, before the load this prepares.
            episodeId = stateData.value.currentEpisode?.id,
            syncPosition = resumeAt ?: (position + lead),
            previousQualityIndex = previousQualityIndex,
            previousVideo = previousVideo,
            // AM (PREPARED_EPISODE_SWITCH)
            resumeOnly = resumeAt != null,
        )
        pending.player.mpv.setPropertyInt("volume", 0)
        pending.player.mpv.setPropertyBoolean("pause", true)
        _qualitySwitch.value = pending
        qualitySwitchJob = viewModelScope.launchIO {
            val loadedObserver = launch {
                pending.player.eventFlow
                    .filterIsInstance<MPVPlayer.Event.FileLoaded>()
                    .collect { pending.fileLoaded = true }
            }
            // AM (A_CLEAN_FRAME_IS_THE_READINESS)
            val restartObserver = launch {
                pending.player.eventFlow
                    .filterIsInstance<MPVPlayer.Event.PlaybackRestart>()
                    .collect { pending.restarted = true }
            }
            val switched = try {
                withTimeoutOrNull(QUALITY_SWITCH_TIMEOUT_MS) {
                    pending.surfaceAttached.filter { it }.first()
                    val anime = stateData.value.currentAnime
                    val statedMedia = statedStreamsFor(anime, video)
                    val separateFiles = separateStreamFiles(video)
                    // AM (A_LOOPING_IS_THE_USERS_CALL): the session's answer,
                    // which a quality switch carries across unchanged.
                    pending.clipPlayback.prepare(loopCurrentEntry)
                    pending.clipPlayback.onSurfaceAttachedChanged(true)
                    val episodeId = pending.episodeId
                    if (statedMedia != null && episodeId != null) {
                        val entryId = stateData.value.currentEpisode?.anime_id ?: anime?.id
                            ?: throw Exception("Missing quality entry")
                        // AM (PREPARED_EPISODE_SWITCH)
                        pending.clipLoad = true
                        pending.clipPlayback.loadPaused(
                            key = episodeId,
                            url = ClipVideoResolver.cacheableUrl(
                                context = context,
                                retainMaxBytes = playerPreferences.retainRecentEpisodeMediaMaxBytes.get(),
                                animeId = entryId,
                                playable = statedMedia,
                                owner = qualityProxyOwner(pending.player),
                            ),
                            // AM (A_PAIRS_AUDIO_IS_CACHED_TOO)
                            audioUrl = ClipVideoResolver.cacheableAudioUrl(
                                context = context,
                                retainMaxBytes = playerPreferences.retainRecentEpisodeMediaMaxBytes.get(),
                                animeId = entryId,
                                playable = statedMedia,
                                owner = qualityProxyOwner(pending.player),
                            ),
                            httpHeaderFields = statedMedia.httpHeaderFields,
                            resumeAt = pending.syncPosition,
                            reload = true,
                        )
                    } else if (separateFiles != null && episodeId != null) {
                        // AM (PREPARED_EPISODE_SWITCH)
                        pending.clipLoad = true
                        pending.clipPlayback.loadPaused(
                            key = episodeId,
                            url = separateFiles.first,
                            audioUrl = separateFiles.second,
                            httpHeaderFields = null,
                            resumeAt = pending.syncPosition,
                            reload = true,
                        )
                    } else {
                        val playbackUrl = proxiedPlaybackUrl(
                            video.videoUrl,
                            video,
                            pending.player,
                        ) ?: video.videoUrl
                        val url = parseVideoUrl(playbackUrl) ?: throw Exception("Invalid quality URL")
                        // AM (A_AN_OPTION_OUTLIVES_THE_FILE)
                        httpHeaderFieldsFor(video)?.let {
                            pending.player.mpv.setOptionString("http-header-fields", it)
                        }
                        val options = (video.mpvArgs + listOf(
                            "sid" to "no",
                            "aid" to "no",
                            "vid" to "auto",
                            "start" to pending.syncPosition.toString(),
                            "pause" to "yes",
                        )).joinToString(",") { (name, value) -> "$name=\"$value\"" }
                        pending.player.mpv.loadFileWithHwdecGuard(
                            url,
                            options,
                            hasAttachedSurface = true,
                            // AM (ADOPTED_SURFACE_KEEPS_HWDEC)
                            hwdec = pending.player.preferredHwdec(),
                        )
                    }

                    while (true) {
                        if (_qualitySwitch.value !== pending) return@withTimeoutOrNull false
                        val oldPosition = currentPositionSeconds() ?: pending.syncPosition
                        val oldStarved = outgoing.mpv.getPropertyBoolean("paused-for-cache") == true ||
                            playbackData.value.stalled
                        // AM (PREPARED_EPISODE_SWITCH): a starved OUTGOING file is a
                        // reason to hand over early only when the two share a
                        // timeline. For an episode switch it says nothing about the
                        // incoming one, and taking over before it is ready is what
                        // would show its first frames half-decoded.
                        if (oldStarved && !pending.resumeOnly) {
                            return@withTimeoutOrNull completeQualitySwitch(pending, outgoing, takeover = true)
                        }

                        // AM (SCROLLER_BUFFER_IS_A_CACHED_RANGE): cache-duration. The
                        // incoming file is loaded with start=syncPosition, so cache-time
                        // cleared 0.35 the instant it opened anywhere past that mark and
                        // the switch completed onto an empty cache.
                        // AM (LOCAL_NEEDS_NO_CACHE) -->
                        // A local file has no stream cache, so there is nothing
                        // for this to measure and nothing to starve. mpv's cache
                        // is for streams (cache=auto), and a file loaded with
                        // pause=yes reads ahead barely at all, so a downloaded
                        // episode could sit below the threshold indefinitely and
                        // the preparation only ended at the 30s timeout.
                        // Decoding a frame is the readiness that means anything
                        // here, and that is already in the condition below.
                        // AM (A_DECODED_FRAME_IS_THE_READINESS) -->
                        // Readahead is not a precondition for an EPISODE switch.
                        //
                        // The exemption above was written for a local file and
                        // stops there: isLocalUrl matches a path, content:// or
                        // file://, so a streaming episode whose bytes are all in
                        // the media cache is not "local" and still had to show
                        // 0.35s of demuxer cache - on a file loaded with
                        // pause=yes, which reads ahead barely at all. So a switch
                        // to an episode that was entirely on disk could sit
                        // unready until QUALITY_SWITCH_TIMEOUT_MS and then fall
                        // back to loading in place: buffering, with nothing to
                        // buffer. SEEK_BEFORE_THE_SURFACE's precondition made
                        // that the common path rather than a rare one.
                        //
                        // A quality switch keeps the term. It takes over a
                        // timeline that is still playing, so arriving with
                        // nothing read ahead means stalling the viewer at the
                        // handover. An episode switch starts a new timeline from
                        // a standstill and has no such obligation - the frame it
                        // will display is the whole question, which is what
                        // `decoded` below answers.
                        val buffered = pending.resumeOnly ||
                            isLocalUrl(video.videoUrl) || (
                            pending.player.mpv.getPropertyDouble("demuxer-cache-duration") ?: 0.0
                            ) >= 0.35
                        // <-- AM (A_DECODED_FRAME_IS_THE_READINESS)
                        // <-- AM (LOCAL_NEEDS_NO_CACHE)
                        val decoded = (pending.player.mpv.getPropertyInt("video-params/w") ?: 0) > 0
                        // AM (PREPARED_EPISODE_SWITCH): the clip's gate counts only
                        // for a load the clip performed - see QualitySwitch.clipLoad.
                        val clipReady = !pending.clipLoad || pending.clipPlayback.isReady
                        // AM (A_CLEAN_FRAME_IS_THE_READINESS): a frame that is
                        // actually right to show, not merely the first one out of
                        // the decoder - see QualitySwitch.restarted.
                        val ready = pending.fileLoaded && clipReady && buffered && decoded &&
                            pending.restarted
                        val oldPaused = outgoing.mpv.getPropertyBoolean("pause") == true
                        // AM (PREPARED_EPISODE_SWITCH): nothing to line up on an
                        // episode switch, so ready is the whole condition.
                        if (ready && (pending.resumeOnly || oldPosition >= pending.syncPosition || oldPaused)) {
                            return@withTimeoutOrNull completeQualitySwitch(pending, outgoing, takeover = false)
                        }

                        // AM (PREPARED_EPISODE_SWITCH): rescheduling moves the meeting
                        // point further ahead, which only means something for a shared
                        // timeline. An episode switch simply waits for ready.
                        if (!pending.resumeOnly && !ready && oldPosition >= pending.syncPosition) {
                            if (pending.attempts >= QUALITY_SWITCH_MAX_RESCHEDULES) {
                                return@withTimeoutOrNull false
                            }
                            pending.attempts++
                            val lateness = (oldPosition - pending.syncPosition).coerceAtMost(2.0)
                            val margin = (2.0 * pending.attempts).coerceAtMost(6.0)
                            pending.syncPosition = oldPosition + margin + lateness
                            if (pending.clipPlayback.isSplit) {
                                pending.clipPlayback.seekTo(pending.syncPosition.toFloat())
                            } else {
                                pending.player.mpv.command("seek", pending.syncPosition.toString(), "absolute", "exact")
                            }
                        }
                        delay(QUALITY_SWITCH_POLL_MS)
                    }
                } == true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Quality preparation failed" }
                false
            } finally {
                loadedObserver.cancel()
                // AM (A_CLEAN_FRAME_IS_THE_READINESS)
                restartObserver.cancel()
            }

            if (!switched && _qualitySwitch.value === pending) {
                _qualitySwitch.value = null
                qualitySwitchJob = null
                releaseProxyOwner(pending.player)
                pending.clipPlayback.releaseCompanion()
                instancePool.let { pool ->
                    if (pool != null) pool.release(pending.player) else pending.player.release()
                }
                // AM (PREPARED_EPISODE_SWITCH) -->
                // An episode switch has nothing to roll back TO - the episode
                // has already changed and the previous quality belongs to a file
                // that is no longer the subject. It loads in place instead, which
                // is what this session did before anything was prepared, so a
                // preparation that cannot be trusted costs a plain load and not
                // a dead switch.
                if (pending.resumeOnly) {
                    setVideo(
                        pending.video,
                        keepPosition = false,
                        // The position this preparation was built with, not a
                        // fresh reading - see resumeOverrideSeconds. keepPosition
                        // was true here and that was wrong twice over: it
                        // suppressed the resume entirely, so the episode started
                        // from the beginning.
                        resumeOverrideSeconds = pending.syncPosition.toLong(),
                    )
                    return@launchIO
                }
                // <-- AM (PREPARED_EPISODE_SWITCH)
                qualityIndex = pending.previousQualityIndex
                updateStateData { it.copy(currentVideo = pending.previousVideo) }
                updateUiData {
                    it.copy(
                        isLoadingEpisode = false,
                        selectedHosterVideoIndex = oldSelectedIndex,
                    )
                }
                _eventFlow.emit(Event.ToastString("Couldn't switch quality; continuing the current quality."))
            }
        }
    }

    private fun completeQualitySwitch(
        pending: QualitySwitch,
        outgoing: MPVPlayer,
        takeover: Boolean,
    ): Boolean {
        val holder = mediaHolder ?: return false
        if (_qualitySwitch.value !== pending || outgoing !== player) return false
        if (stateData.value.currentEpisode?.id != pending.episodeId) return false

        if (takeover) {
            val position = currentPositionSeconds() ?: pending.syncPosition
            pending.syncPosition = position
            if (pending.clipPlayback.isSplit) {
                pending.clipPlayback.seekTo(position.toFloat())
            } else {
                pending.player.mpv.command("seek", position.toString(), "absolute", "exact")
            }
        }
        // AM (PREPARED_EPISODE_SWITCH): captured before the swap, which replaces
        // all three.
        val outgoingEpisodeId = liveEpisodeId
        val outgoingVideo = liveVideo
        val outgoingClip = _clipPlayback
        val outgoingClipLoad = liveClipLoad
        // AM (A_RETAINED_SNAPSHOT_PREDATES_THE_CLEAR)
        val outgoingTracks = outgoingTrackSnapshot(outgoingEpisodeId)
        val retains = pending.resumeOnly &&
            outgoingEpisodeId != null &&
            outgoingEpisodeId != pending.episodeId &&
            outgoingVideo != null &&
            outgoingClip != null
        val promoted = promote(
            outgoing = outgoing,
            incoming = pending.player,
            incomingClip = pending.clipPlayback,
            alreadyLoaded = pending.fileLoaded,
            holder = holder,
            // AM (PREPARED_EPISODE_SWITCH) -->
            retainOutgoing = retains,
            driveIncomingClip = pending.clipLoad,
            carryTrackSelection = !pending.resumeOnly,
            // <-- AM (PREPARED_EPISODE_SWITCH)
            // AM (THE_PLAYER_STARTS_WHEN_A_FRAME_IS_ON_SCREEN) -->
            // An EPISODE switch defers its completion until a frame reaches the
            // live surface. A quality switch does not: it promotes into a
            // timeline that is already playing and need not emit another
            // playback restart afterwards, so waiting for one would hold it for
            // the whole timeout on every change.
            completeTheLoad = !pending.resumeOnly,
            // <-- AM (THE_PLAYER_STARTS_WHEN_A_FRAME_IS_ON_SCREEN)
        )
        // Only once the swap actually happened: a holder that refused it still
        // holds the outgoing player, so this switch is still pending and its
        // prepared instance still belongs to it.
        if (promoted) {
            _qualitySwitch.value = null
            qualitySwitchJob = null
            // AM (THE_PLAYER_STARTS_WHEN_A_FRAME_IS_ON_SCREEN) -->
            // Cleared first, so the prepared surface leaves the composition
            // before anything starts playing, and then the start waits for a
            // frame on the live one.
            if (pending.resumeOnly) {
                if (uiData.value.previousPauseState == null) {
                    updateUiData { it.copy(previousPauseState = false) }
                }
                completeWhenOnScreen(pending.player)
            }
            // <-- AM (THE_PLAYER_STARTS_WHEN_A_FRAME_IS_ON_SCREEN)
            // AM (PREPARED_EPISODE_SWITCH) -->
            if (retains) {
                retain(outgoing, outgoingClip!!, outgoingEpisodeId!!, outgoingVideo!!, outgoingClipLoad, outgoingTracks)
            }
            if (pending.resumeOnly) {
                liveEpisodeId = pending.episodeId
                liveVideo = pending.video
                liveClipLoad = pending.clipLoad
                MediaCache.peek()?.setActiveEpisode(pending.episodeId)
                // AM (PREPARED_EPISODE_SWITCH) -->
                // The track list mpv reported for this file arrived while this
                // instance was the PENDING one, and nothing was subscribed to it
                // then - wirePlayerFlows only ever follows the live player, and
                // mpv's event flow has no replay. An episode switch cleared the
                // track flags on its way out, so without reading the list back
                // here hasLoadedSubs/hasLoadedAudio would never turn true, which
                // is the condition checkFileLoaded unpauses on: the episode would
                // arrive loaded, correct, and paused.
                //
                // The ordinary flow from here: hasLoadedTracks is false, so this
                // goes to onTracksLoaded and selects preferred tracks exactly as
                // a load in place would. The file is fresh, so there is nothing
                // already added for it to duplicate.
                mpv.getPropertyNode("track-list")?.let { onTrackListChanged(it) }
                // <-- AM (PREPARED_EPISODE_SWITCH)
            }
            // <-- AM (PREPARED_EPISODE_SWITCH)
        }
        return promoted
    }

    // AM (PROMOTION_IS_THE_SWITCH) -->
    /**
     * Makes [incoming] this session's live player, in place of [outgoing].
     *
     * Lifted out of completeQualitySwitch unchanged. It is written in terms of
     * two instances and a holder, and nothing in it is about quality: a
     * prepared instance holding a different episode - or a different entry
     * entirely - is promoted by exactly this sequence. That is the point of
     * pulling it out, because every other way this session changes what is
     * playing currently mutates the live instance instead, which is where the
     * flash and the teardown-and-relaunch both come from.
     *
     * Track selection is carried across from the outgoing instance rather than
     * re-derived: it is the user's own choice for this session, and a newly
     * loaded file has only mpv's defaults.
     *
     * Returns false without changing anything when the holder refuses the swap
     * - which it does when [outgoing] is no longer the player it holds, so a
     * caller that raced another promotion loses cleanly.
     */
    private fun promote(
        outgoing: MPVPlayer,
        incoming: MPVPlayer,
        incomingClip: ClipPlayback,
        alreadyLoaded: Boolean,
        holder: PlayerMediaHolder,
        // AM (PREPARED_EPISODE_SWITCH) -->
        /** Keep [outgoing] loaded and in the pool instead of handing it back. */
        retainOutgoing: Boolean = false,
        /**
         * Whether the incoming clip performed its own load, and so may decide
         * the pause state. For a plain loadfile it may not: videoReady is false
         * for the life of that clip, and applyPlaybackState() turns that into
         * pause=true - which is how a promoted instance ended up loading
         * correctly and then sitting there paused and silent.
         */
        driveIncomingClip: Boolean = true,
        /**
         * Whether to carry the outgoing file's track ids over. Right for
         * another quality of the SAME file; for a different episode it
         * overwrites a correct selection with ids that mean something else
         * there, or nothing at all.
         */
        carryTrackSelection: Boolean = true,
        // <-- AM (PREPARED_EPISODE_SWITCH)
        // AM (ONE_OWNER_FOR_THE_COMPLETION) -->
        /**
         * Whether this promote finishes the switch. False from a caller that
         * still has session state to restore afterwards and will call
         * checkFileLoaded() itself once it has: the pause decision reads flags
         * that caller is about to write, so taking it here reads them stale.
         */
        completeTheLoad: Boolean = true,
        // <-- AM (ONE_OWNER_FOR_THE_COMPLETION)
        // AM (A_RESTORE_PRECEDES_THE_REWIRE) -->
        /**
         * The per-file track state [incoming] already has loaded, put in place
         * as part of the swap rather than after it.
         *
         * Non-null only for a promotion of a RETAINED instance, whose file has
         * been open since it was last live: there is nothing to re-derive, and
         * the snapshot is what tells this view model so.
         *
         * It has to land before [wirePlayerFlows], not after the promote
         * returns. wirePlayerFlows clears the prop-flow cache and re-observes
         * `track-list` on the incoming instance, and mpv answers a fresh
         * observe with the current value, so the incoming file's track list is
         * delivered as part of the rewire - against whatever stateData holds at
         * that moment. Held after the promote, that was the state changeEpisode
         * had already cleared: hasLoadedTracks false, so onTrackListChanged took
         * the first-load branch and ran preferred-track selection over a file
         * that was already correctly selected. selectSubById is a toggle, so
         * selecting the track that is already `sid` turns subtitles OFF; an
         * external track took the other shape and was added a second time.
         *
         * Null for a PREPARED instance: its file is new, mpv has reported
         * nothing about it to anything that was listening, and re-deriving is
         * exactly what should happen there.
         */
        incomingTracks: TrackSnapshot? = null,
        // <-- AM (A_RESTORE_PRECEDES_THE_REWIRE)
    ): Boolean {
        // AM (PROMOTE_RESTORES_MPV_VOLUME) -->
        // mpv's own volume, carried from the instance that is playing - not
        // playbackData.currentVolume, which is the Android STREAM volume.
        //
        // Those are different scales. mpv's volume is a percentage where 100 is
        // normal (higher with the boost cap); the stream volume is 0 to
        // AudioManager.getStreamMaxVolume(), typically 0-15. Writing one into
        // the other left the promoted instance playing at about 7% - audible in
        // principle, nothing at all in practice - which is why a switch arrived
        // with picture and no sound. A deliberate 0 is carried across as 0,
        // because that is what the live instance is actually at; the fallback is
        // only for an instance that reports no volume at all.
        incoming.mpv.setPropertyInt("volume", outgoing.mpv.getPropertyInt("volume") ?: 100)
        // <-- AM (PROMOTE_RESTORES_MPV_VOLUME)
        incoming.mpv.setPropertyDouble("speed", uiData.value.playerSpeedPref.toDouble())
        // AM (PREPARED_EPISODE_SWITCH)
        if (carryTrackSelection) {
            outgoing.mpv.getPropertyString("aid")?.let { incoming.mpv.setPropertyString("aid", it) }
            outgoing.mpv.getPropertyString("sid")?.let { incoming.mpv.setPropertyString("sid", it) }
        }

        if (!holder.replacePlayer(outgoing, incoming)) return false
        // AM (ONE_OWNER_FOR_THE_COMPLETION): a caller that still has state to put
        // in place decides the pause itself, afterwards.
        val shouldPause = if (completeTheLoad) uiData.value.previousPauseState == true else true
        outgoing.mpv.setPropertyBoolean("pause", true)
        _player = incoming
        // AM (A_RESTORE_PRECEDES_THE_REWIRE): ahead of wirePlayerFlows below,
        // and ahead of the fileLoaded()/checkFileLoaded() pair, which read the
        // very flags this puts back.
        incomingTracks?.let { restoreTracks(it) }
        incoming.requestAudioFocus()
        // AM (PREPARED_EPISODE_SWITCH)
        if (driveIncomingClip) {
            if (shouldPause) {
                incomingClip.pause()
            } else {
                incomingClip.play()
            }
        } else {
            // The file was prepared with pause=yes, and its clip has no say
            // over it, so this is the only thing that starts it.
            incoming.mpv.setPropertyBoolean("pause", shouldPause)
        }

        // AM (PREPARED_EPISODE_SWITCH): a retained instance keeps its companion,
        // or the episode comes back with its separate audio stream torn down.
        if (!retainOutgoing) _clipPlayback?.releaseCompanion()
        _clipPlayback = incomingClip
        holder.setClipPlayback(incomingClip)
        wirePlayerFlows()
        // AM (ONE_OWNER_FOR_THE_COMPLETION) -->
        // The completion - the pause decision and the flags that record it was
        // made - belongs to whoever finishes the switch.
        //
        // This applied it here, in the middle of a swap: fileLoaded() reaches
        // checkFileLoaded(), which reads hasLoadedSubs/hasLoadedAudio, and on the
        // retained path those still describe the OUTGOING episode because
        // restoreTracks() has not run yet. So the decision was taken against
        // half-updated state, the slot was then cleared so the caller's own
        // checkFileLoaded() had nothing left to apply, and a video that was
        // playing came back paused a millisecond after being started.
        if (alreadyLoaded) fileLoaded(completeTheLoad = completeTheLoad)
        if (completeTheLoad) {
            updateUiData { it.copy(isLoadingEpisode = false, previousPauseState = null) }
        }
        // <-- AM (ONE_OWNER_FOR_THE_COMPLETION)
        publishStreamingPlaybackState()
        // AM (PREPARED_EPISODE_SWITCH) -->
        // A retained instance keeps its proxy registration and its pool slot:
        // its file is still open, so its bytes are still wanted and the slot is
        // still occupied. Releasing either is what makes coming back a reload.
        if (retainOutgoing) return true
        // <-- AM (PREPARED_EPISODE_SWITCH)
        releaseProxyOwner(outgoing)
        // AM (POOLED_PLAYER_INSTANCES): handed back rather than closed. This ran
        // close() on an instance whose event threads were still unwinding, which
        // is the teardown the feed's pool exists to avoid; the pool adopts an
        // instance it did not itself hand out, so the session's original player
        // returns here on the first switch like any other.
        instancePool.let { pool ->
            if (pool != null) pool.release(outgoing) else outgoing.release()
        }
        return true
    }
    // <-- AM (PROMOTION_IS_THE_SWITCH)

    // AM (PREPARED_EPISODE_SWITCH) -->
    /**
     * An episode left behind on its own instance, still open at the position it
     * was left at, so coming back to it is a promotion rather than a load.
     *
     * The unit is the instance, its clip companion, and the per-file state the
     * view model holds ABOUT that instance. The companion because it is built
     * against one player and owns the separate audio stream. The state because
     * hasLoadedTracks/Subs/Audio, the track lists and the chapters are
     * single-valued and describe whichever file is loaded, and changeEpisode
     * clears them on the way out - a promoted instance issues no load, so mpv
     * never re-reports any of it, and without this the flags stayed false,
     * checkFileLoaded never reached its unpause and nothing selected audio.
     */
    private class RetainedSession(
        val player: MPVPlayer,
        val clipPlayback: ClipPlayback,
        val episodeId: Long,
        val video: Video,
        val clipLoad: Boolean,
        val tracks: TrackSnapshot,
        // AM (A_RETAINED_SESSION_IS_A_FILE_NOT_A_POSITION)
        val reachedEof: Boolean,
    ) {
        // AM (A_RETAINED_SESSION_IS_A_FILE_NOT_A_POSITION) -->
        /**
         * Whether this session still holds a file that can be played on.
         *
         * Retaining an instance keeps a LOADED FILE, so the question is whether
         * one is still loaded. mpv unloads on EOF - "finished playback" in the
         * log - which is the state a viewer produces simply by watching to the
         * end.
         *
         * [reachedEof] says whether THIS instance's file ended, captured in
         * retain() from [fileEndedOnInstance] at the moment it stopped being the
         * live one. Captured rather than read back here because
         * EOF_REPLAY_NO_RELOAD records that mpv clears its own eof-reached
         * property, so a live read of it is not an answer; and the file a
         * retained session holds cannot change while it is retained, so the
         * value cannot go stale.
         */
        fun isResumable(): Boolean = !player.isReleased && !reachedEof

        // AM (NOTHING_IS_PROMOTED_BEFORE_IT_IS_READY) -->
        /**
         * Whether this instance is ALREADY at [resumeAt], within a second.
         *
         * A retained instance has no surface of its own, so it cannot decode and
         * present a new position until it has been promoted - which means a
         * promote-then-seek shows the frame it was left on, from its persistent
         * texture, and then jumps. Reordering the seek ahead of the swap only
         * narrows that window; nothing closes it, because the work cannot start
         * before the surface arrives.
         *
         * So position agreement is a precondition of using this session at all.
         * When it holds - the ordinary step-back, where the temp position was
         * written as the viewer left this very instance - the promote is instant
         * and seeks nothing. When it does not, this session is dropped and the
         * switch takes the prepared path, which loads at `start`, decodes
         * off-screen on its own small surface and is promoted only once it is
         * showing the right frame. That path is not slower than seeking here: a
         * seek on a paused instance is a full restart either way, and the bytes
         * are cached.
         *
         * A null [resumeAt] means the caller has no particular point in mind, so
         * wherever this sits is the point.
         */
        fun sitsAt(resumeAt: Double?): Boolean {
            if (resumeAt == null) return true
            // AM (A_PAIR_SITS_AT_ITS_OWN_TIME): a pair's position is the entry's,
            // off its longer stream. This instance's own time-pos is the video's,
            // which for most pairs restarts with every lap of a few seconds, so it
            // agreed with a resume point only by the coincidence of a lap.
            val current = if (clipPlayback.isSplit) {
                clipPlayback.positionSeconds.toDouble()
            } else {
                player.mpv.getPropertyDouble("time-pos") ?: return false
            }
            return abs(current - resumeAt) <= RETAINED_RESUME_TOLERANCE_SECONDS
        }
        // <-- AM (NOTHING_IS_PROMOTED_BEFORE_IT_IS_READY)
        // <-- AM (A_RETAINED_SESSION_IS_A_FILE_NOT_A_POSITION)
    }

    private class TrackSnapshot(
        val subtitleTracks: List<TrackNode>,
        val audioTracks: List<TrackNode>,
        val externalSubtitleTracks: List<MpvVideoTrack.External>,
        val externalAudioTracks: List<MpvVideoTrack.External>,
        val hasLoadedTracks: Boolean,
        val hasLoadedSubs: Boolean,
        val hasLoadedAudio: Boolean,
        val chapters: List<Segment>,
        val currentChapter: Segment?,
    )

    private val retainedSessions = mutableListOf<RetainedSession>()

    /** What the live instance holds, which is what retaining records. */
    private var liveEpisodeId: Long? = null

    // AM (PROGRESS_FOLLOWS_THE_LIVE_TIMELINE) -->
    /**
     * Whether the live player's position is a position IN the current episode.
     *
     * Every progress writer pairs stateData's currentEpisode with a position
     * read from the live player, and that pairing is only valid while the live
     * instance actually holds that episode's file. setupEpisode() repoints
     * currentEpisode to the TARGET as the first step of a switch, long before
     * the new file is loaded - seconds, when hosters still have to resolve - and
     * the live instance goes on playing the outgoing file throughout. Any write
     * landing in that window records the outgoing episode's position under the
     * incoming episode's id.
     *
     * That is where "an episode I have never opened starts part-watched" comes
     * from, and where "it resumes at the end, paused" comes from when the switch
     * was made near the end of a longer episode: the inherited position is at or
     * past the new episode's own end, so the load starts there and mpv pauses on
     * immediate EOF.
     *
     * Each writer already checked isLoadingEpisode, but that is an ordering
     * guard - it only helps if the flag happens to be true at the instant the
     * write arrives, and a promote clears it on its own schedule (see
     * completeQualitySwitch) while a pause-time flush arrives whenever the
     * observer runs. This asks the question the writers actually mean, and the
     * answer does not depend on when they ask it. [liveEpisodeId] is the episode
     * whose file the live instance holds: set immediately before an in-place
     * load, and to the prepared episode on promote.
     *
     * Null means nothing is loaded yet, so there is no timeline to attribute a
     * position to and nothing should be written.
     */
    // AM (ONE_DEFINITION_OF_THE_RESUME_POINT) -->
    /**
     * Where [episode] should start, in seconds.
     *
     * Lifted out of setVideo unchanged so the UI can ask the same question
     * setVideo answers. The seekbar and the notification used to show 0 for the
     * whole of a switch and then jump to the real point once the first tick
     * landed, because nothing but setVideo could work this out, and setVideo
     * runs after the hosters resolve - seconds later.
     *
     * [tempPosition] is the session's temp row, which setVideo consumes and a
     * display caller peeks; everything else is the episode's own stored state.
     */
    private fun resumeSecondsFor(episode: Episode, tempPosition: Long?, preservePos: Boolean): Long = when {
        // AM (A_FINISHED_POSITION_IS_NOT_A_RESUME_POINT): the temp row gets the
        // same rule as the episode row below. It still wins outright when it is a
        // real position, but one at the end of the episode is the episode having
        // finished, and finished starts from the top. The store applies this rule
        // as it writes, but only for a writer that hands it a duration; this is
        // where every writer's rows are read, including ones already stored.
        tempPosition != null && tempPosition > 0 ->
            if (positionIsTheEnd(tempPosition, episode.total_seconds)) 0L else tempPosition / 1000L
        episode.seen && !preservePos -> 0L
        // AM (A_FINISHED_POSITION_IS_NOT_A_RESUME_POINT)
        storedPositionIsTheEnd(episode) -> 0L
        else -> episode.last_second_seen / 1000L
    }
    // <-- AM (ONE_DEFINITION_OF_THE_RESUME_POINT)

    // AM (A_FINISHED_POSITION_IS_NOT_A_RESUME_POINT) -->
    /**
     * Whether [episode]'s stored position sits at the end of it.
     *
     * The same rule RecentPositionManager.remember already applies to the temp
     * row, including the one-second buffer and the reason for it: the tick that
     * crosses the true final second is also the tick deciding whether to move to
     * the next episode, so settling a second early keeps the two from racing.
     *
     * The episode row never got the rule because "finished" was read off
     * episode.seen instead - and seen is written by runEpisodeCompletion, which
     * is gated on shouldTrack. In incognito with no trackers nothing sets it,
     * while the per-tick write keeps last_second_seen climbing to the end
     * because that write is gated on !seen. The row therefore ends up holding
     * the end of the episode with seen still false, the resume chain falls
     * through to it, and coming back plays the final second into EOF.
     *
     * Read-time rather than write-time on purpose: rows already carrying an
     * end-of-episode position are fixed by this too, where a write-time guard
     * would only stop new ones.
     */
    private fun storedPositionIsTheEnd(episode: Episode): Boolean =
        positionIsTheEnd(episode.last_second_seen, episode.total_seconds)

    /**
     * Whether [positionMs] sits at the end of something [durationMs] long - the
     * one-second rule above, for any stored position. An unknown length answers
     * no, which leaves the position to be used as it is.
     */
    private fun positionIsTheEnd(positionMs: Long, durationMs: Long): Boolean =
        durationMs > 0L && positionMs >= durationMs - 1000L
    // <-- AM (A_FINISHED_POSITION_IS_NOT_A_RESUME_POINT)

    private fun livePositionIsCurrentEpisode(): Boolean {
        val current = stateData.value.currentEpisode?.id ?: return false
        return liveEpisodeId == current
    }
    // <-- AM (PROGRESS_FOLLOWS_THE_LIVE_TIMELINE)
    private var liveVideo: Video? = null
    private var liveClipLoad: Boolean = false

    // AM (A_RETAINED_SNAPSHOT_PREDATES_THE_CLEAR) -->
    /**
     * The live session's track state, taken at the moment [clearTracks] is
     * about to destroy it.
     *
     * A retained session has to carry the per-file track state of ITS file -
     * that is what RetainedSession documents, and what restoring it on a
     * promotion is for. Both retain sites took that snapshot at promote time
     * instead, which is too late by the whole length of a switch: changeEpisode
     * calls clearTracks() as its first step, so by then hasLoadedTracks /
     * hasLoadedSubs / hasLoadedAudio are already false and the external track
     * lists are already empty, while subtitleTracks/audioTracks hold whatever
     * embedded list was last reported. A retained session therefore recorded a
     * file that had never loaded its tracks, and promoting it back told this
     * view model to load them again.
     *
     * The clear is exactly the boundary where the live state stops describing
     * the live file, so it is where the snapshot belongs. Guarded on
     * hasLoadedTracks so a second clear for the same change - setVideo's, after
     * changeEpisode's - cannot overwrite a good snapshot with the cleared one it
     * is clearing.
     */
    private var tracksBeforeClear: Pair<Long, TrackSnapshot>? = null

    /**
     * The snapshot taken for [episodeId], else the live state as it is.
     *
     * Matched on the episode rather than just taken, because neither caller can
     * promise it will retain after reading this: handOffForEpisodeChange reads
     * it above its own `retains` test, and the retained-promotion path returns
     * early when it loses the holder race. Either route leaves the snapshot in
     * place, so a LATER retain can reach it - and while the clear in between
     * normally overwrites it, that clear is guarded on hasLoadedTracks, so an
     * outgoing file that never finished loading its tracks overwrites nothing.
     * Unkeyed, the retained session then carried the WRONG file's track lists
     * with hasLoadedTracks already true, which is precisely the state that stops
     * onTrackListChanged from rebuilding them: the same wrong-tracks-on-
     * promotion bug this snapshot exists to fix, one episode further along.
     *
     * Keyed rather than consumed on read, which was the other way to close it.
     * Consuming also loses the snapshot on the lost-race path, where it is still
     * the right snapshot for that episode and is simply used a moment later -
     * trading wrong tracks for a needless reload. The id makes a stale snapshot
     * unusable without discarding a valid one.
     */
    private fun outgoingTrackSnapshot(episodeId: Long?): TrackSnapshot {
        val (capturedFor, captured) = tracksBeforeClear ?: return trackSnapshot()
        return if (episodeId != null && capturedFor == episodeId) captured else trackSnapshot()
    }
    // <-- AM (A_RETAINED_SNAPSHOT_PREDATES_THE_CLEAR)

    private fun trackSnapshot(): TrackSnapshot = stateData.value.let {
        TrackSnapshot(
            subtitleTracks = it.subtitleTracks,
            audioTracks = it.audioTracks,
            externalSubtitleTracks = it.externalSubtitleTracks,
            externalAudioTracks = it.externalAudioTracks,
            hasLoadedTracks = it.hasLoadedTracks,
            hasLoadedSubs = it.hasLoadedSubs,
            hasLoadedAudio = it.hasLoadedAudio,
            chapters = it.chapters,
            currentChapter = it.currentChapter,
        )
    }

    private fun retain(
        player: MPVPlayer,
        clipPlayback: ClipPlayback,
        episodeId: Long,
        video: Video,
        clipLoad: Boolean,
        tracks: TrackSnapshot,
    ) {
        // AM (A_RETAINED_SNAPSHOT_PREDATES_THE_CLEAR): nothing to release here.
        // The snapshot is keyed to the episode it was taken for, so a leftover
        // one cannot be mistaken for this episode's, and the next clear for a
        // loaded file replaces it. See outgoingTrackSnapshot.
        retainedSessions.removeAll { it.episodeId == episodeId }
        retainedSessions += RetainedSession(
            player,
            clipPlayback,
            episodeId,
            video,
            clipLoad,
            tracks,
            // AM (A_RETAINED_SESSION_IS_A_FILE_NOT_A_POSITION): captured as this
            // instance stops being the live one - see RetainedSession.reachedEof.
            // AM (EOF_BELONGS_TO_AN_INSTANCE): THIS instance's end, not whichever
            // one happened to end last.
            reachedEof = fileEndedOnInstance === player,
        )
        while (retainedSessions.size > RETAINED_SESSIONS) {
            drop(retainedSessions.removeAt(0))
        }
    }

    private fun drop(session: RetainedSession) {
        // AM (CACHED_BYTES_STAY_ADDRESSABLE) -->
        // The proxy registration outlives the session while the cache still
        // holds this episode.
        //
        // That registration is the only thing that maps a request to a cached
        // entry, so releasing it here made bytes that are still on disk
        // unreachable: coming back to the episode had to resolve the stream
        // again and register it again before it could read a single byte it
        // already had. Waiting on a server to be allowed to read a local file is
        // the opposite of what retaining those bytes is for.
        //
        // Released as normal once the bytes are gone - which retainOnly and the
        // eviction pass decide, and which is the only thing that makes the
        // registration useless.
        if (MediaCache.peek()?.holdsEpisode(session.episodeId) != true) {
            releaseProxyOwner(session.player)
        }
        // <-- AM (CACHED_BYTES_STAY_ADDRESSABLE)
        session.clipPlayback.releaseCompanion()
        instancePool.let { pool ->
            if (pool != null) pool.release(session.player) else session.player.release()
        }
    }

    // AM (INSTANCE_BUDGET_INCLUDES_THE_SPARE) -->
    /**
     * Frees retention down to what the budget leaves while a spare is out.
     *
     * One live plus one being prepared is two of [MAX_PLAYER_INSTANCES], so the
     * rest is what retention may hold during a preparation. Between
     * preparations it may hold [RETAINED_SESSIONS] - the instance just promoted
     * away from is retained after the swap, when nothing is being prepared.
     */
    private fun trimRetainedForPreparation() {
        val allowance = (MAX_PLAYER_INSTANCES - 2).coerceAtLeast(0)
        while (retainedSessions.size > allowance) {
            drop(retainedSessions.removeAt(0))
        }
    }
    // <-- AM (INSTANCE_BUDGET_INCLUDES_THE_SPARE)

    /**
     * Gives every retained instance back.
     *
     * Each holds an open file and a decoder session, and MediaCodec instances
     * are finite, so nothing should sit on them once this session is not what
     * is on screen - the same reason the feed drops its preload tiers.
     */
    fun dropRetainedInstances() {
        retainedSessions.toList().forEach { drop(it) }
        retainedSessions.clear()
    }

    /**
     * Routes an episode change onto another instance instead of loading over the
     * live one. Returns whether the caller's load has been taken care of.
     *
     * Two outcomes. The target is already open on a retained instance, which is
     * promoted here and now - no load, no decoder init, no gap, because that
     * instance is paused with its last frame still in its own SurfaceTexture.
     * Or it is not, and a prepared switch is started: the current episode keeps
     * playing and showing while the new one opens on a spare instance, and the
     * swap happens when that instance is genuinely ready. The one thing this
     * never does is load onto an instance that is already on screen.
     */
    private fun handOffForEpisodeChange(video: Video, resumeAt: Double?): Boolean {
        val holder = mediaHolder ?: return false
        if (instancePool == null) return false
        val targetEpisodeId = stateData.value.currentEpisode?.id ?: return false
        val outgoingEpisodeId = liveEpisodeId ?: return false
        if (outgoingEpisodeId == targetEpisodeId) return false
        val outgoing = player
        if (outgoing.isReleased) return false
        val outgoingClip = _clipPlayback ?: return false
        val outgoingVideo = liveVideo ?: return false

        // AM (A_RETAINED_SESSION_IS_A_FILE_NOT_A_POSITION) -->
        // A retained session whose file has ENDED is not a handoff target.
        //
        // This branch promoted whatever it found, on the premise that a retained
        // instance is already where the viewer left it. That premise fails at
        // exactly one point, and it is a point viewers reach constantly: the end.
        // An instance that ran to EOF has finished playback - the file is
        // unloaded, the position is the end, and it is stopped - so stepping back
        // to that episode promoted a dead instance and handed over an episode
        // paused at its own end. Which is also the "replays the last second"
        // case: promote, one frame, EOF again.
        //
        // Dropped rather than kept: it cannot serve this handoff and it will not
        // become resumable later, so leaving it in the list would hold an
        // instance against MAX_PLAYER_INSTANCES for nothing. Falling through
        // starts the ordinary preparation, which loads at resumeAt.
        retainedSessions.firstOrNull { it.episodeId == targetEpisodeId }
            ?.takeIf { !it.isResumable() || !it.sitsAt(resumeAt) }
            ?.let { unusable ->
                retainedSessions.remove(unusable)
                drop(unusable)
            }
        // <-- AM (A_RETAINED_SESSION_IS_A_FILE_NOT_A_POSITION)
        val retained = retainedSessions.firstOrNull { it.episodeId == targetEpisodeId } ?: return run {
            startQualitySwitch(
                video = video,
                oldSelectedIndex = uiData.value.selectedHosterVideoIndex,
                previousQualityIndex = qualityIndex,
                previousVideo = stateData.value.currentVideo,
                resumeAt = resumeAt ?: 0.0,
            )
            true
        }

        retainedSessions.remove(retained)
        // AM (NOTHING_IS_PROMOTED_BEFORE_IT_IS_READY): no seek here. A retained
        // session is only used when it already sits at the resume point - see
        // sitsAt - so by this line there is nothing to move.
        // AM (A_RETAINED_SNAPSHOT_PREDATES_THE_CLEAR)
        val outgoingTracks = outgoingTrackSnapshot(outgoingEpisodeId)
        val outgoingClipLoad = liveClipLoad
        // AM (A_RESTORE_PRECEDES_THE_REWIRE): the incoming file's own video, in
        // place before the promote rather than after it, for the same reason the
        // track snapshot is - onTracksLoaded reads currentVideo to rebuild the
        // external track list, and the rewire can reach it during the swap.
        updateStateData { it.copy(currentVideo = retained.video) }
        val promoted = promote(
            outgoing = outgoing,
            incoming = retained.player,
            incomingClip = retained.clipPlayback,
            alreadyLoaded = true,
            holder = holder,
            retainOutgoing = true,
            driveIncomingClip = retained.clipLoad,
            carryTrackSelection = false,
            // AM (ONE_OWNER_FOR_THE_COMPLETION): the resume seek below comes
            // after this, so the completion does too.
            completeTheLoad = false,
            // AM (A_RESTORE_PRECEDES_THE_REWIRE)
            incomingTracks = retained.tracks,
        )
        if (!promoted) {
            // Lost the race for the holder: put it back and let the caller load
            // in place, which is what it would have done anyway.
            retainedSessions.add(retained)
            return false
        }
        retain(outgoing, outgoingClip, outgoingEpisodeId, outgoingVideo, outgoingClipLoad, outgoingTracks)
        liveEpisodeId = targetEpisodeId
        liveVideo = retained.video
        liveClipLoad = retained.clipLoad
        // AM (A_RESTORE_PRECEDES_THE_REWIRE): currentVideo and the track state
        // are both in place before the promote now, so nothing is applied here.
        // AM (ONE_OWNER_FOR_THE_COMPLETION) -->
        // The completion, now that the incoming session's state is in place.
        // No recorded intent means play, which is what the mid-swap form worked
        // out to - `previousPauseState == true` is false for a null slot - and
        // the incoming instance is held paused until this runs, so leaving the
        // slot null here would leave it paused.
        if (uiData.value.previousPauseState == null) {
            updateUiData { it.copy(previousPauseState = false) }
        }
        // AM (THE_PLAYER_STARTS_WHEN_A_FRAME_IS_ON_SCREEN): the completion waits
        // for a frame on the live surface - see completeWhenOnScreen.
        completeWhenOnScreen(retained.player)
        // <-- AM (ONE_OWNER_FOR_THE_COMPLETION)
        // AM (ACTIVE_EPISODE_NEVER_EVICTED): no new proxy url is built on this
        // path and that is the only other thing that sets it, so the eviction
        // exemption would otherwise stay with the episode just left.
        MediaCache.peek()?.setActiveEpisode(targetEpisodeId)
        return true
    }

    // AM (THE_PLAYER_STARTS_WHEN_A_FRAME_IS_ON_SCREEN) -->
    /**
     * Applies the pause decision once [incoming] has put a frame on the LIVE
     * surface, not merely on the one it was prepared against.
     *
     * The preparation already proves a clean frame exists - that is what
     * QualitySwitch.restarted is - but that frame was rendered to the prepared
     * instance's own surface. The promote moves the instance onto the screen's
     * surface, and nothing waited for a frame THERE before starting playback,
     * so the opening moment showed whatever the adopted texture happened to
     * hold and then caught up.
     *
     * A short hold on the previous frame or on black is the correct cost here: a
     * brief black is fine, a flash of the wrong content is not. The media is
     * cached and already decoded, so this waits on presentation, not on loading.
     *
     * Bounded, and the timeout starts it anyway: a frame that never arrives must
     * not leave the session paused with no way out. mpv emits PlaybackRestart
     * when it has one ready to show, which is the same signal the preparation
     * gated on.
     */
    private fun completeWhenOnScreen(incoming: MPVPlayer) {
        viewModelScope.launchIO {
            withTimeoutOrNull(FIRST_FRAME_ON_SCREEN_TIMEOUT_MS) {
                incoming.eventFlow
                    .filterIsInstance<MPVPlayer.Event.PlaybackRestart>()
                    .first()
            }
            checkFileLoaded()
        }
    }
    // <-- AM (THE_PLAYER_STARTS_WHEN_A_FRAME_IS_ON_SCREEN)

    private fun restoreTracks(snapshot: TrackSnapshot) {
        updateStateData {
            it.copy(
                subtitleTracks = snapshot.subtitleTracks,
                audioTracks = snapshot.audioTracks,
                externalSubtitleTracks = snapshot.externalSubtitleTracks,
                externalAudioTracks = snapshot.externalAudioTracks,
                hasLoadedTracks = snapshot.hasLoadedTracks,
                hasLoadedSubs = snapshot.hasLoadedSubs,
                hasLoadedAudio = snapshot.hasLoadedAudio,
                chapters = snapshot.chapters,
                currentChapter = snapshot.currentChapter,
            )
        }
    }
    // <-- AM (PREPARED_EPISODE_SWITCH)

    private fun cancelQualitySwitch() {
        val pending = _qualitySwitch.value
        qualitySwitchJob?.cancel()
        qualitySwitchJob = null
        _qualitySwitch.value = null
        if (pending != null) {
            releaseProxyOwner(pending.player)
            pending.clipPlayback.releaseCompanion()
            // AM (POOLED_PLAYER_INSTANCES): an abandoned switch gives its
            // instance back too - it was never promoted, so nothing has been
            // rendering it and it is immediately reusable.
            instancePool.let { pool ->
                if (pool != null) pool.release(pending.player) else pending.player.release()
            }
        }
    }
    // <-- AM (SEAMLESS_QUALITY_SWITCH)

    private fun setVideo(
        video: Video?,
        keepPosition: Boolean = false,
        // AM (PREPARED_EPISODE_SWITCH): false on the fallback load a failed
        // preparation makes, so it cannot prepare again and recurse.
        /**
         * AM (PREPARED_EPISODE_SWITCH): the resume point already worked out for
         * this load, in seconds.
         *
         * Only the fallback load passes it, and it has to: working the position
         * out CONSUMES it - consumePendingExternalResume() clears the pending
         * value and recentPositionManager.consume() deletes the row - so a
         * second attempt at the same load would find it gone and fall back to
         * the episode's stored last_second_seen, which is older than where the
         * viewer actually was. The preparation already holds the right answer,
         * so it hands it back rather than asking again.
         */
        resumeOverrideSeconds: Long? = null,
    ) {
        cancelQualitySwitch()
        if (player.isReleased) return
        if (video == null) return
        stopHttpServer()
        // DEBUG (POSITION_BLEED_TRACE) -->
        logcat(LogPriority.INFO) {
            "PositionTrace: setVideo ENTRY animeId=${stateData.value.currentAnime?.id} " +
                "episodeId=${stateData.value.currentEpisode?.id} " +
                "holderState=(animeId=${mediaHolder?.state?.value?.animeId} " +
                "episodeId=${mediaHolder?.state?.value?.episodeId})"
        }
        // <-- DEBUG (POSITION_BLEED_TRACE)

        val castState = castManager.castState.value
        val isLoadingEpisode = if (castState.hasLoadedVideo) {
            castUiData.value.isLoadingEpisode
        } else {
            uiData.value.isLoadingEpisode
        }
        // AM (VIDEO_SWITCH_KEEPS_POSITION) -->
        // isLoadingEpisode alone used to pick this branch, and loadVideo sets it
        // true for a quality switch as well as an episode load - so switching
        // quality mid-episode resumed from the DB's last tick, or from 0 outright
        // once the episode had passed the seen threshold with
        // preserveWatchingPosition off. That 0 is what made a quality change
        // re-fetch the new file from the first byte.
        // <-- AM (VIDEO_SWITCH_KEEPS_POSITION)
        // AM (PREPARED_EPISODE_SWITCH)
        val resumePosition = resumeOverrideSeconds ?: if (isLoadingEpisode && !keepPosition) {
            // AM (EXTERNAL_RESUME_POSITION) -->
            // An external session has no episode row, so the branch below yields
            // null for it and nothing would set `start` at all - the file would
            // reload from zero every time the session was rebuilt. This is the
            // same decision for a session whose "last here" came off the reopen
            // Intent instead of the DB, which is why it sits here rather than
            // seeking after the load: setVideo stays the one place that decides
            // where a file starts.
            consumePendingExternalResume()
                ?: stateData.value.currentEpisode?.let { episode ->
                val preservePos = playerPreferences.preserveWatchingPosition.get()
                val liveHolderState = mediaHolder?.state?.value
                // AM (RESUME_PRIORITY_SYSTEM) -->
                // Two-step resume: (1) any live/temp position wins outright, no matter
                // what the episode's seen state is - it's currently/very-recently in
                // progress, so it isn't stale. (2) only once no temp position exists do
                // we fall back to what "watch progress" means for this episode: 0 if
                // it's marked seen (unless preserving watch position on seen episodes),
                // otherwise the DB's last_second_seen (0 by default for anything never
                // played or already wiped).
                val resumeFromLast = forceResumeFromLastPosition
                forceResumeFromLastPosition = false
                // AM (TEMP_MEMORY_PRIORITY_FIX) -->
                // Checked first, unconditionally - not nested inside the resumeFromLast
                // branches below. forceResumeFromLastPosition is set true on EVERY fresh
                // PlayerActivity launch (onNewIntent()'s shared cold-start path), not just
                // a genuine process-death reinit - that includes the deliberate
                // teardown-and-relaunch a cross-series switch does (see
                // CROSS_SERIES_TEARDOWN_RELAUNCH_FIX). With the manager consult nested
                // under an `else` that only ran once resumeFromLast's own branches had
                // already been checked, resumeFromLast being (near-)always true on a
                // fresh launch meant temp memory got shadowed on essentially every
                // cross-series reopen, even with a correct, present cache entry sitting
                // right there. This matches the original design intent: any live/temp
                // position wins outright, no matter what else is going on.
                // AM (CONTENT_AGNOSTIC_SESSION) -->
                val targetSessionKey = stateData.value.currentAnime?.id?.let { animeId ->
                    episode.id?.let { SessionKey.Library(animeId, it) }
                }
                // AM (MERGED_SOURCES) -->
                // Keyed on the episode alone - see SessionKey.storageKey.
                val tempFromManager = targetSessionKey?.let { recentPositionManager.consume(it) }
                // <-- AM (MERGED_SOURCES)
                // <-- AM (CONTENT_AGNOSTIC_SESSION)
                val tempPositionMs = when {
                    tempFromManager != null -> tempFromManager
                    // <-- AM (TEMP_MEMORY_PRIORITY_FIX)
                    // AM (LIVE_POSITION_REINIT_ONLY_FIX) -->
                    // Gated on resumeFromLast, deliberately - NOT "any time the holder's
                    // identity happens to match, trust its position." setupEpisode() ->
                    // syncHolderSessionState() updates the holder's animeId/episodeId on
                    // EVERY episode switch, including a completely ordinary
                    // changeEpisode() - but syncSessionState()'s positionMs param is left
                    // null on that path on purpose (see its own doc comment: the
                    // foreground path has its own separate, continuous position-tracking
                    // timer and never touches this field here). That means the instant
                    // after an ordinary switch, the holder's identity already matches the
                    // NEW episode while positionMs is still whatever was last live-tracked
                    // for the OLD one - so without this guard, every ordinary next-episode
                    // click would satisfy every condition below and hand back the previous
                    // episode's position. resumeFromLast is only true for the one case
                    // this shortcut is actually valid for: a process died mid-playback and
                    // this is the reinit picking that exact same episode back up, where
                    // there's no live in-memory temp source left and the holder's position
                    // genuinely still belongs to what's being resumed. animeId/episodeId
                    // checks below guard a narrower cross-series bleed within that same
                    // reinit case: the holder's state stays live for whatever was
                    // PREVIOUSLY playing right up until a new session adopts it.
                    // AM (CONTENT_AGNOSTIC_SESSION) -->
                    // Was two separate animeId/episodeId comparisons; one key
                    // comparison now. Built via a non-null local rather than
                    // inline, so a missing anime/episode id can never collapse
                    // into a null that matches a holder with no session at all.
                    resumeFromLast && liveHolderState != null &&
                        targetSessionKey != null &&
                        liveHolderState.sessionKey == targetSessionKey &&
                        liveHolderState.positionMs > 0 ->
                        liveHolderState.positionMs.toLong()
                    // <-- AM (CONTENT_AGNOSTIC_SESSION)
                    // <-- AM (LIVE_POSITION_REINIT_ONLY_FIX)
                    // Process died mid-playback and this is the reinit picking the
                    // session back up - there's no live in-memory temp source left, but
                    // the position just persisted to the DB right before restart plays
                    // that same role here: it's a live position, not a stored one, so it
                    // also has to bypass the seen check below.
                    resumeFromLast -> episode.last_second_seen
                    else -> null
                }
                // AM (ONE_DEFINITION_OF_THE_RESUME_POINT)
                resumeSecondsFor(episode, tempPositionMs, preservePos)
                    // DEBUG (POSITION_BLEED_TRACE) -->
                    .also { chosen ->
                        logcat(LogPriority.INFO) {
                            "PositionTrace: setVideo RESUME chosen=${chosen}s " +
                                "animeId=${stateData.value.currentAnime?.id} episodeId=${episode.id} " +
                                "resumeFromLast=$resumeFromLast " +
                                "liveHolderState=(animeId=${liveHolderState?.animeId} " +
                                "episodeId=${liveHolderState?.episodeId} " +
                                "posMs=${liveHolderState?.positionMs}) " +
                                "tempPositionMs=$tempPositionMs " +
                                "episode.seen=${episode.seen} " +
                                "episode.last_second_seen=${episode.last_second_seen}"
                        }
                    }
                    // <-- DEBUG (POSITION_BLEED_TRACE)
                // <-- AM (RESUME_PRIORITY_SYSTEM)
            }
        } else if (castState.hasLoadedVideo) {
            castState.position
        } else {
            playbackData.value.position.toLong()
        }

        if (stateData.value.isCasting) {
            startCasting(startPosition = resumePosition ?: 0L)
            return
        }

        updateStateData { it.copy(isStopped = false) }
        setHttpOptions(video)
        // AM (CLIP_PLAYBACK) -->
        // The session's playback is the same ClipPlayback the feed uses, over
        // the instance this session already owns: the loop and its buffer, the
        // separate audio stream where the entry has one, and the gate that
        // keeps either from starting before both are open.
        //
        // prepare() runs for every file, not only looping ones - this session
        // is reused across episodes and an ordinary episode must not inherit a
        // loop left behind by a clip that declared one.
        val anime = stateData.value.currentAnime
        val statedMedia = statedStreamsFor(anime, video)
        val separateFiles = separateStreamFiles(video)
        // AM (A_LOOPING_IS_THE_USERS_CALL) -->
        // Whether this entry repeats is the viewer's answer, carried on the
        // session and bound to the ToggleLoop control - not a property read
        // off the entry.
        //
        // It used to be `declaredLooping(anime) || statedMedia != null ||
        // separateFiles != null`: a two-stream entry looped because it HAD two
        // streams. That is a statement about how the thing was encoded, and
        // the player has no control that could disagree with it, so an ordinary
        // episode that happened to ship its audio separately could not be
        // played through to the next one at all. The feed is the surface whose
        // entries repeat by nature, and it still prepares its own cards that
        // way; a session here plays an entry once unless the viewer says
        // otherwise.
        clipPlayback.prepare(loopCurrentEntry)
        // <-- AM (A_LOOPING_IS_THE_USERS_CALL)
        // <-- AM (CLIP_PLAYBACK)
        // AM (CLIP_RESUME_FOLDS_ONTO_STREAMS) -->
        // Not for a pair. This is a global option that the next loadfile on
        // this instance picks up, so for a two-stream entry it put the video
        // at a position belonging to the audio - past the short file's own
        // end, where it renders nothing. ClipPlayback puts a pair in place
        // itself, once both streams are open and their lengths are known.
        // AM (PREPARED_EPISODE_SWITCH) -->
        // Here rather than at the top of this function: everything above has
        // worked out WHICH file and from WHERE, which is exactly what a
        // preparation needs, and nothing above has touched the live instance
        // yet. True means the switch has been taken over - either promoted from
        // a retained instance or now being prepared on a spare one - and this
        // load must not also happen here.
        // AM (AN_EPISODE_SWITCH_LOADS_IN_PLACE) -->
        // No handoff. An episode switch loads here, on the live instance, which
        // is what it did before this session and what the local path has always
        // done cleanly.
        //
        // The prepared/retained machinery was a second way to do the same thing,
        // and every display artifact came from it: a second mpv instance means a
        // second video output, a second surface, and a texture handed between
        // two TextureViews at the swap - which is where the wrong frame, the
        // half-size frame and the late pixels all came from. The local path
        // never had any of that and never had the problem.
        //
        // What made an in-place switch slow was never the loading. It was that
        // the bytes were not there to load: retention was tied to the
        // temp-position table, so resuming an episode made its own bytes
        // evictable (BYTES_ARE_NOT_TIED_TO_TEMP_MEMORY), and dropping a session
        // released the proxy registration while the entry was still on disk
        // (CACHED_BYTES_STAY_ADDRESSABLE). With those right, this load reads
        // from the cache through the loopback proxy - the same position the
        // local path is in.
        //
        // startQualitySwitch keeps its original job, a quality change within one
        // file, and is no longer reached with a resume position.
        // <-- AM (AN_EPISODE_SWITCH_LOADS_IN_PLACE)
        liveEpisodeId = stateData.value.currentEpisode?.id
        liveVideo = video
        liveClipLoad = statedMedia != null || separateFiles != null
        // <-- AM (PREPARED_EPISODE_SWITCH)

        val pairResumes = statedMedia != null || separateFiles != null
        resumePosition?.takeIf { !pairResumes }?.let {
            mpvCommand("set", "start", it.toString())
        }
        // <-- AM (CLIP_RESUME_FOLDS_ONTO_STREAMS)

        // We handle selecting these in the viewmodel
        val mpvOpts = listOf(
            Pair("sid", "no"),
            Pair("aid", "no"),
            Pair("vid", "auto"),
        )
        val videoOptions = (video.mpvArgs + mpvOpts).joinToString(",") { (option, value) ->
            "$option=\"$value\""
        }

        // AM (CLIP_PLAYBACK) -->
        // An entry whose listing states its own streams is loaded by
        // ClipPlayback, which is the load the feed has always used for these:
        // both streams issued together with pause=yes, held until each has
        // actually opened, then started as one.
        //
        // Not the session's own load path with pieces of that bolted on. Its
        // path exists to turn a source's episode into a stream - hosters,
        // quality, the http server, the cache proxy, the track selection that
        // follows - and for an entry whose streams are already named, every
        // one of those steps is something else happening to a clip that was
        // ready to play. Going through them is what left the player's version
        // of these entries different from the feed's in a different way after
        // each fix.
        if (statedMedia != null) {
            val episode = stateData.value.currentEpisode
            val episodeId = episode?.id
            // anime_id is nullable on this model; the entry it was resolved
            // against is the same one, so that id is the fallback.
            val entryId = episode?.anime_id ?: anime?.id
            if (episodeId != null && entryId != null) {
                clipPlayback.loadPaused(
                    key = episodeId,
                    // Through the same cache, under the same content key the
                    // feed uses, so the bytes it already pulled for this entry
                    // are read rather than fetched again.
                    url = ClipVideoResolver.cacheableUrl(
                        context = context,
                        retainMaxBytes = playerPreferences.retainRecentEpisodeMediaMaxBytes.get(),
                        animeId = entryId,
                        playable = statedMedia,
                        owner = qualityProxyOwner(player),
                    ),
                    // AM (A_PAIRS_AUDIO_IS_CACHED_TOO): the audio the same way,
                    // which until now went to mpv uncached.
                    audioUrl = ClipVideoResolver.cacheableAudioUrl(
                        context = context,
                        retainMaxBytes = playerPreferences.retainRecentEpisodeMediaMaxBytes.get(),
                        animeId = entryId,
                        playable = statedMedia,
                        owner = qualityProxyOwner(player),
                    ),
                    httpHeaderFields = statedMedia.httpHeaderFields,
                    resumeAt = resumePosition?.toDouble(),
                    // Every call here is a deliberate load - including coming
                    // back to the episode that was last played, whose file
                    // this instance no longer has open.
                    reload = true,
                )
                // AM (CLIP_TRACKS_ARE_SETTLED_AT_LOAD): read before settling,
                // which consumes previousPauseState.
                val wantsToPlay = uiData.value.previousPauseState != true
                settleClipTracks()
                // The load holds both streams paused by design; this is the
                // session saying it wants them playing, and the gate decides
                // when that actually happens.
                if (wantsToPlay) clipPlayback.play()
            }
        } else if (torrentPreferences.torrServerEnable.get() && isTorrent(video)) {
            // AM (CLIP_PLAYBACK): nothing below loads a companion, so whatever
            // the entry before this one left running has to stop here.
            clipPlayback.stopCompanion()
            launchIO {
                TorrentServerService.start(context)
                torrentLinkHandler(video.videoUrl, video.videoTitle, videoOptions)
            }
        } else {
            // AM (CLIP_PLAYBACK)
            clipPlayback.stopCompanion()
            launchIO {
                // AM (SEPARATE_AUDIO_PLAYBACK) -->
                // A downloaded pair plays the way the same two streams play
                // when they are remote: the video repeating on its own
                // instance under the full audio, neither cut short.
                separateFiles?.let { (videoUri, audioUri) ->
                    val episodeId = stateData.value.currentEpisode?.id
                    if (episodeId != null) {
                        clipPlayback.loadPaused(
                            key = episodeId,
                            url = videoUri,
                            audioUrl = audioUri,
                            httpHeaderFields = null,
                            resumeAt = resumePosition?.toDouble(),
                            reload = true,
                        )
                        // AM (CLIP_TRACKS_ARE_SETTLED_AT_LOAD)
                        val wantsToPlay = uiData.value.previousPauseState != true
                        settleClipTracks()
                        if (wantsToPlay) clipPlayback.play()
                        return@launchIO
                    }
                }
                // <-- AM (SEPARATE_AUDIO_PLAYBACK)
                // AM (MERGED_SOURCES) -->
                val httpSource = stateData.value.currentEpisodeSource as? AnimeHttpSource
                // <-- AM (MERGED_SOURCES)
                var videoUrl: String = video.videoUrl
                if (video.usesHttpServer() && httpSource != null) {
                    val port = try {
                        httpServer = httpSource.createHttpServer()
                        httpServer?.start()
                        httpServer?.listeningPort ?: 0
                    } catch (e: Exception) {
                        logcat(LogPriority.ERROR, e) { "Failed to start http server" }
                        showMessage(AYMR.strings.http_server_start_failure)
                        return@launchIO
                    }

                    val newVideo = video.copyHttpServer(port)
                    videoUrl = newVideo.videoUrl
                    updateStateData { it.copy(currentVideo = newVideo) }
                }

                // AM (MEDIA_CACHE) -->
                // Read through MediaProxyServer under the same (episode, quality)
                // key the downloader uses, so an episode being downloaded while it
                // is watched is fetched once and read twice instead of pulled twice
                // over the same connection.
                //
                // Only for a remote URL: a downloaded file, a local source and the
                // source's own localhost server all stay exactly as they were, and
                // a proxy that cannot start falls through to the direct URL.
                val playbackUrl = proxiedPlaybackUrl(videoUrl, video) ?: videoUrl
                // AM (ADAPTIVE_TIMELINE) -->
                val timeline = adaptiveTimeline(video, playbackUrl)
                loadFile(parseVideoUrl(timeline ?: playbackUrl)!!, videoOptions)
                // <-- AM (ADAPTIVE_TIMELINE)
                // <-- AM (MEDIA_CACHE)
            }
        }

        viewModelScope.launch {
            _eventFlow.emit(Event.UpdateDiscordRPC(false))
        }
        // AM (STREAMING_PLAYBACK_SIGNAL) -->
        // The loaded file just changed, which is the other half of the signal -
        // a downloaded episode and a streamed one are the same "playing" state.
        publishStreamingPlaybackState()
        // <-- AM (STREAMING_PLAYBACK_SIGNAL)
    }

    // AM (MEDIA_CACHE) -->
    /**
     * Registers [url] with the loopback proxy under this episode's cache key, or
     * returns null to play it directly.
     *
     * The registration is never released: mpv reopens the URL on its own for seeks
     * and reconnects, so the mapping has to outlive any single request. The entries
     * are a handful of strings and the session drops them when the process ends.
     */
    private fun proxiedPlaybackUrl(
        url: String,
        video: Video,
        ownerPlayer: MPVPlayer = player,
        // AM (ADAPTIVE_TIMELINE): a timeline part registers under an owner of
        // its own, so the parts do not replace one another.
        ownerOverride: String? = null,
        // AM (ADAPTIVE_TIMELINE): true for a registration that exists only to
        // read a rendition's index, which must yield to what is playing.
        throttled: Boolean = false,
    ): String? {
        if (!url.startsWith("http")) return null
        if (url.contains("127.0.0.1") || url.contains("localhost")) return null

        val episodeId = stateData.value.currentEpisode?.id ?: return null
        val headers = video.headers ?: (stateData.value.currentEpisodeSource as? AnimeHttpSource)?.headers
            ?: return null

        MediaProxyServer.attachCache(
            MediaCache.get(
                context,
                // Zero allowance is the off state - see the preference's own note.
                playerPreferences.retainRecentEpisodeMediaMaxBytes.get() > 0,
                playerPreferences.retainRecentEpisodeMediaMaxBytes.get(),
            ).also {
                // AM (ACTIVE_EPISODE_NEVER_EVICTED) -->
                // Set here because this runs immediately before the loadfile for
                // this episode, so the cache knows what is playing before the
                // first byte of it is ever requested.
                it.setActiveEpisode(episodeId)
                // <-- AM (ACTIVE_EPISODE_NEVER_EVICTED)
            },
        )
        return MediaProxyServer.proxyUrlFor(
            url = url,
            headers = headers,
            httpClient = networkService.client,
            cacheKey = MediaProxyServer.cacheKeyFor(episodeId, video.videoTitle),
            throttled = throttled,
            // AM (RELEASE_PREVIOUS_REGISTRATION) -->
            // One registration per session, replaced on each load rather than
            // added alongside the last one.
            owner = ownerOverride ?: qualityProxyOwner(ownerPlayer),
            // <-- AM (RELEASE_PREVIOUS_REGISTRATION)
        )?.second
    }
    // <-- AM (MEDIA_CACHE)

    // AM (ADAPTIVE_TIMELINE) -->
    /** True while the loaded file is a timeline whose tail can be replaced. */
    private var timelineActive = false

    /** Serial for per-part proxy owners, so each part gets its own URL. */
    private var timelinePartSerial = 0

    /**
     * How far past the loaded bytes a switch is placed, in seconds.
     *
     * Not at the end of the buffer: at the end of the buffer the reader stops
     * pulling the old rendition the moment the switch is queued, and mpv opens
     * the replacement part lazily - when it reaches the boundary. The connect
     * and seek for the new source then run while the only thing left to play is
     * the buffer that is no longer being topped up, and it drains.
     *
     * Placing the boundary ahead of the buffer means the old rendition keeps
     * filling right up to it, and the new source opens with everything from the
     * playhead to the boundary still in hand. It is the same reason a segmented
     * player switches at the next segment rather than the current one.
     */
    private val timelineSwitchLeadSeconds = 4.0

    /**
     * How much of the timeline mpv is allowed to hold, in seconds.
     *
     * This is what a switch costs in latency, and nothing else is: a boundary
     * cannot be placed inside what the reader has already taken, so however
     * deep this is, that is how long a rendition change takes to appear. Thirty
     * seconds of buffer meant a thirty-second wait, and while the viewer kept
     * changing their mind the boundary kept moving out ahead of them, so nothing
     * ever arrived.
     *
     * The depth is not given up, it is moved: [MediaProxyServer.fetchAhead]
     * holds the viewer's own buffer setting on local storage, and mpv reads its
     * few seconds from there over loopback. What protects against a network
     * stall is the same number of seconds it always was - it just is not mpv
     * holding them any more, and a boundary can now be placed close enough to
     * the playhead to be worth placing.
     *
     * Only applied while a timeline is active. A plain file keeps the viewer's
     * setting as mpv's own, since there is nothing to switch.
     */
    private val timelineMpvCacheSeconds = 6.0

    /**
     * The floor mpv puts under a part it creates, mirrored here.
     *
     * demux_timeline's MIN_PART_LENGTH keeps a replacement boundary at least
     * this far past the reader, so a boundary asked for any closer comes back
     * moved - off the keyframe it was snapped to, and leaving a sliver of the
     * rendition that was supposed to be dropped. Applying the same floor here,
     * before snapping, means mpv accepts the boundary unchanged and both sides
     * agree on where it is.
     */
    private val timelineMpvMinPartSeconds = 2.0

    /**
     * Shortest part a switch may create, in seconds.
     *
     * A part shorter than the rendition's keyframe interval can contain no
     * keyframe at all, and a part with nothing decodable in it is the corrupt
     * stretch you get from switching rapidly.
     *
     * AM (ADAPTIVE_QUALITY): this looks redundant now that a boundary is snapped
     * onto a keyframe of the rendition starting there - a part that begins on a
     * keyframe contains one by construction, whatever its length - and it is
     * redundant exactly when that snap succeeds. It does not always. The snap
     * needs an index and a keyframe within a lead of the floored boundary, and
     * where either is missing the boundary stands unsnapped, mid-GOP, with
     * nothing but this floor between the switch and a part with no keyframe in
     * it. Removing it means making the snap mandatory and declining the switch
     * when it fails, which is a different trade; until then it stays, and it is
     * applied before the snap because that is where the part length is known.
     */
    private val timelineMinPartSeconds = 6.0

    /**
     * How many seconds of the incoming rendition are fetched to local storage
     * before the handover, starting at the switch point.
     *
     * Enough that the decoder has somewhere to read from while the new source's
     * own reads catch up, and no more: these bytes are fetched in competition
     * with the rendition still playing, and a switch the viewer changes their
     * mind about throws them away.
     */
    private val timelineAheadSeconds = 8.0

    /** The switch point most recently placed, so a later switch can respect it. */
    private var timelineBoundary: Double? = null

    /**
     * The parts of the timeline as mpv was last told them: start time and the
     * URL that plays from it, ascending.
     *
     * Kept so the thing holding the depth knows which rendition covers the
     * seconds it is about to fetch. While a change is pending that is two
     * different files - the one being read now, up to the boundary, and the one
     * taking over after it - and fetching the wrong one leaves the rendition
     * actually on screen without a buffer.
     */
    @Volatile
    private var timelineParts: List<Pair<Double, String>> = emptyList()

    /** The job holding the local buffer ahead of the reader. */
    private var timelineAheadJob: Job? = null

    // AM (ADAPTIVE_QUALITY) -->
    /**
     * A rendition the timeline can reach, with what is needed to price it.
     *
     * The key, not a URL: a rendition's proxy registration is minted to read its
     * moov and is of no use afterwards, while the tables stay cached under the
     * content key for as long as the content is the same - which is what makes
     * pricing a rendition a map lookup rather than a fetch.
     */
    private class TimelineRendition(
        val video: Video,
        val contentKey: String,
        val height: Int,
        val hosterIndex: Int,
        val videoIndex: Int,
    )

    /**
     * Every rendition a selection may choose between, tallest first, and only
     * those whose tables were actually read.
     *
     * A rendition that could not be indexed is left out rather than carried as
     * an unpriceable candidate: there is no honest cost for it, and a selection
     * that cannot price a rendition must not reach for it.
     */
    @Volatile
    private var timelineRenditions: List<TimelineRendition> = emptyList()

    /** The last thing said about a switch, so a standing state is said once. */
    private var timelineSwitchNote: String? = null
    // <-- AM (ADAPTIVE_QUALITY)

    /**
     * Loads this episode as a timeline rather than as a single file, so the
     * rendition it plays can be changed later without reloading.
     *
     * Returns the `edl://` URL to load, or null to load [playbackUrl] as the
     * single file it has always been. Null is the answer for anything that is
     * not a plain remote file with at least one other usable rendition behind
     * it: a local file, a source's own server, or a listing that states one
     * quality.
     *
     * The timeline starts as one part covering the whole episode. Parts are not
     * laid down in advance because the switch point is not known in advance: it
     * is wherever the loaded bytes run out at the moment the viewer asks for a
     * different quality.
     */
    private fun adaptiveTimeline(
        video: Video,
        playbackUrl: String,
    ): String? {
        // vd-lavc-o is global and sticks across loads, so a plain file after a
        // timeline would otherwise inherit the previous episode's bounds. The
        // same goes for the shortened cache: a plain file gets the viewer's own
        // buffer setting back, since it has nothing to switch.
        mpv.setPropertyString("vd-lavc-o", "")
        timelineActive = false
        timelineParts = emptyList()
        // AM (ADAPTIVE_QUALITY)
        timelineRenditions = emptyList()
        timelineSwitchNote = null
        timelineAheadJob?.cancel()
        timelineAheadJob = null
        MediaProxyServer.cancelFetchAhead()
        mpv.setPropertyString(
            "cache-secs",
            playerPreferences.networkBufferSeconds.get().toString(),
        )

        if (!RenditionTimeline.ENABLED) return null
        if (!playbackUrl.startsWith("http")) return null

        val (hosterIdx, videoIdx) = uiData.value.selectedHosterVideoIndex
        val ready = stateData.value.hosterState.getOrNull(hosterIdx) as? HosterState.Ready
        if (ready == null) {
            logcat(LogPriority.INFO) { "AdaptiveTimeline: declined, hoster $hosterIdx is not ready" }
            return null
        }

        val currentHeight = RenditionTimeline.heightOf(video.videoTitle, video.resolution)
        if (currentHeight == null) {
            logcat(LogPriority.INFO) {
                "AdaptiveTimeline: declined, no height in \"${video.videoTitle}\""
            }
            return null
        }

        // Every rendition the timeline could reach, so the decoder can be sized
        // for the largest of them up front.
        val heights = ready.videoList
            .filterIndexed { index, _ -> index != videoIdx }
            .filter { it.videoUrl.startsWith("http") }
            .mapNotNull { RenditionTimeline.heightOf(it.videoTitle, it.resolution) }
        if (heights.isEmpty()) {
            logcat(LogPriority.INFO) {
                "AdaptiveTimeline: declined, nothing to switch to among " +
                    ready.videoList.joinToString { it.videoTitle }
            }
            return null
        }

        // The video par needs a URL of its own: mpv's EDL parser deduplicates
        // parts by URL, and both pars sharing one source would give them one
        // shared demuxer, which a segment switch then seeks out from under the
        // other par. A second registration of the same upstream is a different
        // loopback URL for the same cached bytes.
        val videoOwner = timelineProxyOwner(player, ++timelinePartSerial)
        val videoUrl = proxiedPlaybackUrl(
            url = video.videoUrl,
            video = video,
            ownerOverride = videoOwner,
        )
        if (videoUrl == null || videoUrl == playbackUrl) {
            logcat(LogPriority.INFO) { "AdaptiveTimeline: declined, no second URL" }
            return null
        }
        timelineProxyOwners.add(videoOwner)

        val edl = RenditionTimeline.edlUrl(
            audioSource = playbackUrl,
            video = listOf(RenditionTimeline.Part(url = videoUrl)),
        ) ?: return null

        // MediaCodec allocates its output buffers at configure time, so a
        // decoder sized for whichever rendition happens to be first cannot take
        // a larger one later. Configuring it for the largest up front is what
        // makes a rendition change free, and it is the same thing media3 does in
        // MediaCodecVideoRenderer.getCodecMaxValues() over the whole track group.
        //
        // Set as a property rather than folded into the loadfile options string:
        // vd-lavc-o is a key-value list whose value holds the same comma that
        // separates those options, and the quoted form did not survive that
        // parse.
        val maxFrame = RenditionTimeline.maxFrameSize(heights + currentHeight)
        if (maxFrame != null) {
            mpv.setPropertyString(
                "vd-lavc-o",
                "max_width=${maxFrame.first},max_height=${maxFrame.second}",
            )
        }

        timelineActive = true
        timelineBoundary = null
        timelineParts = listOf(0.0 to videoUrl)

        // mpv holds only enough to switch inside; the depth lives on disk from
        // here on - see timelineMpvCacheSeconds.
        mpv.setPropertyString("cache-secs", timelineMpvCacheSeconds.toString())
        startTimelineAhead()
        indexRenditions(videoUrl, video, ready.videoList, videoIdx)

        logcat(LogPriority.INFO) {
            "AdaptiveTimeline: ${video.videoTitle}($currentHeight) over " +
                "${heights.size} other renditions, decoder bounds " +
                "${maxFrame?.first}x${maxFrame?.second}, mpv holding " +
                "${timelineMpvCacheSeconds}s against a " +
                "${playerPreferences.networkBufferSeconds.get()}s local buffer"
        }
        return edl
    }

    /**
     * Reads every rendition's sample tables up front, off the switch path.
     *
     * The first switch to a rendition was paying for its moov - measured at
     * 700ms on 720p - between deciding the boundary and issuing the command,
     * and the reader moved through the boundary while it waited. It also meant
     * the first switch to a rendition was the one switch that could not be
     * snapped to a keyframe, because there was nothing to snap against yet.
     *
     * Registered throttled: these are speculative, and must never be the reason
     * the thing being watched is waiting for bandwidth. One at a time, after
     * playback has had a moment, for the same reason.
     */
    private fun indexRenditions(
        playingUrl: String,
        playing: Video,
        videoList: List<Video>,
        playingIdx: Int,
    ) {
        // AM (ADAPTIVE_QUALITY): the list index travels with each rendition,
        // because that is what a switch is addressed by - loadVideo takes the
        // hoster and video index, not a Video.
        val others = videoList.withIndex().filter { (index, it) ->
            index != playingIdx && it.videoUrl.startsWith("http")
        }

        viewModelScope.launchIO {
            // AM (ADAPTIVE_QUALITY): the candidate list is built here because
            // this is the one pass that already visits every rendition and
            // learns whether its tables could be read at all. Published after
            // each one rather than at the end, so a selection made while
            // indexing is still running chooses among what is ready instead of
            // among nothing.
            val priceable = mutableListOf<TimelineRendition>()

            // The playing rendition first and without waiting: its moov is at
            // the head of the file, which playback has just read, so this is a
            // local read - and nothing can hold a buffer for the part now
            // playing until its tables are known.
            val playingKey = MediaProxyServer.contentKeyOf(playingUrl)
            val playingIndexed = Mp4Index.index(
                url = playingUrl,
                client = networkService.client,
                contentKey = playingKey,
            )
            if (playingIndexed != null && playingKey != null) {
                timelineRendition(playing, playingKey, playingIdx)?.let { priceable += it }
                timelineRenditions = priceable.sortedByDescending { it.height }
            }

            if (others.isEmpty()) return@launchIO
            delay(TIMELINE_INDEX_DELAY_MS)
            for ((otherIdx, other) in others) {
                if (!timelineActive) return@launchIO
                val owner = timelineProxyOwner(player, ++timelinePartSerial)
                val url = proxiedPlaybackUrl(
                    url = other.videoUrl,
                    video = other,
                    ownerOverride = owner,
                    throttled = true,
                ) ?: continue
                timelineProxyOwners.add(owner)
                val contentKey = MediaProxyServer.contentKeyOf(url)
                val indexed = Mp4Index.index(
                    url = url,
                    client = networkService.client,
                    contentKey = contentKey,
                )
                if (indexed == null || contentKey == null) continue
                timelineRendition(other, contentKey, otherIdx)?.let { priceable += it }
                timelineRenditions = priceable.sortedByDescending { it.height }
            }
            logcat(LogPriority.INFO) {
                "AdaptiveQuality: priceable renditions " +
                    timelineRenditions.joinToString { "${it.video.videoTitle}(${it.height})" }
            }
        }
    }

    // AM (ADAPTIVE_QUALITY) -->
    /** What one fetcher has been getting from the source behind [proxyUrl]. */
    private fun sustainedRate(proxyUrl: String): Long? =
        MediaProxyServer.servedBytesPerSecond(
            proxyUrl = proxyUrl,
            connections = TIMELINE_RATE_CONNECTIONS,
            maxAgeNanos = TIMELINE_RATE_ANY_AGE,
        )

    private fun timelineRendition(video: Video, contentKey: String, videoIndex: Int): TimelineRendition? {
        val height = RenditionTimeline.heightOf(video.videoTitle, video.resolution) ?: return null
        return TimelineRendition(
            video = video,
            contentKey = contentKey,
            height = height,
            hosterIndex = uiData.value.selectedHosterVideoIndex.first,
            videoIndex = videoIndex,
        )
    }

    /**
     * The best rendition the measured rate can carry from [from] onwards, or
     * null when nothing measured says it can carry any of them.
     *
     * This answers what the connection supports and nothing else. It does not
     * decide whether to act on the answer - a rendition worth switching to is
     * not the same as a switch worth making, and the buffer thresholds and the
     * deadline test are what stand between the two.
     *
     * Ranked by height, not by what each rendition costs. media3's
     * AdaptiveTrackSelection ranks by `Format.bitrate` and takes the highest
     * that fits, which works there because a bitrate is one number per rendition
     * and so stands in for its quality. A cost measured over a span is not a
     * stand-in for anything: over any given eight seconds a 480p stretch of
     * noise genuinely costs more than a 720p stretch of a still shot, and
     * ranking by cost would hand the viewer the 480p one for being dearer. The
     * exact cost belongs in the affordability test, where it is the real
     * question, and the quality order is read off the heights, where it is
     * known.
     *
     * When nothing fits, the cheapest candidate over this span, which is what
     * AdaptiveTrackSelection does in falling back to its lowest allowed format.
     * The question has changed by then: not which picture is best, but which is
     * least likely to starve, and over this span that is the cheapest one
     * whatever its height.
     */
    private fun supportedRendition(from: Double): TimelineRendition? {
        val candidates = timelineRenditions
        if (candidates.isEmpty()) return null

        // The rate of the registration that is actually being served, which is
        // the part now playing. Every rendition of one episode comes off one
        // host in the ordinary case, so this is the rate the incoming one will
        // see as well - and where it is not, the proxy has no sample for that
        // host and says so.
        val servingUrl = timelineParts.lastOrNull()?.second ?: return null
        val rate = sustainedRate(servingUrl) ?: return null
        val budget = rate * TIMELINE_BANDWIDTH_FRACTION

        // The span the proxy is asked to hold ahead of the reader, which is the
        // horizon a selection has to hold over: a rendition the connection can
        // carry across exactly that much is one whose buffer can be kept full.
        // Floored at the switch's own fetch, so a viewer who has set a very
        // shallow buffer is still priced over more than a keyframe or two.
        val window = maxOf(
            playerPreferences.networkBufferSeconds.get().toDouble(),
            timelineAheadSeconds,
        )

        var cheapest: TimelineRendition? = null
        var cheapestCost = Long.MAX_VALUE
        for (candidate in candidates) {
            val cost = Mp4Index.cached(candidate.contentKey)
                ?.costOf(from, from + window)
                ?: continue
            if (cost.bytesPerSecond <= budget) return candidate
            if (cost.bytesPerSecond < cheapestCost) {
                cheapest = candidate
                cheapestCost = cost.bytesPerSecond
            }
        }
        return cheapest
    }

    /**
     * How many seconds past [reader] the proxy is holding, across parts, or null
     * when the tables needed to measure it are not there.
     *
     * This is what media3's `bufferedDurationUs` maps to, and it is emphatically
     * not `demuxer-cache-time`: mpv is held to [timelineMpvCacheSeconds] by
     * design so a boundary can be placed close to the playhead, so reading its
     * cache would report six seconds forever and every threshold below would
     * resolve the same way whatever the real buffer was doing.
     *
     * Walks the parts, because a switch is pending whenever two renditions cover
     * the span ahead and each half is held in its own file. Stops at the first
     * stretch that is not held: what is behind a hole does not protect a reader
     * that has to get through the hole first.
     */
    private fun heldAheadSeconds(reader: Double): Double? {
        val parts = timelineParts
        var measured = false
        var at = reader
        var total = 0.0

        for ((n, part) in parts.withIndex()) {
            val partEnd = parts.getOrNull(n + 1)?.first ?: Double.MAX_VALUE
            if (partEnd <= at) continue
            val from = maxOf(at, part.first)

            val index = MediaProxyServer.contentKeyOf(part.second)
                ?.let { Mp4Index.cached(it) }
                ?: break
            val offset = index.offsetAt(from) ?: break
            val heldTo = index.timeAtOffset(offset + MediaProxyServer.heldBytesFrom(part.second, offset))
                ?: break
            measured = true
            if (heldTo <= from) break

            val reached = minOf(heldTo, partEnd)
            total += reached - from
            if (reached < partEnd) break
            at = partEnd
        }
        return if (measured) total else null
    }

    /**
     * The rendition to change to now, or null to stay as we are.
     *
     * Selection says what the connection can carry; this says whether acting on
     * that is worth the change, and the two thresholds it applies are asymmetric
     * on purpose - the same asymmetry as media3's. Going up on a thin buffer
     * spends bandwidth the buffer needs and risks a stall for a picture nobody
     * asked to be sharper. Going down while the buffer is deep throws away
     * quality to solve a problem the buffer is already solving. So the thin case
     * blocks an up-switch and the deep case defers a down-switch, and in between
     * both are allowed.
     *
     * As fractions of the viewer's own depth rather than media3's absolute ten
     * and twenty-five seconds. Those are not arbitrary numbers but they are
     * numbers about a particular buffer: media3's load control holds fifty
     * seconds, so they are a fifth of it and a half of it. Carried across as
     * seconds they would be nonsense here - someone holding a twenty-second
     * buffer would never satisfy the twenty-five-second test and could never
     * down-switch, and ten seconds of a six-second buffer cannot happen at all.
     * Carried across as fractions they mean what they meant.
     */
    private fun pendingSwitch(reader: Double): TimelineRendition? {
        // The last part, not the part under the reader: the selection as it
        // already stands is whatever the timeline is heading to, and a boundary
        // that has been placed is a decision that has been made. Comparing
        // against what is on screen instead would find the same difference on
        // every poll for as long as the reader took to arrive at the boundary,
        // and issue the same switch again and again - each one taking over the
        // boundary of the last and throwing away the bytes fetched for it.
        //
        // It also means a change of mind still works. If the rate moves while a
        // boundary is pending, the wanted rendition stops matching the tail, and
        // replaceTimelineTail takes the pending boundary over - which is the
        // branch it already has for a viewer who changes their mind twice.
        val committedKey = MediaProxyServer.contentKeyOf(
            timelineParts.lastOrNull()?.second ?: return null,
        ) ?: return null
        val committed = timelineRenditions.firstOrNull { it.contentKey == committedKey } ?: return null

        val wanted = supportedRendition(reader + timelineSwitchLeadSeconds) ?: return null
        if (wanted.contentKey == committed.contentKey) return null

        val held = heldAheadSeconds(reader) ?: return null
        val depth = playerPreferences.networkBufferSeconds.get().toDouble()

        // Why a wanted switch did not happen is the only thing worth saying
        // here. A switch that does happen says so itself, twice over - this
        // class's own line and the timeline's - and a steady state where
        // nothing is wanted is not news. What is hard to diagnose from outside
        // is a rendition the connection supports that never arrives, so that
        // and only that is reported, once per reason rather than once per poll.
        val blocked = when {
            wanted.height > committed.height -> when {
                held < depth * TIMELINE_UP_BUFFER_FRACTION ->
                    "buffer is %.1fs of the %.0fs it would take".format(
                        held,
                        depth * TIMELINE_UP_BUFFER_FRACTION,
                    )
                !landsInTime(wanted, reader) ->
                    "its first ${timelineAheadSeconds}s would not land before the boundary"
                else -> null
            }
            // No deadline test going down. A down-switch appends after what is
            // loaded rather than replacing it, so nothing has to arrive by any
            // particular instant - the bytes already on disk play at the quality
            // they were fetched at, and the new rendition takes over when they
            // run out.
            wanted.height < committed.height ->
                "buffer is %.1fs, deep enough to ride it out".format(held)
                    .takeIf { held >= depth * TIMELINE_DOWN_BUFFER_FRACTION }
            // Same height, different rendition: nothing to trade off either way,
            // so neither threshold has anything to say about it.
            else -> null
        }

        val note = "${wanted.contentKey}/$blocked"
        if (note != timelineSwitchNote) {
            timelineSwitchNote = note
            if (blocked != null) {
                logcat(LogPriority.INFO) {
                    "AdaptiveQuality: holding off ${wanted.video.videoTitle}(${wanted.height}) - $blocked"
                }
            }
        }
        return wanted.takeIf { blocked == null }
    }

    /**
     * Whether [wanted]'s first seconds can be on disk before the reader reaches
     * the boundary they would be placed at.
     *
     * This is the deadline that protects an up-switch, and it is the one place
     * this can be arithmetic where the players it is modelled on have to guess.
     * media3 keeps a replacement at least one and a half segment lengths from
     * the playhead, which is a stand-in for a byte count it does not have: it
     * knows a nominal bitrate and a segment duration, not what the next eight
     * seconds of that particular rendition actually weigh. Both numbers are here
     * - the bytes from the rendition's own tables, the rate from the proxy - so
     * the question can be asked directly, and an up-switch can be placed closer
     * to the playhead than a web player would dare.
     *
     * Asked of the rate the contended moment will actually see: two connections,
     * because the rendition being replaced is still being fetched ahead while
     * this one arrives, and a strict freshness, because this commits to a
     * handover at a particular instant and a figure from a link that may be gone
     * is no basis for that. Null anywhere - no estimate, a stale one, tables
     * that cannot price the span - means the replacement does not fire. The rate
     * is not ours to guarantee, so the test fails closed.
     *
     * Discounted by the same fraction as the selection. The estimate is
     * measurably optimistic on a warm connection, where a short fetch drains a
     * grown window rather than climbing to it, and the margin that makes a
     * rendition choice safe is the margin that makes this safe.
     */
    private fun landsInTime(wanted: TimelineRendition, reader: Double): Boolean {
        // A lead past the reader is the closest a boundary is ever placed:
        // replaceTimelineTail starts from there, floors it further out against
        // the reader as it stands when the command goes, and snaps it forward
        // onto a keyframe. So the deadline is at least this long, and testing
        // against the shortest it can be is the conservative reading - the
        // alternative is predicting a boundary that has not been placed yet.
        val secondsUntil = timelineSwitchLeadSeconds
        val boundary = reader + secondsUntil

        val servingUrl = timelineParts.lastOrNull()?.second ?: return false
        val rate = MediaProxyServer.servedBytesPerSecond(
            proxyUrl = servingUrl,
            connections = TIMELINE_DEADLINE_CONNECTIONS,
            maxAgeNanos = TIMELINE_DEADLINE_RATE_MAX_AGE_NANOS,
        ) ?: return false

        val cost = Mp4Index.cached(wanted.contentKey)
            ?.costOf(boundary, boundary + timelineAheadSeconds)
            ?: return false

        return cost.bytes <= rate * TIMELINE_BANDWIDTH_FRACTION * secondsUntil
    }

    /**
     * Acts on [pendingSwitch], if the viewer has asked for that to happen.
     *
     * Through the same call a viewer's own quality change goes through, rather
     * than straight to [replaceTimelineTail]. That call is what keeps the rest
     * of the app's idea of the current quality true - the sheet's selection, the
     * hoster state, the resolved-link cache - and a switch that bypassed it
     * would leave the quality sheet naming a rendition that stopped playing
     * minutes ago. Seamless and keeping position, which is exactly what a manual
     * switch on a live timeline already asks for.
     */
    private suspend fun applyPendingSwitch(reader: Double) {
        if (!playerPreferences.adaptiveQuality.get()) return
        val wanted = pendingSwitch(reader) ?: return
        if (wanted.hosterIndex < 0) return
        timelineSwitchNote = null

        logcat(LogPriority.INFO) {
            "AdaptiveQuality: switching to ${wanted.video.videoTitle}(${wanted.height})"
        }
        loadVideo(
            video = wanted.video,
            hosterIndex = wanted.hosterIndex,
            videoIndex = wanted.videoIndex,
            keepPosition = true,
            seamless = true,
        )
    }

    // <-- AM (ADAPTIVE_QUALITY)

    /**
     * Keeps the viewer's buffer on local storage, ahead of mpv's reader.
     *
     * mpv is holding [timelineMpvCacheSeconds] so a switch can land soon; this
     * is what makes that safe. It walks the parts mpv was told about, works out
     * which rendition covers each stretch of the span it wants held, and has
     * the proxy fetch the bytes for it - so a network stall has the same number
     * of seconds to recover in as it did when mpv held them all.
     */
    private fun startTimelineAhead() {
        timelineAheadJob = viewModelScope.launchIO {
            while (timelineActive) {
                delay(TIMELINE_AHEAD_POLL_MS)
                if (!timelineActive || isLoadFileOutstanding()) continue
                val reader = mpv.getPropertyDouble("demuxer-cache-time")
                    ?: currentPositionSeconds()
                    ?: continue
                val depth = playerPreferences.networkBufferSeconds.get().toDouble()
                if (depth <= timelineMpvCacheSeconds) continue
                holdAhead(from = reader, to = reader + depth)
                applyPendingSwitch(reader)
            }
        }
    }

    /**
     * Has the proxy hold [from]..[to] of the timeline, part by part.
     *
     * A span that crosses a switch point spans two files, and each half has to
     * be asked for against its own rendition's tables - the same second is a
     * different byte offset in each.
     */
    private fun holdAhead(from: Double, to: Double) {
        val parts = timelineParts
        for ((n, part) in parts.withIndex()) {
            val partStart = part.first
            val partEnd = parts.getOrNull(n + 1)?.first ?: Double.MAX_VALUE
            val spanFrom = maxOf(from, partStart)
            val spanTo = minOf(to, partEnd)
            if (spanTo <= spanFrom) continue

            val index = Mp4Index.cached(MediaProxyServer.contentKeyOf(part.second) ?: continue)
                ?: continue
            val range = index.byteRangeFor(spanFrom, spanTo) ?: continue
            MediaProxyServer.fetchAhead(part.second, range.first, range.last)
        }
    }

    /**
     * Switches the playing timeline to [video] without reloading anything.
     *
     * The switch point is the end of what is loaded: the bytes already fetched
     * play out at the quality they were fetched at, and the new rendition takes
     * over where they run out. That is the same rule in both directions, and it
     * is why nothing has to be thrown away or waited for.
     *
     * Returns false only when this load is not a timeline at all, which is the
     * one case where the caller should fall back to reloading.
     *
     * A timeline that cannot carry out the switch returns true regardless. The
     * fallback reloads the file, and a reload drops everything buffered and
     * re-fetches from the new position - which is worse than the switch simply
     * not happening, and it is what made a failed switch look like the timeline
     * throwing away loaded data. A switch that cannot be made is logged and
     * playback carries on undisturbed.
     */
    private fun replaceTimelineTail(video: Video): Boolean {
        if (!timelineActive) {
            logcat(LogPriority.INFO) { "AdaptiveTimeline: not a timeline load, falling back" }
            return false
        }
        if (!video.videoUrl.startsWith("http")) {
            logcat(LogPriority.WARN) {
                "AdaptiveTimeline: cannot switch, ${video.videoTitle} is not a remote url"
            }
            return true
        }

        val owner = timelineProxyOwner(player, ++timelinePartSerial)
        val url = proxiedPlaybackUrl(
            url = video.videoUrl,
            video = video,
            ownerOverride = owner,
        )
        if (url == null) {
            logcat(LogPriority.WARN) {
                "AdaptiveTimeline: cannot switch, ${video.videoTitle} would not proxy"
            }
            return true
        }
        timelineProxyOwners.add(owner)

        // Past the end of the loaded bytes, so what is loaded keeps playing at
        // the quality it was loaded at and keeps growing until the boundary -
        // see timelineSwitchLeadSeconds.
        val position = currentPositionSeconds() ?: playbackData.value.position.toDouble()
        val cacheEnd = mpv.getPropertyDouble("demuxer-cache-time")?.takeIf { it > position }
        // Only still committed if the reader has not already passed it. The
        // playhead is the wrong test: the reader runs ahead of it, and a
        // boundary it has already crossed belongs to the part now being read,
        // so reusing it would cut that part at its own start and leave nothing
        // in it.
        val committed = timelineBoundary?.takeIf { it > maxOf(position, cacheEnd ?: position) }
        val fresh = (cacheEnd ?: position) + timelineSwitchLeadSeconds

        val reason: String
        var from: Double
        if (committed == null) {
            from = fresh
            reason = "nothing pending, placed past the loaded bytes"
        } else if (fresh < committed) {
            // The pending boundary is further out than this switch needs to go,
            // and nothing has been watched from it, so it is dropped and the
            // new rendition applies sooner.
            from = fresh
            reason = "moved earlier from $committed, which was ${committed - position}s out"
        } else {
            // A boundary can never usefully move later: the rendition queued at
            // the pending one is a choice that has since been changed, so
            // appending after it would play a stretch of something nobody wants
            // and delay what they asked for. Taking the boundary over replaces
            // that tail instead - the pending rendition never plays at all.
            //
            // Always reachable: committed is only committed while it is ahead of
            // the reader, so replacing the tail from it cuts nothing that has
            // been read.
            from = committed
            reason = "took over the pending boundary at $committed, " +
                "dropping the rendition queued there"
        }

        // Never leave a part too short to hold a keyframe. Only applies when a
        // part is being appended after an existing boundary; taking one over
        // replaces that part rather than following it, so there is no short
        // part to create.
        val previous = timelineParts.lastOrNull()?.first
        if (previous != null && previous < from && from - previous < timelineMinPartSeconds) {
            from = previous + timelineMinPartSeconds
        }

        val duration = mpv.getPropertyDouble("duration") ?: 0.0

        logcat(LogPriority.INFO) {
            "AdaptiveTimeline: switching to ${video.videoTitle} at $from - $reason " +
                "(position $position, loaded to ${cacheEnd ?: -1.0}) of $duration"
        }
        // Recorded before the work below as well as after it, so a second
        // switch arriving while this one is still resolving sees a boundary
        // close to the one that is about to be set rather than a stale one.
        timelineBoundary = from

        // Snap the boundary onto a keyframe of the rendition being switched
        // to, so the incoming part begins with a frame that stands on its own
        // instead of one the decoder has to run up to from an earlier
        // keyframe, discarding frames at the moment of the handover.
        //
        // Off the player's thread: every rendition is indexed when the timeline
        // is set up, so this is normally a map lookup, but a rendition that
        // arrived late still has a moov to read and that is a fetch.
        viewModelScope.launchIO {
            val index = Mp4Index.index(
                url = url,
                client = networkService.client,
                contentKey = MediaProxyServer.contentKeyOf(url),
            )

            // Against the reader as it is now, not as it was when the boundary
            // was worked out: indexing a rendition for the first time is a
            // fetch, and the reader keeps moving through it. mpv would apply
            // this floor itself, but it would apply it after the snap - moving
            // the boundary off its keyframe and leaving a fragment of the
            // rendition being replaced.
            val readerNow = mpv.getPropertyDouble("demuxer-cache-time") ?: cacheEnd ?: position
            val floored = maxOf(from, readerNow + timelineMpvMinPartSeconds + TIMELINE_COMMAND_SLACK)
            if (floored > from) {
                logcat(LogPriority.INFO) {
                    "AdaptiveTimeline: held $from off the reader at $readerNow, now $floored"
                }
            }

            // AM (ADAPTIVE_QUALITY_PART_FLOOR) -->
            // The minimum part length again, now that the boundary is where it
            // is actually going to be.
            //
            // It was applied above to `from`, before the two steps that are
            // free to move the boundary later - the floor against the reader
            // and the snap onto a keyframe. Both move it forward, and moving
            // it forward past the previous boundary is what makes this
            // necessary: a switch that took over the pending boundary skipped
            // the length check on the grounds that it replaces that part
            // rather than following it, which stops being true the moment the
            // reader floor pushes the boundary beyond it. The takeover becomes
            // an append, and the part left behind is as short as the distance
            // the floor moved - two seconds, against a six second minimum,
            // with nothing left to catch it.
            //
            // Read fresh rather than reusing `previous`: an earlier switch's
            // own boundary is recorded at the end of this block, so a rapid
            // sequence of switches is exactly when the value from before the
            // suspension point is stale.
            //
            // The part this boundary truncates is the last one that starts
            // before it, which is not always the last one there is. A switch
            // can place its boundary EARLIER than a pending one - that is the
            // "moved earlier from" branch above, taken whenever the loaded
            // bytes now end sooner than the boundary already queued - and then
            // the pending part is dropped and the part being cut is the one
            // before it. Measuring against the last part in the list instead
            // compared the new boundary with a start that sits after it, found
            // it smaller, and concluded there was nothing to protect: six
            // second parts came out five seconds long.
            val previousNow = timelineParts.lastOrNull { it.first < floored }?.first
            val target = if (previousNow != null &&
                floored - previousNow < timelineMinPartSeconds
            ) {
                logcat(LogPriority.INFO) {
                    "AdaptiveTimeline: $floored would leave a " +
                        "${floored - previousNow}s part after $previousNow, " +
                        "holding it to ${previousNow + timelineMinPartSeconds}"
                }
                previousNow + timelineMinPartSeconds
            } else {
                floored
            }
            // <-- AM (ADAPTIVE_QUALITY_PART_FLOOR)

            val snapped = index
                ?.keyframeAtOrAfter(target)
                ?.takeIf { it > target && it - target < timelineSwitchLeadSeconds }
            if (snapped != null) {
                logcat(LogPriority.INFO) {
                    "AdaptiveTimeline: snapped $target to keyframe $snapped"
                }
            }
            val boundary = snapped ?: target
            timelineBoundary = boundary

            // What mpv is about to be told, so the thing holding the buffer
            // knows which rendition covers which seconds. The tail goes with
            // the parts it replaces.
            timelineParts = timelineParts.filter { it.first < boundary } + (boundary to url)

            // The bytes the incoming rendition is about to be read from, pulled
            // down before the handover rather than at it. mpv opens the
            // replacement part and seeks it to the boundary, but it reads
            // nothing from it until the boundary arrives - so left alone, the
            // first read of the new rendition is a cold network fetch at the
            // one instant the buffer is no longer being topped up.
            if (index != null) {
                val range = index.byteRangeFor(boundary, boundary + timelineAheadSeconds)
                if (range != null) {
                    logcat(LogPriority.INFO) {
                        "AdaptiveTimeline: fetching ahead ${range.last - range.first + 1} bytes " +
                            "for $boundary-${boundary + timelineAheadSeconds}"
                    }
                    MediaProxyServer.fetchAhead(url, range.first, range.last)
                }
            }

            mpvCommand(
                "timeline-replace-tail",
                RenditionTimeline.VIDEO_PAR.toString(),
                boundary.toString(),
                url,
                duration.toString(),
            )
        }
        return true
    }

    // <-- AM (ADAPTIVE_TIMELINE)

    private suspend fun torrentLinkHandler(videoUrl: String, title: String, videoOptions: String) {
        val videoTorrentUrl = getTorrentUrl(videoUrl, title)
        // AM (TRACK_LIST_FILE_GENERATION): this path issues its own loadfile
        // rather than going through loadFile(), so it has to be counted too.
        noteLoadFileIssued()
        mpvCommand(
            "loadfile",
            videoTorrentUrl,
            "replace",
            "0",
            videoOptions,
        )
    }

    private suspend fun getTorrentUrl(videoUrl: String, title: String): String {
        var index = 0

        // check if link is from localSource
        if (videoUrl.startsWith("content://")) {
            val videoInputStream = context.contentResolver.openInputStream(videoUrl.toUri())
            val torrent = torrentServerApi.uploadTorrent(videoInputStream!!, title, false)
            return torrentServerUtils.getTorrentPlayLink(torrent, 0)
        }

        // check if link is from magnet, in that check if index is present
        if (videoUrl.startsWith("magnet")) {
            if (videoUrl.contains("index=")) {
                index = try {
                    videoUrl.substringAfter("index=").substringBefore("&").toInt()
                } catch (_: NumberFormatException) {
                    0
                }
            }
        }

        val currentTorrent = torrentServerApi.addTorrent(videoUrl, title, "", "", false)
        return torrentServerUtils.getTorrentPlayLink(currentTorrent, index)
    }

    private fun isTorrent(video: Video): Boolean {
        if (video.videoUrl.startsWith(torrentServerApi.hostUrl)) {
            return true
        }

        if (video.videoUrl.startsWith("magnet")) {
            return true
        }

        return video.videoUrl.endsWith("torrent")
    }

    private suspend fun loadThumbnails(video: Video, source: AnimeSource?) {
        if (source is AnimeHttpSource) {
            try {
                val thumbInfo = source.getVideoThumbnails(video)
                if (thumbInfo != null) {
                    updatePlaybackData {
                        it.copy(
                            thumbnailInfo = ThumbnailInfo(
                                tileInfo = thumbInfo.tileInfo.sortedBy { it.timeMs },
                                imageTileUrls = thumbInfo.imageTileUrls,
                            ),
                        )
                    }

                    // Preload first 2 tilemaps
                    thumbInfo.imageTileUrls.take(2).forEachIndexed { index, tileUrl ->
                        val bitmap = source.getImageTile(tileUrl)
                        if (bitmap != null) {
                            thumbnailTileCache[index] = bitmap
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                logcat(LogPriority.ERROR, e) { "Failed to fetch thumbnails" }
            }
        }
    }

    private fun parseVideoUrl(videoUrl: String?): String? {
        return videoUrl?.toUri()?.resolveUri(context)
            ?: videoUrl
    }

    private fun setHttpOptions(video: Video) {
        // AM (CLIP_PLAYBACK): built by the function below, which the companion
        // audio instance is given the same string from - a source that needs a
        // Referer needs it on both streams or the second one fails its
        // handshake and the entry plays silent.
        val httpHeaderString = httpHeaderFieldsFor(video) ?: return
        // AM (A_AN_OPTION_OUTLIVES_THE_FILE): the comment above says what a
        // source needing a Referer costs when the second stream does not get
        // it, and a property set before the load is how it stopped getting it.
        mpv.setOptionString("http-header-fields", httpHeaderString)
    }

    // AM (CLIP_PLAYBACK) -->
    /** mpv's own `http-header-fields` form for [video], or null where it needs none. */
    private fun httpHeaderFieldsFor(video: Video): String? {
        if (!stateData.value.isEpisodeOnline) return null
        // AM (MERGED_SOURCES) -->
        val source = stateData.value.currentEpisodeSource as? AnimeHttpSource
            ?: return null
        // <-- AM (MERGED_SOURCES)

        return (video.headers ?: source.headers)
            .toMultimap()
            .mapValues { it.value.firstOrNull() ?: "" }
            .map { it.key + ": " + it.value.replace(",", "\\,") }
            .joinToString(",")
    }

    // AM (SEPARATE_AUDIO_PLAYBACK) -->
    /**
     * A downloaded entry's two stream files, or null for an ordinary episode.
     *
     * Recognised by the video's own name and its pair found beside it - no
     * probing, no reading of the entry's listing. Both of those were tried and
     * both were wrong for the same reason: they answer from somewhere other
     * than the thing being played, so they could disagree with what is
     * actually on disk. The files are the statement.
     */
    private fun separateStreamFiles(video: Video): Pair<String, String>? {
        if (stateData.value.isEpisodeOnline) return null
        val uri = video.videoUrl
        val name = runCatching { UniFile.fromUri(context, uri.toUri())?.name }.getOrNull()
            ?: return null
        if (!name.endsWith(Downloader.VIDEO_SUFFIX)) return null

        val episode = stateData.value.currentEpisode ?: return null
        val anime = stateData.value.currentEpisodeAnime ?: return null
        val source = stateData.value.currentEpisodeSource ?: return null
        val folder = downloadProvider.findEpisodeDir(
            episode.name,
            episode.scanlator,
            episode.url,
            // AM (CUSTOM_INFORMATION)
            anime.ogTitle,
            source,
        ) ?: return null

        val audioName = name.removeSuffix(Downloader.VIDEO_SUFFIX) + Downloader.AUDIO_SUFFIX
        val audio = folder.findFile(audioName)?.takeIf { it.length() > 0L } ?: return null
        return uri to audio.uri.toString()
    }
    // <-- AM (SEPARATE_AUDIO_PLAYBACK)

    /**
     * The entry's own separate audio stream, where this video is the bare one.
     *
     * A listing that states its media states the audio with it (see
     * ScrollerFeedMedia, which is where the feed gets it). Where it does, that
     * pair is what gets played - the video from the same listing rather than
     * the source's muxed pick, so there is one audio stream and it is the full
     * one. See the substitution in setVideo.
     */
    private fun statedStreamsFor(anime: Anime?, video: Video): ClipVideoResolver.Result.Playable? {
        // A source that hands over its own external audio has already said
        // what the audio is; this is for the entries where only the listing
        // knows.
        if (video.audioTracks.isNotEmpty()) return null
        // AM (CLIP_PLAYLIST) -->
        // Not for a downloaded episode. Its streams are the files in its own
        // folder, and the listing's urls are remote - so an entry that had
        // been downloaded was played from the network anyway, which is the one
        // thing downloading it was for.
        if (!stateData.value.isEpisodeOnline) return null
        // <-- AM (CLIP_PLAYLIST)
        val entry = anime ?: return null
        // The streams named by an entry belong to that entry and nothing else.
        //
        // currentAnime is the session's, and on a switch it is not updated in
        // the same breath as the episode: reading it unconditionally meant the
        // outgoing entry's own video url was handed to the incoming episode's
        // load, so skipping to the next clip played the previous one again.
        // AM (MERGED_SOURCES): a merged parent's children own their episodes,
        // so the owner is looked up before the parent is trusted.
        val episode = stateData.value.currentEpisode ?: return null
        val episodeAnimeId = episode.anime_id ?: return null
        val owner = stateData.value.playlistOwnerByAnimeId[episodeAnimeId]
            ?: entry.takeIf { it.id == episodeAnimeId }
            ?: return null
        val stated = ClipVideoResolver.statedBy(owner, stateData.value.currentEpisodeSource)
            ?: return null
        return stated.takeIf { !it.audioUrl.isNullOrBlank() }
    }

    // <-- AM (CLIP_PLAYBACK)

    // AM (EOF_REPLAY_NO_RELOAD) -->
    /**
     * Latched copy of mpv's own `eof-reached` for the currently loaded file.
     *
     * A latch rather than a live read because of WHEN it gets consulted: [endFile]
     * runs on MPV_EVENT_END_FILE, which for a failed post-EOF re-read arrives after
     * the seek that triggered the re-read has already cleared mpv's own property.
     * Cleared in [fileLoaded] - i.e. exactly once per genuine file load - so it can
     * never describe a file other than the one currently open.
     */
    // AM (EOF_BELONGS_TO_AN_INSTANCE): derived, so there is one piece of state
    // rather than a boolean and an owner that can disagree. A promote changes
    // which instance is live and touches neither, so asking whether the END of a
    // file belongs to the file now playing is the only form of this that stays
    // true across one.
    // AM (ONE_ENTRY_RULE): a pair's end is the pair's, and ClipPlayback holds it.
    // Read from there rather than latched here, because nothing on this
    // instance clears the latch for a pair: for one whose audio is the longer
    // half the video never reaches EOF, so no later EOF(false) ever arrives to
    // say a seek or a replay has taken the entry off its end.
    private val currentFileReachedEof: Boolean
        get() = if (clipPlayback.isSplit) clipPlayback.entryEnded else fileEndedOnInstance === player
    // <-- AM (EOF_REPLAY_NO_RELOAD)

    // AM (EOF_BELONGS_TO_AN_INSTANCE) -->
    /**
     * WHICH instance the [currentFileReachedEof] latch is about.
     *
     * The latch above was written when there was one instance, so "the current
     * file" named it unambiguously. There are several now - one live, up to
     * [RETAINED_SESSIONS] retained, one being prepared - and the latch is set
     * from the LIVE instance's end-file event while being cleared in
     * [fileLoaded], which a promoted instance never reaches: the promote calls
     * checkFileLoaded(), which does not touch it, and the incoming instance's
     * own FileLoaded is consumed by the preparation's observer rather than by
     * the session's handler.
     *
     * So after any episode ran to the end, the latch stayed true across every
     * later promote, and retain() stamped "finished" onto instances that had
     * never finished - which dropped good retained instances and reloaded them,
     * and sent every step-back down the prepared path and its timeout.
     *
     * Holding the instance makes the latch answerable per instance, which is
     * what retention needs, without a second mechanism tracking the same event.
     */
    private var fileEndedOnInstance: MPVPlayer? = null
    // <-- AM (EOF_BELONGS_TO_AN_INSTANCE)

    // AM (COMPLETION_RUNS_ONCE) -->
    /**
     * The episode whose completion work has already SUCCEEDED this session.
     *
     * Keyed on the episode rather than cleared on file load, deliberately: a
     * quality switch reloads the file without changing the episode, and completion
     * should not run a second time for it.
     */
    private var completedEpisodeId: Long? = null

    /**
     * The episode whose completion work is running right now.
     *
     * Two flags rather than one, because they answer different questions and a
     * single flag gets one of them wrong. Marking "done" when the work STARTS makes
     * a failure permanent - a tracker call that throws during a network drop meant
     * the episode was never marked seen and never retried, which is exactly what
     * happened on device. Marking it only when the work SUCCEEDS fixes that but
     * leaves nothing to stop the next tick, a second later, launching its own copy
     * while the first is still waiting on the network - the pile-up this guard
     * exists to prevent. This one blocks that, is cleared in a finally, and so a
     * genuine failure is retried on the following tick.
     */
    private var completionInFlightEpisodeId: Long? = null

    /**
     * Runs the completion work for [episode] at most once, from whichever trigger
     * gets there first.
     */
    private fun runEpisodeCompletion(episode: Episode) {
        val id = episode.id ?: return
        if (completedEpisodeId == id || completionInFlightEpisodeId == id) return
        // Same gate the tick path applies, repeated here because the EOF trigger
        // reaches this function without passing through it.
        if (stateData.value.incognitoMode && !stateData.value.hasTrackers) return

        completionInFlightEpisodeId = id
        viewModelScope.launchNonCancellable {
            try {
                updateEpisodeProgressOnComplete(episode)
                // AM (QUEUE_BLOCK_PROGRESS) -->
                // The queue is told the episode FINISHED, not merely that it
                // played - which is what lets resuming step past it instead of
                // handing back an episode the user watched to the end. Written
                // here because this is the one place that knows the threshold
                // was crossed; nothing downstream can work it out afterwards.
                rememberQueueCompletion(id)
                // <-- AM (QUEUE_BLOCK_PROGRESS)
                completedEpisodeId = id
            } catch (e: Throwable) {
                if (e is CancellationException) throw e
                logcat(LogPriority.ERROR, e) { "COMPLETION_RUNS_ONCE failed for episodeId=$id" }
            } finally {
                if (completionInFlightEpisodeId == id) completionInFlightEpisodeId = null
            }
        }
    }
    // <-- AM (COMPLETION_RUNS_ONCE)

    // AM (A_AN_ENTRY_ENDS_WITH_ITS_SHORTER_STREAM) -->
    /**
     * Publishes a two-stream entry's length.
     *
     * Its own function because two things need it and neither is the mpv
     * `duration` property: that one is the video instance's, which for a
     * two-stream entry is one of the pair rather than the entry, so the
     * property observer skips a split load entirely. Before this, the once-a-
     * second ticker was the only thing that published it - so a split entry
     * wore the PREVIOUS entry's duration for up to a second after it started,
     * which is the wrong length flashing up as a video begins.
     *
     * Still guarded on isSplit: a single-stream entry's length is the video
     * instance's own duration, which the property observer publishes, and two
     * writers for one value is how they drift.
     */
    private fun publishClipDuration() {
        if (!clipPlayback.isSplit) return
        val total = clipPlayback.durationSeconds.toInt()
        if (total > 0 && total != playbackData.value.duration) {
            updatePlaybackData { it.copy(duration = total) }
        }
    }
    // <-- AM (A_AN_ENTRY_ENDS_WITH_ITS_SHORTER_STREAM)

    // AM (A_PAIRS_BUFFER_IS_BOTH_HALVES) -->
    /**
     * Publishes the playback buffer's state for MediaProxyServer's rate limiter:
     * whether playback has run dry, and how full it is against the buffer
     * setting.
     *
     * Read from this instance's properties for an ordinary file, exactly as the
     * two observers that call this used to compute it inline. For a pair, from
     * ClipPlayback, which sees both halves: this instance holds only the video,
     * usually the short repeating half, so its own readahead can never reach the
     * target and its own cache says nothing about the audio's.
     *
     * Called from this instance's observers and from ClipPlayback when the
     * companion's cache moves, and recomputed from current state each time, so
     * whichever source changed last, the published value describes the entry as
     * it is now - including across a pair giving way to an ordinary file, where
     * the next readahead change on this instance replaces the pair's values.
     */
    // AM (A_PAIRS_BUFFER_IS_BOTH_HALVES) -->
    /**
     * Where the buffer runs out, on the entry's own timeline - what the seek
     * bar draws its read-ahead track to.
     *
     * The bar read `demuxer-cache-time` off this instance, which for a pair is
     * the VIDEO half alone. On an entry whose two streams are different lengths
     * - a short clip under a full-length song, which is the ordinary shape on
     * the sites this is tested against - the video half is held whole within
     * moments, so the bar drew a full buffer over audio that was still
     * arriving, and a stall landed in the middle of what looked fully buffered.
     *
     * [ClipPlayback.bufferedPositionSeconds] is the honest answer for a pair:
     * it takes the lesser of the two halves, which is the one that will run
     * out first. An ordinary file keeps the cached range end it already used,
     * read as the range endpoint rather than built out of the playhead for the
     * reason SCROLLER_BUFFER_IS_A_CACHED_RANGE records.
     *
     * Published from [publishBufferSignals], which the two cache observers on
     * this instance and ClipPlayback's companion observer all already call - so
     * whichever half moved last, this describes the entry as it is now.
     */
    private val _bufferedPositionSeconds = MutableStateFlow(0f)
    val bufferedPositionSeconds = _bufferedPositionSeconds.asStateFlow()
    // <-- AM (A_PAIRS_BUFFER_IS_BOTH_HALVES)

    private fun publishBufferSignals() {
        val split = clipPlayback.isSplit
        // AM (A_PAIRS_BUFFER_IS_BOTH_HALVES)
        _bufferedPositionSeconds.value = if (split) {
            clipPlayback.bufferedPositionSeconds
        } else {
            mpv.getPropertyDouble("demuxer-cache-state/cache-end")?.toFloat()?.takeIf { it.isFinite() }
                ?: mpv.getPropertyDouble("demuxer-cache-time")?.toFloat()?.takeIf { it.isFinite() }
                ?: 0f
        }
        PlayerMediaHolder.setPlaybackStarved(
            if (split) clipPlayback.pairPausedForCache else mpv.getPropertyBoolean("paused-for-cache") == true,
        )
        val target = playerPreferences.networkBufferSeconds.get().toFloat()
        val streaming = PlayerMediaHolder.streamingPlaybackActive.value
        PlayerMediaHolder.setPlaybackBufferFill(
            when {
                !streaming || target <= 0f -> null
                split -> clipPlayback.pairBufferFill(target)
                // AM (ONE_FILL_RULE): the pair's rule - against what is left
                // where that is less than the target.
                else -> mpv.getPropertyDouble("demuxer-cache-duration")?.toFloat()?.let { ahead ->
                    val position = mpv.getPropertyDouble("time-pos")?.toFloat()?.takeIf { it.isFinite() }
                    val length = mpv.getPropertyDouble("duration")?.toFloat()?.takeIf { it.isFinite() && it > 0f }
                    val remaining = if (position != null && length != null) length - position else null
                    ClipPlayback.bufferFill(ahead, remaining, target)
                }
            },
        )
    }
    // <-- AM (A_PAIRS_BUFFER_IS_BOTH_HALVES)

    private fun eofReached(eofReached: Boolean, combinedTimelineEnded: Boolean = false) {
        // AM (CLIP_PLAYBACK) -->
        // AM (ONE_ENTRY_RULE): a pair ends only as combinedTimelineEnded.
        //
        // Was gated on videoIsRepeating, which had this handler work out from
        // the VIDEO instance's EOF whether that EOF was the entry's - one half
        // of the rule, here, while the other half lived in ClipPlayback's own
        // watcher for the audio. Which stream ends a pair is decided in
        // ClipPlayback, where the lengths are, and it reports the end itself
        // whichever instance it came from. This instance's EOF says nothing
        // about a pair either way.
        if (!combinedTimelineEnded && clipPlayback.isSplit) return
        // <-- AM (CLIP_PLAYBACK)
        // AM (EOF_REPLAY_NO_RELOAD) -->
        // AM (EOF_BELONGS_TO_AN_INSTANCE): this event is the live instance's.
        fileEndedOnInstance = if (eofReached) player else null
        // <-- AM (EOF_REPLAY_NO_RELOAD)
        // AM (COMPLETION_RUNS_ONCE) -->
        // EOF is a completion trigger in its own right, and the only one that can
        // catch a skip to the very end. onSecondReached samples `time-pos`, which
        // is an Int: a seek landing in the same whole second the flow last emitted
        // produces no new value, and with keep-open=yes no further ticks ever
        // arrive - so the episode stayed unwatched permanently. The file ending is
        // unambiguous where a position sample is not.
        if (eofReached) {
            stateData.value.currentEpisode?.let { runEpisodeCompletion(it) }
        }
        // <-- AM (COMPLETION_RUNS_ONCE)
        if (eofReached && uiData.value.autoPlayEnabled) {
            // AM (CUSTOM_EPISODE_ORDER) -->
            seasonBoundaryAhead()?.let { prompt ->
                if (playerPreferences.askBeforeNextSeason.get()) {
                    updateUiData { it.copy(seasonAdvancePrompt = prompt) }
                    return
                }
            }
            // <-- AM (CUSTOM_EPISODE_ORDER)
            nextEpisode(next = true, autoplay = true)
        }
    }

    // AM (CUSTOM_EPISODE_ORDER) -->
    /**
     * The next-season prompt, if the upcoming playlist step crosses a season
     * boundary; null when it stays within the season or there is no next
     * episode.
     *
     * Only the AUTOMATIC end-of-episode advance consults this. Every other
     * route onto the next episode - the next button, gestures, media keys,
     * PiP controls - is the user choosing to move, so asking would just be
     * friction.
     */
    private fun seasonBoundaryAhead(): SeasonAdvancePrompt? {
        val state = stateData.value
        if (state.playlistSeasonById.isEmpty()) return null
        val current = state.currentPlaylist.getOrNull(state.currentPlaylistIndex) ?: return null
        val next = state.currentPlaylist.getOrNull(state.currentPlaylistIndex + 1) ?: return null
        val currentId = current.id ?: return null
        val nextId = next.id ?: return null
        val currentSeason = state.playlistSeasonById[currentId] ?: return null
        val nextSeason = state.playlistSeasonById[nextId] ?: return null
        if (currentSeason == nextSeason) return null
        return SeasonAdvancePrompt(
            nextEpisodeId = nextId,
            finishedSeason = currentSeason,
            nextSeason = nextSeason,
        )
    }

    fun confirmSeasonAdvance() {
        val prompt = uiData.value.seasonAdvancePrompt ?: return
        updateUiData { it.copy(seasonAdvancePrompt = null) }
        changeEpisode(prompt.nextEpisodeId, autoPlay = true)
    }

    fun dismissSeasonAdvance() {
        updateUiData { it.copy(seasonAdvancePrompt = null) }
    }
    // <-- AM (CUSTOM_EPISODE_ORDER)

    private fun endFile(node: MPVNode) {
        // AM (TRACK_LIST_FILE_GENERATION) -->
        // Before the early return below: a load that ends without ever reaching
        // FILE_LOADED still has to clear the gate.
        noteLoadFileSettled()
        // <-- AM (TRACK_LIST_FILE_GENERATION)
        val errorNode = node.asMap()?.get("file_error") ?: return
        var errorMessage = errorNode.asString() ?: "Error: File ended"

        val httpError = player.getHttpError()
        if (!httpError.isNullOrEmpty()) {
            errorMessage += ": $httpError"
            player.resetHttpError()
        }

        logcat(LogPriority.ERROR) { errorMessage }
        viewModelScope.launch {
            showMessage(errorMessage)
        }

        // AM (EOF_REPLAY_NO_RELOAD) -->
        // A read failure that happens AFTER the file already played through is not
        // evidence that this video is bad - the far likelier cause is a hoster link
        // that expired somewhere during playback, which only shows up once the
        // demuxer has to go back to the network (its cache is capped at 64MB, so
        // replaying from the start always does). Routing that through
        // setCurrentVideoError() marks a perfectly good video ERROR and hands
        // switchOnFailure a hoster list it has just poisoned. Re-resolve THIS video
        // once instead; if that attempt fails too the latch is already cleared, so
        // the second pass falls through to the normal error handling below.
        if (currentFileReachedEof) {
            // AM (EOF_BELONGS_TO_AN_INSTANCE)
            fileEndedOnInstance = null
            // AM (SHARED_LINK_RESOLUTION) -->
            // This link just failed, so the downloader must not pick it up.
            ResolvedVideoCache.invalidate(
                ResolvedVideoCache.key(
                    stateData.value.currentEpisode?.id,
                    stateData.value.currentVideo?.videoTitle.orEmpty(),
                ),
            )
            // <-- AM (SHARED_LINK_RESOLUTION)
            if (reloadCurrentVideo()) return
        }
        // <-- AM (EOF_REPLAY_NO_RELOAD)

        failCurrentVideo()
    }

    // AM (A_AN_ENTRY_WITH_NO_SOUND_HAS_NOT_LOADED) -->
    /**
     * Marks this video unplayable and does whatever the failure preference
     * says, which is the tail [endFile] has always ended with.
     *
     * Extracted so the audio half of a two-stream entry can fail the entry the
     * same way the video half does - see [audioStreamFailed]. A separate copy
     * would be a second answer to "what happens when this entry cannot be
     * played", and the two would drift.
     */
    private fun failCurrentVideo() {
        setCurrentVideoError()

        if (playerPreferences.switchOnFailure.get()) {
            if (!loadBestVideo()) {
                viewModelScope.launch { _eventFlow.emit(Event.Finish) }
            }
        } else {
            updateStateData { it.copy(isStopped = true) }
        }
    }

    /**
     * The companion instance could not open this entry's audio url.
     *
     * Treated as the entry failing, not as the entry playing silently. A
     * separate audio stream is part of the same resolved video as the picture,
     * so a url that will not open means the resolution is stale or the hoster
     * is gone - the same condition [endFile] handles for the picture, and it
     * has the same two answers: resolve it again, and failing that, move to
     * another hoster.
     *
     * Bounded to one re-resolution per loaded video, by the episode and video
     * the attempt was made for. A dead host would otherwise re-resolve on
     * every attempt's own failure, and the entry would sit in a resolve loop
     * instead of moving on.
     */
    private fun audioStreamFailed() {
        // AM (A_AN_ENTRY_WITH_NO_SOUND_HAS_NOT_LOADED): the resolution that
        // produced this url is wrong, so it is dropped and the next attempt at
        // this entry resolves again. Nothing more: ClipPlayback lets the entry
        // through to play without its sound, and failing an entry that is
        // already playing would be the louder of two wrong answers.
        val episodeId = stateData.value.currentEpisode?.id
        val videoTitle = stateData.value.currentVideo?.videoTitle.orEmpty()
        // AM (SHARED_LINK_RESOLUTION): this link just failed, so the
        // downloader must not pick it up either.
        ResolvedVideoCache.invalidate(ResolvedVideoCache.key(episodeId, videoTitle))
    }
    // <-- AM (A_AN_ENTRY_WITH_NO_SOUND_HAS_NOT_LOADED)

    fun setCurrentVideoError() {
        // AM (A_FAILURE_WITH_NO_SELECTION_IS_NOT_A_CRASH): the selection is
        // (-1, -1) whenever nothing in the hoster list is selected - it is
        // reset to that in three places - and a load that fails then still
        // ends here through endFile. Indexed directly, that was an
        // IndexOutOfBoundsException on the main thread. Read the way
        // reloadCurrentVideo already reads it: no selected video, nothing to
        // mark.
        val (hosterIdx, videoIdx) = uiData.value.selectedHosterVideoIndex
        val currentHosterState = stateData.value.hosterState.getOrNull(hosterIdx) as? HosterState.Ready ?: return
        val currentVideo = currentHosterState.videoList.getOrNull(videoIdx) ?: return

        updateStateData {
            it.copy(
                currentVideo = null,
                hosterState = getHosterStateAt(
                    hosters = it.hosterState,
                    index = hosterIdx,
                    state = currentHosterState.getChangedAt(videoIdx, currentVideo, Video.State.ERROR),
                ),
            )
        }
    }

    // AM (EOF_REPLAY_NO_RELOAD) -->
    /**
     * Re-resolves and reloads the video that is already selected, leaving its
     * hoster/video selection untouched. Setting the slot back to LOAD_VIDEO is what
     * makes [loadVideo] call getResolvedVideo() again rather than reuse the stale
     * (expired) URL it still holds. Returns false when there is no selected video to
     * reload, so the caller can fall back to its normal failure handling.
     */
    private fun reloadCurrentVideo(): Boolean {
        val (hosterIdx, videoIdx) = uiData.value.selectedHosterVideoIndex
        val hosterState = stateData.value.hosterState.getOrNull(hosterIdx) as? HosterState.Ready ?: return false
        val video = hosterState.videoList.getOrNull(videoIdx) ?: return false

        updateHosterStateAt(hosterIdx, hosterState.getChangedAt(videoIdx, video, Video.State.LOAD_VIDEO))
        viewModelScope.launchIO {
            loadVideo(video, hosterIdx, videoIdx)
        }
        return true
    }
    // <-- AM (EOF_REPLAY_NO_RELOAD)

    fun onVideoClicked(hosterIndex: Int, videoIndex: Int) {
        val hosterState = stateData.value.hosterState[hosterIndex] as? HosterState.Ready
        val video = hosterState?.videoList
            ?.getOrNull(videoIndex)
            ?: return // How did we get here?

        val videoState = hosterState.videoState
            .getOrNull(videoIndex)
            ?: return

        if (videoState == Video.State.ERROR) {
            return
        }

        // AM (VIDEO_SELECT_PLAYS) -->
        // Tapping a video is an explicit request to watch THAT video, so it
        // should play once loaded - not inherit the paused state of whatever
        // it replaces. Without this, loadVideo()'s
        // `previousPauseState ?: playbackData.value.paused` capture picks up
        // the current pause and checkFileLoaded() re-applies it to the new
        // file: pause a video, pick another one, and the new one arrives
        // paused. Setting the slot (rather than passing a flag) keeps
        // recordPauseIntentDuringLoad() authoritative afterwards: a pause
        // arriving DURING this load still wins over this default.
        updateUiData { it.copy(previousPauseState = false) }
        // <-- AM (VIDEO_SELECT_PLAYS)

        viewModelScope.launchIO {
            // AM (VIDEO_SWITCH_KEEPS_POSITION) -->
            val seamless = !stateData.value.isCasting &&
                !isTorrent(video) &&
                !video.usesHttpServer()
            val success = loadVideo(
                video,
                hosterIndex,
                videoIndex,
                keepPosition = true,
                seamless = seamless,
            )
            // <-- AM (VIDEO_SWITCH_KEEPS_POSITION)
            if (success) {
                if (uiData.value.sheetShown == Sheets.QualityTracks ||
                    castUiData.value.sheetShown == CastSheet.Quality
                ) {
                    dismissSheet()
                }
            } else if (seamless) {
                _eventFlow.emit(Event.ToastString("Couldn't switch quality; continuing the current quality."))
            }
        }
    }

    fun onHosterClicked(index: Int) {
        when (stateData.value.hosterState[index]) {
            is HosterState.Ready -> {
                updateUiData {
                    it.copy(
                        hosterExpandedList = it.hosterExpandedList.toMutableList().apply {
                            this[index] = !it.hosterExpandedList[index]
                        }.toList(),
                    )
                }
            }
            is HosterState.Idle -> {
                // AM (MERGED_SOURCES) -->
                val source = stateData.value.currentEpisodeSource
                    ?: throw Exception("Source not loaded")
                // <-- AM (MERGED_SOURCES)

                val hosterName = stateData.value.hosterList[index].hosterName
                updateHosterStateAt(index, HosterState.Loading(hosterName))

                viewModelScope.launchIO {
                    val hosterState = episodeLoader.loadHosterVideos(
                        source = source,
                        hoster = stateData.value.hosterList[index],
                        force = true,
                    )
                    updateHosterStateAt(index, hosterState)
                }
            }
            is HosterState.Error, is HosterState.Loading -> { }
        }
    }

    private fun getHosterStateAt(hosters: List<HosterState>, index: Int, state: HosterState): List<HosterState> {
        return hosters.toMutableList().apply {
            this[index] = state
        }.toList()
    }

    private fun updateHosterStateAt(index: Int, state: HosterState) {
        updateStateData {
            it.copy(
                hosterState = getHosterStateAt(it.hosterState, index, state),
            )
        }
    }

    // AM (ONE_OWNER_FOR_THE_COMPLETION): completeTheLoad=false when a promote is
    // mid-swap and will finish the switch itself - see promote.
    private fun fileLoaded(completeTheLoad: Boolean = true) {
        if (player.isReleased) return

        // AM (LOOPING_CLIP_PLAYBACK) -->
        // The resume position is set as mpv's `start`, which is an option on
        // the instance rather than on the file - and mpv seeks to `start` on
        // every repetition, so a looping clip resumed part way through looped
        // back to the resume point forever instead of to its beginning. It
        // also outlived the file it was set for: the next load that did not
        // set its own start inherited this one's.
        //
        // The load has already happened by the time this runs, so clearing it
        // here leaves the resume intact and takes both of those with it.
        // AM (A_RUNTIME_CHANGE_IS_A_PROPERTY): stays an option. start is read
        // when a file is opened rather than applied to the running core, and the
        // property of that name reports playback position semantics instead.
        mpv.setOptionString("start", "0")
        // <-- AM (LOOPING_CLIP_PLAYBACK)

        // AM (TRACK_LIST_FILE_GENERATION) -->
        noteLoadFileSettled()
        // <-- AM (TRACK_LIST_FILE_GENERATION)

        // AM (CHAPTER_LIST_FILE_GENERATION) -->
        // The new file's chapters, read now the gate above is open. Doing it
        // here rather than relying on the property event means guarding that
        // event cannot drop a list mpv reported before FILE_LOADED, and a file
        // with no chapters clears what the last one left behind even though mpv
        // reports no change for it.
        mpv.getPropertyNode("chapter-list")
            ?.let { onChapterListChanged(it) }
            ?: updateStateData { it.copy(chapters = emptyList(), currentChapter = null) }
        // <-- AM (CHAPTER_LIST_FILE_GENERATION)

        // AM (EOF_REPLAY_NO_RELOAD) -->
        // AM (EOF_BELONGS_TO_AN_INSTANCE)
        fileEndedOnInstance = null
        // <-- AM (EOF_REPLAY_NO_RELOAD)

        // AM (PINCH_ZOOM): the zoom is session state, not per-file - one left on at
        // the end of an episode would otherwise greet the viewer on the next.
        resetVideoZoom()

        setMpvOptions()
        setMpvMediaTitle()
        setupChapters()
        setupPlayerOrientation()
        // AM (ONE_OWNER_FOR_THE_COMPLETION)
        if (completeTheLoad) checkFileLoaded()
        generateEpisodeThumbnailIfMissing()
        // AM (EXTERNAL_STREAM_COVER)
        captureExternalStreamArtwork()

        // AniSkip stuff
        val chapterCount = mpv.getPropertyInt("chapter-list/count") ?: 0
        val duration = playbackData.value.duration
        loadAniSkip(chapterCount, duration)
    }

    private fun loadAniSkip(chapterCount: Int, duration: Int?) {
        viewModelScope.launchIO {
            if (introSkipEnabled && aniSkipEnabled && !(disableAniSkipOnChapters && chapterCount > 0)) {
                aniSkipResponse(duration)?.let { stamps ->
                    updateStateData { it.copy(aniskipChapters = stamps) }
                    if (!stateData.value.isCasting) {
                        addTimeStamps(stamps)
                    }
                } ?: run {
                    updateStateData { it.copy(aniskipChapters = emptyList()) }
                }
            } else {
                updateStateData { it.copy(aniskipChapters = emptyList()) }
            }
        }
    }

    // Signals when a thumbnail finishes generating, so notification/metadata artwork
    // (which only re-checks on episode/anime/duration change) re-checks preview_url too.
    private val _thumbnailGenerated = MutableStateFlow(0L)
    val thumbnailGenerated = _thumbnailGenerated.asStateFlow()

    /**
     * Lazily generates a missing thumbnail for local episodes only, a few seconds into
     * playback of this episode specifically. Streaming sources are skipped (no local
     * folder to save alongside).
     */
    private fun generateEpisodeThumbnailIfMissing() {
        // AM (MERGED_SOURCES) -->
        val anime = stateData.value.currentEpisodeAnime ?: return
        // <-- AM (MERGED_SOURCES)
        val episode = stateData.value.currentEpisode ?: return
        val episodeId = episode.id ?: return
        if (!anime.isLocal()) return
        if (!episode.preview_url.isNullOrBlank()) return

        viewModelScope.launchIO {
            // Give mpv a moment to decode a real frame, not a black/loading frame.
            delay(3000)
            if (player.isReleased) return@launchIO
            // Only capture if still on the episode this was scheduled for.
            if (stateData.value.currentEpisode?.id != episodeId) return@launchIO
            runCatching {
                val tempFile = File(context.cacheDir, "${episodeId}_auto_thumbnail_tmp.jpg")
                mpvCommand("screenshot-to-file", tempFile.absolutePath, "video")
                if (!tempFile.exists()) return@launchIO
                tempFile.inputStream().use { stream ->
                    episode.editThumbnail(anime, thumbnailManager, stream)
                }
                tempFile.delete()
            }.onSuccess {
                _thumbnailGenerated.update { episodeId }
            }
        }
    }

    // AM (EXTERNAL_STREAM_COVER) -->
    /** The capture running for the current external entry, cancelled when it changes. */
    private var externalStreamCoverJob: Job? = null

    /**
     * Gives an external stream entry artwork taken from the video itself.
     *
     * An entry on ExternalStreamSource has nothing to take a cover from the way
     * a local entry does: there is no folder to extract a frame into and the
     * stream url carries no artwork, so the entry screen the eye icon opens
     * showed a blank cover and its one episode row a blank thumbnail. The frame
     * mpv is already decoding is the one thing on hand that depicts the video,
     * and the player already turns that frame into artwork - this is the same
     * capture generateEpisodeThumbnailIfMissing makes.
     *
     * Written to the cache first and pointed at by `thumbnail_url`, BEFORE the
     * entry is anything the library knows about. The custom cover store cannot
     * hold it yet - editCover writes there only for a local or favorited entry
     * - but the cover is wanted precisely when the entry is neither, which is
     * what the eye icon opens onto. A `file://` url needs none of that: the
     * image fetcher loads one for any entry, favorited or not (see
     * AnimeImageFetcher.getResourceType), and the same file answers for the
     * episode's preview.
     *
     * Being in the cache is what makes it temporary, and the promotion below is
     * what makes it permanent once there is somewhere permanent to put it. A
     * capture evicted before then is simply taken again on the next play, which
     * is why this checks for the FILE rather than remembering that it ran.
     */
    private fun captureExternalStreamArtwork() {
        externalStreamCoverJob?.cancel()
        externalStreamCoverJob = null

        val anime = stateData.value.currentAnime ?: return
        if (anime.source != ExternalStreamSource.ID) return
        // Already promoted - the permanent copy outranks anything taken here.
        if (coverCache.getCustomCoverFile(anime.id).exists()) return
        val episode = stateData.value.currentEpisode
        val episodeId = episode?.id

        externalStreamCoverJob = viewModelScope.launchIO {
            val file = externalStreamArtworkFile(anime.id)
            if (!file.exists() || file.length() == 0L) {
                // The same lead-in the thumbnail capture takes: a frame asked
                // for too early is the black one mpv starts on, not the video.
                delay(COVER_CAPTURE_LEAD_IN_MS)
                if (player.isReleased) return@launchIO
                if (stateData.value.currentAnime?.id != anime.id) return@launchIO
                runCatching {
                    file.parentFile?.mkdirs()
                    mpvCommand("screenshot-to-file", file.absolutePath, "video")
                    if (!file.exists() || file.length() == 0L) return@launchIO
                    val fileUrl = "file://${file.absolutePath}"
                    updateAnime.await(AnimeUpdate(id = anime.id, thumbnailUrl = fileUrl))
                    // Bumped so the image loader re-reads rather than serving
                    // the blank it already cached for this entry.
                    updateAnime.awaitUpdateCoverLastModified(anime.id)
                    // The row is not the only copy. currentAnime and
                    // currentEpisodeAnime are snapshots taken at init() and
                    // never re-read, and syncSessionState feeds the media
                    // session's animeThumbnailUrl straight off them - so
                    // leaving them stale would keep pushing a null cover to
                    // the notification for the rest of the session no matter
                    // what the database says.
                    updateStateData { data ->
                        data.copy(
                            currentAnime = data.currentAnime
                                ?.takeIf { it.id == anime.id }
                                ?.copy(thumbnailUrl = fileUrl)
                                ?: data.currentAnime,
                            currentEpisodeAnime = data.currentEpisodeAnime
                                ?.takeIf { it.id == anime.id }
                                ?.copy(thumbnailUrl = fileUrl)
                                ?: data.currentEpisodeAnime,
                        )
                    }
                    if (episodeId != null && episode.preview_url.isNullOrBlank()) {
                        updateEpisode.await(EpisodeUpdate(id = episodeId, previewUrl = fileUrl))
                        _thumbnailGenerated.update { episodeId }
                    }
                }.onFailure {
                    logcat(LogPriority.INFO, it) { "EXTERNAL_STREAM artwork capture failed for ${anime.id}" }
                    return@launchIO
                }
            }
            promoteExternalStreamCoverWhenFavorited(anime.id, file)
        }
    }

    /**
     * Copies the cached capture into the custom cover store once the entry is
     * favorited, which is the first moment anything can be kept there.
     *
     * A subscription rather than a hook on the player's own add-to-library
     * action, so the heart on the entry screen counts too - the eye icon is how
     * most of these get favorited, and that path never comes back through this
     * ViewModel. Tied to viewModelScope: close the player before adding the
     * entry and the cover stays the cached one until the next play promotes it.
     */
    private suspend fun promoteExternalStreamCoverWhenFavorited(animeId: Long, file: File) {
        val favorited = getAnime.subscribe(animeId).first { it.favorite }
        if (coverCache.getCustomCoverFile(animeId).exists()) return
        if (!file.exists() || file.length() == 0L) return
        runCatching {
            file.inputStream().use { stream ->
                favorited.editCover(coverManager, stream, updateAnime, coverCache)
            }
        }.onFailure {
            logcat(LogPriority.INFO, it) { "EXTERNAL_STREAM cover promotion failed for $animeId" }
        }
    }

    /** Where an external entry's capture is kept until it can be promoted. */
    private fun externalStreamArtworkFile(animeId: Long): File =
        File(File(context.cacheDir, EXTERNAL_ARTWORK_DIR), "$animeId.png")
    // <-- AM (EXTERNAL_STREAM_COVER)

    private fun setMpvOptions() {
        val video = stateData.value.currentVideo ?: return

        // Only check for `MPV_ARGS_TAG` on downloaded videos
        if (listOf("file", "content", "data").none { video.videoUrl.startsWith(it) }) {
            return
        }

        try {
            val metadata = mpv.getPropertyNode("metadata")?.asMap()
                ?: return

            val opts = metadata[Video.MPV_ARGS_TAG]
                ?.asString()
                ?.split(";")
                ?.map { it.split("=", limit = 2) }
                ?: return

            opts.forEach { (option, value) ->
                setPropertyString(option, value)
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to read video metadata" }
        }
    }

    private fun setMpvMediaTitle() {
        val anime = stateData.value.currentAnime ?: return
        val episode = stateData.value.currentEpisode ?: return

        // Write to mpv table
        setPropertyString("user-data/current-anime/episode-title", episode.name)

        val epNumber = episode.episode_number.let { number ->
            if (ceil(number) == floor(number)) number.toInt() else number
        }.toString().padStart(2, '0')

        val title = context.stringResource(
            AYMR.strings.mpv_media_title,
            anime.title,
            epNumber,
            episode.name,
        )

        setPropertyString("force-media-title", title)
    }

    private fun setupChapters() {
        val timeStamps = stateData.value.currentVideo?.timestamps?.takeIf { it.isNotEmpty() }
            ?.map { timeStamp ->
                if (timeStamp.name.isEmpty() && timeStamp.type != ChapterType.Other) {
                    timeStamp.copy(
                        name = timeStamp.type.getStringRes()?.let { context.stringResource(it) } ?: "",
                    )
                } else {
                    timeStamp
                }
            }
            ?: return

        addTimeStamps(timeStamps)
    }

    private fun addTimeStamps(timeStamps: List<TimeStamp>) {
        if (timeStamps.isEmpty()) return

        val current = (
            mpv.getPropertyNode("chapter-list")
                ?.toObject<List<ChapterNode>>(json) ?: emptyList()
            )
            .map { IndexedSegment(name = it.chapterTitle, start = it.time, index = 0) }
        val merged = ChapterUtils.mergeChapters(current, timeStamps, playbackData.value.duration)
        val node = MPVNode.ArrayNode(
            merged.map { c ->
                MPVNode.MapNode(
                    value = mapOf(
                        "time" to MPVNode.DoubleNode(c.start.toDouble()),
                        "title" to MPVNode.StringNode(c.name),
                    ),
                )
            }.toTypedArray(),
        )
        setPropertyNode("chapter-list", node)
    }

    /** (Un)pauses once loading finishes; waits on external sub/audio tracks if selected. */
    private fun checkFileLoaded() {
        if (uiData.value.isLoadingEpisode && stateData.value.hasLoadedSubs && stateData.value.hasLoadedAudio) {
            uiData.value.previousPauseState?.let { shouldPause ->
                if (shouldPause) pause() else unpause()
            }

            updateUiData {
                it.copy(
                    isLoadingEpisode = false,
                    previousPauseState = null,
                )
            }
        }
    }

    fun clearTracks() {
        pendingNoAudioFallbackJob?.cancel()
        // AM (A_RETAINED_SNAPSHOT_PREDATES_THE_CLEAR): the live file's track
        // state, kept for a retain that happens later in this change - see
        // tracksBeforeClear. Only when there is something loaded to keep.
        // Keyed by the episode it describes; see outgoingTrackSnapshot.
        liveEpisodeId?.let { episodeId ->
            if (stateData.value.hasLoadedTracks) {
                tracksBeforeClear = episodeId to trackSnapshot()
            }
        }
        updateStateData {
            it.copy(
                externalSubtitleTracks = emptyList(),
                externalAudioTracks = emptyList(),
                hasLoadedTracks = false,
                hasLoadedSubs = false,
                hasLoadedAudio = false,
            )
        }
    }

    // AM (TRACK_LIST_FILE_GENERATION) -->
    /**
     * Counts every `loadfile` this view model issues; [loadedFileGeneration] is
     * brought up to it once mpv confirms the new file. While the two differ, a
     * load is outstanding and any track list mpv reports still describes the
     * OUTGOING file.
     *
     * Track state - hasLoadedTracks/hasLoadedAudio/hasLoadedSubs and
     * lastKnownAudioTrackId - was global to this view model with nothing tying an
     * event to the file it came from, and `loadfile` is asynchronous. Switching
     * episodes while one was still loading let a late track-list event from the
     * file being replaced arrive after clearTracks() had already reset the flags:
     * onTrackListChanged saw hasLoadedTracks == false, treated the old file's
     * tracks as the new file's, and set hasLoadedTracks and hasLoadedAudio true.
     * The incoming file's real track list then took the already-loaded branch and
     * the !hasLoadedAudio retry was skipped, so nothing ever selected audio for
     * it; aid kept the previous file's track id, mpv dropped it as invalid, and
     * the restore below put back lastKnownAudioTrackId - also the previous file's.
     *
     * Discriminating on mpv's own FILE_LOADED/END_FILE rather than on elapsed
     * time: the question "is this event about the file I asked for" has an exact
     * answer, and a delay would only be a guess at it.
     */
    private var pendingLoadGeneration = 0
    private var loadedFileGeneration = 0

    /** Raised by every `loadfile`, including the torrent path's direct command. */
    private fun noteLoadFileIssued() {
        pendingLoadGeneration++
    }

    /**
     * Opens the gate once mpv has actually switched files.
     *
     * Also called from [endFile] so a load that never completes - a dead link, an
     * unplayable file - does not leave track events discarded indefinitely. There
     * is no file to select tracks for in that case, but the next genuine load must
     * not inherit a stuck gate.
     */
    private fun noteLoadFileSettled() {
        loadedFileGeneration = pendingLoadGeneration
    }

    /** Whether a `loadfile` is outstanding, so reported tracks are the old file's. */
    private fun isLoadFileOutstanding(): Boolean = loadedFileGeneration != pendingLoadGeneration

    /**
     * Whether [generation], captured when a deferred track command was queued, is
     * still the file that command was meant for.
     *
     * AM (EXTERNAL_TRACK_ADD_FILE_GENERATION): the outbound half of the gate
     * above. [isLoadFileOutstanding] stops a stale track list mpv REPORTS from
     * being read as the new file's; this stops a track command WE queued for one
     * file from being run against another. `sub-add`/`audio-add` for an external
     * track are issued from a coroutine, so a `loadfile` between the queueing and
     * the command added the previous video's subtitle or audio file to the video
     * that replaced it - which is how a subtitle track from the episode before
     * ended up rendering over the current one, at its own timings and with no
     * relation to what was on screen.
     */
    private fun isLoadGenerationCurrent(generation: Int): Boolean = generation == pendingLoadGeneration
    // <-- AM (TRACK_LIST_FILE_GENERATION)

    /** Selects the preferred subtitle/audio track once all tracks are loaded. */
    fun onTrackListChanged(tracks: MPVNode) {
        // AM (TRACK_LIST_FILE_GENERATION) -->
        if (isLoadFileOutstanding()) return
        // <-- AM (TRACK_LIST_FILE_GENERATION)
        val tracks = tracks.toObject<List<TrackNode>>(json).ifEmpty { return }
        // AM (ADAPTIVE_TIMELINE) -->
        // Both pars are muxed sources, so each contributes a video and an audio
        // track. The audio par comes first, so the default selection already
        // lands on its audio; the video has to be pointed at the other par
        // explicitly, or playback would run entirely off the par that never
        // changes rendition.
        if (timelineActive) {
            tracks.lastOrNull { it.isVideo }?.let { track ->
                if (mpv.getPropertyInt("vid") != track.id) {
                    logcat(LogPriority.INFO) { "AdaptiveTimeline: video par is track ${track.id}" }
                    mpv.setPropertyInt("vid", track.id)
                }
            }
        }
        // <-- AM (ADAPTIVE_TIMELINE)
        updateStateData {
            it.copy(
                subtitleTracks = tracks.filter { it.isSubtitle }
                    .filterNot { it.title?.startsWith(MpvVideoTrack.TRACK_TITLE_TAG) == true },
                audioTracks = tracks.filter { it.isAudio }
                    .filterNot { it.title?.startsWith(MpvVideoTrack.TRACK_TITLE_TAG) == true },
            )
        }

        if (stateData.value.hasLoadedTracks) {
            onTrackAdded(tracks)
            // mpv can report the embedded track list across multiple events (video
            // first, audio later); onTrackAdded() only handles external tracks, so
            // retry embedded selection here if it hasn't actually succeeded yet.
            if (!stateData.value.hasLoadedAudio || !stateData.value.hasLoadedSubs) {
                onTracksLoaded(tracks)
            }
        } else {
            updateStateData { it.copy(hasLoadedTracks = true) }
            onTracksLoaded(tracks)
        }
    }

    /** Tracks newly added external tracks internally. */
    private fun onTrackAdded(tracks: List<TrackNode>) {
        val externalSubtitle = tracks.filter {
            it.isSubtitle && it.title?.startsWith(MpvVideoTrack.TRACK_TITLE_TAG) == true
        }
        val externalAudio = tracks.filter {
            it.isAudio && it.title?.startsWith(MpvVideoTrack.TRACK_TITLE_TAG) == true
        }

        externalSubtitle.forEach { track ->
            val idx = track.title!!.split("=")[1].toInt()
            // AM (EXTERNAL_TRACK_ADD_FILE_GENERATION): a tag that no longer
            // resolves is a track added for a file that is no longer loaded -
            // mpv reports it tagged with an index into a list that has since
            // been replaced by a shorter one. Indexing it directly threw.
            val external = stateData.value.externalSubtitleTracks.getOrNull(idx) ?: return@forEach

            if (external.id != null) {
                // External subtitle has already been added
                return@forEach
            }

            updateSubtitleTrackAt(idx) {
                it.copy(id = track.id, state = TrackState.Loaded, lang = track.getLanguage())
            }
            updateStateData { it.copy(hasLoadedSubs = true) }
            checkFileLoaded()
            selectSubById(track.id)
        }

        externalAudio.forEach { track ->
            val idx = track.title!!.split("=")[1].toInt()
            // AM (EXTERNAL_TRACK_ADD_FILE_GENERATION): as above.
            val external = stateData.value.externalAudioTracks.getOrNull(idx) ?: return@forEach

            if (external.id != null) {
                // External audio has already been added
                return@forEach
            }

            updateAudioTrackAt(idx) {
                it.copy(id = track.id, state = TrackState.Loaded, lang = track.getLanguage())
            }
            updateStateData { it.copy(hasLoadedAudio = true) }
            checkFileLoaded()
            selectAudioById(track.id, false)
        }
    }

    /** Called when embedded tracks are first loaded. */
    private fun onTracksLoaded(tracks: List<TrackNode>) {
        val embeddedSubs = tracks.filter { it.isSubtitle }
        val embeddedAudio = tracks.filter { it.isAudio }
        val currentVideo = stateData.value.currentVideo
        val externalSubs = currentVideo?.subtitleTracks.orEmpty().distinctBy { it.url }
            .mapIndexed { idx, track -> MpvVideoTrack.External(track, idx) }
        val externalAudio = currentVideo?.audioTracks.orEmpty().distinctBy { it.url }
            .mapIndexed { idx, track -> MpvVideoTrack.External(track, idx) }

        updateStateData {
            it.copy(
                externalSubtitleTracks = externalSubs,
                externalAudioTracks = externalAudio,
            )
        }

        val preferredSubtitle = trackSelect.getPreferredTrackIndex(
            tracks = embeddedSubs.map { MpvVideoTrack.Internal(it) } + externalSubs,
            subtitle = true,
        )
        if (preferredSubtitle == null) {
            updateStateData { it.copy(hasLoadedSubs = true) }
        } else {
            selectSub(preferredSubtitle)
        }

        val preferredAudio = trackSelect.getPreferredTrackIndex(
            tracks = embeddedAudio.map { MpvVideoTrack.Internal(it) } + externalAudio,
            subtitle = false,
        )
        if (preferredAudio == null) {
            // Deliberately not marking hasLoadedAudio = true here: mpv can report the
            // track list before an embedded audio track is registered (see
            // onTrackListChanged), and this flag lets that retry logic try again on
            // the next update. But if the file genuinely has no audio track at all,
            // no further track-list-changed event will ever arrive to trigger that
            // retry, so fall back after a short delay rather than blocking
            // checkFileLoaded()/isLoadingEpisode forever.
            pendingNoAudioFallbackJob?.cancel()
            pendingNoAudioFallbackJob = viewModelScope.launch {
                delay(1000)
                if (!stateData.value.hasLoadedAudio) {
                    updateStateData { it.copy(hasLoadedAudio = true) }
                    checkFileLoaded()
                }
            }
        } else {
            pendingNoAudioFallbackJob?.cancel()
            selectAudio(preferredAudio, true)
        }
    }

    // Debounced fallback for genuinely audio-less files, set in onTracksLoaded() above.
    private var pendingNoAudioFallbackJob: Job? = null

    // AM (CLIP_TRACKS_ARE_SETTLED_AT_LOAD) -->
    /**
     * Declares this session's track selection finished, for a load that has
     * nothing to select.
     *
     * A clip's video instance carries no audio the session can choose: the
     * sound is the companion stream ClipPlayback owns, and where the two come
     * from one file the video copy is opened with `aid=no` on purpose. So
     * there is no track to wait for - and waiting is what happened, because
     * the only thing that clears isLoadingEpisode for a stream with no
     * selectable audio is [pendingNoAudioFallbackJob]'s one-second delay. That
     * put a loading indicator over every clip for a full second after it was
     * already playing, which on a clip a few seconds long is most of the way
     * through it.
     *
     * That fallback is right for what it was written for - a file whose audio
     * track might still register - and this is not that case. Saying so at
     * load time is the difference between a known answer and a timeout.
     */
    private fun settleClipTracks() {
        pendingNoAudioFallbackJob?.cancel()
        updateStateData { it.copy(hasLoadedTracks = true, hasLoadedSubs = true, hasLoadedAudio = true) }
        checkFileLoaded()
    }
    // <-- AM (CLIP_TRACKS_ARE_SETTLED_AT_LOAD)

    private fun updateSubtitleTrackAt(index: Int, transform: (MpvVideoTrack.External) -> MpvVideoTrack.External) {
        updateStateData {
            it.copy(
                externalSubtitleTracks = it.externalSubtitleTracks.toMutableList().apply {
                    this[index] = transform(this[index])
                }.toList(),
            )
        }
    }

    private fun updateAudioTrackAt(index: Int, transform: (MpvVideoTrack.External) -> MpvVideoTrack.External) {
        updateStateData {
            it.copy(
                externalAudioTracks = it.externalAudioTracks.toMutableList().apply {
                    this[index] = transform(this[index])
                }.toList(),
            )
        }
    }

    fun addSubtitle(uri: Uri) {
        val url = uri.toString()
        val isContentUri = url.startsWith("content://")
        val path = (if (isContentUri) uri.openContentFd(context) else url)
            ?: return
        val name = if (isContentUri) uri.getFileName(context) else null
        if (name == null) {
            mpvCommand("sub-add", path, "cached")
        } else {
            mpvCommand("sub-add", path, "cached", name)
        }
    }

    fun selectSub(track: MpvVideoTrack) {
        when (track) {
            is MpvVideoTrack.External -> {
                if (track.id == null) {
                    updateSubtitleTrackAt(track.index) {
                        it.copy(state = TrackState.Loading)
                    }
                    // AM (EXTERNAL_TRACK_ADD_FILE_GENERATION): the file this
                    // track belongs to. Dropping the add is right rather than
                    // deferring it - the file that replaced it selects its own
                    // preferred subtitle in onTracksLoaded.
                    val generation = pendingLoadGeneration
                    viewModelScope.launchIO {
                        if (!isLoadGenerationCurrent(generation)) return@launchIO
                        mpvCommand(
                            "sub-add",
                            track.data.url,
                            "auto",
                            "${MpvVideoTrack.TRACK_TITLE_TAG}=${track.index}",
                        )
                    }
                } else {
                    updateStateData { it.copy(hasLoadedSubs = true) }
                    checkFileLoaded()
                    selectSubById(track.id)
                }
            }
            is MpvVideoTrack.Internal -> {
                updateStateData { it.copy(hasLoadedSubs = true) }
                checkFileLoaded()
                selectSubById(track.data.id)
            }
        }
    }

    private fun selectSubById(id: Int) {
        val selectedSubs = Pair(mpv.getPropertyInt("sid"), mpv.getPropertyInt("secondary-sid"))
        when (id) {
            selectedSubs.first -> Pair(selectedSubs.second, null)
            selectedSubs.second -> Pair(selectedSubs.first, null)
            else -> if (selectedSubs.first != null) Pair(selectedSubs.first, id) else Pair(id, null)
        }.let {
            it.second?.let { setPropertyInt("secondary-sid", it) }
                ?: setPropertyBoolean("secondary-sid", false)
            it.first?.let { setPropertyInt("sid", it) } ?: setPropertyBoolean("sid", false)
        }
    }

    private fun onSubtitleTrackSelectChange() {
        val id = mpv.getPropertyInt("sid")
        val sid = mpv.getPropertyInt("secondary-sid")

        updateStateData {
            it.copy(
                externalSubtitleTracks = it.externalSubtitleTracks.map { tracks ->
                    tracks.copy(
                        mainSelection = when (tracks.id) {
                            null -> -1
                            id -> 0
                            sid -> 1
                            else -> -1
                        },
                    )
                },
            )
        }
    }

    fun addAudio(uri: Uri) {
        val url = uri.toString()
        val isContentUri = url.startsWith("content://")
        val path = (if (isContentUri) uri.openContentFd(context) else url)
            ?: return
        val name = if (isContentUri) uri.getFileName(context) else null
        if (name == null) {
            mpvCommand("audio-add", path, "cached")
        } else {
            mpvCommand("audio-add", path, "cached", name)
        }
    }

    fun selectAudio(track: MpvVideoTrack, force: Boolean = false) {
        when (track) {
            is MpvVideoTrack.External -> {
                if (track.id == null) {
                    updateAudioTrackAt(track.index) {
                        it.copy(state = TrackState.Loading)
                    }
                    // AM (EXTERNAL_TRACK_ADD_FILE_GENERATION): as for subtitles
                    // above - an external audio file added to the wrong video is
                    // the same defect, heard rather than read.
                    val generation = pendingLoadGeneration
                    viewModelScope.launchIO {
                        if (!isLoadGenerationCurrent(generation)) return@launchIO
                        mpvCommand(
                            "audio-add",
                            track.data.url,
                            "auto",
                            "${MpvVideoTrack.TRACK_TITLE_TAG}=${track.index}",
                        )
                    }
                } else {
                    updateStateData { it.copy(hasLoadedAudio = true) }
                    checkFileLoaded()
                    selectAudioById(track.id, force)
                }
            }
            is MpvVideoTrack.Internal -> {
                updateStateData { it.copy(hasLoadedAudio = true) }
                checkFileLoaded()
                selectAudioById(track.data.id, force)
            }
        }
    }

    // AM (AUDIO_DESELECT_IS_EXPLICIT) -->
    /**
     * Turns the audio track off, at the user's request.
     *
     * Deselecting used to be inferred inside selectAudioById, from the requested
     * id being equal to the currently selected aid - the UI's "tap the track
     * that's already on to turn it off" expressed as a state comparison rather
     * than as intent. mpv track ids are small per-file integers that get reused,
     * so a programmatic selection could collide with a stale aid and be read as a
     * deliberate toggle: onTrackAdded() calls the selection path non-forced for
     * every external audio track, and a new track whose id matched the outgoing
     * file's aid silently muted the episode - then set audioDeselectedByUser,
     * which suppressed the self-heal that would otherwise have caught it.
     *
     * Intent now comes from the one place that has it. Every programmatic path
     * selects; only the UI can deselect.
     */
    fun deselectAudio() {
        audioDeselectedByUser = true
        pendingAudioTrackRestoreJob?.cancel()
        setPropertyBoolean("aid", false)
    }

    /**
     * What tapping an audio track in the sheet does: turn it off if it is the one
     * already playing, otherwise switch to it.
     *
     * Reads the selection from [MpvVideoTrack.selection], which is the state the
     * sheet itself rendered, rather than re-deriving it from mpv - the user acted
     * on what they saw.
     */
    fun toggleAudio(track: MpvVideoTrack) {
        if (track.selection == 0) deselectAudio() else selectAudio(track, force = true)
    }
    // <-- AM (AUDIO_DESELECT_IS_EXPLICIT)

    private fun selectAudioById(id: Int, force: Boolean) {
        // AM (AUDIO_DESELECT_IS_EXPLICIT): `force` is kept for call-site
        // compatibility but no longer gates a hidden deselect - selecting a track
        // selects it, every time. Deselecting is deselectAudio() above.
        audioDeselectedByUser = false
        setPropertyInt("aid", id)
    }

    // Tracked reactively as the freshest known-good audio track: mpv can spontaneously
    // clear it ~100-200ms after a decoder reconfig, so onAudioTrackSelectChange below
    // self-heals reactively from this value instead of timing a one-shot reapply.
    private var lastKnownAudioTrackId: Int? = null

    // Tracks the pending, debounced restore below - cancelled whenever a genuine
    // value change arrives, so a real track switch is never delayed by this.
    private var pendingAudioTrackRestoreJob: Job? = null

    // Set when the user explicitly deselects the audio track (as opposed to mpv
    // spontaneously clearing aid mid-reconfig), so the self-heal below doesn't
    // fight a deliberate "no audio" choice. Cleared as soon as any real track
    // becomes selected again.
    private var audioDeselectedByUser = false

    private fun onAudioTrackSelectChange() {
        val id = mpv.getPropertyInt("aid")
        if (id != null && id > 0) {
            lastKnownAudioTrackId = id
            audioDeselectedByUser = false
            pendingAudioTrackRestoreJob?.cancel()
        } else if (!uiData.value.isLoadingEpisode && !audioDeselectedByUser) {
            // Guarded by isLoadingEpisode so this doesn't fight genuine "no track
            // selected yet" states during an actual new episode load, and by
            // audioDeselectedByUser so it doesn't fight a deliberate deselect.
            //
            // Debounced past mpv's own documented ~100-200ms clear window (see
            // lastKnownAudioTrackId's doc comment above), and re-checks aid is
            // STILL cleared before restoring, rather than acting on the very
            // first flow emission - avoids fighting mpv's own in-flight
            // reconfigure while it's still settling.
            pendingAudioTrackRestoreJob?.cancel()
            pendingAudioTrackRestoreJob = viewModelScope.launch {
                delay(300)
                val stillCleared = (mpv.getPropertyInt("aid") ?: 0) <= 0
                if (stillCleared) {
                    lastKnownAudioTrackId?.let { savedId ->
                        if (savedId > 0) setPropertyInt("aid", savedId)
                    }
                }
            }
        }

        updateStateData {
            it.copy(
                externalAudioTracks = it.externalAudioTracks.map { tracks ->
                    tracks.copy(
                        mainSelection = when (tracks.id) {
                            null -> -1
                            id -> 0
                            else -> -1
                        },
                    )
                },
            )
        }
    }

    fun onTrackLoadedFailure(url: String) {
        val subtitleIdx = stateData.value.externalSubtitleTracks.indexOfFirst {
            it.data.url == url
        }
        if (subtitleIdx != -1) {
            updateSubtitleTrackAt(subtitleIdx) {
                it.copy(state = TrackState.Error)
            }
            updateStateData { it.copy(hasLoadedSubs = true) }
            checkFileLoaded()
        }
        val audioIdx = stateData.value.externalAudioTracks.indexOfFirst {
            it.data.url == url
        }
        if (audioIdx != -1) {
            updateAudioTrackAt(audioIdx) {
                it.copy(state = TrackState.Error)
            }
            updateStateData { it.copy(hasLoadedAudio = true) }
            checkFileLoaded()
        }
    }

    // AM (STALE_CHAPTER_INDICATOR_FIX) -->
    // currentChapter (what ChapterSlot in BottomPlayerControls actually checks)
    // was previously left to the separate "chapter" mpv property observer
    // (onChapterChanged()) to populate on every file transition. That observer
    // only fires on an actual value CHANGE as mpv tracks it, and mpv's "chapter"
    // property doesn't reliably re-transition through every file load - notably,
    // going from a chapterless episode to a chaptered one could land on the same
    // raw index mpv last held, firing nothing, leaving currentChapter stuck null.
    // This now queries mpv's "chapter" property directly, synchronously, the
    // moment the new file's chapter-list itself changes - not dependent on that
    // separate observer's timing/firing behavior at all - so it's correct
    // immediately on every transition, chaptered-to-chapterless or the reverse.
    fun onChapterListChanged(node: MPVNode) {
        // AM (CHAPTER_LIST_FILE_GENERATION): same gate as onTrackListChanged.
        // mpv's chapter-list is global to the instance, so a list reported while
        // a load is outstanding describes the OUTGOING file - installing it put
        // the previous video's chapters on the new one, which is why a chapter
        // button that should have been hidden came back on a video with no
        // chapters. The hide itself was never the problem: the state it reads
        // was. fileLoaded() reads the real list once the gate opens, so nothing
        // is lost whichever side of FILE_LOADED mpv reported it on.
        if (isLoadFileOutstanding()) return
        val chapterNodes = node.toObject<List<ChapterNode>>(json)
        updateStateData {
            it.copy(
                chapters = chapterNodes.map { chapterNode -> chapterNode.toSegment() },
                currentChapter = currentChapterFor(chapterNodes),
            )
        }
    }

    private fun currentChapterFor(chapterNodes: List<ChapterNode>): Segment? {
        if (chapterNodes.isEmpty()) return null
        val chapterIndex = mpv.getPropertyInt("chapter") ?: -1
        val chapterNode = if (chapterIndex == -1) {
            ChapterNode(time = 0.0f, "")
        } else {
            chapterNodes.getOrNull(chapterIndex) ?: return null
        }
        return chapterNode.toSegment()
    }
    // <-- AM (STALE_CHAPTER_INDICATOR_FIX)

    private data class EpisodeLoadResult(
        val hosterList: List<Hoster>?,
        val episodeTitle: String,
    )

    /** Loads an episode, returning its hoster list and title. */
    private suspend fun loadEpisode(episodeId: Long?): EpisodeLoadResult? {
        val displayAnime = stateData.value.currentAnime ?: return null

        // AM (PLAYLIST_SEARCH_SCOPE) -->
        // Resolved against the unscoped list. currentPlaylist is what plays
        // NEXT; being asked to start a specific episode is not constrained by
        // it, and refusing here returned null - which left isLoadingEpisode
        // true with nothing to clear it, so the player buffered forever on any
        // episode outside the active scope.
        val chosenEpisode = stateData.value.currentPlaylist.firstOrNull { ep -> ep.id == episodeId }
            ?: stateData.value.playlistUnscoped.firstOrNull { ep -> ep.id == episodeId }
            ?: return null
        // <-- AM (PLAYLIST_SEARCH_SCOPE)

        // AM (MERGED_SOURCES) -->
        val (anime, source) = resolveEpisodeAnimeAndSource(displayAnime, chosenEpisode) ?: return null
        updateStateData { it.copy(currentEpisodeAnime = anime, currentEpisodeSource = source) }
        // <-- AM (MERGED_SOURCES)

        setupEpisode(chosenEpisode)

        return withIOContext {
            // AM (LOAD_FAILURE_NOT_FATAL) -->
            // The result is built from THIS episode's resolved hosters, held in
            // a local first. It used to assign currentHosterList inside the try
            // and then read that field back out below, so a getHosters() throw -
            // the 404 a deleted entry's page returns - left the field holding the
            // PREVIOUS episode's list and handed it back as if it were this
            // one's. The caller saw a perfectly good hoster list, loaded it, and
            // played the previous video under this episode's slot: the duplicate
            // in the play order. The catch logged and swallowed, so nothing said
            // otherwise.
            //
            // Failure is now null, and currentHosterList is cleared with it - a
            // stale list is worse than none, since init()'s defaultResult reads
            // this field too.
            // AM (CONTENT_AGNOSTIC_SESSION) -->
            // Built once, outside the try, so the title below comes from the
            // same source that resolved the streams rather than being rebuilt
            // from displayAnime a second time - two spellings of one string
            // that nothing kept in step.
            //
            // AM (NEXT_EPISODE_PREFETCH) -->
            // The prefetched list is handed to the source rather than checked
            // around it, so "where does a stream come from" has one answer per
            // session instead of one per call site.
            // <-- AM (NEXT_EPISODE_PREFETCH)
            // AM (A_STATED_ENTRY_IS_ALREADY_RESOLVED): an entry whose listing
            // states its streams has nothing to resolve, so it takes the
            // prefetched path whether or not anything prefetched it.
            val stated = statedPrefetch(chosenEpisode, anime, source)?.first?.also { rememberResolved(it) }
            val playbackSource = librarySourceFor(
                episode = chosenEpisode,
                anime = anime,
                source = source,
                displayAnime = displayAnime,
                // AM (PREFETCH_FOLLOWS_THE_QUEUE): awaits a resolve already in
                // flight rather than starting a second copy of it beside one.
                prefetched = (stated ?: awaitPrefetchedFor(chosenEpisode.id))?.hosterList,
            )
            // <-- AM (CONTENT_AGNOSTIC_SESSION)
            val resolved = try {
                val hosters = playbackSource.resolveStreams()
                this@PlayerViewModel.episodeId = chosenEpisode.id!!
                hosters
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                logcat(LogPriority.ERROR, e) { "Failed to resolve hosters for episodeId=${chosenEpisode.id}" }
                null
            }
            currentHosterList = resolved
            // <-- AM (LOAD_FAILURE_NOT_FATAL)

            EpisodeLoadResult(
                hosterList = resolved,
                episodeTitle = playbackSource.title,
            )
        }
    }

    // AM (MERGED_SOURCES) -->
    /**
     * Resolves the real anime/source [episode] actually belongs to, given the
     * session's library entry [displayAnime]. For a normal session this is
     * just currentAnime/currentSource re-used as-is (episode.animeId already
     * equals displayAnime.id there, so no extra lookup happens); for a merged
     * session, episode.animeId points at the real child anime instead of the
     * merge parent, so this is what makes hoster/video fetching, HTTP
     * headers, thumbnail tiles, and download/local checks land on the right
     * source per episode instead of MergedSource (which never fetches
     * anything itself - see MergedSource's doc comment).
     */
    private suspend fun resolveEpisodeAnimeAndSource(displayAnime: Anime, episode: Episode): Pair<Anime, AnimeSource>? {
        val episodeAnimeId = episode.anime_id ?: return null
        if (episodeAnimeId == displayAnime.id) {
            val source = stateData.value.currentSource ?: sourceManager.getOrStub(displayAnime.source)
            return displayAnime to source
        }
        val anime = getAnime.await(episodeAnimeId) ?: return null
        val source = sourceManager.getOrStub(anime.source)
        return anime to source
    }
    // <-- AM (MERGED_SOURCES)

    fun nextEpisode(next: Boolean, autoplay: Boolean = false) {
        // AM (EXTERNAL_FOLDER_GRANT) -->
        // An external session navigates its folder, not a playlist of episodes -
        // changeEpisode() below takes an episode id it has none of. Branching
        // here keeps that function about episodes, which every other caller of it
        // is.
        if (externalSource != null) {
            nextExternal(next)
            return
        }
        // <-- AM (EXTERNAL_FOLDER_GRANT)
        // AM (CONTENT_AGNOSTIC_SESSION) -->
        // Stepping one position and asking the queue what is there, instead of
        // indexing currentPlaylist directly. keyAt() returns null for an index
        // outside the queue, which folds the old bounds check and the
        // null-episode-id check into one answer.
        val queue = playbackQueue ?: return
        val currentIndex = stateData.value.currentPlaylistIndex
        val newIndex = if (next) currentIndex + 1 else currentIndex - 1
        // AM (QUEUE_SOURCE_STEP) -->
        // Stepping BACK out of a source does not land on the previous
        // source's last episode but on the episode the user left it at. Going
        // back is "take me back to where I was", and where they were in that
        // source is a thing the queue remembers (see rememberQueueProgress);
        // its last episode is only where they were if they happened to finish
        // it. Forward is untouched: moving on through the order is exactly
        // what the next position means.
        val resolvedIndex = if (!next && leavesBlock(queue, currentIndex, newIndex)) {
            landingIndexIn(queue, newIndex, fallbackToFirst = false)
        } else {
            newIndex
        }
        val target = queue.keyAt(resolvedIndex) as? SessionKey.Library ?: return
        // <-- AM (QUEUE_SOURCE_STEP)

        changeEpisode(target.episodeId, autoplay)
        // <-- AM (CONTENT_AGNOSTIC_SESSION)
    }

    // AM (QUEUE_SOURCE_STEP) -->
    /** Whether moving from [fromIndex] to [toIndex] crosses out of a source's run. */
    private fun leavesBlock(queue: PlaybackQueue, fromIndex: Int, toIndex: Int): Boolean {
        val from = queue.blockRangeAt(fromIndex) ?: return false
        return toIndex !in from
    }

    /**
     * Where to land inside the run holding [index].
     *
     * The episode the user left that source at, when the queue remembers one
     * that is still in the run - a block refilled with a different set of
     * episodes can remember one that is no longer there, and a remembered
     * episode filtered out of the current playlist is not somewhere this can
     * land either, so both fall through to the default.
     *
     * The default differs by what asked. Jumping to a source
     * ([fallbackToFirst]) means wanting to watch it, so it starts at its
     * beginning; stepping back one position is continuing backwards through
     * the order, so it lands on the run's last item, which is the position
     * that step would have reached anyway.
     */
    private fun landingIndexIn(queue: PlaybackQueue, index: Int, fallbackToFirst: Boolean): Int {
        val range = queue.blockRangeAt(index) ?: return index
        val blockId = queue.blockAt(index)
        val remembered = blockId?.let { stateData.value.playlistBlockLastPlayed[it] }
        if (remembered != null) {
            val rememberedIndex = queue.indexOf(
                SessionKey.Library(
                    animeId = stateData.value.currentAnime?.id ?: return range.first,
                    episodeId = remembered,
                ),
            )
            if (rememberedIndex in range) return rememberedIndex
        }
        return if (fallbackToFirst) range.first else range.last
    }

    /**
     * Skips to the source before or after the one playing - the queue's own
     * grouping, so a merged entry is one source and anything queued is its
     * own.
     *
     * Lands where [landingIndexIn] says: where the user left that source, or
     * its first episode when they have not been in it. Does nothing when
     * there is no further source that way, rather than falling back to an
     * episode step - the gesture asked for a source.
     */
    fun nextSource(next: Boolean, autoplay: Boolean = false) {
        val queue = playbackQueue ?: return
        val currentIndex = stateData.value.currentPlaylistIndex
        val adjacent = queue.adjacentBlockRange(currentIndex, forward = next) ?: return
        val landing = landingIndexIn(queue, adjacent.first, fallbackToFirst = true)
        val target = queue.keyAt(landing) as? SessionKey.Library ?: return
        if (target.episodeId == stateData.value.currentEpisode?.id) return
        changeEpisode(target.episodeId, autoplay)
    }

    /** Whether a source exists before/after the one playing - for the controls. */
    fun hasAdjacentSource(next: Boolean): Boolean {
        val queue = playbackQueue ?: return false
        return queue.adjacentBlockRange(stateData.value.currentPlaylistIndex, forward = next) != null
    }
    // <-- AM (QUEUE_SOURCE_STEP)

    // AM (EPISODE_CHANGE_RACE_FIX) -->
    // Was PlayerMediaHolder's currentSkipJob, scoped to the now-deleted background
    // skip path only (BACKGROUND_SKIP_RACE_FIX). That protection never made it
    // into changeEpisode() itself, because changeEpisode() was previously only
    // ever called from foreground UI taps, naturally rate-limited by a human and
    // by the UI disabling itself while isLoadingEpisode is true - concurrent
    // overlapping calls essentially never happened in practice. Now that every
    // skip trigger (autoplay-on-EOF, external media-button presses, backgrounded
    // or not) routes through this exact function unconditionally, that assumption
    // no longer holds: a skip that hasn't finished loading (e.g. one arriving
    // while backgrounded, with the notification/PIP UI never actually blocking a
    // second one from firing) followed by another before the first completes
    // means two independent loadEpisode() calls both running loadfile() against
    // mpv, neither aware of the other, each eventually committing its own
    // episode as "current" whichever happens to finish last - confirmed
    // reproducible via: autoplay-on-EOF (or an external skip) left pending while
    // backgrounded, then Next/Previous pressed again after reopening - the first,
    // never-cancelled call's result still lands, on top of the second one's,
    // giving a predictable extra +1 (or a net-zero forward+back) beyond what was
    // actually requested. Cancelling any still-in-flight change before starting a
    // new one, at this single shared implementation, is the correct fix - not
    // re-splitting this back into two separately-guarded paths.
    private var episodeChangeJob: Job? = null
    // <-- AM (EPISODE_CHANGE_RACE_FIX)

    // AM (LOAD_FAILURE_NOT_FATAL) -->
    /**
     * Suspends until the in-flight episode/anime change has settled.
     *
     * [changeEpisode], [changeAnime] and the initial load are fire-and-forget
     * - they assign [episodeChangeJob] and return - so a caller that needs to
     * know WHAT the session ended up on has to wait for the job rather than
     * assume the request it made is what landed. Since a failed load now rolls
     * the session back, "the request" and "what is playing" are no longer the
     * same thing, and PlayerHostScreen's reconciliation bookkeeping reads the
     * real state through this instead of recording its own request as fact.
     *
     * Joining a job that a newer change has already replaced waits on the
     * newer one, which is correct: the newer change is the one that decides
     * where the session lands.
     */
    suspend fun awaitEpisodeChange() {
        episodeChangeJob?.join()
    }
    // <-- AM (LOAD_FAILURE_NOT_FATAL)

    /** Switches playback to [episodeId]; [autoPlay] indicates an automatic transition. */
    fun changeEpisode(episodeId: Long?, autoPlay: Boolean = false) {
        if (stateData.value.isCasting) {
            castManager.stopRemoteMediaClient()
            updateCastUiData { it.copy(isLoadingEpisode = true) }
        } else {
            pause()
            clearTracks()
        }

        // AM (RECENT_EPISODE_POSITIONS_PERSISTED) -->
        rememberRecentEpisodePosition()
        // <-- AM (RECENT_EPISODE_POSITIONS_PERSISTED)

        // AM (RESOLVED_EPISODES_KEPT) -->
        // The episode being left, kept as a resolve of its own. Everything the
        // instant path needs is still in state at this point and is about to be
        // cleared two lines below, which is why this is read here rather than
        // reconstructed later: the hoster list, the READY hoster states holding
        // the resolved video lists, and which video of which hoster was playing.
        //
        // Recorded under its real age, so an entry whose urls are nearly expired
        // is not handed a fresh five minutes by the act of stepping away from it.
        rememberOutgoingResolve()
        // <-- AM (RESOLVED_EPISODES_KEPT)

        updateStateData { it.copy(hosterList = emptyList()) }
        updateUiData {
            it.copy(
                sheetShown = Sheets.None,
                panelShown = Panels.None,
                isLoadingEpisode = true,
                isLoadingHosters = true,
                previousPauseState = false,
                hosterExpandedList = emptyList(),
                selectedHosterVideoIndex = Pair(-1, -1),
            )
        }
        cancelHosterVideoLinksJob()
        thumbnailTileCache.clear()
        thumbnailFetchJob?.cancel()
        lastThumbnailFetch = 0L

        // AM (EPISODE_CHANGE_RACE_FIX) -->
        // See episodeChangeJob's own doc comment just above.
        episodeChangeJob?.cancel()
        episodeChangeJob = viewModelScope.launch {
            // <-- AM (EPISODE_CHANGE_RACE_FIX)
            // AM (PLAYLIST_SEARCH_SCOPE) -->
            // Submitting a search and picking an episode is one action, so the
            // rebuild belongs in this job, before the load - not in a collector
            // racing it. Two coroutines writing playlist state during a switch
            // is how the index ended up anchored on whichever finished last.
            stateData.value.currentAnime?.let { anime ->
                if (PlaylistSearchScope.queryFor(anime.id) != stateData.value.playlistSearchQuery) {
                    setupEpisodeList(anime)
                }
            }
            // <-- AM (PLAYLIST_SEARCH_SCOPE)
            // AM (LOAD_FAILURE_NOT_FATAL) -->
            // An entry whose source has nothing left to give is stepped over
            // rather than played. Both of the old outcomes were wrong for a play
            // order: an empty hoster list raised InitialEpisodeError, whose only
            // handler finishes the legacy Activity and which nothing subscribes
            // to here at all, and a null one fell through to a bare logcat, so
            // the order simply stopped on a dead entry with no explanation.
            //
            // The walk is bounded by the playlist: each attempt advances the
            // index (loadEpisode -> setupEpisode), and it ends at the last entry.
            // Failures are counted so the user gets one message at the end of the
            // run instead of one per dead entry.
            var targetId = episodeId
            var skipped = 0

            while (true) {
                val switchMethod = loadEpisode(targetId)

                if (switchMethod == null) {
                    updateUiData { it.copy(isLoadingEpisode = false, isLoadingHosters = false) }
                    if (skipped > 0) {
                        showMessage(AMMR.strings.skipped_missing_sources, skipped)
                    } else if (stateData.value.currentAnime != null && !autoPlay) {
                        showMessage(AYMR.strings.no_next_episode)
                    }
                    return@launch
                }

                if (!switchMethod.hosterList.isNullOrEmpty()) {
                    updateUiData { it.copy(isLoadingHosters = false) }
                    if (skipped > 0) {
                        showMessage(AMMR.strings.skipped_missing_sources, skipped)
                    }
                    loadHosters(
                        hosterList = switchMethod.hosterList,
                        hosterIndex = -1,
                        videoIndex = -1,
                    )
                    if (pipEpisodeToasts) {
                        _eventFlow.emit(Event.EpisodeTitle(switchMethod.episodeTitle))
                    }
                    return@launch
                }

                skipped++
                val nextIndex = stateData.value.currentPlaylistIndex + 1
                val nextId = stateData.value.currentPlaylist.getOrNull(nextIndex)?.id
                if (nextId == null) {
                    // Nothing loaded, so no later stage will clear the episode
                    // spinner - it has to come down here or the player buffers
                    // forever on an order that has run out.
                    updateUiData { it.copy(isLoadingEpisode = false, isLoadingHosters = false) }
                    showMessage(AMMR.strings.skipped_missing_sources_none_left, skipped)
                    return@launch
                }
                targetId = nextId
            }
            // <-- AM (LOAD_FAILURE_NOT_FATAL)
        }
    }

    // AM (CROSS_ANIME_IN_PLACE_SWITCH) -->
    /**
     * Cross-anime ("playlist") counterpart of [changeEpisode]: switches this LIVE
     * session to a different anime entirely, in place - same ViewModel, same
     * player, same surface, same dummy-pip window. mpv only ever sees a new
     * loadfile, exactly like an episode change. The old teardown-and-relaunch
     * for this case (CROSS_SERIES_TEARDOWN_RELAUNCH_FIX) predates the
     * persistent-host architecture and threw away the whole session - holder,
     * pip window state, auto-enter pip registration - on every playlist switch,
     * which is also what made recents-button pip entry flaky afterward.
     *
     * Prep mirrors changeEpisode() (pause, position save, UI reset, job
     * cancel); the load itself reuses [init] wholesale - everything init does
     * per fresh session (source, trackers, episode list, hosters, user-data
     * props) is exactly the set a cross-anime switch needs. Also serves as the
     * initial load for a fresh ViewModel (currentAnime == null): routing that
     * through here too means every load this session ever performs serializes
     * through episodeChangeJob.
     */
    fun changeAnime(
        animeId: Long,
        episodeId: Long,
        hostList: String,
        hostIndex: Int,
        vidIndex: Int,
        // AM (PLAYBACK_QUEUE)
        continuesQueue: Boolean = false,
    ) {
        if (stateData.value.currentAnime?.id == animeId) {
            // Same anime is changeEpisode()'s case - never let a caller
            // route it through the heavier cross-anime path by accident.
            changeEpisode(episodeId)
            return
        }
        // AM (MERGED_SOURCES) -->
        // Different entry, but the episode ALREADY PLAYING. A merged entry and
        // its children share episodes, so opening the one that's on screen from
        // the other entry is not a content switch at all - only the surrounding
        // playlist differs. Reloading it would restart the video from the
        // resume position and drop the live position, so re-host in place
        // instead. hostList guards an explicit hoster/quality request, which
        // does need a real reload.
        if (hostList.isBlank() && stateData.value.currentEpisode?.id == episodeId) {
            episodeChangeJob?.cancel()
            episodeChangeJob = viewModelScope.launch {
                if (!rehostPlaylist(animeId)) {
                    // AM (PLAYBACK_QUEUE)
                    switchToAnime(animeId, episodeId, hostList, hostIndex, vidIndex, continuesQueue)
                }
            }
            return
        }
        episodeChangeJob?.cancel()
        episodeChangeJob = viewModelScope.launch {
            // AM (PLAYBACK_QUEUE)
            switchToAnime(animeId, episodeId, hostList, hostIndex, vidIndex, continuesQueue)
        }
    }

    /**
     * The original body of [changeAnime] - a genuine cross-anime switch, which
     * always reloads the episode. Extracted so [changeAnime] can fall back to
     * it from inside episodeChangeJob when [rehostPlaylist] turns out not to
     * apply, without re-entering changeAnime() and cancelling the very job it
     * is running on.
     */
    private suspend fun switchToAnime(
        animeId: Long,
        episodeId: Long,
        hostList: String,
        hostIndex: Int,
        vidIndex: Int,
        // AM (PLAYBACK_QUEUE)
        continuesQueue: Boolean = false,
    ) {
        // <-- AM (MERGED_SOURCES)
        // AM (LOAD_FAILURE_NOT_FATAL) -->
        // Taken before the teardown below, while the state still describes what is
        // actually loaded in mpv.
        val snapshot = captureSession()
        val hadLiveSession = stateData.value.currentVideo != null
        // <-- AM (LOAD_FAILURE_NOT_FATAL)

        if (stateData.value.isCasting) {
            castManager.stopRemoteMediaClient()
            updateCastUiData { it.copy(isLoadingEpisode = true) }
        } else {
            pause()
            clearTracks()
        }

        rememberRecentEpisodePosition()

        // AM (NEXT_EPISODE_PREFETCH) -->
        // The playlist itself is about to be replaced, so any prefetched "next"
        // belongs to a playlist that no longer applies.
        clearPrefetch()
        // <-- AM (NEXT_EPISODE_PREFETCH)
        // AM (PREPARED_EPISODE_SWITCH): and so do the episodes held open for it.
        dropRetainedInstances()

        updateStateData { it.copy(hosterList = emptyList()) }
        updateUiData {
            it.copy(
                sheetShown = Sheets.None,
                panelShown = Panels.None,
                isLoadingEpisode = true,
                isLoadingHosters = true,
                previousPauseState = false,
                hosterExpandedList = emptyList(),
                selectedHosterVideoIndex = Pair(-1, -1),
            )
        }
        cancelHosterVideoLinksJob()
        thumbnailTileCache.clear()
        thumbnailFetchJob?.cancel()
        lastThumbnailFetch = 0L

        // AM (MERGED_SOURCES) -->
        // episodeChangeJob is now owned by changeAnime()/the caller - this runs
        // inside it rather than starting its own.
        val (initResult, loadResult) = init(
            animeId = animeId,
            initialEpisodeId = episodeId,
            hostList = hostList,
            hostIndex = hostIndex,
            vidIndex = vidIndex,
            // AM (PLAYBACK_QUEUE)
            continuesQueue = continuesQueue,
        )
        logcat(LogPriority.INFO) {
            "CROSS_ANIME_IN_PLACE_SWITCH init() returned initResult=$initResult loadResult=$loadResult"
        }

        // AM (LOAD_FAILURE_NOT_FATAL) -->
        // loadResult used to be logged and then ignored, so a failed init fell
        // through into loadHosters() anyway. That is wrong twice over: the empty
        // list makes loadHosters() raise "No available videos", which both hides
        // the real reason (a 404 from a deleted entry's page, say) and used to
        // crash the process on its way out - and on the other branch, init()'s
        // defaultResult carries the PREVIOUS anime's hoster list, which would have
        // been loaded under the new anime's state.
        val failure: Throwable? = loadResult.exceptionOrNull()
            ?: if (loadResult.getOrDefault(false)) null else IllegalStateException("Unknown error")
        if (failure != null) {
            if (hadLiveSession) {
                restoreSession(snapshot)
            } else {
                updateUiData { it.copy(isLoadingEpisode = false, isLoadingHosters = false) }
            }
            reportLoadFailure(failure)
            return
        }
        // <-- AM (LOAD_FAILURE_NOT_FATAL)

        updateUiData { it.copy(isLoadingHosters = false) }
        loadHosters(
            hosterList = initResult.hosterList ?: emptyList(),
            hosterIndex = initResult.videoIndex.first,
            videoIndex = initResult.videoIndex.second,
        )
        // <-- AM (MERGED_SOURCES)
    }
    // <-- AM (CROSS_ANIME_IN_PLACE_SWITCH)

    // AM (MERGED_SOURCES) -->
    /**
     * Moves the live session under a different library entry WITHOUT touching
     * playback: same player, same loaded file, same position, same
     * currentEpisodeAnime/currentEpisodeSource (the episode's real owner hasn't
     * changed - only the entry it's being browsed through has). Rebuilds the
     * playlist so next/previous, the seekbar's episode context and the entry's
     * own filters/sort come from the new host, and repoints everything scoped
     * to the library entry - trackers, skip-intro length, incognito, the mpv
     * user-data props - at it.
     *
     * Returns false without mutating anything if [animeId] can't host the
     * current episode, so the caller can fall back to a real switch. The one
     * post-mutation false is a genuine invariant break (setupEpisodeList
     * guarantees the selected episode is in the list it builds); falling back
     * there is still correct, since switchToAnime() overwrites all of it.
     */
    private suspend fun rehostPlaylist(animeId: Long): Boolean {
        val currentEpisodeId = stateData.value.currentEpisode?.id ?: return false
        val anime = getAnime.await(animeId) ?: return false
        sourceManager.isInitialized.first { it }

        val canHost = getEpisodeOrder.await(anime).any { it.id == currentEpisodeId }
        if (!canHost) return false

        val source = sourceManager.getOrStub(anime.source)
        val incognito = getIncognitoState.await(anime.source)
        updateStateData { it.copy(currentAnime = anime, currentSource = source, incognitoMode = incognito) }
        updateUiData { it.copy(animeTitle = anime.title) }
        episodeId = currentEpisodeId

        setupTrackers(anime.id)
        setupEpisodeList(anime)

        val episode = stateData.value.currentPlaylist.firstOrNull { it.id == currentEpisodeId }
        if (episode == null) {
            logcat(LogPriority.ERROR) {
                "MERGED_SOURCES rehostPlaylist lost episode=$currentEpisodeId in anime=$animeId playlist"
            }
            return false
        }
        setupEpisode(episode)

        val skipIntroLength = getAnimeSkipIntroLength()
        updateCastUiData { it.copy(skipIntroLength = skipIntroLength.toLong()) }
        val parentTitle = anime.parentId?.let { getAnime.await(it)?.title } ?: ""
        setPropertyString("user-data/current-anime/anime-title", anime.title)
        setPropertyString("user-data/current-anime/parent-title", parentTitle)
        setPropertyInt("user-data/current-anime/intro-length", skipIntroLength)
        setPropertyString(
            "user-data/current-anime/category",
            getCategories.await(anime.id).joinToString { it.name },
        )
        return true
    }
    // <-- AM (MERGED_SOURCES)

    // === Controls ===

    fun onKey(keyEvent: KeyEvent): Boolean {
        return player.onKey(keyEvent)
    }

    fun updateHasPip(value: Boolean) {
        updateStateData { it.copy(isPipAvailable = value) }
    }

    // AM (PIP_AUTOENTER_DURING_LOAD_FIX) -->
    /**
     * The pause state a PiP auto-enter registration should read.
     *
     * During a load, playbackData.paused is true for no reason other than
     * loadVideo()'s freeze - it says nothing about what playback will do once
     * the file arrives. The reactive setPictureInPictureParams() push on every
     * pause change therefore registers setAutoEnterEnabled(false) for the
     * whole load/buffer window, and the OS's auto-enter (the only path a
     * Recents press has) reads exactly that stale registration: PiP cannot be
     * entered until the load finishes. previousPauseState is the answer
     * checkFileLoaded() will apply, so it - not the transient freeze - is the
     * intent to register.
     */
    fun pauseStateForPipRegistration(): Boolean {
        val ui = uiData.value
        return if (ui.isLoadingEpisode) {
            ui.previousPauseState ?: playbackData.value.paused
        } else {
            playbackData.value.paused
        }
    }
    // <-- AM (PIP_AUTOENTER_DURING_LOAD_FIX)

    // AM (UNIFIED_CAST_PLAY_PAUSE) -->
    // Was two separate paths: this ViewModel's pause()/unpause()/pauseUnpause()
    // touched mpv only, while the CastScreen play/pause button dispatched
    // CastManagerEvent.PlayPause straight to CastManager, bypassing the
    // ViewModel entirely (see PlayerScreen's onCastManagerEvent wiring). Since
    // the unified MediaSession.Callback (buildMediaSessionCallback() above)
    // calls these same three functions regardless of whether an Activity/UI is
    // attached, that meant a backgrounded play/pause command while casting hit
    // local mpv instead of the actual cast session - the two states silently
    // desynced and the TV never responded. These now branch on isCasting and
    // are the single path either caller (MediaSession callback or CastScreen's
    // button, see PlayerScreen.kt) goes through - CastManager.handleCastManagerEvent
    // is only ever invoked from here for play/pause now.
    //
    // CastManagerEvent.PlayPause is toggle-only (it reads castState.value.playing
    // itself), so pause()/unpause() guard on the current playing state before
    // firing it, to preserve their explicit (not toggle) semantics and stay
    // idempotent - onPlay()/onPause() above call these directly, not
    // pauseUnpause().
    fun pauseUnpause() {
        if (stateData.value.isCasting) {
            castManager.handleCastManagerEvent(CastManagerEvent.PlayPause)
            return
        }
        // AM (EOF_REPLAY_NO_RELOAD) -->
        if (restartIfAtEof()) return
        // <-- AM (EOF_REPLAY_NO_RELOAD)
        mpvCommand("cycle", "pause")
    }

    // AM (EOF_REPLAY_NO_RELOAD) -->
    /**
     * Handles a play request made while playback is sitting at EOF - the last
     * episode in a playlist finishing is the common way to get there, since nothing
     * advances past it.
     *
     * The file is STILL LOADED at that point (keep-open=yes), so playing it again is
     * a seek, never a reload: no changeEpisode(), no loadEpisode(), no hoster
     * re-resolution. It also can't be left to the plain `cycle pause` below, because
     * mpv's own handle_keep_open() re-pauses immediately at EOF unless the position
     * actually moves first - so an unpause alone visibly does nothing.
     *
     * Returns true when it handled the request.
     */
    private fun restartIfAtEof(): Boolean {
        if (player.isReleased) return false
        // AM (ONE_ENTRY_RULE): for a pair, the end is the entry's, not this
        // instance's - for one whose audio is longer, the video is part way
        // through a lap when the entry ends, so its own eof-reached was false
        // and replaying a finished pair did nothing.
        if (clipPlayback.isSplit) {
            if (!clipPlayback.entryEnded) return false
            clipPlayback.seekTo(0f)
        } else {
            if (mpv.getPropertyBoolean("eof-reached") != true) return false
            mpvCommand("seek", "0", "absolute")
        }
        setPropertyBoolean("pause", false)
        updatePlaybackData { it.copy(paused = false, position = 0) }
        return true
    }
    // <-- AM (EOF_REPLAY_NO_RELOAD)
    fun pause() {
        pauseInternal()
        // AM (PAUSE_DURING_LOAD_WINS) -->
        recordPauseIntentDuringLoad(shouldPause = true)
        // <-- AM (PAUSE_DURING_LOAD_WINS)
    }

    // AM (PAUSE_DURING_LOAD_WINS) -->
    /**
     * Pauses without expressing an intent about what should happen after the
     * current load - for loadVideo()'s own freeze, which pauses precisely BECAUSE
     * a load is starting. Routing that through pause() would have it record
     * "paused" as the post-load answer and leave every episode paused on arrival.
     */
    // AM (PERSIST_ON_CADENCE) -->
    // Every pause routes through here, including the freeze before a load and the
    // one before PIP entry, so persisting on it covers the moments where the app is
    // most likely to be killed next.
    // <-- AM (PERSIST_ON_CADENCE)
    private fun pauseInternal() {
        if (stateData.value.isCasting) {
            if (castManager.castState.value.playing) {
                castManager.handleCastManagerEvent(CastManagerEvent.PlayPause)
            }
            return
        }
        setPropertyBoolean("pause", true)

        // PiP needs the state immediately
        updatePlaybackData { it.copy(paused = true) }

        // AM (PERSIST_ON_CADENCE) -->
        // AM (IDLE_SESSION_COST_FIX) -->
        // Was persistPositionNow() here. Moved to PlayerMediaHolder's PauseChanged
        // observer, which sees every pause rather than only the ones routed through
        // this function - see that observer's own note. Leaving it here as well would
        // mean two writes for every pause that does come through here, with the holder
        // covering the rest, which is exactly the kind of split-writer arrangement
        // HOLDER_PAUSE_STATE_SYNC_FIX and MEDIASESSION_SINGLE_WRITER_FIX removed
        // elsewhere in this flow.
        // <-- AM (IDLE_SESSION_COST_FIX)
        // <-- AM (PERSIST_ON_CADENCE)
    }
    // <-- AM (PAUSE_DURING_LOAD_WINS)

    // AM (PAUSE_DURING_LOAD_WINS) -->
    /**
     * Keeps [PlayerUiData.previousPauseState] in step with the most recent
     * explicitly expressed intent while a load is in flight.
     *
     * That field is not a record of the past - it is the answer to "what should the
     * pause state be once this file finishes loading", captured when the load
     * starts and applied by [checkFileLoaded]. Nothing updated it afterwards, so a
     * pause arriving DURING the load wrote through to mpv and was then undone the
     * moment the file loaded and the stale pre-load answer was applied. Dismissing
     * a video before it had loaded therefore started it playing.
     *
     * Updating the slot is the fix rather than ordering the two events: whoever
     * expressed an intent last is the one the load should honour, whenever it
     * happens to finish.
     */
    private fun recordPauseIntentDuringLoad(shouldPause: Boolean) {
        if (!uiData.value.isLoadingEpisode) return
        updateUiData { it.copy(previousPauseState = shouldPause) }
    }
    // <-- AM (PAUSE_DURING_LOAD_WINS)
    fun unpause() {
        if (stateData.value.isCasting) {
            if (!castManager.castState.value.playing) {
                castManager.handleCastManagerEvent(CastManagerEvent.PlayPause)
            }
            return
        }
        // AM (EOF_REPLAY_NO_RELOAD) -->
        // Every non-toggle play entry point lands here - the PIP play action, the
        // MediaSession callback, the dummy-pip button - so the EOF case has to be
        // handled here too, not just in pauseUnpause() above.
        if (restartIfAtEof()) return
        // <-- AM (EOF_REPLAY_NO_RELOAD)
        setPropertyBoolean("pause", false)
        updatePlaybackData { it.copy(paused = false) }

        // AM (PAUSE_DURING_LOAD_WINS) -->
        // Symmetric: hitting play while a file is still loading should survive the
        // load too, not be reverted to a pre-load paused snapshot.
        recordPauseIntentDuringLoad(shouldPause = false)
        // <-- AM (PAUSE_DURING_LOAD_WINS)
    }
    // <-- AM (UNIFIED_CAST_PLAY_PAUSE)

    // AM (MEDIA_SESSION_FALLBACK_CALLBACK) -->
    /**
     * Re-syncs [playbackData]'s paused flag from mpv's actual property. Called once from
     * PlayerActivity.onServiceConnected() right after (re)binding to the Service-owned
     * player - mpv is the only reliable source of truth at that point, since play/pause
     * may have been driven by PlayerMediaHolder's fallback MediaSession callback (see
     * PlayerMediaHolder.setPaused) while this Activity/ViewModel didn't exist to keep its
     * own playbackData in sync. Without this, a freshly constructed ViewModel's default
     * paused state could silently disagree with what mpv is actually doing.
     */
    fun reconcilePausedFromPlayer() {
        val actuallyPaused = mpv.getPropertyBoolean("pause") ?: return
        updatePlaybackData { it.copy(paused = actuallyPaused) }
    }
    // <-- AM (MEDIA_SESSION_FALLBACK_CALLBACK)

    // AM (STREAMING_PLAYBACK_SIGNAL) -->
    /**
     * Publishes whether this session is currently pulling media off the network,
     * so the downloader can yield to it (see Downloader's launchDownloaderJob).
     *
     * A local file is a path, a content:// or a file:// URI; everything else -
     * including a source's own localhost HTTP server, which proxies a remote
     * fetch - is network traffic competing with whatever the downloader is doing.
     */
    private fun publishStreamingPlaybackState() {
        PlayerMediaHolder.setStreamingPlaybackActive(
            !isLocalUrl(stateData.value.currentVideo?.videoUrl) && !playbackData.value.paused,
        )
        // AM (ONE_FILL_RULE): the fill is published as null while nothing is
        // streaming, so it has to be worked out again when that changes. It
        // was only recomputed when the cache moved, and a buffer that has
        // stopped moving - paused, or holding its file whole - kept whatever
        // it last said while playing: a pause left downloads capped at a
        // level computed for playback that was no longer running.
        publishBufferSignals()
    }

    /**
     * Whether this url is read off the device rather than pulled over the
     * network. Null counts as local: nothing is being streamed.
     *
     * AM (LOCAL_NEEDS_NO_CACHE): extracted from the call above so the prepared
     * switch can ask the same question - see its readiness condition.
     */
    private fun isLocalUrl(url: String?): Boolean =
        url == null ||
            url.startsWith("/") ||
            url.startsWith("content://") ||
            url.startsWith("file://")
    // <-- AM (STREAMING_PLAYBACK_SIGNAL)

    fun showControls() {
        val currentUi = uiData.value
        if (currentUi.sheetShown != Sheets.None ||
            currentUi.panelShown != Panels.None ||
            currentUi.dialogShown != Dialogs.None
        ) {
            return
        }
        updateUiData {
            it.copy(
                controlsShown = true,
            )
        }
    }

    fun hideControls() {
        updateUiData {
            it.copy(
                controlsShown = false,
            )
        }
    }

    // AM (SYSTEM_BARS_DERIVED_FROM_CONTROLS) -->
    // statusBarShown no longer exists as independent state. Every past
    // "player controls visible but system bars not" (and vice versa) bug
    // - reopen-from-notification stuck bars, dummy-pip expand leaving
    // bars up, paused-playback timers hiding bars under visible controls
    // - traced back to some caller setting the two separately and a
    // later transition only fixing one of them. Bar visibility is now
    // DERIVED at the single place that applies it (PlayerScreen's
    // SystemBarOverlay): bars show iff (controlsShown && the
    // showSystemStatusBar preference) OR the dummy pip is up (it floats
    // over ordinary app UI, which always has bars). This function keeps
    // the controls-half for the dummy-pip paths; the bars half needs no
    // write at all anymore.
    // <-- AM (SYSTEM_BARS_DERIVED_FROM_CONTROLS)

    fun hideSeekBar() {
        updateUiData { it.copy(seekBarShown = false) }
    }

    fun showSeekBar() {
        if (uiData.value.sheetShown != Sheets.None) return
        updateUiData { it.copy(seekBarShown = true) }
    }

    fun toggleDurationTimer() {
        val newValue = !uiData.value.invertDuration
        playerPreferences.invertDuration.set(newValue)
        updateUiData { it.copy(invertDuration = newValue) }
        updateCastUiData { it.copy(invertDurationTimer = newValue) }
    }

    fun dismissSheet() {
        updateUiData { it.copy(dismissSheet = true) }
    }

    private fun resetDismissSheet() {
        updateUiData { it.copy(dismissSheet = false) }
    }

    fun setSheet(sheet: Sheets) {
        updateUiData { it.copy(sheetShown = sheet) }
        if (sheet == Sheets.None) {
            resetDismissSheet()
            showControls()
        } else {
            hideControls()
            updateUiData {
                it.copy(
                    panelShown = Panels.None,
                    dialogShown = Dialogs.None,
                )
            }
        }
    }

    fun setPanel(panel: Panels) {
        updateUiData { it.copy(panelShown = panel) }
        if (panel == Panels.None) {
            showControls()
        } else {
            hideControls()
            updateUiData {
                it.copy(
                    sheetShown = Sheets.None,
                    dialogShown = Dialogs.None,
                )
            }
        }
    }

    fun setDialog(dialog: Dialogs) {
        updateUiData { it.copy(dialogShown = dialog) }
        if (dialog == Dialogs.None) {
            showControls()
        } else {
            hideControls()
            updateUiData {
                it.copy(
                    sheetShown = Sheets.None,
                    panelShown = Panels.None,
                )
            }
        }
    }

    fun changeBrightnessTo(brightness: Float) {
        updatePlaybackData { it.copy(currentBrightness = brightness.coerceIn(MIN_BRIGHTNESS, MAX_BRIGHTNESS)) }
    }

    fun displayBrightnessSlider(show: Boolean) {
        updateUiData { it.copy(isBrightnessSliderShown = show) }
    }

    // AM (SYSTEM_VOLUME_PANEL) -->
    // Volume keys are routed per-surface in MainActivity/PlayerActivity
    // onKeyDown: dummy pip uses adjustStreamVolume(FLAG_SHOW_UI) (no
    // in-player slider exists there); casting falls through to the OS
    // (the system panel drives the CAST DEVICE's volume via the active
    // media route; adjusting the phone's stream volume mid-cast changes
    // nothing audible); fullscreen keeps the custom slider, the only UI
    // that can represent mpv's volume boost past 100%.
    // <-- AM (SYSTEM_VOLUME_PANEL)

    // Keys handled via adjustStreamVolume() (dummy pip) bypass
    // changeVolumeTo(), so the app's own copy of the volume (slider
    // state, persisted restore value) would go stale without this re-read.
    fun syncVolumeFromSystem() {
        val volume = audioManager.getVolume()
        playerPreferences.playerVolumeValue.set(volume)
        updatePlaybackData { it.copy(currentVolume = volume) }
    }

    fun changeVolumeBy(change: Int) {
        val mpvVolume = mpv.getPropertyInt("volume")
        if ((stateData.value.volumeBoostCap ?: audioPreferences.volumeBoostCap.get()) > 0 &&
            playbackData.value.currentVolume == maxVolume
        ) {
            if (mpvVolume == 100 && change < 0) changeVolumeTo(playbackData.value.currentVolume + change)

            val finalMPVVolume = (mpvVolume?.plus(change))?.coerceAtLeast(100) ?: 100
            if (finalMPVVolume in
                100..(stateData.value.volumeBoostCap ?: audioPreferences.volumeBoostCap.get()) + 100
            ) {
                changeMPVVolumeTo(finalMPVVolume)
                return
            }
        }
        changeVolumeTo(playbackData.value.currentVolume + change)
    }

    fun setVolumeTo(volume: Int) {
        updatePlaybackData { it.copy(currentVolume = volume) }
    }

    fun changeVolumeTo(volume: Int) {
        val newVolume = volume.coerceIn(0..maxVolume)
        audioManager.setVolume(newVolume)
        playerPreferences.playerVolumeValue.set(newVolume)
        updatePlaybackData { it.copy(currentVolume = newVolume) }
    }

    fun changeMPVVolumeTo(volume: Int) {
        setPropertyInt("volume", volume)
    }

    fun displayVolumeSlider(show: Boolean) {
        updateUiData { it.copy(isVolumeSliderShown = show) }
    }

    // AM (ASPECT_OVERRIDE_PICKER): two states, not three - Stretch is no longer a
    // viewing mode. Still here because gestures and custom buttons bind to it.
    private fun cycleAspectRatio() {
        val newAspectRatio = if (playerPreferences.aspectState.get() == VideoAspect.Crop) {
            VideoAspect.Fit
        } else {
            VideoAspect.Crop
        }

        setAspectRatio(newAspectRatio)
    }

    // AM (PINCH_ZOOM) -->
    /**
     * The zoom and pan the player's graphicsLayer applies.
     *
     * The state machine itself is [VideoZoomState], shared with the scroller's
     * expanded view; everything below forwards to it so that no call site had
     * to learn where it moved. What stays here is the one part that is the
     * player's own: clearing mpv's transform, which this zoom never writes but
     * an older build did.
     */
    val videoZoomState = VideoZoomState { update -> updateUiData { it.copy(playerUpdate = update) } }

    val videoZoom get() = videoZoomState.videoZoom
    val videoPan get() = videoZoomState.videoPan
    val layerZoom get() = videoZoomState.layerZoom
    val layerPanX get() = videoZoomState.layerPanX
    val layerPanY get() = videoZoomState.layerPanY
    val settleTarget get() = videoZoomState.settleTarget
    val settleToken get() = videoZoomState.settleToken
    val pendingZoomDetent get() = videoZoomState.pendingZoomDetent

    fun setVideoCoverage(coverX: Float, coverY: Float) = videoZoomState.setVideoCoverage(coverX, coverY)

    fun setLayerTransform(zoom: Float, panX: Float, panY: Float) =
        videoZoomState.setLayerTransform(zoom, panX, panY)

    fun transformVideoBy(scaleFactor: Float = 1f, deltaXFraction: Float = 0f, deltaYFraction: Float = 0f) =
        videoZoomState.transformVideoBy(scaleFactor, deltaXFraction, deltaYFraction)

    fun settleVideoZoom(): Boolean = videoZoomState.settleVideoZoom()

    fun onZoomSettled() = videoZoomState.onZoomSettled()

    /**
     * Back to 1x, unpanned. The zoom is session state rather than per-file, so
     * without this it would outlive the episode it was applied to.
     */
    fun resetVideoZoom() {
        videoZoomState.reset()
        // Clears anything an earlier build left on mpv's own transform; the zoom
        // itself never writes these.
        setPropertyDouble("video-zoom", 0.0)
        setPropertyDouble("video-pan-x", 0.0)
        setPropertyDouble("video-pan-y", 0.0)
    }
    // <-- AM (PINCH_ZOOM)

    fun setAspectRatio(aspect: VideoAspect, showConfirmation: Boolean = true) {
        // AM (PINCH_ZOOM): a new aspect mode redraws the fitted video, so the
        // coverage the pan limits are built on no longer describes it.
        resetVideoZoom()

        // AM (ASPECT_OVERRIDE_PICKER) -->
        // Stretch is retired. Anyone whose stored preference still says so is moved
        // to the equivalent pair - fit the picture, override the ratio to the
        // screen's - once, here, rather than through a store migration, because this
        // is the one place the value is ever applied.
        @Suppress("DEPRECATION")
        if (aspect == VideoAspect.Stretch) {
            playerPreferences.aspectOverride.set(VideoAspectOverride.Screen)
            setAspectRatio(VideoAspect.Fit, showConfirmation)
            return
        }

        val pan = if (aspect == VideoAspect.Crop) 1.0 else 0.0
        setPropertyDouble("panscan", pan)
        playerPreferences.aspectState.set(aspect)
        applyAspectOverride(playerPreferences.aspectOverride.get())
        // <-- AM (ASPECT_OVERRIDE_PICKER)
        if (showConfirmation) {
            updateUiData { it.copy(playerUpdate = PlayerUpdates.AspectRatio(aspect)) }
        }
    }

    // AM (ASPECT_OVERRIDE_PICKER) -->
    /**
     * Imposes a display aspect ratio on the video, for files tagged wrong. Separate
     * from [setAspectRatio] on purpose: how the picture fits the screen and what
     * shape the picture actually is are different questions, and conflating them is
     * what made the old Stretch mode a repair tool disguised as a viewing mode.
     */
    fun setAspectOverride(override: VideoAspectOverride, showConfirmation: Boolean = true) {
        playerPreferences.aspectOverride.set(override)
        applyAspectOverride(override)
        if (showConfirmation) {
            updateUiData { it.copy(playerUpdate = PlayerUpdates.ShowTextResource(override.titleRes)) }
        }
    }

    private fun applyAspectOverride(override: VideoAspectOverride) {
        // -1 hands the decision back to the file, which is mpv's own default.
        val ratio = when {
            override.useScreen -> screenAspectRatio
            else -> override.ratio ?: -1.0
        }
        setPropertyDouble("video-aspect-override", ratio)
    }
    // <-- AM (ASPECT_OVERRIDE_PICKER)

    private fun setSpeed(value: Float) {
        setPropertyFloat("speed", value)
        playerPreferences.playerSpeed.set(value)
    }

    private fun setAutoPlay(value: Boolean) {
        val textRes = if (value) {
            AYMR.strings.enable_auto_play
        } else {
            AYMR.strings.disable_auto_play
        }
        updateUiData { it.copy(playerUpdate = PlayerUpdates.ShowTextResource(textRes)) }
        playerPreferences.autoplayEnabled.set(value)
        setPropertyString("user-data/aniyomi/auto_play", value.toString())
    }

    // === Custom buttons ===

    fun executeButton(button: CustomButton) {
        mpvCommand("script-message", "call_button_${button.id}")
    }

    fun executeLongPressButton(button: CustomButton) {
        mpvCommand("script-message", "call_button_${button.id}_long")
    }

    fun executeButton(button: CustomButton, input: ControlInput) {
        val suffix = when (input) {
            ControlInput.Tap -> ""
            ControlInput.DoubleTap -> "_double"
            ControlInput.LongPress -> "_long"
        }
        mpvCommand("script-message", "call_button_${button.id}$suffix")
    }

    fun setPrimaryCustomButtonTitle(button: CustomButton) {
        updateUiData { it.copy(primaryButtonTitle = button.name) }
    }

    fun handleLuaInvocation(property: String, value: String) {
        val data = value
            .removePrefix("\"")
            .removeSuffix("\"")
            .ifEmpty { return }

        when (property.substringAfterLast("/")) {
            "control_action" -> ControlAction.fromKey(data)?.let(::dispatch)
            "show_text" -> updateUiData { it.copy(playerUpdate = PlayerUpdates.ShowText(data)) }
            "toggle_ui" -> {
                when (data) {
                    "show" -> showControls()
                    "toggle" -> if (uiData.value.controlsShown) hideControls() else showControls()
                    "hide" -> {
                        updateUiData {
                            it.copy(
                                sheetShown = Sheets.None,
                                panelShown = Panels.None,
                                dialogShown = Dialogs.None,
                            )
                        }
                        hideControls()
                    }
                }
            }
            "show_panel" -> {
                when (data) {
                    "subtitle_settings" -> setPanel(Panels.SubtitleSettings)
                    "subtitle_delay" -> setPanel(Panels.SubtitleDelay)
                    "audio_delay" -> setPanel(Panels.AudioDelay)
                    "video_filters" -> setPanel(Panels.VideoFilters)
                }
            }
            "set_button_title" -> {
                updateUiData { it.copy(primaryButtonTitle = data) }
            }
            "set_button_toggle" -> {
                val id = data.substringBefore(':').toLongOrNull()
                val checked = data.substringAfter(':', "").toBooleanStrictOrNull()
                if (id != null && checked != null) {
                    updateUiData { it.copy(customToggleStates = it.customToggleStates + (id to checked)) }
                }
            }
            "reset_button_title" -> {
                uiData.value.customButtons.firstOrNull { it.isFavorite }?.let {
                    setPrimaryCustomButtonTitle(it)
                }
            }
            "switch_episode" -> {
                when (data) {
                    "n" -> nextEpisode(next = true)
                    "p" -> nextEpisode(next = false)
                }
            }
            "launch_int_picker" -> {
                val (title, nameFormat, start, stop, step, pickerProperty) = data.split("|")
                val defaultValue = mpv.getPropertyInt(pickerProperty)!!
                setDialog(
                    Dialogs.IntegerPicker(
                        defaultValue = defaultValue,
                        minValue = start.toInt(),
                        maxValue = stop.toInt(),
                        step = step.toInt(),
                        nameFormat = nameFormat,
                        title = title,
                        onChange = { setPropertyInt(pickerProperty, it) },
                        onDismissRequest = { setDialog(Dialogs.None) },
                    ),
                )
            }
            "show_seek_text" -> {
                val (forward, text) = data.split("|", limit = 2)
                showSeekText(forward == "true", text)
            }
            "pause" -> {
                when (data) {
                    "pause" -> pause()
                    "unpause" -> unpause()
                    "pauseunpause" -> pauseUnpause()
                }
            }
            "seek_to_with_text" -> {
                val (seekValue, text) = data.split("|", limit = 2)
                seekToWithText(seekValue.toInt(), text)
            }
            "seek_by_with_text" -> {
                val (seekValue, text) = data.split("|", limit = 2)
                seekByWithText(seekValue.toInt(), text)
            }
            "seek_by" -> seekByWithText(data.toInt(), null)
            "seek_to" -> seekToWithText(data.toInt(), null)
            "toggle_button" -> {
                fun showButton() {
                    if (uiData.value.primaryButton == null) {
                        updateUiData {
                            it.copy(
                                primaryButton = it.customButtons.firstOrNull { it.isFavorite },
                            )
                        }
                    }
                }

                when (data) {
                    "show" -> showButton()
                    "hide" -> updateUiData { it.copy(primaryButton = null) }
                    "toggle" -> if (uiData.value.primaryButton == null) {
                        showButton()
                    } else {
                        updateUiData { it.copy(primaryButton = null) }
                    }
                }
            }
            "software_keyboard" -> {
                viewModelScope.launch {
                    when (data) {
                        "show" -> _eventFlow.emit(Event.SetKeyboard(true))
                        "hide" -> _eventFlow.emit(Event.SetKeyboard(false))
                        "toggle" -> _eventFlow.emit(Event.ToggleKeyboard)
                    }
                }
            }
        }

        setPropertyString(property, "")
    }

    private operator fun <T> List<T>.component6(): T = get(5)

    // === Seeking ===

    fun updateGestureSeekAmount(value: Pair<Int, Int>?) {
        updatePlaybackData { it.copy(gestureSeekAmount = value, isGestureSeeking = value != null) }
    }

    fun updateIsSeeking(value: Boolean) {
        updatePlaybackData { it.copy(isSeeking = value) }
        if (!value) {
            updatePlaybackData { it.copy(thumbnailImage = null) }
        }
    }

    fun updateSeekAmount(amount: Int) {
        updatePlaybackData { it.copy(doubleTapSeekAmount = amount) }
    }

    fun updateSeekText(value: String?) {
        updatePlaybackData { it.copy(seekText = value) }
    }

    // AM (CONTROL_BINDINGS) -->
    /**
     * Runs whatever is bound to [anchor] for [input].
     *
     * One dispatcher rather than a handler per slot: the slots are about to become
     * user-ordered, so a function that knows which position it belongs to cannot
     * survive. Direction lives on the action, which is why there is no longer a
     * left/right distinction here.
     *
     * Note this now honours bindings the old per-slot handlers silently dropped - a
     * double tap bound to Screenshot, for instance, used to do nothing at all.
     */
    fun handleControl(anchor: ControlAnchor, input: ControlInput) {
        dispatch(controlLayout.value.action(anchor, input))
    }

    private fun dispatch(action: ControlAction) {
        when (action) {
            ControlAction.None -> Unit
            ControlAction.PlayPause -> pauseUnpause()
            ControlAction.SeekBackward -> leftSeek()
            ControlAction.SeekForward -> rightSeek()
            ControlAction.PreviousEpisode -> nextEpisode(next = false)
            ControlAction.NextEpisode -> nextEpisode(next = true)
            ControlAction.PreviousSource -> nextSource(next = false)
            ControlAction.NextSource -> nextSource(next = true)
            ControlAction.Screenshot -> {
                pause()
                setSheet(Sheets.Screenshot)
            }
            ControlAction.Lock -> updateUiData { it.copy(isControlsLocked = true) }
            ControlAction.CycleRotation -> cycleRotations()
            ControlAction.PlaybackSpeed -> setSheet(Sheets.PlaybackSpeed)
            ControlAction.Chapters -> setSheet(Sheets.Chapters)
            ControlAction.PictureInPicture -> viewModelScope.launch { _eventFlow.emit(Event.EnterPip) }
            ControlAction.AspectRatio -> setSheet(Sheets.Aspect)
            ControlAction.Cast -> Unit
            ControlAction.ToggleAutoPlay -> setAutoPlay(!playerPreferences.autoplayEnabled.get())
            // AM (A_LOOPING_IS_THE_USERS_CALL)
            ControlAction.ToggleLoop -> toggleLoop()
            ControlAction.SubtitleTracks -> setSheet(Sheets.SubtitleTracks)
            ControlAction.SubtitleSettings -> setPanel(Panels.SubtitleSettings)
            ControlAction.AudioTracks -> setSheet(Sheets.AudioTracks)
            ControlAction.AudioDelay -> setPanel(Panels.AudioDelay)
            ControlAction.VideoQuality -> setSheet(Sheets.QualityTracks)
            ControlAction.VideoFilters -> setPanel(Panels.VideoFilters)
            ControlAction.Overflow -> setSheet(Sheets.More)
            ControlAction.PrimaryCustomButton -> uiData.value.primaryButton?.let { executeButton(it) }
            is ControlAction.CustomButton -> uiData.value.customButtons
                .firstOrNull { it.id == action.id }
                ?.let { button ->
                    if (button.isToggle && action.input == ControlInput.Tap) {
                        updateUiData {
                            it.copy(
                                customToggleStates = it.customToggleStates +
                                    (button.id to !(it.customToggleStates[button.id] ?: false)),
                            )
                        }
                    }
                    executeButton(button, action.input)
                }
            is ControlAction.CustomKey -> mpvCommand("keypress", action.code)
        }
    }

    /**
     * Named entry points kept for the fixed callers that have no slot of their own -
     * hardware keys, the gesture handler's screen zones, and queue events. They are
     * thin wrappers over [handleControl] so there is still exactly one dispatcher.
     */
    fun handleLeftDoubleTap() = handleControl(ControlAnchor.ScreenLeft, ControlInput.DoubleTap)

    fun handleCenterDoubleTap() = handleControl(ControlAnchor.ScreenCenter, ControlInput.DoubleTap)

    fun handleRightDoubleTap() = handleControl(ControlAnchor.ScreenRight, ControlInput.DoubleTap)

    fun handleLongPress() = handleControl(ControlAnchor.ScreenCenter, ControlInput.LongPress)

    // AM (MEDIA_CONTROLS) -->
    fun handleMediaPrevious() = handleControl(ControlAnchor.MediaPrevious, ControlInput.Tap)

    fun handleMediaPlayPause() = handleControl(ControlAnchor.MediaPlayPause, ControlInput.Tap)

    fun handleMediaNext() = handleControl(ControlAnchor.MediaNext, ControlInput.Tap)
    // <-- AM (MEDIA_CONTROLS)
    // <-- AM (CONTROL_BINDINGS)

    fun leftSeek() {
        if (playbackData.value.position > 0) {
            updatePlaybackData { it.copy(doubleTapSeekAmount = it.doubleTapSeekAmount - doubleTapToSeekDuration) }
        }
        updatePlaybackData { it.copy(isSeekingForwards = false) }
        seekBy(-doubleTapToSeekDuration)
        if (showSeekBar) showSeekBar()
    }

    fun rightSeek() {
        if (playbackData.value.position < playbackData.value.duration) {
            updatePlaybackData { it.copy(doubleTapSeekAmount = it.doubleTapSeekAmount + doubleTapToSeekDuration) }
        }
        updatePlaybackData { it.copy(isSeekingForwards = true) }
        seekBy(doubleTapToSeekDuration)
        if (showSeekBar) showSeekBar()
    }

    private fun showSeekText(isForward: Boolean, text: String) {
        updatePlaybackData {
            it.copy(
                seekText = text,
                isSeekingForwards = isForward,
                doubleTapSeekAmount = if (isForward) 1 else -1,
            )
        }
        if (showSeekBar) showSeekBar()
    }

    private fun seekToWithText(seekValue: Int, text: String?) {
        updatePlaybackData {
            it.copy(
                seekText = text,
                isSeekingForwards = seekValue > 0,
                doubleTapSeekAmount = seekValue - it.position,
            )
        }
        seekTo(seekValue)
        if (showSeekBar) showSeekBar()
    }

    private fun seekByWithText(value: Int, text: String?) {
        updatePlaybackData {
            it.copy(
                seekText = text,
                isSeekingForwards = value > 0,
                doubleTapSeekAmount = if ((value < 0 && it.doubleTapSeekAmount < 0) ||
                    it.position + value > it.duration
                ) {
                    0
                } else {
                    it.doubleTapSeekAmount + value
                },
            )
        }
        seekBy(value)
        if (showSeekBar) showSeekBar()
    }

    // AM (PLAYING_IS_POSITION_ADVANCING) -->
    /**
     * Where playback is, in seconds, or null when nothing is loaded.
     *
     * The same split the seeks below make: a two-stream entry's position is
     * the pair's, not either instance's own clock.
     */
    private fun currentPositionSeconds(): Double? = if (clipPlayback.isSplit) {
        clipPlayback.positionSeconds.toDouble().takeIf { clipPlayback.durationSeconds > 0f }
    } else {
        player.mpv.getPropertyDouble("time-pos")?.takeIf { it.isFinite() }
    }
    // <-- AM (PLAYING_IS_POSITION_ADVANCING)

    fun seekBy(offset: Int) {
        // AM (CLIP_TIMELINE): two streams of different lengths have one
        // timeline and it is not either instance's own clock - ClipPlayback
        // owns the arithmetic, so every seek for such an entry goes through
        // it rather than being issued at mpv directly.
        if (clipPlayback.isSplit) {
            clipPlayback.seekBy(offset)
            return
        }
        mpvCommand("seek", offset.toString(), if (smoothSeeking) "relative+exact" else "relative")
    }

    fun seekTo(position: Int) {
        if (position !in 0..playbackData.value.duration) return
        pendingSeekPosition = position
        pendingSeekStartedAt = SystemClock.elapsedRealtime()
        updatePlaybackData {
            it.copy(
                position = position,
                seekPosition = position.toFloat(),
                isSeeking = false,
            )
        }
        // AM (CLIP_TIMELINE)
        if (clipPlayback.isSplit) {
            clipPlayback.seekTo(position.toFloat())
        } else {
            mpvCommand("seek", position.toString(), if (smoothSeeking) "absolute" else "absolute+keyframes")
        }

        // AM (PERSIST_ON_CADENCE) -->
        // A seek is the other moment the stored position becomes wrong in a way
        // the user would notice if the app died before the next backstop write.
        // Passing the target explicitly: playbackData still holds the pre-seek
        // position at this point, so the default would persist the place the user
        // just left rather than the one they jumped to.
        persistPositionNow(position)
        // <-- AM (PERSIST_ON_CADENCE)

        viewModelScope.launch {
            if (!playbackData.value.paused) {
                _eventFlow.emit(Event.UpdateDiscordRPC(false, position))
            }
        }
    }

    fun selectChapter(index: Int) {
        setPropertyInt("chapter", index)
        dismissSheet()
        unpause()
    }

    private var lastThumbnailFetch = 0L

    // AM (PERSIST_ON_CADENCE) -->
    /** Position, in seconds, at the last database write - see onSecondReached. */
    private var lastPersistedPositionSeconds = 0

    // AM (A_HISTORY_HAS_A_THRESHOLD) -->
    /**
     * Seconds the current episode has actually been watched for this session.
     *
     * Counted rather than read off the playhead, because the playhead answers a
     * different question: resuming an episode near its end starts at a high
     * position having been watched for no time at all, and a seek moves it
     * without anything having been watched. The threshold is about elapsed
     * watching, so it needs a count of the ticks that happened - the same thing
     * the browse feed counts for its cards.
     *
     * Reset per episode in setupEpisode, alongside the persist backstop.
     */
    private var watchedSecondsThisEpisode = 0
    // <-- AM (A_HISTORY_HAS_A_THRESHOLD)
    private var pendingSeekPosition: Int? = null
    private var pendingSeekStartedAt = 0L

    // AM (CONTENT_AGNOSTIC_SESSION) -->
    // historyWrittenForEpisodeId and syncRequestedForEpisodeId moved into
    // LibraryProgressStore as plain flags. They were ids held here only so a
    // once-per-episode guard had something to compare the current episode
    // against; a store that exists for exactly one episode needs no comparison.
    //
    // Recreated on demand rather than in setupEpisode() so a save that lands
    // before (or after) an episode switch still writes through a store for the
    // episode it is actually saving, instead of depending on which of the two
    // ran first.
    private var progressStore: PlaybackProgressStore? = null

    /** The store for [episode], creating one if the last was for something else. */
    private fun progressStoreFor(episode: Episode): PlaybackProgressStore? {
        val episodeId = episode.id ?: return null
        val animeId = stateData.value.currentAnime?.id ?: return null
        val key = SessionKey.Library(animeId = animeId, episodeId = episodeId)
        progressStore?.takeIf { it.sessionKey == key }?.let { return it }
        return LibraryProgressStore(
            episode = episode,
            sessionKey = key,
            context = context,
            getEpisode = getEpisode,
            updateEpisode = updateEpisode,
            upsertHistory = upsertHistory,
            playerPreferences = playerPreferences,
            syncPreferences = syncPreferences,
            isIncognito = { stateData.value.incognitoMode },
            hasTrackers = { stateData.value.hasTrackers },
        ).also { progressStore = it }
    }
    // <-- AM (CONTENT_AGNOSTIC_SESSION)

    /**
     * Writes the current position now, for the moments where durability actually
     * matters. Resets the cadence so an event-driven save and the backstop never
     * double up.
     */
    // AM (IDLE_SESSION_COST_FIX) -->
    // Public now: PlayerMediaHolder's PauseChanged observer is the single pause-time
    // flush, since it is the only place that sees every pause regardless of cause.
    // See that observer for why it moved out of pauseInternal().
    // <-- AM (IDLE_SESSION_COST_FIX)
    fun persistPositionNow(positionSeconds: Int = playbackData.value.position) {
        val episode = stateData.value.currentEpisode ?: return
        if (uiData.value.isLoadingEpisode) return
        // AM (PROGRESS_FOLLOWS_THE_LIVE_TIMELINE): this is the pause-time flush,
        // and a pause arrives whenever its observer runs - including after a
        // switch has already repointed currentEpisode.
        if (!stateData.value.isCasting && !livePositionIsCurrentEpisode()) return

        // The caller may know a position the tick loop has not caught up to yet -
        // a seek target, most obviously - so the episode's own field is brought up
        // to date here rather than persisting whatever the last tick left behind.
        // Same seen/preserveWatchingPosition rule onSecondReached applies.
        if (!episode.seen || playerPreferences.preserveWatchingPosition.get()) {
            episode.last_second_seen = positionSeconds.toLong() * 1000L
        }
        lastPersistedPositionSeconds = positionSeconds
        saveWatchingProgress(episode)
    }
    // <-- AM (PERSIST_ON_CADENCE)

    fun updateSeekPos(pos: Float) {
        updatePlaybackData { it.copy(seekPosition = pos, isSeeking = true) }

        val thumbInfo = playbackData.value.thumbnailInfo ?: return
        val info = thumbInfo.tileInfo.lastOrNull { it.timeMs <= pos * 1000L }
        if (info != null) {
            val tileBitmap = thumbnailTileCache[info.imageIndex]
            if (tileBitmap != null) {
                createThumbnail(tileBitmap, info)
            } else {
                val now = System.currentTimeMillis()
                if (now - lastThumbnailFetch < 2.seconds.inWholeMilliseconds) return
                lastThumbnailFetch = now

                thumbnailFetchJob?.cancel()
                thumbnailFetchJob = viewModelScope.launchIO {
                    // AM (MERGED_SOURCES) -->
                    val source = stateData.value.currentEpisodeSource as? AnimeHttpSource ?: return@launchIO
                    // <-- AM (MERGED_SOURCES)

                    try {
                        val tileUrl = thumbInfo.imageTileUrls[info.imageIndex]
                        val bitmap = source.getImageTile(tileUrl)
                        if (bitmap != null) {
                            withUIContext {
                                thumbnailTileCache[info.imageIndex] = bitmap
                                createThumbnail(bitmap, info)
                            }
                        }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        logcat(LogPriority.ERROR, e) { "Failed to fetch thumbnails tiles" }
                    }
                }
            }
        }
    }

    private fun createThumbnail(tileBitmap: Bitmap, tileInfo: TileInfo) {
        val thumbnail = Bitmap.createBitmap(tileBitmap, tileInfo.x, tileInfo.y, tileInfo.width, tileInfo.height)
        updatePlaybackData {
            it.copy(thumbnailImage = thumbnail.asImageBitmap())
        }
    }

    // === Aniyomi ===

    /** Persists progress when the activity is saved without a config change. */
    fun onSaveInstanceStateNonConfigurationChange() {
        val currentEpisode = stateData.value.currentEpisode ?: return
        // AM (CONTENT_AGNOSTIC_SESSION) -->
        // Position only, no history write - same as the saveEpisodeProgress()
        // call this replaces, which deliberately did not go through
        // saveWatchingProgress() and so never touched history.
        val store = progressStoreFor(currentEpisode) ?: return
        viewModelScope.launchNonCancellable {
            store.savePosition(writeSeenState = false)
        }
        // <-- AM (CONTENT_AGNOSTIC_SESSION)
    }

    // AM (SERVICE_OWNED_VIEWMODEL) -->
    // Public, not protected (the default for an override with no explicit
    // modifier is to inherit the parent's visibility, not widen to public) -
    // PlayerMediaHolder.release() now calls this directly once ViewModelProvider
    // no longer does. See release()'s own doc comment for why.
    public override fun onCleared() {
    // <-- AM (SERVICE_OWNED_VIEWMODEL)
        cancelQualitySwitch()
        // AM (PREPARED_EPISODE_SWITCH)
        dropRetainedInstances()
        // AM (CLIP_PLAYBACK) -->
        // Only the companion: the video instance is the service-owned one and
        // deliberately outlives this view model.
        if (mediaHolder?.viewModel === this) mediaHolder?.setClipPlayback(null)
        _clipPlayback?.releaseCompanion()
        _clipPlayback = null
        // <-- AM (CLIP_PLAYBACK)
        // AM (COMPANION_BUILT_AHEAD)
        releaseSpareCompanion()
        // AM (ACTIVE_EPISODE_NEVER_EVICTED) -->
        // Nothing is playing once this view model is gone, so the exemption ends
        // with it - otherwise the last episode watched would hold its bytes
        // against the ceiling for the rest of the process.
        MediaCache.peek()?.setActiveEpisode(null)
        // <-- AM (ACTIVE_EPISODE_NEVER_EVICTED)
        stateData.value.currentEpisode?.let {
            // AM (PRESERVE_POSITION_SETTING) -->
            // Per-second saves during playback keep last_second_seen live in the DB so
            // background/notification playback can resume correctly if the process dies.
            // On true exit though, only keep that position for an already-seen episode if
            // the user opted in to preserving watch position on seen episodes.
            if (it.seen && !playerPreferences.preserveWatchingPosition.get()) {
                it.last_second_seen = 0L
            }
            // <-- AM (PRESERVE_POSITION_SETTING)
            saveWatchingProgress(it)
            episodeToDownload?.let { toDownload ->
                downloadManager.addDownloadsToStartOfQueue(listOf(toDownload))
            }
        }

        // AM (RECENT_EPISODE_POSITIONS_PERSISTED) -->
        // changeEpisode()'s own call to this only covers next/prev within the same
        // series - backing out of the player entirely to go watch something else never
        // goes through changeEpisode() at all, so without this, temp memory was never
        // actually written on the one path that's most of what "switching series"
        // means in practice. Same call, same guards (finished-episode clear, duration
        // buffer) as the in-series case - this is just the other real exit point.
        rememberRecentEpisodePosition()
        // <-- AM (RECENT_EPISODE_POSITIONS_PERSISTED)

        super.onCleared()
    }

    /** Called each second; marks episode seen, updates tracking, and queues next-episode download. */
    fun onSecondReached(position: Int, isCasting: Boolean = false) {
        pendingSeekPosition?.let { target ->
            val confirmed = abs(position - target) <= 1
            val expired = SystemClock.elapsedRealtime() - pendingSeekStartedAt >= 2_000L
            if (!confirmed && !expired) return
            pendingSeekPosition = null
        }
        updatePlaybackData { it.copy(position = position) }
        if (uiData.value.isLoadingEpisode) return
        val currentEpisode = stateData.value.currentEpisode ?: return
        if (episodeId == -1L) return
        // AM (PROGRESS_FOLLOWS_THE_LIVE_TIMELINE): the local player's position,
        // so the local timeline is what it has to belong to. A cast session's
        // position comes from the receiver and has its own bookkeeping.
        if (!isCasting && !livePositionIsCurrentEpisode()) return
        val duration = if (isCasting) castUiData.value.duration.toInt() else playbackData.value.duration
        if (duration == 0) return

        if (isCasting) {
            val chapter = castUiData.value.chapters.filter { it.start <= position }.maxByOrNull { it.start }
            if (chapter != castUiData.value.currentChapter) {
                castOnChapterChanged(chapter)
            }
        }

        // Set netflix-style timeout
        if (isCasting) {
            castUiData.value.netflixTimeout?.let { timeout ->
                if (timeout > 0) {
                    updateCastUiData { it.copy(netflixTimeout = timeout - 1) }
                } else {
                    castOnSkipIntro()
                }
            }
        } else {
            playbackData.value.netflixTimeout?.let { timeout ->
                if (timeout > 0) {
                    updatePlaybackData { it.copy(netflixTimeout = timeout - 1) }
                } else {
                    onSkipIntro()
                }
            }
        }

        // It's called seconds, but it's supposed to be in milliseconds. WTF?
        // AM (PRESERVE_POSITION_SETTING) -->
        // Skip the live position write for an already-seen episode when the user hasn't
        // opted in to preserving watch position on seen episodes - otherwise the very
        // first tick of a rewatch clobbers the "fully watched" position with a low one.
        if (!currentEpisode.seen || playerPreferences.preserveWatchingPosition.get()) {
            currentEpisode.last_second_seen = position.toLong() * 1000L
        }
        // <-- AM (PRESERVE_POSITION_SETTING)
        currentEpisode.total_seconds = duration.toLong() * 1000L

        episodePosition = position.toLong()
        // AM (A_HISTORY_HAS_A_THRESHOLD): one tick of real playback, counted
        // past every gate above so a stalled or wrong-episode tick does not
        // count as watching. See watchedSecondsThisEpisode.
        watchedSecondsThisEpisode++
        val shouldTrack = !stateData.value.incognitoMode || stateData.value.hasTrackers
        // AM (COMPLETION_RUNS_ONCE) -->
        // This condition stays true for every remaining tick of the episode once
        // the threshold is crossed - roughly the last 15% - and had no guard, so
        // updateEpisodeProgressOnComplete() re-ran once a second: a getTracks DB
        // read plus (until the tracker's own lastEpisodeSeen catches up) a refresh
        // and update over the network per tracker, a pending-deleter write, and a
        // seen-state save. It is a once-per-episode
        // transition; make it run once.
        if (position >= duration * progress && shouldTrack) {
            runEpisodeCompletion(currentEpisode)
        }
        // <-- AM (COMPLETION_RUNS_ONCE)

        // AM (PERSIST_ON_CADENCE) -->
        // The in-memory episode fields above are updated every tick, because that
        // is the live truth the UI and the position table read. Writing them to
        // the database every tick is a different question, and the answer was
        // never "every second": each save is a getEpisode read, an updateEpisode
        // write and a history upsert, so a 24-minute episode performed roughly
        // 1400 reads and 2800 writes to record a number that only has to survive
        // the app dying.
        //
        // Durability is event-shaped, not tick-shaped. Pause, seek, episode change
        // and teardown all persist explicitly; this is only the crash backstop
        // between those moments.
        // AM (PERSIST_CADENCE_IS_NOT_MONOTONIC): how far the position has moved,
        // not how much further forward it is. A looping entry goes back to zero
        // every lap, so a forward-only comparison was satisfied twice on the
        // first pass and then never again: the stored value stayed at wherever
        // that pass got to, which for a clip loop meant the entry showed no
        // progress at all. A seek backwards had the same effect for the rest of
        // an ordinary episode.
        if (abs(position - lastPersistedPositionSeconds) >= PERSIST_INTERVAL_SECONDS) {
            lastPersistedPositionSeconds = position
            saveWatchingProgress(currentEpisode)
        }
        // <-- AM (PERSIST_ON_CADENCE)

        // AM (PREFETCH_FOLLOWS_THE_QUEUE) -->
        // Was the PREFETCH_LEAD_SECONDS trigger. The prefetch no longer has
        // anything to do with where the playhead is - see observeNextEpisode().
        // <-- AM (PREFETCH_FOLLOWS_THE_QUEUE)

        // AM (DOWNLOAD_AHEAD_ONCE) -->
        // Was re-evaluated on every tick past the 35% mark. downloadNextEpisodes()
        // ran two isDownload() checks synchronously before its own launchIO, and
        // this function runs on Main (propFlow("time-pos").launchIn(viewModelScope)),
        // so that was two SAF directory walks a second on the main thread for the
        // back two-thirds of every episode. Nothing it checks can change from one
        // second to the next in a way that matters.
        val inDownloadRange = position.toDouble() / duration > 0.35
        if (inDownloadRange && downloadAheadEpisodeId != currentEpisode.id) {
            downloadAheadEpisodeId = currentEpisode.id
            downloadNextEpisodes()
        }
        // <-- AM (DOWNLOAD_AHEAD_ONCE)
    }

    private suspend fun updateEpisodeProgressOnComplete(currentEp: Episode) {
        currentEp.seen = true
        // AM (PLAYBACK_SEEN_REACHES_PLAYLIST): the Episode object above is the
        // playlist's own, but nothing observes it - so the same fact is put in
        // state, where the list can see it. See PlayerStateData.
        currentEp.id?.let { id ->
            updateStateData { it.copy(playlistPlaybackSeen = it.playlistPlaybackSeen + id) }
        }
        // Reset resume position now that it's finished, otherwise it stays near the
        // "seen" threshold (close to the end) for anything reading it later.
        currentEp.last_second_seen = 0L
        updateTrackEpisodeSeen(currentEp)
        deleteEpisodeIfNeeded(currentEp)
        // Persist explicitly - not guaranteed to run after onSecondReached()'s own call.
        // writeSeenState = true: this call is the one intentionally making the episode
        // seen (natural completion), unlike every other saveWatchingProgress call site.
        saveWatchingProgress(currentEp, writeSeenState = true)

        // AM (MERGE_SETTINGS): the sweep that marked every same-numbered episode
        // in the playlist seen is gone with the "mark duplicate seen episode as
        // seen" preference. A merge's dedupe mode keeps one copy of a number in
        // the list to begin with, and TransferMergeEpisodeMarks carries seen onto
        // it when the visible copy changes, so there is nothing left to sweep.

        // AM (SYNC) -->
        val isSyncEnabled = syncPreferences.isSyncEnabled()
        val syncTriggerOpt = syncPreferences.getSyncTriggerOptions()
        if (isSyncEnabled && syncTriggerOpt.syncOnEpisodeSeen) {
            SyncDataJob.startNow(context.workManager)
        }
        // <-- AM (SYNC)
    }

    private fun updateTrackEpisodeSeen(episode: Episode) {
        if (basePreferences.incognitoMode.get() || !stateData.value.hasTrackers) return
        if (!trackPreferences.autoUpdateTrack.get()) return

        val anime = stateData.value.currentAnime ?: return

        viewModelScope.launchNonCancellable {
            trackEpisode.await(context, anime.id, episode.episode_number.toDouble())
        }
    }

    fun saveCurrentEpisodeWatchingProgress() {
        stateData.value.currentEpisode?.let {
            saveWatchingProgress(it)
        }
    }

    /** Called on episode change or activity pause. */
    // AM (TICK_NEVER_OWNS_SEEN) -->
    // writeSeenState is false for every routine per-second call - a live tick has no
    // business writing seen/bookmark at all, it only owns position/duration. Passing
    // null for those fields coalesces to "leave whatever's in the DB alone" (see the
    // episodes.sq update query), so a tick can never race an external mark-as-seen and
    // stomp it back to false, no matter how the timing lines up. Only a call that is
    // itself intentionally changing seen (episode naturally finishing) passes true.
    // <-- AM (TICK_NEVER_OWNS_SEEN)
    // AM (CONTENT_AGNOSTIC_SESSION) -->
    // saveEpisodeProgress() and saveEpisodeHistory() moved verbatim into
    // LibraryProgressStore (see PlaybackProgressStore.kt) - the DB writes, the
    // version-staleness check, WIPE_POSITION_ON_SEEN, SAVE_ONLY_WHAT_CHANGED and
    // both once-per-episode guards all behave as they did. What is left here is
    // the dispatch: WHERE progress goes is the store's business now, not the
    // ViewModel's, which is what gives a session with no library row somewhere
    // to write at all.
    private fun saveWatchingProgress(episode: Episode, writeSeenState: Boolean = false) {
        val store = progressStoreFor(episode) ?: return
        viewModelScope.launchNonCancellable {
            store.savePosition(writeSeenState)
            // AM (A_HISTORY_HAS_A_THRESHOLD) -->
            // The threshold applies to a session in progress, not to one that
            // finished: writeSeenState = true is the episode naturally
            // completing, which is a definite statement that it was watched
            // however little of this session it took to get there - resuming at
            // 99% and playing out is the case. Null is the interface's "no
            // threshold to apply".
            store.recordWatched(watchedSeconds = if (writeSeenState) null else watchedSecondsThisEpisode)
            // <-- AM (A_HISTORY_HAS_A_THRESHOLD)
        }
    }
    // <-- AM (CONTENT_AGNOSTIC_SESSION)

    // AM (PLAYER_ADD_TO_LIBRARY) -->
    /**
     * The entry screen's heart, for the episode list dialog, on the playlist's
     * own entry - and the same behaviour as there, including what it asks.
     *
     * The tap itself writes nothing: it opens the categories dialog, whose
     * checked set is the entry's library membership (at least one category puts
     * it in, none takes it out), so the same button adds and removes without a
     * misread tap doing either. Duplicates in the library are raised first, as
     * on the entry screen. With no categories to choose from there is nothing to
     * ask, and the entry is simply added or removed.
     *
     * See AnimeViewModel.toggleFavorite and applyFavoriteCategories, which this
     * follows.
     */
    fun toggleCurrentAnimeFavorite(checkDuplicate: Boolean = true) {
        toggleAnimeFavorite(stateData.value.currentAnime ?: return, checkDuplicate)
    }

    // AM (PLAYLIST_ADD_TO_LIBRARY): by entry rather than always the session's
    // own, because the playlist's selection can name any entry in the queue -
    // and because the duplicate prompt has to be answerable for the entry it
    // was raised about rather than for whatever happens to be playing.
    fun toggleAnimeFavorite(anime: Anime, checkDuplicate: Boolean = true) {
        viewModelScope.launchIO {
            if (!anime.favorite && checkDuplicate) {
                val duplicates = getDuplicateLibraryAnime(anime)
                if (duplicates.isNotEmpty()) {
                    setDialog(Dialogs.DuplicateAnime(anime, duplicates))
                    return@launchIO
                }
            }

            val categories = getCategories.await()
            if (categories.isEmpty()) {
                // Nothing to ask: add or remove outright.
                applyFavoriteCategories(anime, emptyList(), hadCategoriesToChooseFrom = false)
                return@launchIO
            }

            // Whatever the entry is already filed under, which outlives a
            // removal, falling back to the default category for one that has
            // none - so the common case is one tap on OK.
            // AM (DEFAULT_CATEGORIES): all of the defaults now, not the one id
            // the preference used to hold.
            val checked = getCategories.await(anime.id).map { it.id }.ifEmpty {
                getDefaultCategories.storedIds().toList()
            }
            setDialog(
                Dialogs.ChangeCategory(
                    // AM (PLAYLIST_ADD_TO_LIBRARY): a list of one, so the
                    // dialog has one shape whether it was raised by this
                    // button or by a selection of several entries.
                    animeList = listOf(anime),
                    initialSelection = categories.mapAsCheckboxState { it.id in checked },
                ),
            )
        }
    }

    // AM (PLAYLIST_ROW_ENTRY_RESOLUTION) -->
    /**
     * The entry a source or season row stands for: the one its block was
     * queued AS, which on a merged entry is the merge parent.
     *
     * Here rather than at each caller because two of them now ask it - the
     * double tap that opens the row, and the selection bar's library action -
     * and a second copy of this is a second chance for the two to disagree
     * about what a merge row means. Falls back to the session's own entry,
     * which is the same answer for a playlist with no queue behind it.
     */
    fun playlistEntryOfBlock(blockId: Long): Anime? {
        val state = stateData.value
        return state.playlistBlockByEpisodeId.entries
            .firstOrNull { it.value == blockId }
            ?.key
            ?.let { state.playlistQueuedEntryByEpisodeId[it] }
            ?: state.currentAnime
    }

    /**
     * The id of the entry an episode came FROM - the merge child that owns it,
     * where the block was queued as a merge.
     *
     * The id rather than the entry, because that is all opening it needs and
     * the episode carries it directly; [playlistEntryOfEpisode] is the same
     * answer as an entry, for the callers that need one.
     */
    fun playlistEntryIdOfEpisode(episodeId: Long): Long? {
        val state = stateData.value
        return state.currentPlaylist.firstOrNull { it.id == episodeId }?.anime_id
            ?: state.currentAnime?.id
    }

    /**
     * [playlistEntryIdOfEpisode] as the entry itself, or null where the
     * playlist's owners have not resolved yet - which is a reason to leave that
     * episode out rather than to fall back to the entry being played, since
     * that would act on an entry the user did not select.
     */
    fun playlistEntryOfEpisode(episodeId: Long): Anime? {
        val animeId = playlistEntryIdOfEpisode(episodeId) ?: return null
        val state = stateData.value
        return state.playlistOwnerByAnimeId[animeId]
            ?: state.currentAnime?.takeIf { it.id == animeId }
    }
    // <-- AM (PLAYLIST_ROW_ENTRY_RESOLUTION)

    // AM (PLAYLIST_ADD_TO_LIBRARY) -->
    /**
     * Library membership for the playlist's selection, from the selection bar.
     *
     * The selection names rows, and a row stands for one of two different
     * entries once a merge is in the queue - which is the whole of why this
     * takes two lists rather than a set of episode ids. A source or season
     * header stands for the entry its block was queued AS, the merge parent;
     * an episode stands for the entry it came FROM, the merge child that owns
     * it. The two have their own library status, and acting on the wrong one
     * either files a merge the user never selected or leaves the child they
     * did select untouched. It is the same split the double tap draws when it
     * opens one of these rows, read off the same two maps.
     *
     * [blockIds] are the blocks whose header was selected as a header;
     * [episodeIds] the episodes selected on their own. The caller has already
     * taken the second from the first, so nothing is counted twice.
     *
     * From here it is browse's selection bar exactly: a duplicate prompt for a
     * lone entry on its way in, and otherwise the tri-state category dialog,
     * whose cleared state is what takes an entry back out. See
     * BrowseSourceViewModel.openChangeCategoryDialog.
     */
    fun changePlaylistSelectionCategories(blockIds: List<Long>, episodeIds: List<Long>) {
        viewModelScope.launchIO {
            // AM (PLAYLIST_ROW_ENTRY_RESOLUTION): the same two resolutions the
            // double tap opens a row with, not a second reading of the maps.
            val animeList = (
                blockIds.mapNotNull(::playlistEntryOfBlock) +
                    episodeIds.mapNotNull(::playlistEntryOfEpisode)
                )
                .ifEmpty { listOfNotNull(stateData.value.currentAnime) }
                .distinctBy { it.id }
            if (animeList.isEmpty()) return@launchIO

            val single = animeList.singleOrNull()
            if (single != null) {
                // One entry is the heart's own question, asked the heart's own
                // way - duplicates, the default category, the downloads offer
                // on the way out.
                toggleAnimeFavorite(single)
                return@launchIO
            }

            val categories = getCategories.await().filterNot { it.isSystemCategory }
            if (categories.isEmpty()) {
                // Nothing to ask with. Adding what is not in the library is the
                // only half of this that can be done without a dialog: with no
                // categories there is no cleared state to mean "remove".
                animeList.filterNot { it.favorite }.forEach {
                    applyFavoriteCategories(it, emptyList(), hadCategoriesToChooseFrom = false)
                }
                return@launchIO
            }
            setDialog(
                Dialogs.ChangeCategory(
                    animeList = animeList,
                    initialSelection = getCategorySelection.await(animeList.map { it.id }, categories),
                ),
            )
        }
    }

    /**
     * The category dialog's confirm, for however many entries it was raised
     * about.
     *
     * One entry goes back through [applyFavoriteCategories], which is the
     * heart's path and has the parts that only make sense for one entry - the
     * offer to delete downloads after a removal, the tracker binding. Several
     * take browse's: each entry keeps the categories it had minus [exclude]
     * plus [include], so a category left on the dash keeps whatever each entry
     * already had, and an entry left with none is out of the library.
     */
    fun applyCategorySelection(animeList: List<Anime>, include: List<Long>, exclude: List<Long>) {
        val single = animeList.singleOrNull()
        if (single != null) {
            applyFavoriteCategories(single, include)
            return
        }
        viewModelScope.launchIO {
            animeList.forEach { anime ->
                val categoryIds = getVisibleCategories.await(anime.id)
                    .map { it.id }
                    .subtract(exclude.toSet())
                    .plus(include)
                    .toList()
                setAnimeCategories.await(anime.id, categoryIds)
                val favorite = categoryIds.isNotEmpty()
                if (anime.favorite == favorite) return@forEach
                if (!updateAnime.awaitUpdateFavorite(anime.id, favorite)) return@forEach
                // The playing entry's own copy, so anything reading it agrees -
                // the same line the single-entry path writes.
                if (anime.id == stateData.value.currentAnime?.id) {
                    updateStateData { it.copy(currentAnime = anime.copy(favorite = favorite)) }
                }
            }
        }
    }
    // <-- AM (PLAYLIST_ADD_TO_LIBRARY)

    /**
     * The categories dialog's confirm: [categoryIds] decides membership. Empty
     * removes the entry (and offers to delete its downloads), anything else puts
     * it in the library with exactly those categories.
     *
     * [hadCategoriesToChooseFrom] separates "the user cleared every box" from
     * "there were no boxes": with no categories at all an empty list is just
     * what adding looks like, so it must not read as a removal.
     */
    fun applyFavoriteCategories(
        anime: Anime,
        categoryIds: List<Long>,
        hadCategoriesToChooseFrom: Boolean = true,
    ) {
        viewModelScope.launchIO {
            if (categoryIds.isEmpty()) {
                if (!anime.favorite) {
                    // Nothing checked on an entry that is not in the library:
                    // with boxes to check that is a cleared dialog and means
                    // nothing was asked for; with none it is what adding looks
                    // like, so add it uncategorised.
                    if (hadCategoriesToChooseFrom) return@launchIO
                    if (!updateAnime.awaitUpdateFavorite(anime.id, true)) return@launchIO
                    updateStateData { it.copy(currentAnime = anime.copy(favorite = true)) }
                    stateData.value.currentSource?.let { addTracks.bindEnhancedTrackers(anime, it) }
                    return@launchIO
                }
                if (!updateAnime.awaitUpdateFavorite(anime.id, false)) return@launchIO
                // Category rows left alone on purpose - see
                // AnimeViewModel.applyFavoriteCategories: they are what the
                // dialog offers back if the entry is added again.
                updateStateData { it.copy(currentAnime = anime.copy(favorite = false)) }
                // Only worth asking when there is something to delete - which a
                // local entry never has. AM (LOCAL_ENTRIES_HAVE_NO_DOWNLOADS)
                if (downloadManager.hasDeletableDownloads(anime)) {
                    setDialog(Dialogs.DeleteDownloadsAfterRemoval(anime))
                }
                return@launchIO
            }
            setAnimeCategories.await(anime.id, categoryIds)
            if (anime.favorite) return@launchIO
            if (!updateAnime.awaitUpdateFavorite(anime.id, true)) return@launchIO
            updateStateData { it.copy(currentAnime = anime.copy(favorite = true)) }
            stateData.value.currentSource?.let { addTracks.bindEnhancedTrackers(anime, it) }
        }
    }

    fun deleteDownloadsOf(anime: Anime) {
        val source = stateData.value.currentSource ?: return
        downloadManager.deleteAnime(anime, source)
    }
    // <-- AM (PLAYER_ADD_TO_LIBRARY)

    fun bookmarkEpisode(episodeId: Long?, bookmarked: Boolean) {
        viewModelScope.launchNonCancellable {
            updateEpisode.await(
                EpisodeUpdate(
                    id = episodeId!!,
                    bookmark = bookmarked,
                ),
            )
        }
    }

    // AM (PLAYLIST_SWIPE_ACTIONS) -->
    /**
     * Marks [episodes] seen or unseen, through the same interactor the entry
     * screen uses rather than a bare episode update: seen state carries
     * history and progress with it, and writing the column alone would leave
     * the two disagreeing.
     */
    fun setEpisodesSeen(episodes: List<Episode>, seen: Boolean) {
        val domainEpisodes = episodes.mapNotNull { it.toDomainEpisode() }
        if (domainEpisodes.isEmpty()) return
        viewModelScope.launchNonCancellable {
            setSeenStatus.await(seen = seen, episodes = domainEpisodes.toTypedArray())
        }
    }

    /**
     * What the download swipe does, by what the episode currently is: queue it,
     * stop it mid-flight, or delete it. The same three-way the entry screen's
     * own download button resolves, read off the state the playlist publishes.
     */
    fun toggleEpisodeDownload(episode: Episode) {
        val state = stateData.value
        when (episode.id?.let { state.playlistDownloadStates[it] } ?: Download.State.NOT_DOWNLOADED) {
            Download.State.NOT_DOWNLOADED, Download.State.ERROR -> downloadEpisodes(listOf(episode))
            Download.State.QUEUE, Download.State.DOWNLOADING -> cancelEpisodeDownloads(listOf(episode))
            Download.State.DOWNLOADED -> deleteEpisodeDownloads(listOf(episode))
        }
    }

    fun cancelEpisodeDownloads(episodes: List<Episode>) {
        val downloads = episodes.mapNotNull { episode ->
            episode.id?.let { downloadManager.getQueuedDownloadOrNull(it) }
        }
        if (downloads.isEmpty()) return
        downloadManager.cancelQueuedDownloads(downloads)
    }

    fun deleteEpisodeDownloads(episodes: List<Episode>) {
        enqueueByOwner(episodes) { anime, owned ->
            downloadManager.deleteEpisodes(owned, anime, sourceManager.getOrStub(anime.source))
        }
    }
    // <-- AM (PLAYLIST_SWIPE_ACTIONS)

    fun fillermarkEpisode(episodeId: Long?, fillermarked: Boolean) {
        viewModelScope.launchNonCancellable {
            updateEpisode.await(
                EpisodeUpdate(
                    id = episodeId!!,
                    fillermark = fillermarked,
                ),
            )
        }
    }

    private fun downloadNextEpisodes() {
        if (downloadAheadAmount == 0) return
        val anime = stateData.value.currentAnime ?: return

        val currentPlaylist = stateData.value.currentPlaylist
        val currentPlaylistIndex = stateData.value.currentPlaylistIndex

        // Only download ahead if current + next episode are already downloaded (avoids jank)
        if (currentPlaylistIndex == currentPlaylist.lastIndex) return
        val currentEpisode = stateData.value.currentEpisode ?: return

        val nextEpisode = currentPlaylist[currentPlaylistIndex + 1]

        viewModelScope.launchIO {
            // AM (DOWNLOAD_AHEAD_ONCE) -->
            // Both checks moved inside launchIO (they were above it, on Main) and
            // onto the DownloadCache rather than a fresh SAF directory listing -
            // skipCache exists for the load path, which has to be certain before
            // choosing downloaded-vs-stream. This one only decides whether to queue
            // more downloads, where the cache is authoritative enough.
            val episodesAreDownloaded =
                episodeLoader.isDownload(currentEpisode.toDomainEpisode()!!, anime, skipCache = false) &&
                    episodeLoader.isDownload(nextEpisode.toDomainEpisode()!!, anime, skipCache = false)
            // <-- AM (DOWNLOAD_AHEAD_ONCE)
            if (!episodesAreDownloaded) {
                return@launchIO
            }
            val episodesToDownload = getNextEpisodes.await(anime.id, nextEpisode.id!!)
                .take(downloadAheadAmount)
            downloadManager.downloadEpisodes(anime, episodesToDownload)
        }
    }

    // AM (DOWNLOAD_AHEAD_ONCE) -->
    /** The episode whose download-ahead pass has already run - see onSecondReached. */
    private var downloadAheadEpisodeId: Long? = null
    // <-- AM (DOWNLOAD_AHEAD_ONCE)

    // AM (LOCAL_SOURCE_DOWNLOAD) -->
    /** Downloads [episodes] the ordinary way, owned by the entry they belong to. */
    fun downloadEpisodes(episodes: List<Episode>) {
        enqueueByOwner(episodes) { anime, owned ->
            // AM (LOCAL_SOURCE_DOWNLOAD) -->
            // One download action, with the destination following the entry
            // rather than the button. An entry that only exists because
            // something was opened from outside the app has no library of its
            // own to own the file, so it is saved into the local source, where
            // it becomes an entry the user can find again; everything else is
            // owned by the entry it came from, as before.
            if (anime.source == ExternalStreamSource.ID) {
                saveToLocalSource(anime, owned, entryName = externalAppLabel)
            } else {
                downloadManager.downloadEpisodes(anime, owned)
            }
            // <-- AM (LOCAL_SOURCE_DOWNLOAD)
        }
    }

    // AM (LOCAL_SOURCE_DOWNLOAD) -->
    /**
     * Saves [owned] into the local source, as plain videos under the site they
     * came from - see LocalSourceTarget.
     */
    private fun saveToLocalSource(anime: Anime, owned: List<DomainEpisode>, entryName: String? = null) {
        downloadManager.downloadEpisodesToLocalSource(anime, owned, entryName)
        // The refresh that turns the saved files into a real local entry runs
        // HERE rather than inside Downloader.
        //
        // It needs UpdateAnimeFromRemote, which needs SyncEpisodesWithSource,
        // which needs DownloadManager - so injecting it anywhere in the download
        // layer closes a dependency cycle the graph refuses to build. This
        // ViewModel already holds both interactors for the granted-folder
        // registration, so asking from here adds no dependency anywhere and the
        // download layer stays unaware of the library entirely.
        registerLocalSourceEntryWhenSaved(anime, owned.size, entryName)
    }
    // <-- AM (LOCAL_SOURCE_DOWNLOAD)

    // AM (LOCAL_SOURCE_DOWNLOAD) -->
    /**
     * Waits for the queued saves to leave the download queue, then syncs the
     * local source entry they landed in.
     *
     * The same refresh the granted-folder path makes, for the same reason: it
     * extracts the cover and background from the video, writes them onto the
     * entry, syncs the episode list and starts thumbnail generation, none of
     * which a hand-written episode row would get.
     *
     * Tied to [viewModelScope], so closing the player before the download
     * finishes simply leaves the files to be picked up by the local source's
     * next refresh - the videos are on disk either way, and nothing is lost
     * beyond the entry appearing a little later.
     */
    private fun registerLocalSourceEntryWhenSaved(anime: Anime, queued: Int, entryName: String? = null) {
        if (queued <= 0) return
        val source = sourceManager.get(anime.source) as? AnimeHttpSource ?: return
        // Built the same way the save itself builds it - see
        // DownloadManager.downloadEpisodesToLocalSource - because this waits on
        // the queue emptying of exactly that target.
        val target = LocalSourceTarget(
            entryName = entryName?.let { LocalSourceTarget.entryNameFor(it) }
                ?: LocalSourceTarget.entryNameFor(source),
            seasonName = LocalSourceTarget.seasonNameFor(
                source.baseUrl.ifBlank { anime.url },
            ),
        )
        viewModelScope.launchNonCancellable {
            // Waits for the downloader to say the files are in place. Queue
            // state cannot answer this: it looks empty of the target both
            // before the enqueue lands and after the download is removed on
            // completion, so a refresh driven from it ran against a folder the
            // files had not reached - which is why nothing was ever extracted
            // from them. See Downloader.localSourceSaved.
            downloadManager.localSourceSaves()
                .filter { it == target }
                .take(queued)
                .collect { }
            val local = sourceManager.get(LocalSource.ID) as? LocalSource ?: return@launchNonCancellable
            val entryUrl = "${target.entryName}/${target.seasonName}"
            val entry = networkToLocalAnime(
                SAnime.create().apply {
                    url = entryUrl
                    title = target.seasonName
                }.toDomainAnime(LocalSource.ID),
            )
            updateAnimeFromRemote.awaitEpisodesUpdate(
                source = local,
                anime = entry,
                fetchDetails = true,
                fetchEpisodes = true,
                manualFetch = true,
            ).onFailure {
                logcat(LogPriority.INFO, it) { "LOCAL_SOURCE_DOWNLOAD refresh failed for $entryUrl" }
            }
        }
    }
    // <-- AM (LOCAL_SOURCE_DOWNLOAD)

    /**
     * Runs [enqueue] once per owning entry.
     *
     * Grouped rather than passed wholesale with currentAnime, because on a
     * merged entry the playlist's episodes belong to the CHILDREN while
     * currentAnime is the parent - and the download path resolves the source
     * from the anime it is handed, so handing it the parent would resolve the
     * wrong source (or none) for every child's episodes.
     * playlistOwnerByAnimeId is the same map the episode list uses to label
     * those rows; an ordinary entry leaves it empty and everything falls back
     * to currentAnime, which is then the right answer.
     */
    private fun enqueueByOwner(episodes: List<Episode>, enqueue: (Anime, List<DomainEpisode>) -> Unit) {
        if (episodes.isEmpty()) return
        val state = stateData.value
        val fallback = state.currentAnime ?: return
        episodes
            .groupBy { episode -> state.playlistOwnerByAnimeId[episode.anime_id] ?: fallback }
            .forEach { (anime, owned) ->
                val domainEpisodes = owned.mapNotNull { it.toDomainEpisode() }
                if (domainEpisodes.isNotEmpty()) enqueue(anime, domainEpisodes)
            }
    }
    // <-- AM (LOCAL_SOURCE_DOWNLOAD)

    /** Enqueues the nth-back episode for deletion if the delete-after-seen option is enabled. */
    private fun deleteEpisodeIfNeeded(chosenEpisode: Episode) {
        val currentEpisodePosition = stateData.value.currentPlaylist.indexOf(chosenEpisode)
        val removeAfterSeenSlots = downloadPreferences.removeAfterSeenSlots.get()
        val episodeToDelete = stateData.value.currentPlaylist.getOrNull(
            currentEpisodePosition - removeAfterSeenSlots,
        )
        episodeToDownload = null

        if (removeAfterSeenSlots != -1 && episodeToDelete != null) {
            enqueueDeleteSeenEpisodes(episodeToDelete)
        }
    }

    /** Enqueues [episode] for deletion (persisted across process death) until [deletePendingEpisodes] runs. */
    private fun enqueueDeleteSeenEpisodes(episode: Episode) {
        if (!episode.seen) return
        val anime = stateData.value.currentAnime ?: return
        viewModelScope.launchNonCancellable {
            downloadManager.enqueueEpisodesToDelete(listOf(episode.toDomainEpisode()!!), anime)
        }
    }

    /** Deletes all pending episodes in the background; errors are ignored. */
    fun deletePendingEpisodes() {
        viewModelScope.launchNonCancellable {
            downloadManager.deletePendingEpisodes()
        }
    }

    sealed class SaveImageResult {
        class Success(val uri: Uri) : SaveImageResult()
        class Error(val error: Throwable) : SaveImageResult()
    }

    fun setAsArt(artType: ArtType, imageStream: () -> InputStream) {
        val anime = stateData.value.currentAnime ?: return
        val episode = stateData.value.currentEpisode ?: return

        viewModelScope.launchNonCancellable {
            val result = try {
                when (artType) {
                    ArtType.Cover -> anime.editCover(coverManager, imageStream(), updateAnime, coverCache)
                    ArtType.Background -> anime.editBackground(
                        backgroundManager,
                        imageStream(),
                        updateAnime,
                        backgroundCache,
                    )
                    ArtType.Thumbnail -> episode.editThumbnail(anime, thumbnailManager, imageStream())
                }

                if (anime.isLocal() || anime.favorite) {
                    SetAsArt.Success
                } else {
                    SetAsArt.AddToLibraryFirst
                }
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Failed to set art" }
                SetAsArt.Error
            }
            _eventFlow.emit(Event.SetArtResult(result, artType))
        }
    }

    /**
     * Copies the screenshot to internal storage first (source formats vary, some need
     * decompressing) and shares it. Only the last shared image is kept.
     */
    fun shareImage(imageStream: () -> InputStream) {
        val anime = stateData.value.currentAnime ?: return
        val pos = playbackData.value.position

        val destDir = context.cacheImageDir

        val seconds = Utils.prettyTime(pos)
        val filename = generateFilename(anime, seconds) ?: return

        try {
            viewModelScope.launchIO {
                destDir.deleteRecursively()
                val uri = imageSaver.save(
                    image = Image.Screenshot(
                        inputStream = imageStream,
                        name = filename,
                        location = Location.Cache,
                    ),
                )
                _eventFlow.emit(Event.ShareImage(uri, seconds))
            }
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e)
        }
    }

    /** Saves the screenshot to the pictures directory, with a share/delete notification. */
    fun saveImage(imageStream: () -> InputStream) {
        val anime = stateData.value.currentAnime ?: return
        val pos = playbackData.value.position

        val notifier = SaveImageNotifier(context)
        notifier.onClear()

        val seconds = Utils.prettyTime(pos)
        val filename = generateFilename(anime, seconds) ?: return

        val relativePath = DiskUtil.buildValidFilename(anime.title)

        viewModelScope.launchNonCancellable {
            try {
                val uri = imageSaver.save(
                    image = Image.Screenshot(
                        inputStream = imageStream,
                        name = filename,
                        location = Location.Pictures(relativePath),
                    ),
                )
                notifier.onComplete(uri)
                _eventFlow.emit(Event.SavedImage(SaveImageResult.Success(uri)))
            } catch (e: Throwable) {
                notifier.onError(e.message)
                _eventFlow.emit(Event.SavedImage(SaveImageResult.Error(e)))
            }
        }
    }

    // TODO: Make use of nodes instead of saving to cache
    fun takeScreenshot(showSubtitles: Boolean): InputStream? {
        val filename = context.cacheDir.path + "/${System.currentTimeMillis()}_mpv_screenshot_tmp.png"
        val subtitleFlag = if (showSubtitles) "subtitles" else "video"

        mpvCommand("screenshot-to-file", filename, subtitleFlag)
        val tempFile = File(filename).takeIf { it.exists() } ?: return null
        val newFile = File("${context.cacheDir.path}/mpv_screenshot.png")

        newFile.delete()
        tempFile.renameTo(newFile)
        return newFile.takeIf { it.exists() }?.inputStream()
    }

    private fun generateFilename(
        anime: Anime,
        timePos: String,
    ): String? {
        val episode = stateData.value.currentEpisode ?: return null
        val filenameSuffix = " - $timePos"
        return DiskUtil.buildValidFilename(
            "${anime.title} - ${episode.name}".takeBytes(
                DiskUtil.MAX_FILE_NAME_BYTES - filenameSuffix.byteSize(),
            ),
        ) + filenameSuffix
    }

    // === Skip intro ===

    fun onChapterChanged(chapterIndex: Int?) {
        // AM (CHAPTER_LIST_FILE_GENERATION): as above - this resolves the index
        // against mpv's chapter-list, so while a load is outstanding both the
        // index and the list it is read against are the outgoing file's.
        if (isLoadFileOutstanding()) return
        if (chapterIndex == null) {
            updateStateData { it.copy(currentChapter = null) }
            return
        }

        val chapterList = mpv.getPropertyNode("chapter-list")?.toObject<List<ChapterNode>>(json)
            ?: emptyList()
        val chapter = if (chapterIndex == -1) {
            ChapterNode(
                time = 0.0f,
                "",
            )
        } else {
            chapterList.getOrNull(chapterIndex) ?: return
        }
        updateStateData { it.copy(currentChapter = chapter.toSegment()) }

        if (!introSkipEnabled) return
        val chapterType = chapter.chapterType

        if (chapterType == ChapterType.Other) {
            updateUiData { it.copy(skipIntroText = null) }
            updatePlaybackData { it.copy(netflixTimeout = null) }
        } else {
            if (netflixStyle) {
                // show a toast with the seconds before the skip
                viewModelScope.launch {
                    showMessage(
                        "Skip Intro: ${context.stringResource(
                            AYMR.strings.player_aniskip_dontskip_toast,
                            chapter.chapterTitle,
                            defaultWaitingTime,
                        )}",
                    )
                }
                updateUiData { it.copy(skipIntroText = context.stringResource(AYMR.strings.player_aniskip_dontskip)) }
                updatePlaybackData { it.copy(netflixTimeout = defaultWaitingTime) }
            } else if (autoSkip) {
                skipIntro(chapter.chapterTitle)
            } else {
                updateSkipIntroButton(chapterType)
            }
        }
    }

    private fun skipIntro(chapterName: String) {
        mpvCommand("add", "chapter", "1")
        showSeekText(true, context.stringResource(AYMR.strings.player_intro_skipped, chapterName))
    }

    private fun updateSkipIntroButton(chapterType: ChapterType) {
        val skipButtonString = chapterType.getStringRes()
        val skipIntroText = skipButtonString?.let { s ->
            context.stringResource(
                AYMR.strings.player_skip_action,
                context.stringResource(s),
            )
        }

        updateUiData { it.copy(skipIntroText = skipIntroText) }
        updateCastUiData { it.copy(skipIntroText = skipIntroText) }
    }

    fun onSkipIntro() {
        val chapterIndex = mpv.getPropertyInt("chapter") ?: return
        val chapterList = mpv.getPropertyNode("chapter-list")?.toObject<List<ChapterNode>>(json)
            ?: emptyList()
        val chapter = chapterList.getOrNull(chapterIndex) ?: return

        if ((playbackData.value.netflixTimeout ?: 0) > 0 && netflixStyle) {
            updatePlaybackData { it.copy(netflixTimeout = null) }
            updateSkipIntroButton(chapter.chapterType)
            return
        }

        updatePlaybackData { it.copy(netflixTimeout = null) }
        skipIntro(chapter.chapterTitle)
    }

    fun getAnimeSkipIntroLength(): Int {
        val default = gesturePreferences.defaultIntroLength.get()
        val anime = stateData.value.currentAnime ?: return default
        val skipIntroLength = anime.skipIntroLength
        val skipIntroDisable = anime.skipIntroDisable
        return when {
            skipIntroDisable -> 0
            skipIntroLength <= 0 -> default
            else -> anime.skipIntroLength
        }
    }

    fun setAnimeSkipIntroLength(skipIntroLength: Long) {
        val anime = stateData.value.currentAnime ?: return
        if (!anime.favorite) return
        if (skipIntroLength == getAnimeSkipIntroLength().toLong()) return
        viewModelScope.launchIO {
            setAnimeViewerFlags.awaitSetSkipIntroLength(anime.id, skipIntroLength)
            val newAnime = getAnime.await(anime.id)
            updateStateData { it.copy(currentAnime = newAnime) }
        }
    }

    /** AniSkip response for this episode; only works if tracking is enabled. */
    suspend fun aniSkipResponse(playerDuration: Int?): List<TimeStamp>? {
        val animeId = stateData.value.currentAnime?.id ?: return null
        var malId: Long?
        val episodeNumber = stateData.value.currentEpisode?.episode_number?.toInt() ?: return null
        if (getTracks.await(animeId).isEmpty()) {
            logcat(LogPriority.DEBUG) { "AniSkip: No tracks found for anime $animeId" }
            return null
        }

        getTracks.await(animeId).forEach { track ->
            val tracker = trackerManager.get(track.trackerId)
            malId = when (tracker) {
                is MyAnimeList -> track.remoteId
                is Anilist -> aniSkipApi.getMalIdFromAL(track.remoteId)
                else -> null
            }
            val duration = playerDuration ?: return null
            return malId?.let {
                aniSkipApi.getResult(it.toInt(), episodeNumber, duration.toLong())
            }
        }
        return null
    }

    // === Misc ===

    /** Starts a sleep timer; cancels the current one if [seconds] < 1. */
    fun startTimer(seconds: Int) {
        timerJob?.cancel()
        updatePlaybackData { it.copy(remainingTime = seconds) }
        if (seconds < 1) return
        timerJob = viewModelScope.launch {
            for (time in seconds downTo 0) {
                updatePlaybackData { it.copy(remainingTime = time) }
                delay(1.seconds)
            }
            setPropertyBoolean("pause", true)
            showMessage(AYMR.strings.toast_sleep_timer_ended)
        }
    }

    // === Data ===
    @Stable
    data class PlayerStateData(
        val isCasting: Boolean = false,
        val isLoadingCasting: Boolean = false,
        val isErrorCasting: Boolean = false,
        val isStopped: Boolean = false,
        val hasTrackers: Boolean = false,
        val incognitoMode: Boolean = false,
        val currentPlaylist: List<Episode> = emptyList(),
        val currentPlaylistIndex: Int = -1,
        // AM (PLAYBACK_QUEUE) -->
        /**
         * The queue's episode ids as they were when this playlist was built -
         * the same role [playlistShuffleSeed] plays for the shuffle. Compared
         * against the live queue in observeQueue to tell whether the playlist
         * still matches it.
         *
         * Every episode id in the queue, in order - which is now the whole
         * playlist, so this and the playlist are built from the same read.
         */
        val playlistQueueIds: List<Long> = emptyList(),
        // <-- AM (PLAYBACK_QUEUE)
        // AM (CUSTOM_EPISODE_ORDER) -->
        /**
         * Season of each playlist episode, or empty when the playlist has no
         * season boundaries to stop at (single season, or shuffled). See
         * setupEpisodeList and the season-advance prompt in eofReached.
         */
        val playlistSeasonById: Map<Long, Long> = emptyMap(),
        // <-- AM (CUSTOM_EPISODE_ORDER)
        // AM (NAMED_SEASONS) -->
        /** The entry's seasons in display order, for labelling them. */
        val playlistSeasons: List<EntrySeason> = emptyList(),
        // <-- AM (NAMED_SEASONS)
        // AM (EPISODE_NAMES) -->
        /** Display names for the playlist - custom names and single-episode source titles. */
        val playlistEpisodeNames: Map<Long, String> = emptyMap(),
        // AM (EPISODE_TAGS)
        val playlistEpisodeTags: Map<Long, List<String>> = emptyMap(),
        // <-- AM (EPISODE_NAMES)
        // AM (SHUFFLE_FOLLOWS_SEED) -->
        /** The shuffle seed [currentPlaylist] was ordered by; 0 means unshuffled. */
        val playlistShuffleSeed: Long = 0L,
        // <-- AM (SHUFFLE_FOLLOWS_SEED)
        // AM (PLAYLIST_SEARCH_SCOPE) -->
        /** The submitted search [currentPlaylist] was built from; empty means unscoped. */
        val playlistSearchQuery: String = "",
        /** [currentPlaylist] before the search narrowed it - what the dialog searches. */
        val playlistUnscoped: List<Episode> = emptyList(),
        // <-- AM (PLAYLIST_SEARCH_SCOPE)
        // AM (EPISODE_TAG_SEARCH) -->
        /** Merged children by their anime id; empty for an ordinary entry. */
        val playlistOwnerByAnimeId: Map<Long, Anime> = emptyMap(),
        /** Source name per source id, for the children above. */
        val playlistOwnerSourceNames: Map<Long, String> = emptyMap(),
        // <-- AM (EPISODE_TAG_SEARCH)
        // AM (QUEUE_BLOCK_STRUCTURE) -->
        /**
         * Which queue block each playlist episode belongs to.
         *
         * The queue's own grouping, carried into the player so navigation can
         * ask where one source's run ends - see PlaybackQueue.blockAt. Keyed
         * by episode id for the reason given there.
         */
        val playlistBlockByEpisodeId: Map<Long, Long> = emptyMap(),

        /**
         * Where the user left each block in this queued run, by block id - see
         * QueueBlock.lastPlayedEpisodeId. Absent for a block nothing has
         * played yet.
         */
        val playlistBlockLastPlayed: Map<Long, Long> = emptyMap(),

        // AM (PLAYLIST_SWIPE_ACTIONS)
        /** Download state per playlist episode - see observePlaylistDownloads. */
        val playlistDownloadStates: Map<Long, Download.State> = emptyMap(),

        // AM (PLAYBACK_SEEN_REACHES_PLAYLIST) -->
        /**
         * Episodes this session watched past the seen threshold.
         *
         * The playlist is a snapshot the player never refetches, and crossing
         * the threshold writes seen straight to the database, so the list had
         * no way to hear about it: an episode finished while the dialog was
         * open went on drawing itself unwatched. This is the one thing the
         * write can also say in state, and the list folds it into its own marks
         * (see EpisodeMarkState.syncPlaybackSeen).
         *
         * Ids only, and only ever added to: it says "playback made this seen",
         * which is a fact that does not stop being true, and so it cannot
         * fight the user unmarking the episode afterwards.
         */
        val playlistPlaybackSeen: Set<Long> = emptySet(),
        // <-- AM (PLAYBACK_SEEN_REACHES_PLAYLIST)
        /**
         * A block's seasons, resolved only once its group is first expanded -
         * see loadBlockSeasons. Absent means "not asked for yet", which the
         * list draws as a source with no season layer until the answer lands.
         */
        val playlistBlockSeasons: Map<Long, PlaylistSeasons> = emptyMap(),
        // <-- AM (QUEUE_BLOCK_STRUCTURE)
        // AM (PLAYLIST_SOURCE_IDENTITY) -->
        /**
         * The entry each queued episode was queued AS - the merge parent for an
         * episode of a merged entry, the entry itself otherwise.
         *
         * Distinct from [playlistOwnerByAnimeId], which answers which SOURCE an
         * episode came from. The two differ for exactly the cases the queue
         * made ordinary: a merged entry's children, and any episode of another
         * entry sitting in the same playlist.
         */
        val playlistQueuedEntryByEpisodeId: Map<Long, Anime> = emptyMap(),
        // <-- AM (PLAYLIST_SOURCE_IDENTITY)
        // AM (A_QUEUED_ENTRY_IS_WATCHED_NOT_SNAPSHOTTED) -->
        /**
         * The current row for every entry the playlist names, by anime id.
         *
         * [playlistOwnerByAnimeId] and [playlistQueuedEntryByEpisodeId] are
         * both snapshots, taken when the playlist is built and not taken again
         * - the playlist is deliberately not rebuilt for a change to an entry,
         * because rebuilding it is what decides play order. So everything the
         * queue displays ABOUT an entry was frozen at the moment it was
         * queued: adding a queued source to the library from the entry screen,
         * from the player's own heart, or from anywhere else left the queue
         * still drawing it as not in the library, and a renamed or
         * re-display-moded entry the same.
         *
         * This is the live half of the pair: observed per entry the playlist
         * names (see observePlaylistEntries) and read THROUGH by the accessors
         * below, so what the queue shows follows the row while what the queue
         * PLAYS still follows the snapshot it was built from. Absent for an id
         * whose first emission has not landed, which is what the fallback to
         * the snapshot is for - the queue reads as it did rather than blank.
         */
        val playlistLiveEntryByAnimeId: Map<Long, Anime> = emptyMap(),
        // <-- AM (A_QUEUED_ENTRY_IS_WATCHED_NOT_SNAPSHOTTED)
        val hasPreviousEpisode: Boolean = false,
        val hasNextEpisode: Boolean = false,
        // AM (EXTRA_LOCAL_FOLDERS) -->
        /** Whether to offer folder access - see publishCanGrantExternalFolder. */
        val canGrantExternalFolder: Boolean = false,
        // <-- AM (EXTRA_LOCAL_FOLDERS)
        val isEpisodeOnline: Boolean = false,
        val currentEpisode: Episode? = null,
        val currentAnime: Anime? = null,
        val currentSource: AnimeSource? = null,
        // AM (MERGED_SOURCES) -->
        /**
         * The real anime/source the CURRENTLY LOADED episode actually belongs
         * to - resolved fresh in loadEpisode() from the episode's own animeId.
         * Equal to currentAnime/currentSource for a normal (non-merged)
         * session, since every episode there already belongs to that same
         * anime; only diverges for a merged entry, where currentAnime stays
         * the stable library parent (MergedSource) throughout while this
         * tracks whichever child source the playing episode actually came
         * from. Anything that needs the CONTENT source for the episode on
         * screen right now - hoster/video fetching, HTTP headers, thumbnail
         * tiles, isDownload/isLocal checks - reads these, not
         * currentAnime/currentSource. Anything scoped to the library entry
         * itself - trackers, skip-intro length, the changeAnime() same-session
         * check - keeps reading currentAnime/currentSource unchanged.
         */
        val currentEpisodeAnime: Anime? = null,
        val currentEpisodeSource: AnimeSource? = null,
        // <-- AM (MERGED_SOURCES)
        val currentVideo: Video? = null,
        val videoHeight: Int = 0,
        val videoWidth: Int = 0,
        val maxVolume: Int,
        val volumeBoostCap: Int? = null,
        val hasLoadedTracks: Boolean = false,
        val hasLoadedSubs: Boolean = false,
        val hasLoadedAudio: Boolean = false,
        val chapters: List<Segment> = emptyList(),
        val currentChapter: Segment? = null,
        val aniskipChapters: List<TimeStamp> = emptyList(),
        val subtitleTracks: List<TrackNode> = emptyList(),
        val audioTracks: List<TrackNode> = emptyList(),
        val externalSubtitleTracks: List<MpvVideoTrack.External> = emptyList(),
        val externalAudioTracks: List<MpvVideoTrack.External> = emptyList(),
        val hosterList: List<Hoster> = emptyList(),
        val hosterState: List<HosterState> = emptyList(),
        val isPipAvailable: Boolean = false,
    ) {
        // AM (LOCAL_SOURCE_DOWNLOAD) -->
        /**
         * Whether this playlist has anything downloadable behind it.
         *
         * Derived rather than stored, for the same reason as [displayNameOf]
         * below: it is a question about the entry already in this state, and a
         * stored field would be one more thing every load path has to remember
         * to set. False for an external session, which has no entry, and for a
         * local one, whose episodes are already files on disk.
         *
         * A merged entry answers true off its parent; the per-episode owners
         * are resolved when the download is actually enqueued, where the
         * episodes being acted on are known.
         */
        val canDownloadEpisodes: Boolean
            get() = currentAnime != null && currentAnime.source != LocalSource.ID
        // <-- AM (LOCAL_SOURCE_DOWNLOAD)

        // AM (EPISODE_NAMES) -->
        /**
         * The episode's name as the episode list shows it: a custom name, then
         * a single-episode source's own title, then the source's episode name.
         *
         * Lives on the state rather than the ViewModel so the player's title
         * bar and its episode list resolve a name the same way the list does,
         * from one definition. Deriving it also means it cannot go stale: a
         * name copied into ui state at episode setup would keep whatever was
         * true at that moment, and an episode renamed from the entry screen
         * while the session is alive behind the mini player would not reach
         * the title.
         */
        fun displayNameOf(episode: Episode): String {
            return episode.id?.let { playlistEpisodeNames[it] } ?: episode.name
        }
        // <-- AM (EPISODE_NAMES)

        // AM (PLAYBACK_QUEUE) -->
        /**
         * Whether to show a number or a name for this episode, by its OWN
         * entry's setting.
         *
         * The playlist used the session entry's mode for every row, which is
         * right for a merged host - its children have no mode of their own
         * that the user ever set - but wrong for a queued episode of another
         * entry: in number mode it rendered "Episode 1" and never consulted
         * [displayNameOf] at all, so the single-episode naming rule could not
         * reach the row no matter what resolved it.
         *
         * Falls back to the session's entry, which is what every row got
         * before, so an episode whose owner is not resolved yet behaves as it
         * always did.
         */
        fun displayModeOf(episode: Episode): Long? {
            val owner = episode.anime_id?.let { ownerOf(it) }
            return owner?.displayMode ?: live(currentAnime)?.displayMode
        }
        // <-- AM (PLAYBACK_QUEUE)

        // AM (A_QUEUED_ENTRY_IS_WATCHED_NOT_SNAPSHOTTED) -->
        /**
         * [anime] as the database now holds it, or as it was snapshotted where
         * no emission has arrived for it yet.
         *
         * One place, so that every question the queue asks about an entry -
         * which are all of the accessors below - gets the same answer from the
         * same row. See [playlistLiveEntryByAnimeId].
         */
        private fun live(anime: Anime?): Anime? {
            val snapshot = anime ?: return null
            return playlistLiveEntryByAnimeId[snapshot.id] ?: snapshot
        }

        /** The owning entry for [animeId], live - see [live]. */
        private fun ownerOf(animeId: Long): Anime? = live(playlistOwnerByAnimeId[animeId])

        /** The entry [episodeId] was queued as, live - see [live]. */
        private fun queuedEntryOf(episodeId: Long): Anime? =
            live(playlistQueuedEntryByEpisodeId[episodeId])
        // <-- AM (A_QUEUED_ENTRY_IS_WATCHED_NOT_SNAPSHOTTED)

        // AM (PLAYLIST_SOURCE_IDENTITY) -->
        /**
         * The title of the source this episode came from, which is what the
         * player's title line names.
         *
         * Derived per episode rather than stored on ui state, for the same
         * reason as [displayNameOf]: a session's playlist can hold episodes of
         * entries other than the one it was opened on - a merged entry's
         * children, anything queued - and a title written once at load names
         * whichever entry happened to be first. Falls back to the entry the
         * episode was queued as, then to the session's own entry, so an
         * episode whose owner is not resolved yet reads as it always did.
         */
        fun sourceTitleOf(episode: Episode): String? {
            // AM (A_QUEUED_ENTRY_IS_WATCHED_NOT_SNAPSHOTTED): through the live
            // row, so a retitled entry is retitled here too.
            return episode.anime_id?.let { ownerOf(it) }?.title
                ?: episode.id?.let { queuedEntryOf(it) }?.title
                ?: live(currentAnime)?.title
        }

        /**
         * Whether this episode's source is one the library holds.
         *
         * A merged entry's children are deliberately never favorited
         * themselves - the parent is the library entry - so the question is
         * asked of the entry the episode was queued as when the source itself
         * says no. That is what makes a merged entry's episodes read as
         * library episodes while something queued from Browse does not.
         */
        fun isFromLibraryEntry(episode: Episode): Boolean {
            // AM (A_QUEUED_ENTRY_IS_WATCHED_NOT_SNAPSHOTTED): the same three
            // questions in the same order, asked of the live row rather than
            // the one the playlist was built from - which is what makes adding
            // a queued source to the library show up in the queue.
            val owner = episode.anime_id?.let { ownerOf(it) }
            if (owner?.favorite == true) return true
            val queuedEntry = episode.id?.let { queuedEntryOf(it) }
            if (queuedEntry != null) return queuedEntry.favorite
            return live(currentAnime)?.favorite == true
        }
        // <-- AM (PLAYLIST_SOURCE_IDENTITY)

        // AM (EPISODE_TAG_SEARCH) -->
        /**
         * What the search grammar sees for this episode. The owning entry is
         * the merged child where there is one, so tag: and source: mean that
         * child's rather than the parent's.
         */
        fun searchFieldsOf(episode: Episode): EpisodeSearchFields? {
            // AM (A_QUEUED_ENTRY_IS_WATCHED_NOT_SNAPSHOTTED): live, so a search
            // over the queue matches an entry's tags as they are now.
            val host = live(currentAnime) ?: return null
            val owner = episode.anime_id?.let { ownerOf(it) } ?: host
            return EpisodeSearchFields(
                displayName = displayNameOf(episode),
                episodeNumber = episode.episode_number.toDouble(),
                scanlator = episode.scanlator,
                anime = owner,
                sourceName = playlistOwnerSourceNames[owner.source]
                    ?: currentSource?.name.orEmpty(),
                // AM (EPISODE_TAGS)
                tags = episode.id?.let { playlistEpisodeTags[it] } ?: owner.genre.orEmpty(),
            )
        }
        // <-- AM (EPISODE_TAG_SEARCH)
    }

    @Stable
    data class PlayerUiData(
        val isLoadingHosters: Boolean = false,
        val isLoadingEpisode: Boolean = false,
        val previousPauseState: Boolean? = false,
        val hosterExpandedList: List<Boolean> = emptyList(),
        val selectedHosterVideoIndex: Pair<Int, Int> = Pair(-1, -1),
        // AM (EPISODE_NAMES) -->
        // mediaTitle removed: derived from stateData where it is shown, so a
        // rename reaches the player without an ordering dependency on when
        // the playlist's names were resolved.
        // <-- AM (EPISODE_NAMES)
        val animeTitle: String = "",
        val controlsShown: Boolean = true,
        val seekBarShown: Boolean = true,
        val isControlsLocked: Boolean = false,
        val playerUpdate: PlayerUpdates = PlayerUpdates.None,
        val isBrightnessSliderShown: Boolean = false,
        val isVolumeSliderShown: Boolean = false,
        val sheetShown: Sheets = Sheets.None,
        val panelShown: Panels = Panels.None,
        val dialogShown: Dialogs = Dialogs.None,
        val dismissSheet: Boolean = false,
        val fontList: List<String> = emptyList(),
        val customButtons: List<CustomButton> = emptyList(),
        val customToggleStates: Map<Long, Boolean> = emptyMap(),
        val primaryButtonTitle: String = "",
        val primaryButton: CustomButton? = null,
        val skipIntroText: String? = null,

        // Prefs
        val reduceMotion: Boolean = false,
        val playerTimeToDisappearMs: Int = 4000,
        val swapVolumeAndBrightness: Boolean = false,
        val boostCap: Int = 30,
        val displayVolumeAsPercentage: Boolean = true,
        val showLoadingCircle: Boolean = true,
        val invertDuration: Boolean = false,
        val smoothSeeking: Boolean = false,
        val autoPlayEnabled: Boolean = false,
        // AM (CUSTOM_EPISODE_ORDER) -->
        /** Pending "continue to next season?" decision - see eofReached. */
        val seasonAdvancePrompt: SeasonAdvancePrompt? = null,
        // <-- AM (CUSTOM_EPISODE_ORDER)
        val showChapterIndicator: Boolean = true,
        val playerSpeedPref: Float = 1f,
        val enableCast: Boolean = false,
    )

    // AM (CUSTOM_EPISODE_ORDER) -->
    @Stable
    data class SeasonAdvancePrompt(
        val nextEpisodeId: Long,
        val finishedSeason: Long,
        val nextSeason: Long,
    )
    // <-- AM (CUSTOM_EPISODE_ORDER)

    @Stable
    data class PlayerPlaybackData(
        val paused: Boolean = false,
        val position: Int = 0,
        val duration: Int = 0,
        val currentVolume: Int,
        val currentBrightness: Float,
        val currentOrientation: Int? = null,
        val isSeeking: Boolean = false,
        val isGestureSeeking: Boolean = false,
        val seekPosition: Float = 0f,
        val thumbnailImage: ImageBitmap? = null,
        val thumbnailInfo: ThumbnailInfo? = null,
        val seekText: String? = null,
        val doubleTapSeekAmount: Int = 0,
        val isSeekingForwards: Boolean = false,
        val gestureSeekAmount: Pair<Int, Int>? = null,
        val remainingTime: Int = 0,
        val netflixTimeout: Int? = null,
        // AM (PLAYING_IS_POSITION_ADVANCING) -->
        /**
         * True while this session wants to be playing and is not getting
         * anywhere - see the watcher that sets it. The one thing the loading
         * indicator reads.
         */
        val stalled: Boolean = false,
        // <-- AM (PLAYING_IS_POSITION_ADVANCING)
    )

    sealed interface PlayerEvent {
        data object ChangeAspect : PlayerEvent
        data class ChangeSpeed(val value: Float) : PlayerEvent
        data object CycleRotation : PlayerEvent
        data object EnterPip : PlayerEvent
        // AM (PIP_BRING_MAIN_TO_FRONT_FIX) -->
        // Distinct from EnterPip above on purpose: EnterPip is the dedicated PIP
        // button's event and must stay plain PIP entry, nothing else. This one is
        // only for the two back-press triggers (see PlayerScreen.kt's
        // handleBackPress) - PlayerActivity's handling of it additionally brings
        // MainActivity to front. Keeping them as separate PlayerEvent/Event cases
        // rather than a shared one with a flag means the dedicated PIP button can
        // never accidentally pick up the extra behavior by sharing a code path
        // with back - confirmed by the user this was happening before the split.
        data object EnterPipFromBack : PlayerEvent
        // <-- AM (PIP_BRING_MAIN_TO_FRONT_FIX)
        data class ExecuteCustomButton(val long: Boolean) : PlayerEvent
        data class ExecuteCustomButtonById(val id: Long, val input: ControlInput) : PlayerEvent
        data class LockControls(val lock: Boolean) : PlayerEvent
        data class NextEpisode(val next: Boolean) : PlayerEvent
        // AM (QUEUE_SOURCE_STEP)
        data class NextSource(val next: Boolean) : PlayerEvent
        data object PlayPause : PlayerEvent
        data class Seek(val position: Int) : PlayerEvent
        data class SeekFinished(val position: Int) : PlayerEvent
        data class SetAutoPlay(val value: Boolean) : PlayerEvent
        data class SetPanel(val panel: Panels) : PlayerEvent
        data class SetSheet(val sheet: Sheets) : PlayerEvent
        data class ShowBrightnessSlider(val show: Boolean) : PlayerEvent
        data object ShowEpisodeDialog : PlayerEvent
        data class ShowPlayerUpdate(val update: PlayerUpdates) : PlayerEvent
        data class ShowVolumeSlider(val show: Boolean) : PlayerEvent
        data object SkipIntro : PlayerEvent
        data object ToggleDurationTimer : PlayerEvent
        // AM (A_LOOPING_IS_THE_USERS_CALL)
        data object ToggleLoop : PlayerEvent
    }

    // AM (NEXT_EPISODE_PREFETCH) -->
    companion object {
        // AM (ADAPTIVE_TIMELINE) -->
        /** How often the local buffer ahead of the reader is topped up. */
        private const val TIMELINE_AHEAD_POLL_MS = 2000L

        /** How long speculative rendition indexing waits for playback to settle. */
        private const val TIMELINE_INDEX_DELAY_MS = 2000L

        /**
         * Slack over mpv's own minimum part length, for the time between
         * reading where the reader is and mpv acting on the command.
         */
        private const val TIMELINE_COMMAND_SLACK = 0.5
        // <-- AM (ADAPTIVE_TIMELINE)

        // AM (ADAPTIVE_QUALITY) -->
        /**
         * Fraction of the measured rate a rendition is allowed to need.
         *
         * media3's DEFAULT_BANDWIDTH_FRACTION, unchanged at 0.7, and for the
         * reason it is 0.7 there: the estimate is of what has been delivered,
         * not of what is guaranteed, so a rendition picked to need all of it
         * starves the moment the rate dips. The margin is what the viewer is
         * paying for a change they never see.
         */
        private const val TIMELINE_BANDWIDTH_FRACTION = 0.7

        /**
         * How many connections to the source a sustained rate is asked about.
         *
         * One. The obvious answer is two - the player's read and the ahead-fetch
         * - and it is wrong, because the depth was moved into the proxy: the
         * player reads what it needs off local storage over loopback and opens
         * nothing upstream unless the proxy has fallen behind the reader. In the
         * state this is predicting, one fetcher is pulling bytes and nothing
         * else is.
         *
         * Two is the right number for the instant of a handover, when the
         * current rendition's fetch and the incoming one's run together, and
         * that is the deadline test's question rather than this one's. Asking
         * for two here would halve every answer - a per-connection figure for
         * contention that is not happening - and hold the viewer a rendition or
         * more below what their connection can carry.
         */
        private const val TIMELINE_RATE_CONNECTIONS = 1

        /**
         * How old an estimate a sustained-rate selection will accept: any age.
         *
         * A full buffer fetches nothing, and a link nothing is being pulled over
         * produces no samples, so any expiry at all means the rate reads unknown
         * for exactly as long as the buffer stays healthy - which is the one
         * state in which an up-switch is safe to make. A five-second expiry made
         * that failure immediate.
         *
         * Safe to accept an old figure here because acting on it is what proves
         * it: a switch starts fetching, fetching produces samples, and two
         * samples move the estimate most of the way to the truth. A rendition
         * taken on a figure that has gone stale is corrected within a couple of
         * seconds, with the whole local buffer still standing between the
         * mistake and anything the viewer sees. The deadline test, which commits
         * to a handover at a particular instant, passes its own strict age.
         */
        private const val TIMELINE_RATE_ANY_AGE = Long.MAX_VALUE

        /**
         * Buffer below which an up-switch is not worth making, as a fraction of
         * the depth the viewer asked for.
         *
         * media3's ten seconds against the fifty its load control holds.
         */
        private const val TIMELINE_UP_BUFFER_FRACTION = 0.2

        /**
         * Buffer above which a down-switch is deferred, as the same fraction.
         *
         * media3's twenty-five seconds against that same fifty.
         */
        private const val TIMELINE_DOWN_BUFFER_FRACTION = 0.5

        /**
         * Connections the deadline test asks the rate about.
         *
         * Two, and here the obvious answer is the right one: at the instant a
         * replacement is landing, the rendition being replaced is still being
         * held ahead and the incoming one is being fetched, so both are pulling
         * from the same source at once. This is the contended moment that the
         * sustained question is not about.
         */
        private const val TIMELINE_DEADLINE_CONNECTIONS = 2

        /**
         * How old an estimate the deadline test will accept.
         *
         * Short, unlike the sustained rate's, because the two are answering
         * different kinds of question. A rendition choice is a guess that
         * corrects itself within seconds; a replacement is a commitment that
         * bytes will be somewhere by a particular instant, and missing it is a
         * stall at the handover. So this one refuses anything that might
         * describe a link that is no longer there, and a refusal means the
         * replacement does not happen - which costs a switch, not a stall.
         */
        private const val TIMELINE_DEADLINE_RATE_MAX_AGE_NANOS = 5L * 1_000_000_000L
        // <-- AM (ADAPTIVE_QUALITY)

        private const val QUALITY_SWITCH_TIMEOUT_MS = 30_000L
        private const val QUALITY_SWITCH_POLL_MS = 100L
        private const val QUALITY_SWITCH_MAX_RESCHEDULES = 3

        // AM (EXTERNAL_FOLDER_GRANT) -->
        private const val EXTERNAL_STORAGE_PROVIDER = "com.android.externalstorage.documents"
        private const val PRIMARY_VOLUME_PATH = "/storage/emulated/0"
        // <-- AM (EXTERNAL_FOLDER_GRANT)

        // AM (PERSIST_ON_CADENCE) -->
        /** Backstop write interval between the event-driven saves. */
        // AM (PLAYING_IS_POSITION_ADVANCING) -->
        /** How often the position is checked for movement. */
        private const val STALL_TICK_MS = 250L

        /**
         * How long it may stand still before that counts as loading.
         *
         * Longer than a frame interval and longer than a seek takes to settle,
         * so an ordinary seek or a loop turning over never raises it; short
         * enough that a real stall shows an indicator while the user is still
         * wondering why nothing is happening.
         */
        private const val STALL_AFTER_MS = 700L
        // <-- AM (PLAYING_IS_POSITION_ADVANCING)

        private const val PERSIST_INTERVAL_SECONDS = 5
        // <-- AM (PERSIST_ON_CADENCE)

        /** How long a prefetched, resolved hoster link is trusted. */
        private const val PREFETCH_TTL_MS = 5L * 60L * 1000L

        // AM (RESOLVED_EPISODES_KEPT) -->
        /**
         * How many resolves are held: the next, the one just left, and one
         * spare for a second step back. Deliberately small - each entry pins
         * resolved video lists, and a queue neighbourhood is all that stepping
         * back and forth touches.
         */

        // AM (PREPARED_EPISODE_SWITCH) -->
        /**
         * Episodes kept open on their own instance: the one just left, and one
         * more for a second step back. The live instance is not one of these,
         * so the real ceiling is this plus one, plus one more while a switch is
         * being prepared.
         *
         * Each costs a decoder session, and MediaCodec instances are finite -
         * fewer at high resolution - so this is the knob to turn down if a
         * switch starts failing to open its file at all.
         */
        private const val RETAINED_SESSIONS = 2

        // AM (A_RETAINED_SESSION_IS_A_FILE_NOT_A_POSITION)
        /** How far a retained instance may already be from the resume point. */
        private const val RETAINED_RESUME_TOLERANCE_SECONDS = 1.0

        // AM (THE_PLAYER_STARTS_WHEN_A_FRAME_IS_ON_SCREEN)
        /** How long to hold playback waiting for the first on-screen frame. */
        private const val FIRST_FRAME_ON_SCREEN_TIMEOUT_MS = 2_000L

        // AM (INSTANCE_BUDGET_INCLUDES_THE_SPARE) -->
        /**
         * The most episode instances this session has open at once, counting
         * the live one and one being prepared. A split-audio entry also holds a
         * companion instance for its audio stream, so this bounds sessions,
         * not raw mpv instances.
         */
        private const val MAX_PLAYER_INSTANCES = 3
        // <-- AM (INSTANCE_BUDGET_INCLUDES_THE_SPARE)
        // <-- AM (PREPARED_EPISODE_SWITCH)
        // <-- AM (RESOLVED_EPISODES_KEPT)

        // AM (PREFETCH_FOLLOWS_THE_QUEUE) -->
        /**
         * How often the next episode is re-resolved while it stays next.
         *
         * Inside [PREFETCH_TTL_MS] by a minute, so the held result is replaced
         * before it can age out rather than expiring and leaving the transition
         * with nothing. That margin is what makes starting early safe: the link
         * handed to the loadfile is at most this old whether the episode ran for
         * two minutes or forty.
         */
        private const val PREFETCH_REFRESH_MS = 4L * 60L * 1000L

        /**
         * How long to wait before trying again after a failed resolve.
         *
         * Short enough to recover from a transient failure well inside an
         * episode, long enough that a source which is simply down is not polled
         * at speed for the whole of one.
         */
        private const val PREFETCH_RETRY_MS = 30L * 1000L
        // <-- AM (PREFETCH_FOLLOWS_THE_QUEUE)

        // AM (PINCH_ZOOM): the zoom constants moved with the state machine,
        // to VideoZoomState.

        // AM (EXTERNAL_STREAM_COVER) -->
        // The lead-in a captured frame needs to be the video rather than the
        // black frame mpv opens on, and the cache directory a capture waits in
        // until the entry is favorited and it can be promoted.
        private const val COVER_CAPTURE_LEAD_IN_MS = 3000L
        private const val EXTERNAL_ARTWORK_DIR = "external_artwork"
        // <-- AM (EXTERNAL_STREAM_COVER)
        // <-- AM (PINCH_ZOOM)
    }
    // <-- AM (NEXT_EPISODE_PREFETCH)

    sealed interface Event {
        data object EnterPip : Event
        data object EnterPipFromBack : Event
        data class EpisodeTitle(val name: String) : Event
        data object Finish : Event
        data class InitialEpisodeError(val error: Throwable) : Event
        data class SavedImage(val result: SaveImageResult) : Event
        data class SetArtResult(val result: SetAsArt, val artType: ArtType) : Event
        data class SetKeyboard(val show: Boolean) : Event
        data class ShareImage(val uri: Uri, val seconds: String) : Event
        data class ToastResource(val stringRes: StringResource) : Event
        data class ToastString(val string: String) : Event
        data object ToggleKeyboard : Event
        data class UpdateDiscordRPC(val paused: Boolean, val position: Int? = null) : Event
    }
}

// AM (DUMMY_PIP_REAL_VIDEO_RECT) -->
/**
 * mpv's own report of the surface it rendered into and the letterbox margins it
 * left around the video inside it (osd-dimensions).
 *
 * Top-level rather than nested in [PlayerViewModel.State] so the dummy pip can
 * take it as a plain parameter without depending on the whole state object.
 */
data class VideoOutputRect(
    val surfaceWidth: Int,
    val surfaceHeight: Int,
    val marginLeft: Int,
    val marginTop: Int,
    val marginRight: Int,
    val marginBottom: Int,
) {
    /** Width of the drawn video inside the surface, in surface px. */
    val videoWidth: Int get() = (surfaceWidth - marginLeft - marginRight).coerceAtLeast(0)

    /** Height of the drawn video inside the surface, in surface px. */
    val videoHeight: Int get() = (surfaceHeight - marginTop - marginBottom).coerceAtLeast(0)

    /** True when the rect describes a real, non-degenerate drawn video. */
    val isUsable: Boolean get() = videoWidth > 0 && videoHeight > 0
}
// <-- AM (DUMMY_PIP_REAL_VIDEO_RECT)
