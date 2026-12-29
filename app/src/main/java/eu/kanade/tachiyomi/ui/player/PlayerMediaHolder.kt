package eu.kanade.tachiyomi.ui.player

// AM (SERVICE_OWNED_PLAYER) -->
import android.content.Context
import animiru.domain.player.model.ControlSurface
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadata
import android.media.MediaMetadataRetriever
import android.media.session.MediaSession
import android.media.session.PlaybackState
// AM (BLUETOOTH_DISCONNECT_PAUSE_FIX) -->
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
// <-- AM (BLUETOOTH_DISCONNECT_PAUSE_FIX)
import eu.kanade.tachiyomi.ui.player.mpv.MPVPlayer
import eu.kanade.tachiyomi.ui.player.mpv.MpvInstancePool
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
// <-- AM (SERVICE_OWNED_PLAYER)
// AM (BACKGROUND_SKIP_FIX) -->
import androidx.core.graphics.drawable.toBitmap
import androidx.core.net.toUri
import aniyomi.player.clip.ClipPlayback
import animiru.domain.player.service.PlayerPreferences
import coil3.asDrawable
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.size.Size
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.source.ExternalStreamSource
import eu.kanade.tachiyomi.ui.player.components.HosterState
import eu.kanade.tachiyomi.ui.player.loader.EpisodeLoader
import eu.kanade.tachiyomi.ui.player.loader.HosterLoader
import kotlinx.coroutines.launch
import logcat.LogPriority
import mihon.app.di.appGraph
import eu.kanade.domain.anime.interactor.IsAdultContent
import eu.kanade.tachiyomi.data.notification.NotificationContentGate
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.anime.interactor.GetAnime
import tachiyomi.i18n.animiru.AMMR
import tachiyomi.domain.anime.model.Anime
import tachiyomi.domain.anime.model.asAnimeCover
import tachiyomi.domain.episode.interactor.GetEpisode
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.image.LocalCoverManager
import tachiyomi.source.local.image.LocalEpisodeThumbnailManager
import tachiyomi.source.local.image.VideoFrameUrl
import tachiyomi.source.local.isLocal
// <-- AM (BACKGROUND_SKIP_FIX)

/**
 * Owns the single, long-lived [MPVPlayer] instance and its [MediaSession].
 *
 * [PlayerMediaHolder] is the future home for everything that currently lives on
 * [PlayerViewModel] and dies with it - the mpv instance, the MediaSession, and
 * current playback/episode state. It's constructed once by
 * [PlayerBackgroundPlaybackService] and outlives any single [PlayerActivity]
 * instance, so reattaching a new or recreated Activity never has to fight over
 * player identity.
 *
 * AM (SYNCHRONOUS_HOLDER_LOOKUP_FIX) -->
 * Ownership model, updated: the class doc above originally described
 * PlayerViewModel unconditionally constructing its own MPVPlayer at
 * construction time and handing it off via [adopt] once the (always-async)
 * Service bind completed, discarding it as an orphan if a canonical player
 * already existed - deferred as "the migration plan's step 3" at the time.
 * That gap turned out to be a genuine, confirmed source of native mpv/JNI
 * crashes: constructing a full native mpv context (MPVPlayer's own init{}
 * eagerly builds one, not a lightweight placeholder) only to immediately
 * discard it moments later, while the actual canonical player is concurrently
 * alive and active, is exactly the kind of rapid construct-then-destroy cycle
 * against shared native/OS state (audio focus, hardware decoder slots, the GL/
 * EGL output target) that isn't safe to assume is race-free. This happened on
 * literally every reopen after backgrounding, since the Service (and this
 * holder) are specifically kept alive across that transition.
 *
 * [current] closes that gap without the disruption of making `player`
 * genuinely async everywhere it's read throughout PlayerViewModel (a much
 * larger, riskier change) - PlayerBackgroundPlaybackService and this holder
 * run in the same process as the Activity, so there's no real reason
 * PlayerViewModel needs to wait for bindService()'s async Binder round-trip
 * just to find out whether a live holder already exists; a same-process
 * static reference answers that synchronously, at the exact point
 * PlayerViewModel's own property initializer needs to decide whether
 * constructing a new MPVPlayer is even necessary. [adopt]'s existing
 * first-wins/de-dup contract is unchanged and still runs as the safety net
 * for any case this synchronous check doesn't catch (e.g. two ViewModels
 * genuinely racing to construct at the same instant).
 * <-- AM (SYNCHRONOUS_HOLDER_LOOKUP_FIX)
 */
// AM (PLAYER_OVERLAY_MIGRATION) -->
// AM (CONTENT_AGNOSTIC_SESSION) -->
// PlaybackRequest moved to PlaybackRequest.kt, where it is now a sealed
// hierarchy rather than one library-shaped data class. Still top-level, for the
// resolution reason requestPlayback()'s doc comment records - just no longer
// squatting in this file.
// <-- AM (CONTENT_AGNOSTIC_SESSION)
// <-- AM (PLAYER_OVERLAY_MIGRATION)

class PlayerMediaHolder(
    private val context: Context,
    // AM (BACKGROUND_SKIP_FIX) -->
    private val getAnime: GetAnime = context.appGraph.getAnime,
    private val getEpisode: GetEpisode = context.appGraph.getEpisode,
    private val sourceManager: SourceManager = context.appGraph.sourceManager,
    private val playerPreferences: PlayerPreferences = context.appGraph.playerPreferences,
    // AM (HIDE_NOTIFICATION_CONTENT) -->
    // AM (ADULT_NOTIFICATIONS): the gate rather than the switch, so 18+ only
    // applies here too; the verdict it is given is resolved with the artwork.
    private val notificationContentGate: NotificationContentGate = context.appGraph.notificationContentGate,
    private val isAdultContent: IsAdultContent = context.appGraph.isAdultContent,
    // <-- AM (HIDE_NOTIFICATION_CONTENT)
    private val coverManager: LocalCoverManager = context.appGraph.coverManager,
    private val episodeThumbnailManager: LocalEpisodeThumbnailManager = context.appGraph.episodeThumbnailManager,
    // <-- AM (BACKGROUND_SKIP_FIX)
) {
    // AM (EXTERNAL_SCREEN_CONSUMER_FIX) -->
    // Set true (via a DisposableEffect) by any consumer OTHER than
    // PlayerActivity currently showing this holder's session - initially
    // PlayerVoyagerScreenSpike, adopting a live session per its own doc
    // comment. PlayerActivity.onDestroy()'s genuine-teardown-vs-preserve
    // decision (see that function's own doc comments: DUPLICATE_INSTANCE_
    // SELF_TERMINATE / PIP_FINISH_NOT_MOVETASKTOBACK) was built when
    // PlayerActivity was the only possible consumer, so "this Activity is
    // being destroyed for real" and "the session is over" were the same
    // fact. They no longer are: confirmed live on-device (2026-09-06) that
    // pushing PlayerVoyagerScreenSpike onto MainActivity's Navigator while
    // PlayerActivity was still the foreground Activity caused Android to
    // genuinely finish() PlayerActivity shortly after, and its teardown
    // path - unaware anything else had already taken over display - called
    // through to MPVPlayer.release() and tore down the very
    // persistentSurfaceTexture the new consumer had just started using,
    // producing a real "Missing surface pointer" mpv fatal. This flag is
    // the fix: PlayerActivity's own onDestroy() now defers to a live
    // external consumer's presence instead of assuming its own destruction
    // is authoritative. Still only a partial fix - PlayerActivity remains
    // the sole path that can construct a session from scratch (starts the
    // Service, binds it) until MainActivity/the real player Screen can do
    // that itself without going through PlayerActivity at all; this only
    // protects a session PlayerActivity already started and handed off.
    // AM (PLAYER_OVERLAY_MIGRATION) -->
    // Converted to StateFlow-backed, same shape as isDummyPipActive's own
    // DUMMY_PIP_NOT_OBSERVABLE_FIX - PlayerOverlay (see that composable's
    // own doc comment) needs to reactively show/hide based on this now,
    // which a plain var never notifies Compose about.
    private val _hasExternalScreenConsumer = MutableStateFlow(false)
    val hasExternalScreenConsumerFlow = _hasExternalScreenConsumer.asStateFlow()
    var hasExternalScreenConsumer: Boolean
        get() = _hasExternalScreenConsumer.value
        set(value) { _hasExternalScreenConsumer.value = value }
    // <-- AM (PLAYER_OVERLAY_MIGRATION)
    // <-- AM (EXTERNAL_SCREEN_CONSUMER_FIX)

    // AM (DUMMY_PIP_REPORTS_WINDOW_RECT) -->
    /**
     * The mini player's resting on-screen rect, or null when no window is up.
     *
     * Written by PlayerHostScreen from the window's own report, read by MainActivity
     * when it builds PiP params: entering real PiP while the mini player is up has
     * to hand the system THAT rect as the source-rect hint, not the fullscreen
     * video's, or it has nothing to morph from and resizes the whole window instead.
     *
     * Lives here because the window and the Activity have no other connection -
     * DummyPipWindow deliberately knows nothing about the holder, and MainActivity
     * cannot reach into the composition.
     *
     * A flow rather than a plain var because the Activity has to re-register params
     * with the OS when it changes: an auto-enter uses whatever was last pushed, so a
     * stale rect would be the one the system animates from.
     */
    private val _dummyPipWindowRect = MutableStateFlow<DummyPipWindowRect?>(null)
    val dummyPipWindowRectFlow = _dummyPipWindowRect.asStateFlow()
    var dummyPipWindowRect: DummyPipWindowRect?
        get() = _dummyPipWindowRect.value
        set(value) { _dummyPipWindowRect.value = value }
    // <-- AM (DUMMY_PIP_REPORTS_WINDOW_RECT)

    // AM (DUMMY_PIP) -->
    // True while the floating in-app mini-player (triggered from
    // PlayerScreen's back handler when pipOnExit is enabled - see
    // handleBackPress()'s own doc comment) is showing instead of the real,
    // fullscreen PlayerHostScreen. Deliberately separate from
    // hasExternalScreenConsumer, not a replacement for it: consumers of
    // hasExternalScreenConsumer (MainActivity's key handling, the now-
    // playing lookups, etc.) mean "is there a live foreground consumer of
    // this session at all", which is still true while the dummy pip is
    // showing - only the video's actual on-screen size/visibility changed,
    // not whether the app is actively driving this session. Folding this
    // into hasExternalScreenConsumer instead of adding a second flag would
    // have silently disabled hardware key handling and the now-playing
    // indicator any time the dummy pip was up, for no reason connected to
    // what those actually gate on.
    //
    // What DOES need to key off this specifically: real self-PIP eligibility
    // (MainActivity.buildSelfPipParams()/enterSelfPipIfEligible()) - entering
    // real PIP would otherwise capture whatever's currently laid out
    // on-screen, which while the dummy pip is up is the small floating
    // window, not the fullscreen video. Real self-PIP is intentionally
    // skipped entirely while this is true (see those two functions' own
    // doc comments) rather than attempting to force a fullscreen restore
    // first - the same ordering problem EXTERNAL_SCREEN_CONSUMER_ORDERING_FIX
    // hit (Android's leave-app snapshot can beat Compose recomposition) would
    // apply here too, and needs real on-device verification before relying
    // on it, not an assumption baked into this first pass.
    //
    // AM (DUMMY_PIP_NOT_OBSERVABLE_FIX) -->
    // Was a plain `var`, same shape as hasExternalScreenConsumer above -
    // confirmed on-device this doesn't work for this particular flag:
    // DummyPipOverlay observes PlayerMediaHolder.currentFlow to know which
    // holder to render, but that StateFlow only re-emits when the holder
    // *instance* changes (a session starting/stopping), not when a plain
    // field on the same still-current instance is mutated. hasExternalScreen-
    // Consumer never needed this - every read of it is an imperative check
    // inside a plain function/callback (onKeyDown, buildSelfPipParams, this
    // screen's own onDispose), never something a @Composable needs to
    // recompose live off. This flag is different: DummyPipOverlay's own
    // visibility has to react to it changing, in real time, with nothing
    // else forcing a recomposition when it does. Backed by a StateFlow now,
    // for exactly that; every existing plain-Boolean call site
    // (isDummyPipActive = true, if (holder.isDummyPipActive)) keeps working
    // unchanged through the property below - only DummyPipOverlay itself
    // needs to switch to collecting isDummyPipActiveFlow instead.
    private val _isDummyPipActive = MutableStateFlow(false)
    val isDummyPipActiveFlow = _isDummyPipActive.asStateFlow()
    var isDummyPipActive: Boolean
        get() = _isDummyPipActive.value
        set(value) { _isDummyPipActive.value = value }
    // <-- AM (DUMMY_PIP_NOT_OBSERVABLE_FIX)
    // <-- AM (DUMMY_PIP)

    // AM (SYNCHRONOUS_HOLDER_LOOKUP_FIX) -->
    companion object {
        // AM (PLAYLIST_PROGRESS)
        /** How often [livePositionMs] samples mpv. One second: it feeds a mm:ss label. */
        private const val POSITION_SAMPLE_INTERVAL_MS = 1_000L

        // AM (IDLE_SESSION_COST_FIX) -->
        /** How often the live media state is pushed while playback is actually running. */
        private const val LIVE_PUSH_INTERVAL_MS = 15_000L
        // <-- AM (IDLE_SESSION_COST_FIX)

        // AM (EXTERNAL_STREAM_COVER)
        /** How long artwork resolution waits for a stream entry's captured cover. */
        private const val EXTERNAL_COVER_WAIT_MS = 30_000L

        // AM (NOW_PLAYING_INDICATOR) -->
        // Backing StateFlow so UI (e.g. the episode list) can react to a holder
        // being created/released, not just read the value once. [current] stays
        // as a plain property over this for every existing synchronous call site.
        private val _current = MutableStateFlow<PlayerMediaHolder?>(null)
        val currentFlow = _current.asStateFlow()
        // <-- AM (NOW_PLAYING_INDICATOR)

        /**
         * The currently-alive holder for this process, if any. Set the moment a
         * holder is constructed, cleared on [release] - self-managed rather than
         * requiring [PlayerBackgroundPlaybackService] to remember to do it, since
         * this holder's own construction/release lifecycle is already the
         * authoritative signal for whether a live session exists.
         */
        var current: PlayerMediaHolder?
            // AM (NOW_PLAYING_INDICATOR) -->
            get() = _current.value
            private set(value) { _current.value = value }
            // <-- AM (NOW_PLAYING_INDICATOR)

        // AM (STREAMING_PLAYBACK_SIGNAL) -->
        /**
         * Whether a session is currently PLAYING media that is coming off the
         * network - streamed, or served through a source's local HTTP server,
         * which still fetches remotely. False while paused, while playing a
         * downloaded or local file, and whenever no session exists.
         *
         * Exists so the downloader can yield to playback (see Downloader's own
         * note). Written by PlayerViewModel, which is the only thing that knows
         * both what is loaded and whether it is actually running.
         */
        private val _streamingPlaybackActive = MutableStateFlow(false)
        val streamingPlaybackActive = _streamingPlaybackActive.asStateFlow()

        fun setStreamingPlaybackActive(active: Boolean) {
            _streamingPlaybackActive.value = active
        }
        // <-- AM (STREAMING_PLAYBACK_SIGNAL)

        // AM (PLAYBACK_STARVED_SIGNAL) -->
        /**
         * Whether playback is currently stopped waiting for its own buffer - mpv's
         * `paused-for-cache`. Distinct from [streamingPlaybackActive], which only
         * says the player is pulling from the network: this says it has run out and
         * the picture is frozen, which is the point at which anything else sharing
         * the connection should yield almost entirely.
         */
        private val _playbackStarved = MutableStateFlow(false)
        val playbackStarved = _playbackStarved.asStateFlow()

        fun setPlaybackStarved(starved: Boolean) {
            _playbackStarved.value = starved
        }
        // <-- AM (PLAYBACK_STARVED_SIGNAL)

        // AM (MEASURED_BANDWIDTH_SHARE) -->
        /**
         * How full the player's read-ahead buffer is against its own target, 0f to
         * 1f, or null when nothing is streaming.
         *
         * This is the signal a bandwidth split should key on, rather than "is
         * something playing". A stream the connection comfortably outruns - a lower
         * quality than the link can carry - sits pegged at 1f, which means playback
         * has headroom and a download competing for it costs nothing. A stream that
         * cannot keep up sits low. The number says how much trouble playback is in,
         * which is the only thing that should decide what a download is allowed.
         */
        private val _playbackBufferFill = MutableStateFlow<Float?>(null)
        val playbackBufferFill = _playbackBufferFill.asStateFlow()

        fun setPlaybackBufferFill(fill: Float?) {
            _playbackBufferFill.value = fill
        }
        // <-- AM (MEASURED_BANDWIDTH_SHARE)

        // AM (PLAYER_OVERLAY_MIGRATION) -->
        // What used to be "push a PlayerHostScreen onto the Navigator" is
        // now "submit a request here" - PlayerOverlay (hosted once, at
        // MainActivity's root, outside the Navigator entirely) observes
        // this and renders PlayerHostScreen as a persistent composable kept
        // alive for the life of the request, instead of a Screen that gets
        // disposed on pop. That's the actual fix for the dummy-pip video
        // freeze: real system PIP aside, nothing about entering or leaving
        // dummy pip mode disposes or recreates the video surface anymore -
        // it's the same MpvSurface, the same TextureView, for the entire
        // life of a session, with fullscreen vs dummy-pip being a pure
        // paint-time transform (see PlayerHostScreen's own doc comment) -
        // not two different surfaces with a handoff between them, which is
        // what every previous attempt at this bug was trying to patch
        // around rather than eliminate.
        //
        // PlaybackRequest itself is a top-level class (below, outside this
        // companion object) rather than nested here - a nested version
        // failed to resolve from MainActivity.kt as PlayerMediaHolder.
        // PlaybackRequest even after a clean build, for reasons not fully
        // pinned down; top-level sidesteps whatever that was entirely.
        // AM (EXTERNAL_ARTWORK_HANDSHAKE_FIX) -->
        /** Where the external poster frame is taken from - see resolveExternalArtwork. */
        private const val POSTER_FRAME_US = 1_000_000L
        // <-- AM (EXTERNAL_ARTWORK_HANDSHAKE_FIX)

        // AM (EXTERNAL_FD_OWNERSHIP) -->
        /**
         * An open file descriptor for an externally-opened video, held at
         * process scope so a reload can still play the file after the grant
         * that delivered it is gone.
         *
         * An app that hands Vidi a video grants read access to that one URI,
         * and unless it sets FLAG_GRANT_PERSISTABLE_URI_PERMISSION - which
         * ACTION_VIEW senders generally do not; ES File Explorer does not -
         * that grant lives only as long as the receiving TASK. Swiping the app
         * away destroys the task and revokes it. Confirmed on-device
         * (2026-10-17): the first play opened `fd://171` happily; after a swipe
         * the reload could not openFileDescriptor() the same URI at all, so
         * parseVideoUrl() fell through to the raw content:// string, which mpv
         * cannot open - audio kept running off the already-open fd while mpv
         * logged `Missing surface pointer`, failed to reinit the VO and
         * deselected the video track outright.
         *
         * A descriptor does not care about any of that. It is opened once,
         * while the grant is known-good, and [dupExternalFd] hands out a fresh
         * dup per load so mpv can close its own copy (it does) without costing
         * us the original.
         *
         * Lives HERE, in the companion, and not on the holder: release() nulls
         * the holder, and the reload after a swipe-away is exactly the case
         * this exists to serve - a holder-scoped descriptor would be closed by
         * the teardown immediately before the load that needs it. The static
         * playback request next to it has the same lifetime for the same
         * reason, which is the honest scope for "this process can still play
         * that file".
         *
         * Deliberately NOT a fix to where release() is called from. Tearing the
         * player down on task removal is what a library session does too, and it
         * recovers by reloading; the asymmetry was never the teardown, it was
         * that an external reload had nothing durable to reload FROM.
         */
        private var externalFd: ParcelFileDescriptor? = null
        private var externalFdUri: String? = null

        /**
         * Claims an owned descriptor for [uri], returning false if it cannot be
         * opened.
         *
         * Idempotent per uri: a reload of the same file reuses the descriptor
         * already held rather than asking the provider again, which is the
         * whole point - by then the grant may be gone.
         *
         * Claiming a DIFFERENT uri closes the previous one, and that is the only
         * thing that ever closes it. Closing on session teardown was tried and
         * is wrong: the teardown runs immediately before the reload that needs
         * the descriptor. The cost is one descriptor lingering until the next
         * external open or process death, which is bounded and cheap; the cost
         * of the alternative is the bug.
         */
        fun claimExternalFd(context: Context, uri: String): Boolean {
            if (externalFdUri == uri && externalFd != null) return true
            closeExternalFd()
            return try {
                externalFd = context.contentResolver.openFileDescriptor(uri.toUri(), "r")
                externalFdUri = uri.takeIf { externalFd != null }
                externalFd != null
            } catch (e: Exception) {
                // The grant is already gone, or the provider cannot open it.
                // Nothing to recover; the caller falls back to the URI and lets
                // the normal resolve path fail with a real message.
                logcat(LogPriority.WARN, e) { "EXTERNAL_PLAYBACK could not claim fd for $uri" }
                externalFd = null
                externalFdUri = null
                false
            }
        }

        /**
         * A fresh dup of the held descriptor as an `fd://N` path for mpv, or
         * null when none is held for [uri].
         *
         * Dup per call because mpv closes the fd it is handed. Giving it the
         * original would work exactly once, and the second load - the one after
         * the grant is gone, which is the one that matters - would get a closed
         * descriptor.
         */
        fun dupExternalFd(uri: String): String? {
            if (externalFdUri != uri) return null
            val held = externalFd ?: return null
            return try {
                "fd://${held.dup().detachFd()}"
            } catch (e: Exception) {
                logcat(LogPriority.WARN, e) { "EXTERNAL_PLAYBACK could not dup fd for $uri" }
                null
            }
        }

        /**
         * The raw fd of the held descriptor for [uri], or null when none is held.
         *
         * For resolving the file's real path after the launching app's grant has
         * expired - see Uri.realFilePath's heldFd parameter. A bare int, NOT
         * dup'ed: the caller only readlinks /proc for it and must not close it.
         * [dupExternalFd] is the one that hands out ownership.
         */
        fun heldExternalFd(uri: String): Int? {
            if (externalFdUri != uri) return null
            return externalFd?.fd
        }

        private fun closeExternalFd() {
            try {
                externalFd?.close()
            } catch (e: Exception) {
                logcat(LogPriority.INFO, e) { "EXTERNAL_PLAYBACK fd close failed" }
            }
            externalFd = null
            externalFdUri = null
        }
        // <-- AM (EXTERNAL_FD_OWNERSHIP)

        private val _playbackRequest = MutableStateFlow<PlaybackRequest?>(null)
        val playbackRequestFlow = _playbackRequest.asStateFlow()

        fun requestPlayback(request: PlaybackRequest) {
            _playbackRequest.value = request
        }

        /** Called once PlayerHostScreen's session for this request has genuinely ended. */
        fun clearPlaybackRequest() {
            _playbackRequest.value = null
        }

        // AM (CONTROL_BINDINGS) -->
        private val _layoutEditor = MutableStateFlow(false)

        // AM (SCROLLER_CONTROLS_SURFACE): which surface's rows are being edited.
        // The editor is the player screen either way - the controls are the
        // subject, and a card's rows are the same rows drawn by the same code -
        // so the surface is what it opens with rather than a second editor.
        private val _layoutEditorSurface = MutableStateFlow(ControlSurface.Player)

        /**
         * The player is open to lay its controls out rather than to watch something.
         *
         * A flag beside the request rather than a kind of request: there is nothing to
         * play, so there is nothing for a request to describe. Everything else about
         * the session is the session's as usual - this only says which mode the
         * controls are in, and that the host should show them with nothing loaded.
         */
        val layoutEditorFlow = _layoutEditor.asStateFlow()

        // AM (SCROLLER_CONTROLS_SURFACE)
        val layoutEditorSurfaceFlow = _layoutEditorSurface.asStateFlow()

        fun openLayoutEditor(surface: ControlSurface = ControlSurface.Player) {
            // AM (SCROLLER_CONTROLS_SURFACE)
            _layoutEditorSurface.value = surface
            // The editor shows the player's controls at full size, so a session that
            // is up comes out of the dummy pip first - laying out controls inside a
            // floating window would be laying out the wrong thing. It is also paused:
            // the controls are the subject here, and a video playing behind them is
            // both a distraction and, left running, a session the user did not mean
            // to keep watching while in settings. Backing out pauses nothing further,
            // so the usual pip-on-exit behaviour resumes from exactly here.
            current?.let { holder ->
                holder.isDummyPipActive = false
                holder.viewModel?.pause()
                // Revealing the controls is PlayerScreen's, keyed on the mode and on
                // the pip having actually collapsed - doing it here raced the expand,
                // which leaves them hidden from when the pip was entered.
            }
            _layoutEditor.value = true
        }

        fun closeLayoutEditor() {
            _layoutEditor.value = false
        }
        // <-- AM (CONTROL_BINDINGS)
        // <-- AM (PLAYER_OVERLAY_MIGRATION)
    }
    // <-- AM (SYNCHRONOUS_HOLDER_LOOKUP_FIX)

    private var _player: MPVPlayer? = null
    val player: MPVPlayer
        get() = _player ?: error("PlayerMediaHolder.player accessed before any PlayerViewModel adopted into it")
    val mpv get() = player.mpv

    /**
     * The session's clip engine, registered by its ViewModel. For a split
     * audio/video load, mpv's video instance only knows the short repeating
     * video clock; every holder consumer must read the same combined timeline
     * as the player controls instead.
     */
    @Volatile
    private var clipPlayback: ClipPlayback? = null

    fun setClipPlayback(playback: ClipPlayback?) {
        clipPlayback = playback
    }

    private fun activeSplitPlayback(): ClipPlayback? =
        clipPlayback?.takeIf { it.video === _player && it.isSplit }

    // AM (AUDIO_FOCUS_ORPHAN_FIX) -->
    /**
     * Must be checked by callers BEFORE calling adopt(), not after - adopt()
     * itself may mutate _player as a side effect of the very call being checked
     * against. PlayerViewModel.bindToService() uses this to know whether its own
     * adopt() call is resolving a genuinely first-ever adoption (audio focus
     * needs requesting) versus returning an already-established canonical player
     * from a prior session (which already holds focus from back when it was
     * originally constructed, and must not request it again).
     */
    val hasAdoptedPlayer: Boolean get() = _player != null
    // <-- AM (AUDIO_FOCUS_ORPHAN_FIX)

    // AM (SERVICE_OWNED_VIEWMODEL) -->
    /**
     * Direct mirror of _player/adopt() above, one level up: PlayerActivity no
     * longer owns a PlayerViewModel via `by viewModels()` (see that property's
     * own removal notes) - this holder does, so the exact same object, same
     * viewModelScope, same in-memory state survives Activity onStop()/onDestroy()
     * identically to how the player already does. adoptViewModel() mirrors
     * adopt()'s exact shape: a fresh cold start still has to build one directly
     * (no holder may exist yet either, same as the player's own cold-start case),
     * then hands it off here the first time a holder does exist - later calls
     * with an already-adopted ViewModel are a no-op, returning the existing one
     * unchanged, same as adopt() already does for the player.
     */
    // AM (QUEUE_STAYS_OPEN): StateFlow-backed, same shape as isDummyPipActive.
    private val _viewModelFlow = MutableStateFlow<PlayerViewModel?>(null)
    val viewModelFlow = _viewModelFlow.asStateFlow()
    private var _viewModel: PlayerViewModel?
        get() = _viewModelFlow.value
        set(value) { _viewModelFlow.value = value }
    val viewModel: PlayerViewModel? get() = _viewModel

    fun adoptViewModel(existing: PlayerViewModel): PlayerViewModel {
        if (_viewModel == null) {
            _viewModel = existing
        }
        return _viewModel!!
    }
    // <-- AM (SERVICE_OWNED_VIEWMODEL)


    var mediaSession: MediaSession? = null
        private set

    // AM (BLUETOOTH_DISCONNECT_PAUSE_FIX) -->
    // Pausing when the audio output goes away was previously handled ONLY by
    // PlayerActivity's own noisyReceiver (ACTION_AUDIO_BECOMING_NOISY), which
    // leaves two genuine gaps rather than one:
    //
    //  1. Wrong signal. ACTION_AUDIO_BECOMING_NOISY is the wired-headset-unplug
    //     broadcast. Whether it also fires for a Bluetooth sink disappearing is
    //     route- and OEM-dependent and routinely doesn't happen at all - a
    //     disconnect (headphones powering off, walking out of range, the peer
    //     dropping the link) is a route change, not an unplug, and the reliable
    //     signal for a route change is AudioDeviceCallback. That's what this
    //     observes instead of adding another broadcast filter and hoping.
    //
    //  2. Wrong owner. That receiver is registered in PlayerActivity's own
    //     onServiceConnected and unregistered in its onDestroy, so it only
    //     exists while a PlayerActivity does. Sessions originated through
    //     PlayerHostScreen/MainActivity (see PLAYER_OVERLAY_MIGRATION - the
    //     only kind MainActivity.startPlayerActivity() creates now) never
    //     register it at all, and no Activity is alive during ordinary
    //     background playback - which is precisely when headphones dying
    //     matters most and audio would otherwise keep playing out of the
    //     phone speaker. This holder's lifetime IS the session's lifetime, so
    //     it's the correct owner; registered on first real adoption alongside
    //     the other holder-lifetime observers, unregistered in release().
    //
    // Only pauses once NO Bluetooth output remains, rather than on any
    // Bluetooth device removal: disconnecting one of two connected sinks, or a
    // handoff between them, is not the user losing audio and must not pause.
    private val audioManager by lazy {
        context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }
    private var audioDeviceCallback: AudioDeviceCallback? = null

    private fun isBluetoothOutputType(type: Int): Boolean {
        if (type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
            return true
        }
        // LE Audio sinks are a separate set of types, not reported as A2DP -
        // omitting them would miss every disconnect on an LE Audio headset.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            (type == AudioDeviceInfo.TYPE_BLE_HEADSET || type == AudioDeviceInfo.TYPE_BLE_SPEAKER)
        ) {
            return true
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            type == AudioDeviceInfo.TYPE_BLE_BROADCAST
        ) {
            return true
        }
        return false
    }

    private fun hasBluetoothOutput(): Boolean =
        audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .any { isBluetoothOutputType(it.type) }

    private fun registerAudioRouteObserver() {
        if (audioDeviceCallback != null) return
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                val lostBluetoothSink = removedDevices.any { it.isSink && isBluetoothOutputType(it.type) }
                if (!lostBluetoothSink) return
                // Another Bluetooth sink is still connected - audio has moved,
                // not stopped.
                if (hasBluetoothOutput()) return
                // Nothing to pause: no player adopted yet, or already paused
                // (a redundant setPaused would push a needless MediaSession
                // state update through pushLiveMediaState()).
                if (_player == null || state.value.paused) return
                setPaused(true)
            }
        }
        audioDeviceCallback = callback
        audioManager.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
    }

    private fun unregisterAudioRouteObserver() {
        audioDeviceCallback?.let { audioManager.unregisterAudioDeviceCallback(it) }
        audioDeviceCallback = null
    }
    // <-- AM (BLUETOOTH_DISCONNECT_PAUSE_FIX)

    // AM (ARTWORK_WIPE_FIX) -->
    // See pushLiveMediaState()'s own doc comment - these track the last artwork the
    // artwork flow successfully resolved so other metadata pushes can preserve it
    // instead of silently wiping it back out.
    //
    // AM (ARTWORK_VISIBILITY_FIX) -->
    // @Volatile added: these are written by the artwork flow and read by
    // pushLiveMediaState(), which run as separate coroutines on holderScope's
    // Dispatchers.Default - a thread POOL, not a single thread. Without this, a
    // write on one thread isn't guaranteed to be visible to a read on another
    // thread promptly - a classic memory-visibility gap, not a scheduling race,
    // which matches the reported symptom precisely: mostly fails, occasionally
    // succeeds, no consistent timing pattern to it.
    // <-- AM (ARTWORK_VISIBILITY_FIX)
    @Volatile
    private var lastArtwork: Bitmap? = null
    @Volatile
    private var lastArtworkKey: SessionKey? = null
    // <-- AM (ARTWORK_WIPE_FIX)

    private val _state = MutableStateFlow(PlayerMediaState())
    val state = _state.asStateFlow()

    // AM (PLAYLIST_PROGRESS) -->
    /**
     * Live playback position, sampled once a second, for UI that wants to follow
     * playback as it happens.
     *
     * Neither existing source is fast enough for that: the database is written
     * on a 5s cadence (PlayerViewModel's PERSIST_ON_CADENCE - a save is a read,
     * an episode update and a history upsert, which is why it is not per tick),
     * and [state]'s own positionMs comes from the 15s MediaSession timer plus
     * pause/restart events, which is all the system media controls need since
     * they extrapolate between pushes.
     *
     * Deliberately separate from [state] rather than ticking that every second:
     * state changes drive the MediaSession PlaybackState pushes, and this is a
     * display concern with no business adding traffic there. Cold and
     * self-contained - nothing samples while nothing collects, and each sample
     * is one mpv property read - so a screen that shows progress pays for it
     * only while it is on screen.
     */
    val livePositionMs: Flow<Long> = flow {
        while (true) {
            samplePositionMs()?.let { emit(it) }
            delay(POSITION_SAMPLE_INTERVAL_MS)
        }
    }

    // AM (PLAYLIST_PROGRESS_LOAD_GUARD) -->
    /**
     * A single on-demand [livePositionMs] sample. Consumers that attribute a
     * position to a holder-state emission (the entry screen's now-playing
     * label) must sample AT that moment: the flow's last emitted value is up
     * to a second old, and during an episode switch that second is exactly
     * where the old file's position lives - replayed against the new
     * episode's id, it flashes the old timestamp on the new row.
     */
    fun samplePositionMs(): Long? = runCatching {
        activeSplitPlayback()?.positionSeconds?.toLong()?.times(1000L)
            ?: _player?.mpv?.getPropertyInt("time-pos")?.toLong()?.times(1000L)
    }.getOrNull()

    /** Position and duration from the timeline the player itself displays. */
    private fun sampleTimelineSeconds(): Pair<Int, Int>? = runCatching {
        activeSplitPlayback()?.let { clip ->
            return@runCatching clip.positionSeconds.toInt() to clip.durationSeconds.toInt()
        }
        val currentPlayer = _player ?: return@runCatching null
        val position = currentPlayer.mpv.getPropertyInt("time-pos") ?: return@runCatching null
        val duration = currentPlayer.mpv.getPropertyInt("duration") ?: return@runCatching null
        position to duration
    }.getOrNull()
    // <-- AM (PLAYLIST_PROGRESS_LOAD_GUARD)
    // <-- AM (PLAYLIST_PROGRESS)

    // AM (LIVE_POSITION_TRACKING) -->
    // Scoped to this holder, not any PlayerViewModel - cancelled in release() and
    // replaced with a fresh one on the next real adopt(). PlayerViewModel's own
    // position tracking (the per-second DB write in onSecondReached()) is launched
    // in viewModelScope, which gets cancelled the instant that ViewModel is
    // cleared - routine while this architecture is specifically designed to let
    // playback itself continue afterward via this Service-owned canonical player.
    // Any playback that happens after the old ViewModel dies but before a new one
    // attaches was going completely unobserved: never reflected here, and - since
    // the DB write lived in that same dead flow - never persisted either, leaving
    // episode.last_second_seen stale by however long the gap lasted. This observer
    // has zero business-logic dependencies (no DB, no repositories, no sync/tracker
    // logic) - it only keeps state.positionMs/durationMs current in memory, cheaply,
    // for as long as the player is alive, completely independent of any ViewModel.
    // PlayerViewModel.setVideo() prefers this over the DB value when resuming a
    // reattached live session - see its forceResumeFromLastPosition handling.
    // A var, not a val: release() can run on this same holder instance while it's
    // still alive and about to be reused by a fast reopen (see STALE_HOLDER_STATE_FIX
    // below) - reusing an already-cancelled scope there would silently no-op every
    // launchIn() in the next adopt() instead of throwing, so a fresh scope each real
    // adoption is what makes that reuse actually work rather than fail invisibly.
    private var holderScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var playerObserverScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var pushLiveMediaStateHandler: suspend () -> Unit = {}
    // <-- AM (LIVE_POSITION_TRACKING)

    /**
     * Registers [existing] as this holder's player if none has been adopted yet, otherwise
     * returns the already-adopted one unchanged. Always returns the player callers should
     * actually use - callers must compare the result against what they passed in to detect
     * whether their own instance was accepted or discarded.
     */
    fun adopt(existing: MPVPlayer): MPVPlayer {
        if (_player == null) {
            _player = existing
            // AM (BLUETOOTH_DISCONNECT_PAUSE_FIX) -->
            // First real adoption only, same gate as the observers below - a
            // later duplicate instance's adopt() call returns the already-adopted
            // player unchanged and must not register a second callback.
            registerAudioRouteObserver()
            // <-- AM (BLUETOOTH_DISCONNECT_PAUSE_FIX)
            // AM (LIVE_POSITION_TRACKING) -->
            // Started only on the very first, real adoption - never for a later
            // duplicate instance's call, which just returns the already-adopted
            // player unchanged and shouldn't start a second observer against it.
            // Fresh scope in case a prior release() on this same holder instance
            // already cancelled the old one (see that var's doc comment).
            holderScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            // AM (BACKGROUND_SEEKBAR_FIGHT_FIX) -->
            // This used to also update state.positionMs directly from mpv's
            // "time-pos" property-change events - a second, uncoordinated writer to
            // the exact same field the periodic timer below (BACKGROUND_SEEKBAR_TICK_FIX)
            // also writes to, independently and on a different cadence. Two writers
            // racing on the same field is what was causing both the visible seek-bar
            // rubberbanding AND inconsistent reads elsewhere (e.g. the recent-
            // positions cache occasionally saving whichever writer's value happened
            // to land last) - there should only be one source of truth for
            // positionMs, and the periodic timer already owns that job. This flow's
            // subscription itself is gone; the timer reads mpv's "time-pos" directly
            // each tick instead of relying on property-change events at all.
            // <-- AM (BACKGROUND_SEEKBAR_FIGHT_FIX)
            // AM (BACKGROUND_DURATION_DESYNC_FIX) -->
            // Also removed reliance on the "duration" property-change event, for the
            // same underlying reason: mpv only emits a change notification when the
            // value differs from what mpv ITSELF last reported - not from whatever
            // this holder's own durationMs last held. Going back to a previously-
            // visited episode whose duration mpv still has cached internally (never
            // actually cleared just because a different episode played in between)
            // doesn't look like a change from mpv's perspective, so no event fires,
            // and durationMs stays stuck at whatever the intervening episode's
            // duration was - "the timer desyncs and never updates" going backward
            // specifically. The periodic timer now reads "duration" directly each
            // tick too, an absolute read-and-compare against this holder's own
            // tracked value rather than trusting mpv's own change-notification
            // bookkeeping.
            // <-- AM (BACKGROUND_DURATION_DESYNC_FIX)
            // <-- AM (LIVE_POSITION_TRACKING)
            // AM (BACKGROUND_SKIP_METADATA_FIX) -->
            // Previously, PlaybackState and MediaMetadata were ONLY ever set from
            // PlayerActivity's own lifecycleScope-bound observers (viewModel.playbackData/
            // stateData) - meaning the lock-screen/notification's rich media controls
            // (title, artist, play/pause state, progress) stayed completely frozen at
            // whatever they showed right before backgrounding, even after a successful
            // background skip actually changed what's playing. updateEpisodeInfo() (see
            // PlayerBackgroundPlaybackService's own reactive observer) only refreshes the
            // notification's own plain text - this is the separate piece that actually
            // drives what the lock screen shows, sourced the same way position tracking
            // above is: directly off this holder's own state, with zero dependency on any
            // ViewModel/Activity existing.
            //
            // Deliberately does NOT set album art - that requires a live network image
            // fetch (see PlayerActivity's artwork observer), which is a meaningfully
            // bigger, riskier thing to replicate here; art simply stays whatever it was
            // last set to rather than attempting and possibly getting it wrong.
            // AM (BACKGROUND_SEEKBAR_FIGHT_FIX) -->
            // The reactive state.map{paused to positionMs}...onEach{ setPlaybackState }
            // observer that used to live here was a SECOND writer racing against the
            // periodic timer below - both pushing PlaybackState in close succession
            // with slightly different position/timestamp bases (the timer's own
            // updateState() call was itself triggering this reactive observer to fire
            // again immediately after). That's what was making the lock-screen seek
            // bar visibly jump back and forth. The periodic timer is now the sole
            // writer - see BACKGROUND_SEEKBAR_TICK_FIX below. Accepts up to ~1s of lag
            // reflecting a pause/resume toggle on the lock screen as the trade-off for
            // eliminating the double-write race entirely.
            // <-- AM (BACKGROUND_SEEKBAR_FIGHT_FIX)
            // AM (BACKGROUND_SEEKBAR_TICK_FIX) -->
            // Supplements the reactive observer above with an explicit 1-second
            // timer that reads mpv's own "time-pos" directly and pushes it to the
            // MediaSession - the reactive observer alone depends on "time-pos"
            // property-CHANGE events firing at some steady cadence, which may not
            // hold true while backgrounded with no active Surface/rendering target;
            // this guarantees a regular push to the lock screen regardless of
            // whether those change events are actually firing on any predictable
            // rhythm. Reads position directly rather than through state.positionMs
            // so it reflects mpv's live truth even if the reactive property-flow
            // observer genuinely isn't keeping state.positionMs current.
            // AM (BACKGROUND_MEDIASESSION_DOUBLE_WRITER_FIX) -->
            // Critical gap in the fix above: PlayerActivity has its OWN, original,
            // still-existing PlaybackState/MediaMetadata-pushing flow
            // (viewModel.playbackData/stateData observers, lifecycleScope-bound) that
            // runs the entire time the Activity is alive. This timer - and the
            // metadata/artwork observers below - were written assuming they'd only
            // matter while backgrounded, but they actually run unconditionally from
            // the moment of first adoption for the holder's ENTIRE lifetime,
            // including whenever the app is in the foreground with a live Activity.
            // That means every single session, not just background-skip ones, has
            // had TWO independent, uncoordinated writers pushing to the same
            // MediaSession simultaneously since this was added - the exact
            // double-writer bug BACKGROUND_SEEKBAR_FIGHT_FIX addressed for state
            // internally, just never actually eliminated at the MediaSession level.
            // Gating every push here behind !PlayerActivity.hasLiveInstance makes
            // this holder defer entirely to the Activity's own, already-correct flow
            // whenever one exists, and only take over once it's genuinely gone -
            // internal state tracking (updateState calls) stays unconditional, since
            // nothing else writes positionMs/durationMs and LIVE_POSITION_TRACKING's
            // reattach-resume logic needs it current regardless of Activity liveness.
            // <-- AM (BACKGROUND_MEDIASESSION_DOUBLE_WRITER_FIX)
            // AM (BACKGROUND_METADATA_DURATION_SYNC_FIX) -->
            // Title/artist used to update via a SEPARATE reactive observer
            // (distinctUntilChanged on state's title fields), firing the instant
            // skipToAdjacentEpisode() changed episodeTitle - independent of, and
            // faster than, this timer's own duration correction, which only lands on
            // its next 1-second tick. That split meant every skip pushed the NEW
            // title paired with the PREVIOUS episode's still-stale duration for
            // roughly a second - and skipping faster than that window let the
            // mismatch persist indefinitely, never catching up. Reading and pushing
            // title/artist/duration together, every tick, in the same call, makes
            // them atomic - there's no longer a window where one has updated and the
            // other hasn't.
            // <-- AM (BACKGROUND_METADATA_DURATION_SYNC_FIX)
            // AM (MEDIASESSION_SINGLE_WRITER_FIX) -->
            // Previously gated behind !PlayerActivity.hasLiveInstance, deferring to
            // PlayerActivity's own separate PlaybackState/MediaMetadata-pushing observers
            // whenever an Activity existed. That left THREE independent, uncoordinated
            // setMetadata()/setPlaybackState() callers alive simultaneously during ordinary
            // foreground playback (this timer, this holder's own artwork flow below, and
            // PlayerActivity's combine()-based metadata push) - since both calls fully
            // replace the previous object, whichever fired last won, regardless of which
            // had the freshest data. That's what produced metadata/notification data
            // appearing to lag behind by a full episode switch. This timer (plus the
            // artwork flow below) is now the SOLE writer of MediaSession state, live
            // Activity or not - PlayerActivity no longer pushes any of this itself (see its
            // own MEDIASESSION_SINGLE_WRITER_FIX removal notes). Title/artist come from
            // syncHolderSessionState(), called the instant any switch happens regardless of
            // Activity liveness.
            // <-- AM (MEDIASESSION_SINGLE_WRITER_FIX)
            // AM (COLD_START_METADATA_DELAY_FIX) -->
            // This used to be a delay(1000)-gated loop only - meaning duration (and
            // PlaybackState) genuinely didn't get pushed at all for up to a full second
            // after cold start or any switch, not "wrong", just not sent yet. Whether
            // that first second's worth of blank duration/artwork was visible depended
            // entirely on how quickly something checked the lock screen after opening -
            // exactly the "sometimes shows up, sometimes doesn't" inconsistency reported.
            // Factored the push itself out into pushLiveMediaState() so it can be called
            // both by this timer (ongoing, every 1s, for position tracking - unchanged)
            // AND immediately whenever animeId/episodeId change (below) - the same
            // distinctUntilChanged() trigger the artwork flow already uses, so this fires
            // exactly once per switch, not continuously, and can't develop the same
            // double-writer race BACKGROUND_SEEKBAR_FIGHT_FIX already ruled out for a
            // continuously-reactive position/pause push. Duration specifically still
            // isn't observed as an mpv property-change event (see
            // BACKGROUND_DURATION_DESYNC_FIX above for why that's unreliable) - this
            // reads it directly, same as the timer always has, just also on switch
            // instead of only on the next tick.
            // AM (ARTWORK_WIPE_FIX) -->
            // Tracks the last artwork the artwork flow below successfully resolved,
            // keyed to which episode it belongs to. pushLiveMediaState() used to build
            // its own MediaMetadata with only TITLE/ARTIST/DURATION - never artwork -
            // and since setMetadata() fully replaces the previous object, any call to
            // pushLiveMediaState() AFTER the artwork flow had already successfully
            // pushed a bitmap (from the 15s backstop timer, or a PauseChanged/
            // PlaybackRestart event, both of which call this function) silently wiped
            // the artwork back out with nothing to indicate it happened or to redraw
            // afterward. That's what made artwork look like it "only loads on the
            // second pass" - the first pass's artwork push was real and correct, it
            // just kept getting overwritten by the very next unrelated metadata push.
            // Keyed to (animeId, episodeId) rather than just caching the Bitmap alone
            // so a stale image from a previous episode can never leak into a push for
            // a different one if this races against a switch.
            // <-- AM (ARTWORK_WIPE_FIX)
            suspend fun pushLiveMediaState() {
                val current = state.value
                val (positionSeconds, durationSeconds) = sampleTimelineSeconds() ?: return
                val positionMs = positionSeconds * 1000
                val durationMs = durationSeconds * 1000
                val paused = player.mpv.getPropertyBoolean("pause") ?: false
                updateState { it.copy(positionMs = positionMs, durationMs = durationMs) }
                // AM (WAIT_FOR_COMPLETE_DATA_FIX) -->
                // PlaybackState (position/pause) is deliberately NOT gated by
                // resolvedSessionKey - unlike metadata below, showing the live,
                // correct position/pause for whatever is ACTUALLY playing right now
                // is always safe regardless of whether title/artwork resolution for
                // a pending switch has finished. Gating this too (an earlier version
                // of this fix did) meant the progress bar simply stopped updating
                // for however long resolution took, then jumped to catch up all at
                // once the moment the gate opened - visually indistinguishable from
                // the double-writer rubber-banding this codebase already fixed once
                // (BACKGROUND_SEEKBAR_FIGHT_FIX), just from freeze-then-snap instead
                // of two writers disagreeing.
                // <-- AM (WAIT_FOR_COMPLETE_DATA_FIX)
                mediaSession?.setPlaybackState(
                    PlaybackState.Builder()
                        .setActions(
                            PlaybackState.ACTION_PLAY or
                                PlaybackState.ACTION_PAUSE or
                                PlaybackState.ACTION_STOP or
                                PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                                PlaybackState.ACTION_SKIP_TO_NEXT,
                        )
                        .setState(
                            if (paused) PlaybackState.STATE_PAUSED else PlaybackState.STATE_PLAYING,
                            positionMs.toLong(),
                            1f,
                        )
                        .build(),
                )
                // AM (WAIT_FOR_COMPLETE_DATA_FIX) -->
                // Metadata (title/artist/duration/art) IS still gated here - this is
                // the part that actually needs to wait, since it's the combination
                // of these specific fields that must never show a mismatched
                // pairing (new episode's duration next to the old episode's title,
                // etc.). Refuses to push anything at all until artwork resolution
                // has genuinely finished for the CURRENT episode (see
                // resolvedSessionKey's own doc comment) - whatever metadata was
                // last fully pushed (the previous episode's complete state) simply
                // keeps showing, untouched, until this matches.
                // <-- AM (WAIT_FOR_COMPLETE_DATA_FIX)
                // AM (CONTENT_AGNOSTIC_SESSION) -->
                // The explicit null check preserves an implicit guard the old
                // pair comparison had for free: with no session at all,
                // resolvedEpisodeKey (null) never equalled (null to null), so
                // this returned. Two nullable keys DO compare equal when both
                // are null, which would let a session-less push through.
                val currentKey = current.sessionKey ?: return
                if (current.resolvedSessionKey != currentKey) return
                // <-- AM (CONTENT_AGNOSTIC_SESSION)
                if (current.animeTitle.isNotEmpty() || current.episodeTitle.isNotEmpty()) {
                    // AM (HIDE_NOTIFICATION_CONTENT) -->
                    // What the system media controls show - the shade's media card,
                    // the lock screen, Bluetooth head units - comes from here, not
                    // from the Service's notification text, so hiding notification
                    // content has to redact this too or the episode name and
                    // thumbnail stay on the lock screen. Read per push so toggling
                    // the setting mid-playback takes effect on the next one.
                    // Duration stays: it is a length, not content, and the controls
                    // need it for their progress bar.
                    // AM (ADULT_NOTIFICATIONS): with the verdict resolved alongside
                    // resolvedSessionKey, so it always belongs to this session.
                    val hideContent = notificationContentGate.hides(current.adultContent)
                    // <-- AM (HIDE_NOTIFICATION_CONTENT)
                    val artworkForCurrentEpisode = lastArtwork
                        .takeIf { lastArtworkKey == current.sessionKey }
                        .takeUnless { hideContent }
                    // AM (MEDIA_TITLE_DEDUPE) -->
                    // Same two strings as the Service's notification text, in the
                    // opposite order: the media controls lead with the episode in
                    // their TITLE slot and carry the entry as ARTIST. A single-entry
                    // video has the same text in both, so the card, the lock screen
                    // and any head unit print it on both lines. See
                    // dedupeMediaTitleLines().
                    val (metadataTitle, metadataArtist) =
                        dedupeMediaTitleLines(current.episodeTitle, current.animeTitle)
                    // <-- AM (MEDIA_TITLE_DEDUPE)
                    mediaSession?.setMetadata(
                        MediaMetadata.Builder()
                            .putString(
                                MediaMetadata.METADATA_KEY_TITLE,
                                if (hideContent) {
                                    context.stringResource(AMMR.strings.player_background_playback_channel)
                                } else {
                                    metadataTitle
                                },
                            )
                            .putString(
                                MediaMetadata.METADATA_KEY_ARTIST,
                                if (hideContent) "" else metadataArtist.orEmpty(),
                            )
                            .putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs.toLong())
                            .apply {
                                if (artworkForCurrentEpisode != null) {
                                    putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, artworkForCurrentEpisode)
                                }
                            }
                            .build(),
                    )
                }
            }
            pushLiveMediaStateHandler = ::pushLiveMediaState

            // AM (WAIT_FOR_COMPLETE_DATA_FIX) -->
            // Removed: this was a separate, unconditional "push whatever we have right
            // now" trigger, firing the instant animeId/episodeId changed - before
            // artwork had any chance to resolve. Since setMetadata() fully replaces,
            // this is what created the whole class of bugs this session kept finding:
            // an incomplete (title-only) push landing, then getting silently wiped or
            // raced against once artwork resolved moments later. The merged flow below
            // (see WAIT_FOR_COMPLETE_DATA_FIX there) now owns every switch entirely -
            // it waits for artwork to resolve (bounded, so a genuinely slow/missing
            // cover can't hang a switch forever) and pushes everything together,
            // atomically, exactly once. The previous episode's complete state stays
            // showing the whole time a switch is in flight, instead of being replaced
            // by an incomplete new one and then patched up later.
            // <-- AM (WAIT_FOR_COMPLETE_DATA_FIX)

            playerObserverScope.cancel()
            playerObserverScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

            existing.eventFlow
                .filterIsInstance<MPVPlayer.Event.PauseChanged>()
                .onEach { event ->
                    // AM (HOLDER_PAUSE_STATE_SYNC_FIX) -->
                    // state.paused used to only ever get written by setPaused()
                    // (the fallback/no-Activity MediaSession callback path) -
                    // meaning any OTHER way pause could change (PlayerViewModel's
                    // own pause()/unpause(), the sleep timer, MPVPlayer's own
                    // audio-focus-loss handling, and any future caller not yet
                    // written) left this holder's copy stale and wrong,
                    // regardless of what was actually happening. This event
                    // already carries mpv's own real, live pause value directly
                    // from its property-change notification - using it here
                    // makes state.paused correct for every possible cause of a
                    // pause change, not just the ones this file happens to call
                    // directly, without needing to hunt down and individually
                    // patch every current and future call site.
                    // <-- AM (HOLDER_PAUSE_STATE_SYNC_FIX)
                    updateState { it.copy(paused = event.paused) }
                    pushLiveMediaState()
                    // AM (IDLE_SESSION_COST_FIX) -->
                    // The persist flush lives here rather than in
                    // PlayerViewModel.pauseInternal() (where PERSIST_ON_CADENCE
                    // originally put it) for the same reason state.paused itself moved
                    // here under HOLDER_PAUSE_STATE_SYNC_FIX: pauseInternal() is only
                    // one of the ways playback pauses. mpv's own audio-focus-loss
                    // handling, the no-Activity MediaSession fallback path and the
                    // Bluetooth-disconnect pause all bypass it, and those are exactly
                    // the pauses most likely to be followed by the process going away
                    // without warning. This event carries mpv's own pause edge, so
                    // every cause is covered, present and future, without hunting down
                    // call sites.
                    //
                    // Reads time-pos from mpv rather than taking playbackData's
                    // position: that field is fed by per-second time-pos events which
                    // have already stopped by the time this runs, so it can be up to a
                    // second behind the frame the user is actually looking at. Once the
                    // session can be reclaimed while paused, this persisted value is
                    // what the next cold open resumes from, so it is worth being exact.
                    if (event.paused) {
                        val seconds = runCatching {
                            activeSplitPlayback()?.positionSeconds?.toInt()
                                ?: existing.mpv.getPropertyInt("time-pos")
                        }.getOrNull()
                        if (seconds != null) _viewModel?.persistPositionNow(seconds)
                    }
                    // <-- AM (IDLE_SESSION_COST_FIX)
                }
                .launchIn(playerObserverScope)

            existing.eventFlow
                .filterIsInstance<MPVPlayer.Event.PlaybackRestart>()
                .onEach { pushLiveMediaState() }
                .launchIn(playerObserverScope)

            // AM (IDLE_SESSION_COST_FIX) -->
            // This tick used to run unconditionally for the life of the holder. While
            // paused nothing it pushes can change - position, duration and pause state
            // are all frozen, and the PauseChanged observer above already pushes the
            // transition itself - so every tick was a thread wakeup, three JNI property
            // reads and a full setMetadata() (album art bitmap included, re-parceled
            // into system_server and rescaled there on each receipt) to deliver a
            // byte-identical state. Across an overnight pause that is thousands of
            // pushes describing nothing that moved.
            //
            // Gated structurally rather than by a flag checked inside the loop: the
            // loop only exists while unpaused, and collectLatest cancels it on the
            // pause edge, so no tick can land after a pause and there is no separate
            // piece of state that can fall out of step with mpv's own. The system
            // media controls extrapolate position from the last PlaybackState they
            // were given, so a paused state pinned at a fixed position stays correct
            // indefinitely without being retold.
            holderScope.launch {
                state
                    .map { it.paused }
                    .distinctUntilChanged()
                    .collectLatest { paused ->
                        if (paused) return@collectLatest
                        while (true) {
                            delay(LIVE_PUSH_INTERVAL_MS)
                            pushLiveMediaState()
                        }
                    }
            }
            // <-- AM (IDLE_SESSION_COST_FIX)
            // <-- AM (BACKGROUND_SEEKBAR_TICK_FIX)
            // AM (BACKGROUND_AUTOPLAY_FIX) -->
            // Removed: existed only because PlayerViewModel.eofReached()'s own
            // autoplay handling used to stop running the moment no Activity was
            // alive to keep its viewModelScope going. Now that the ViewModel is
            // Service-owned and persistent (see PlayerMediaHolder.adoptViewModel()),
            // wirePlayerFlows() - and the eofReached() autoplay handling it wires
            // up - keeps running via the ViewModel's own viewModelScope regardless
            // of Activity state, foreground or not. Nothing left for a separate
            // holder-level path to compensate for.
            // <-- AM (BACKGROUND_AUTOPLAY_FIX)
            // AM (BACKGROUND_ARTWORK_FIX) -->
            // Kept deliberately separate from the fast title/artist/duration observer
            // above - that one exists specifically to update instantly, with no
            // network dependency (see REOPEN_TARGET_STALENESS_FIX's reasoning, which
            // applies identically here). This one does the slow part: fetching
            // episode/anime artwork over the network, same ImageRequest/Coil pattern
            // PlayerActivity's own (Activity-only) artwork flow already used. Re-reads
            // title/artist/duration fresh from state at the moment the fetch
            // completes, rather than closing over the values from when the fetch
            // started, since setMetadata() fully replaces the previous metadata
            // object - a stale closure here would silently revert a title/duration
            // update that happened while the fetch was in flight.
            // AM (MEDIASESSION_SINGLE_WRITER_FIX) -->
            // Previously gated behind !PlayerActivity.hasLiveInstance - see the timer's own
            // note above for the full reasoning. This is now the sole artwork/rich-metadata
            // writer, live Activity or not, replacing PlayerActivity's own equivalent
            // combine()-based flow (which used to duplicate this exact fetch-and-push logic
            // and race against it).
            // <-- AM (MEDIASESSION_SINGLE_WRITER_FIX)
            // AM (ARTWORK_SOURCE_OF_TRUTH_FIX) -->
            // This used to call getAnime.await(animeId) itself, an independent DB read
            // separate from whatever already-working anime object the rest of the app
            // (playlist, episode list) resolved successfully. For local sources,
            // thumbnail_url is resolved dynamically via coverManager.find() whenever an
            // anime is fetched THROUGH the source's own pipeline (see
            // LocalSource.getSAnime()/getOldAnimeDetails()) - it isn't guaranteed to be
            // sitting on a raw AnimeRepository.getAnimeById() row, which is all this
            // independent read was doing. That's why the exact same episode could fail
            // once and then succeed on a later revisit with nothing else changing: two
            // independent reads of the same id have no reason to agree on a value
            // that isn't reliably persisted in the first place.
            //
            // Now uses state.animeThumbnailUrl/episodePreviewUrl directly - the same
            // already-resolved values syncHolderSessionState() populates from the same
            // anime/episode objects that make the title correct (see PlayerViewModel).
            // <-- AM (ARTWORK_SOURCE_OF_TRUTH_FIX)
            // AM (ARTWORK_REACTIVE_WAIT_FIX) -->
            // On cold start with a large playlist, episode-thumbnail generation can be
            // actively scanning/writing many local files at the same moment the anime's
            // own thumbnail_url gets resolved and persisted (confirmed via logcat:
            // repeated MediaProvider opens against .thumbnails/*.jpg right around cold
            // start) - so state.animeThumbnailUrl can genuinely still be blank the
            // first time this fires, not because anything is broken, just because that
            // write hasn't landed yet. A short bounded retry (previous version of this
            // fix) guessed at how long that takes and was wrong for a large playlist.
            // Instead of guessing, subscribe to the DB row directly via
            // getAnime.subscribe() and react to it actually changing - correct
            // regardless of how long the background job takes, bounded only by an
            // overall timeout so this can't wait forever if the anime genuinely has no
            // cover at all.
            // <-- AM (ARTWORK_REACTIVE_WAIT_FIX)
            // AM (ARTWORK_FIRST_EPISODE_INPUT_FIX) -->
            // Was keyed on (animeId, episodeId) alone, so resolution ran exactly
            // once per episode, against whatever animeThumbnailUrl/episodePreviewUrl
            // happened to be in state at that instant. syncSessionState() writes
            // those from the anime/episode objects the session is starting on, and
            // on the FIRST episode of a session it can legitimately run before
            // either url is populated - a later sync for the same episode filled
            // them in, but distinctUntilChanged saw the same ids and never
            // re-resolved, so that episode kept the artwork-less result for the
            // rest of the session while every later switch (whose sync always
            // carries fully resolved urls) worked. The urls are part of the input
            // now, so a corrected url re-resolves on its own. collectLatest, not
            // onEach: a newer input cancels the in-flight resolution (including the
            // 2-minute reactive wait) instead of queueing behind it.
            // <-- AM (ARTWORK_FIRST_EPISODE_INPUT_FIX)
            // AM (EXTERNAL_ARTWORK_HANDSHAKE_FIX) -->
            /**
             * Resolves the poster frame for an externally-opened file, then
             * completes the resolution handshake for it.
             *
             * A local function inside init{}, not a class member, for one
             * reason: [pushLiveMediaState] is itself local to this block
             * (it closes over `player`), so the handshake can only be
             * completed from in here. Hoisting that to a class member to make
             * room for this would have meant touching the single writer of
             * MediaSession state - see MEDIASESSION_SINGLE_WRITER_FIX - for
             * the sake of where a new function sits.
             *
             * The frame comes from the file itself: embedded cover art first,
             * since a file that ships one chose that image on purpose, then a
             * frame a little way in. One second rather than zero because the
             * very first frame of a video is so often black that a poster
             * taken from it looks like a failure.
             *
             * The handshake runs whatever happens, including on failure.
             * Artwork is optional; the notification having a title and a
             * working reopen action is not, and gating those on a thumbnail
             * that may never resolve is the bug this exists to fix.
             */
            suspend fun resolveExternalArtwork(sessionKey: SessionKey.External) {
                val artwork = withIOContext {
                    var retriever: MediaMetadataRetriever? = null
                    try {
                        retriever = MediaMetadataRetriever().apply {
                            setDataSource(context, sessionKey.uri.toUri())
                        }
                        val embedded = retriever.embeddedPicture
                            ?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                        embedded ?: retriever.getFrameAtTime(
                            POSTER_FRAME_US,
                            MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                        )
                    } catch (e: Exception) {
                        // Every failure here is uninteresting and non-fatal: a
                        // codec MediaMetadataRetriever cannot open even though
                        // mpv can, a revoked permission, a stream with no video
                        // track at all.
                        logcat(LogPriority.INFO, e) {
                            "EXTERNAL_PLAYBACK no poster frame for ${sessionKey.uri}"
                        }
                        null
                    } finally {
                        try {
                            retriever?.release()
                        } catch (e: Exception) {
                            logcat(LogPriority.INFO, e) { "EXTERNAL_PLAYBACK retriever release failed" }
                        }
                    }
                }

                // Same staleness guard the library path uses below - the
                // session can have moved on during the decode above.
                if (state.value.sessionKey != sessionKey) return
                if (artwork != null) {
                    lastArtwork = artwork
                    lastArtworkKey = sessionKey
                }
                // AM (ADULT_NOTIFICATIONS): a file from outside the app has no
                // entry, tracker or source to call it 18+.
                updateState { it.copy(resolvedSessionKey = sessionKey, adultContent = false) }
                pushLiveMediaState()
            }
            // <-- AM (EXTERNAL_ARTWORK_HANDSHAKE_FIX)

            // AM (ADULT_NOTIFICATIONS) -->
            // The setting, its scope, or an 18+ mark changed while this session's
            // metadata is already on the lock screen: decide the verdict again for
            // the session that is showing and push, so what is up there is re-
            // checked now rather than at the next episode. Written only while the
            // same session is still the resolved one - a switch in between has
            // its own resolution, which decides for itself.
            holderScope.launch {
                notificationContentGate.changes.collectLatest {
                    val resolvedKey = state.value.resolvedSessionKey ?: return@collectLatest
                    val adultContent = when (resolvedKey) {
                        is SessionKey.Library -> isSessionAdult(resolvedKey.animeId, state.value.titleEntryId)
                        is SessionKey.External -> false
                    }
                    if (state.value.resolvedSessionKey != resolvedKey) return@collectLatest
                    updateState { it.copy(adultContent = adultContent) }
                    pushLiveMediaState()
                }
            }
            // <-- AM (ADULT_NOTIFICATIONS)

            holderScope.launch {
                state
                    .map {
                        ArtworkInputs(
                            sessionKey = it.sessionKey,
                            animeThumbnailUrl = it.animeThumbnailUrl,
                            episodePreviewUrl = it.episodePreviewUrl,
                            // AM (ADULT_NOTIFICATIONS)
                            titleEntryId = it.titleEntryId,
                        )
                    }
                    .distinctUntilChanged()
                    .collectLatest { inputs ->
                    // AM (EXTERNAL_ARTWORK_HANDSHAKE_FIX) -->
                    // A non-library session used to `return@collectLatest` here,
                    // which was wrong in a way that disabled the notification
                    // entirely rather than just leaving it art-less.
                    //
                    // resolvedSessionKey is a HANDSHAKE, not a cache: this flow
                    // setting it is what tells pushLiveMediaState() and the
                    // Service's own notification-text observer that resolution
                    // has finished for the current session and they may push
                    // (see WAIT_FOR_COMPLETE_DATA_FIX). Returning early never
                    // set it, so for an external session it stayed null forever,
                    // both gates stayed shut, and the notification got no title,
                    // no metadata and no reopen target - the symptom being a
                    // blank notification that cannot bring the video back.
                    //
                    // An external file has no library row to resolve artwork
                    // from, so resolution for it is trivially complete the
                    // moment it starts. Completing the handshake is therefore
                    // the honest thing to do, not a shortcut: there is nothing
                    // pending. Artwork comes from the file itself below.
                    if (inputs.sessionKey is SessionKey.External) {
                        resolveExternalArtwork(inputs.sessionKey)
                        return@collectLatest
                    }
                    // <-- AM (EXTERNAL_ARTWORK_HANDSHAKE_FIX)
                    // AM (CONTENT_AGNOSTIC_SESSION) -->
                    // Everything below this point is a library-row lookup
                    // (getAnime.await, the per-episode thumbnail file, the
                    // reactive cover wait), so it runs for a library session and
                    // nothing else.
                    val sessionKey = inputs.sessionKey as? SessionKey.Library ?: return@collectLatest
                    val animeId = sessionKey.animeId
                    val episodeId = sessionKey.episodeId
                    // <-- AM (CONTENT_AGNOSTIC_SESSION)
                    val current = state.value

                    // AM (RESOLUTION_EXCEPTION_FIX) -->
                    // The whole body is now wrapped in try/catch, not just the two
                    // specific file-check calls known to be risky - any uncaught
                    // exception ANYWHERE in this Flow's collector body previously
                    // killed the collector permanently (Flow collection simply stops
                    // on an exception, silently, for the rest of the session), meaning
                    // nothing would ever resolve for ANY later episode either, not
                    // "eventually" - never. This is what "just doesn't load, at all"
                    // actually was: not a timing problem, a crashed collector. Logging
                    // on catch instead of silently swallowing, since a genuinely broken
                    // resolution path should be visible, not just quietly give up.
                    // <-- AM (RESOLUTION_EXCEPTION_FIX)
                    try {

                    // AM (A_A_PREVIEW_IS_FETCHED_LIKE_EVERY_OTHER_COVER) -->
                    // This used to carry a note saying a preview url "is safe to
                    // pass as a raw string - that's how this already worked
                    // before any of these fixes". It was not safe and it did not
                    // work: see the branch below where it is used.
                    // <-- AM (A_A_PREVIEW_IS_FETCHED_LIKE_EVERY_OTHER_COVER)
                    val previewUrl = current.episodePreviewUrl?.takeIf { it.isNotBlank() }

                    // AM (WAIT_FOR_COMPLETE_DATA_FIX) -->
                    // No push happens until this entire resolution finishes - not a
                    // bounded "fast attempt with a text-only fallback" (an earlier
                    // version of this fix did that, and it was still wrong: pushing
                    // title-only after a timeout is exactly the "render an incomplete
                    // state" behavior this fix exists to eliminate). The previous
                    // episode's complete state (title, duration, artwork) simply keeps
                    // showing on the lock screen for however long resolution takes -
                    // fast in the common case (files already exist on disk - see this
                    // whole thread's earlier findings), or up to the patient reactive
                    // wait below in the rare case a cover doesn't exist yet at all.
                    // Either way, exactly one push happens, once, with everything
                    // together - never a partial render in between.
                    // <-- AM (WAIT_FOR_COMPLETE_DATA_FIX)
                    val preDecodedArtwork: Bitmap?
                    // AM (A_A_PREVIEW_IS_FETCHED_LIKE_EVERY_OTHER_COVER): read
                    // for both branches now, because the preview branch needs an
                    // entry to build its AnimeCover from as well.
                    val anime = getAnime.await(animeId) ?: return@collectLatest
                    // AM (ADULT_NOTIFICATIONS) -->
                    // Part of resolution, so it is decided before anything is
                    // shown: both writers below gate on resolvedSessionKey, which
                    // is set together with this.
                    val adultContent = isSessionAdult(animeId, inputs.titleEntryId)
                    // <-- AM (ADULT_NOTIFICATIONS)
                    // AM (DOWNLOADS_HAVE_THEIR_PICTURES) -->
                    // Of a download, the picture is in its file, and is not to be
                    // fetched unless that cannot be read.
                    val downloadArtwork = previewUrl?.takeUnless(VideoFrameUrl::isFrameUrl)
                        ?.let { downloadFrameUrlOf(episodeId, anime) }
                        ?.let { loadArtwork(anime.asAnimeCover().copy(url = it), attempts = 1) }
                    // <-- AM (DOWNLOADS_HAVE_THEIR_PICTURES)
                    val coverData: Any? = if (downloadArtwork != null) {
                        preDecodedArtwork = downloadArtwork
                        null
                    } else if (previewUrl != null) {
                        preDecodedArtwork = null
                        // AM (A_A_PREVIEW_IS_FETCHED_LIKE_EVERY_OTHER_COVER) -->
                        // Handed to Coil as an AnimeCover rather than as the bare
                        // url string it used to be.
                        //
                        // A bare string goes through Coil's own network fetcher:
                        // Coil's client, no source headers. An AnimeCover goes
                        // through AnimeImageFetcher, which fetches with the
                        // SOURCE's OkHttp client and the source's own headers,
                        // and which resolves file:// and SAF content:// urls
                        // through UniFile instead of guessing. Every preview the
                        // app draws elsewhere - the feed's cards, the entry's
                        // episode rows - is built as an AnimeCover and loads;
                        // this one place asked for the same image the one way
                        // that has no referer, no user agent and no interceptor
                        // behind it, so a source that requires any of those
                        // returned nothing and the notification simply had no
                        // artwork. Not slow, not racing - refused.
                        //
                        // The cover's disk cache key follows its url, so each
                        // episode's preview is still cached as itself.
                        // <-- AM (A_A_PREVIEW_IS_FETCHED_LIKE_EVERY_OTHER_COVER)
                        anime.asAnimeCover().copy(url = previewUrl)
                    } else {
                        // AM (EPISODE_THUMBNAIL_MISSING_FIX) -->
                        // episodeThumbnailManager was injected but never actually called
                        // anywhere in this file - a genuine dead-code gap, not a timing
                        // bug. Without this, EVERY episode of the same anime fell through
                        // to the anime-level cover below, which resolves to the SAME
                        // image (the anime's own cover.jpg) regardless of which episode
                        // is playing - looking exactly like "stuck on the previous
                        // episode's image" on every single switch, since it never
                        // changes at all between episodes of the same anime. This checks
                        // the episode's own thumbnail file directly - the same file this
                        // app's own thumbnail-generation feature creates per-episode -
                        // before ever falling back to the anime's generic cover. No
                        // dedicated Coil fetcher is registered for episode-level
                        // thumbnails (only Fetcher.Factory<Anime>/<AnimeCover> exist),
                        // so this decodes the UniFile directly instead of routing
                        // through Coil at all for this specific case - preDecodedArtwork
                        // carries the result past this block; coverData stays null here
                        // since there's nothing left for Coil to fetch when this succeeds.
                        // <-- AM (EPISODE_THUMBNAIL_MISSING_FIX)
                        preDecodedArtwork = if (anime.isLocal()) {
                            // AM (RESOLUTION_EXCEPTION_FIX) -->
                            // Uncaught here previously - any exception from find() or
                            // openInputStream() (a permission hiccup, a file mid-write,
                            // any I/O failure) would propagate out of this Flow's
                            // collector entirely. Flow collection on an exception simply
                            // stops - permanently, for the rest of the session, not just
                            // for this one episode - meaning nothing would ever resolve
                            // again afterward, not "eventually", never. This wasn't a
                            // timing problem masquerading as one; it needed to not crash
                            // in the first place, not a longer wait or another retry.
                            // <-- AM (RESOLUTION_EXCEPTION_FIX)
                            // AM (COLD_START_FILE_CHECK_RETRY_FIX) -->
                            // The bitmap DECODE step elsewhere in this same flow
                            // already retries (2 attempts, 300ms apart) for
                            // transient failures - this file-EXISTENCE check never
                            // did, despite being just as vulnerable to the same
                            // kind of brief unreadiness (SAF/DocumentsProvider not
                            // immediately able to enumerate files the instant the
                            // app's process starts, on cold start specifically).
                            // A single failed attempt fell straight through to the
                            // much slower reactive-wait fallback below instead of
                            // just trying again a moment later - not genuinely
                            // waiting for something that was normally already
                            // there, just briefly not-yet-ready.
                            // <-- AM (COLD_START_FILE_CHECK_RETRY_FIX)
                            var episodeArtwork: Bitmap? = null
                            for (attempt in 0 until 2) {
                                if (attempt > 0) delay(300)
                                episodeArtwork = try {
                                    withContext(Dispatchers.IO) {
                                        episodeThumbnailManager.find(anime.url, "${current.episodeTitle}-thumbnail")
                                            // AM (ENCRYPT_ONE)
                                            ?.let {
                                                context.appGraph.vaultFiles.pictureAt(it.uri)?.inputStream()
                                                    ?: it.openInputStream()
                                            }
                                            ?.use { BitmapFactory.decodeStream(it) }
                                    }
                                } catch (e: Throwable) {
                                    null
                                }
                                if (episodeArtwork != null) break
                            }
                            episodeArtwork
                        } else {
                            null
                        }

                        if (preDecodedArtwork != null) {
                            null
                        } else {
                        // AM (ARTWORK_DIRECT_RESOLVE_FIX) -->
                        // Previously waited (bounded by a 15s timeout) for the anime's
                        // thumbnail_url to eventually appear in the DB, written by some
                        // OTHER, unrelated background job (this app's own episode-
                        // thumbnail generation, or a library refresh) - passive, and
                        // wrong on a cold start with a large playlist: that background
                        // work can genuinely take longer than 15s, and since this only
                        // fires once per episode, a timed-out attempt never retried
                        // until leaving and returning re-triggered it (confirmed: that's
                        // exactly the reported symptom - works on return, not on first
                        // open).
                        //
                        // For local sources specifically, the actual cover resolution
                        // (LocalCoverManager.find()) is a cheap, synchronous file-system
                        // scan for a "cover.*" file in the anime's own folder - it has no
                        // dependency on any background job at all. Calling it directly,
                        // right here, resolves the cover the instant it's needed instead
                        // of passively waiting for someone else to have already done so.
                        // <-- AM (ARTWORK_DIRECT_RESOLVE_FIX)
                        val resolvedUrl = current.animeThumbnailUrl?.takeIf { it.isNotBlank() }
                            ?: anime.thumbnailUrl?.takeIf { it.isNotBlank() }
                            ?: if (anime.isLocal()) {
                                // AM (ARTWORK_RESOLVE_WAIT_FIX) -->
                                // Tries the direct file-system check first (instant, covers
                                // the common case where a cover already exists). If that
                                // comes up empty, the anime genuinely has no cover yet - this
                                // waits for the real completion signal instead of guessing at
                                // a retry schedule. UpdateAnimeFromRemote.awaitUpdateFromSource()
                                // persists a freshly-generated cover straight to the anime's
                                // DB row the moment extraction finishes (confirmed by reading
                                // that code directly) - subscribing to that row and waiting
                                // for thumbnailUrl to actually appear reacts to the real
                                // event, however long it takes, rather than polling on a
                                // fixed interval. The generous 2-minute ceiling is a genuine
                                // safety valve only (e.g. a broken/corrupt video that can
                                // never extract a frame), not a guess at the typical case.
                                // <-- AM (ARTWORK_RESOLVE_WAIT_FIX)
                                // AM (RESOLUTION_EXCEPTION_FIX) -->
                                // Same fix as the episode-level check above - uncaught,
                                // this could kill the whole Flow's collector permanently
                                // on any I/O exception, not just fail this one attempt.
                                // <-- AM (RESOLUTION_EXCEPTION_FIX)
                                // AM (COLD_START_FILE_CHECK_RETRY_FIX) -->
                                // See the episode-level check above for the full
                                // reasoning - same fix, same reason: a single
                                // failed attempt shouldn't fall all the way through
                                // to the 2-minute reactive-wait fallback below
                                // without first just trying again a moment later.
                                // <-- AM (COLD_START_FILE_CHECK_RETRY_FIX)
                                var coverFileUrl: String? = null
                                for (attempt in 0 until 2) {
                                    if (attempt > 0) delay(300)
                                    coverFileUrl = try {
                                        withContext(Dispatchers.IO) {
                                            coverManager.find(anime.url)?.uri?.toString()
                                        }
                                    } catch (e: Throwable) {
                                        null
                                    }
                                    if (coverFileUrl != null) break
                                }
                                coverFileUrl ?: withTimeoutOrNull(120_000) {
                                    getAnime.subscribe(animeId)
                                        .map { it.thumbnailUrl }
                                        .filter { !it.isNullOrBlank() }
                                        .first()
                                }
                            } else if (anime.source == ExternalStreamSource.ID) {
                                // AM (EXTERNAL_STREAM_COVER) -->
                                // The same reactive wait the local branch makes,
                                // for the same reason: this entry's artwork is
                                // produced on this device after playback starts
                                // (PlayerViewModel.captureExternalStreamArtwork),
                                // so at the moment this flow runs the row has no
                                // thumbnail_url yet and never will have one by
                                // the time a single read returns.
                                //
                                // That is why a stream entry's notification stayed
                                // art-less while a local entry's filled in: this
                                // branch read `isLocal()`, which is the wrong
                                // question. What matters is whether the cover is
                                // coming from a source fetch - in which case there
                                // is nothing to wait for and null is right - or
                                // from this app, in which case waiting is the whole
                                // point. Both kinds of on-device artwork now wait.
                                //
                                // A shorter ceiling than the local branch's two
                                // minutes because the write is scheduled rather
                                // than open-ended: the capture is one screenshot
                                // taken a fixed lead-in after the file loads, not
                                // an ffmpeg extraction whose length follows the
                                // size of the video.
                                withTimeoutOrNull(EXTERNAL_COVER_WAIT_MS) {
                                    getAnime.subscribe(animeId)
                                        .map { it.thumbnailUrl }
                                        .filter { !it.isNullOrBlank() }
                                        .first()
                                }
                                // <-- AM (EXTERNAL_STREAM_COVER)
                            } else {
                                null
                            }
                        // AM (ARTWORK_UNIFILE_ROUTING_FIX) -->
                        // anime.thumbnailUrl for local sources is a SAF tree content://
                        // URI (confirmed via logcat:
                        // "content://com.android.externalstorage.documents/tree/...");
                        // AnimeImageFetcher.fileUriLoader() reads that specifically via
                        // UniFile.fromUri(), which handles SAF tree-URI resolution
                        // properly - Coil's own generic content-URI handling does not
                        // reliably resolve this URI shape the same way (confirmed:
                        // passing the raw string directly bypassed AnimeImageFetcher/
                        // UniFile entirely and silently failed to load). Still need an
                        // Anime object to route through the correct, UniFile-aware
                        // fetcher (Fetcher.Factory<AnimeCover> is registered for
                        // AnimeCover, not a bare String) - but overriding its cover url
                        // with the resolvedUrl above (instead of trusting whatever
                        // getAnime.await() itself returns) keeps the actual fix: this
                        // independent read is only for the anime object's OTHER
                        // required fields (sourceId/favorite/lastModified), not for the
                        // URL value itself.
                        // <-- AM (ARTWORK_UNIFILE_ROUTING_FIX)
                        resolvedUrl?.let { anime.asAnimeCover().copy(url = it) }
                        }
                    }

                    var artwork: Bitmap? = preDecodedArtwork
                    if (artwork == null && coverData != null) {
                        artwork = loadArtwork(coverData, attempts = 2)
                    }

                    // Guard against the episode having moved on during the (up to
                    // 2-minute) wait above - without this, artwork resolved for the
                    // episode this onEach started on could get pushed alongside a
                    // DIFFERENT, newer episode's title/duration if the user switched
                    // again in the meantime, since Flow's onEach here doesn't cancel
                    // in-flight work when a new value arrives, only queues it for
                    // after this returns.
                    val latest = state.value
                    if (latest.sessionKey != sessionKey) return@collectLatest
                    // AM (ARTWORK_WIPE_FIX) -->
                    // Cache this before pushing - see pushLiveMediaState()'s doc comment
                    // for why other pushes need this to avoid wiping the artwork back out.
                    if (artwork != null) {
                        lastArtwork = artwork
                        lastArtworkKey = sessionKey
                    }
                    // <-- AM (ARTWORK_WIPE_FIX)
                    // AM (WAIT_FOR_COMPLETE_DATA_FIX) -->
                    // Marks resolution as genuinely finished for this episode - with or
                    // without artwork, either way this is the decision, not "still
                    // pending" - which is what unblocks pushLiveMediaState() for every
                    // caller (see its own doc comment), not just this call right below.
                    // Now part of shared state (not a holder-private var) so
                    // PlayerBackgroundPlaybackService's separate notification-text
                    // writer can gate on the same signal - see PlayerMediaState's own
                    // doc comment on this field for why that matters.
                    // <-- AM (WAIT_FOR_COMPLETE_DATA_FIX)
                    // AM (ADULT_NOTIFICATIONS): with its verdict, in the same write.
                    updateState { it.copy(resolvedSessionKey = sessionKey, adultContent = adultContent) }
                    pushLiveMediaState()
                    } catch (e: CancellationException) {
                        // AM (ARTWORK_FIRST_EPISODE_INPUT_FIX) -->
                        // collectLatest cancels this body when newer inputs arrive -
                        // rethrown so the cancellation completes normally instead of
                        // being swallowed (and logged) as a resolution failure.
                        // <-- AM (ARTWORK_FIRST_EPISODE_INPUT_FIX)
                        throw e
                    } catch (e: Throwable) {
                        logcat(LogPriority.ERROR, e) {
                            "Artwork resolution threw for animeId=$animeId episodeId=$episodeId"
                        }
                    }
                }
            }
            // <-- AM (BACKGROUND_ARTWORK_FIX)
        }
        return _player!!
    }

    // AM (POOLED_PLAYER_INSTANCES) -->
    private var _instancePool: MpvInstancePool? = null

    /**
     * The session's mpv instance pool, created on first use from [create].
     *
     * Held here rather than on PlayerViewModel because the lifetime that
     * matters is the session's, not the view model's: onCleared() deliberately
     * leaves the canonical player alone (it is service-owned and outlives the
     * view model), so a pool owned there would be abandoned with its idle
     * instances still open on every view model teardown. [release] below is the
     * one point that genuinely corresponds to "the session is over", which is
     * also the only point at which closing an instance is safe.
     */
    @Synchronized
    fun instancePool(create: () -> MpvInstancePool): MpvInstancePool =
        _instancePool ?: create().also { _instancePool = it }
    // <-- AM (POOLED_PLAYER_INSTANCES)

    /** Atomically promotes a prepared quality player and moves player-scoped events to it. */
    @Synchronized
    fun replacePlayer(expected: MPVPlayer, replacement: MPVPlayer): Boolean {
        if (_player !== expected) return false
        playerObserverScope.cancel()
        playerObserverScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        _player = replacement

        replacement.eventFlow
            .filterIsInstance<MPVPlayer.Event.PauseChanged>()
            .onEach { event ->
                updateState { it.copy(paused = event.paused) }
                pushLiveMediaStateHandler()
                if (event.paused) {
                    val seconds = runCatching {
                        activeSplitPlayback()?.positionSeconds?.toInt()
                            ?: replacement.mpv.getPropertyInt("time-pos")
                    }.getOrNull()
                    if (seconds != null) _viewModel?.persistPositionNow(seconds)
                }
            }
            .launchIn(playerObserverScope)
        replacement.eventFlow
            .filterIsInstance<MPVPlayer.Event.PlaybackRestart>()
            .onEach { pushLiveMediaStateHandler() }
            .launchIn(playerObserverScope)
        playerObserverScope.launch { pushLiveMediaStateHandler() }
        return true
    }

    /**
     * Creates this holder's MediaSession on first call; on every later call (a new or
     * recreated PlayerActivity instance re-binding), redirects the existing session's
     * callback to the one just passed in instead of creating a second session. Without
     * this redirect, media-button presses after a reattach would keep routing to
     * whichever PlayerViewModel happened to build the session first - which, per the
     * same dedup problem the player itself had, could be an already-orphaned instance.
     */
    fun ensureMediaSession(context: Context, callback: MediaSession.Callback): MediaSession {
        mediaSession?.let {
            it.setCallback(callback)
            return it
        }
        return MediaSession(context, "PlayerMediaHolder").apply {
            setCallback(callback)
            isActive = true
        }.also { mediaSession = it }
    }

    fun updateState(transform: (PlayerMediaState) -> PlayerMediaState) {
        _state.value = transform(_state.value)
    }

    // AM (SETPAUSED_RESTORED) -->
    // Deleted along with the rest of the MEDIA_SESSION_FALLBACK_CALLBACK block
    // by mistake - this has a genuinely separate, still-needed caller outside
    // ui/player entirely: AnimeScreen's "Continue" button toggles a
    // background-playing session's pause state directly through here without
    // opening the player Activity at all. Unchanged from the original.
    fun setPaused(paused: Boolean) {
        _player?.mpv?.setPropertyBoolean("pause", paused)
        updateState { it.copy(paused = paused) }
    }
    // <-- AM (SETPAUSED_RESTORED)

    // AM (DOWNLOADS_HAVE_THEIR_PICTURES) -->
    private suspend fun loadArtwork(data: Any, attempts: Int): Bitmap? {
        repeat(attempts) { attempt ->
            if (attempt > 0) delay(300)
            try {
                val request = ImageRequest.Builder(context)
                    .data(data)
                    .size(Size.ORIGINAL)
                    .build()
                context.imageLoader.execute(request).image
                    ?.asDrawable(context.resources)
                    ?.toBitmap()
                    ?.let { return it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logcat(LogPriority.WARN, e) { "Could not load the artwork" }
            }
        }
        return null
    }

    /** [anime] is what is played, which for a merged entry is not what the episode is of. */
    private suspend fun downloadFrameUrlOf(episodeId: Long, anime: Anime): String? {
        val episode = getEpisode.await(episodeId) ?: return null
        val owner = if (episode.animeId == anime.id) anime else getAnime.await(episode.animeId) ?: return null
        return context.appGraph.downloadProvider.frameUrlOf(owner.source, episode.url)
    }
    // <-- AM (DOWNLOADS_HAVE_THEIR_PICTURES)

    // AM (SHARED_SESSION_SYNC_FIX) -->
    // Replaces two separately-written copies of this exact update -
    // PlayerViewModel.syncHolderSessionState() (foreground) and this holder's own
    // performBackgroundSkipLoad() (background skip, no live Activity) each built
    // their own it.copy(...) call against the same PlayerMediaState fields. That's
    // exactly how the two silently drifted apart once already this session -
    // performBackgroundSkipLoad() simply never included animeTitle in its copy(),
    // an omission that went unnoticed for a long time specifically because nothing
    // structurally prevented it. One shared function both callers go through means
    // that class of bug isn't something to catch by comparison anymore - there's
    // only one place these fields get written together at all.
    //
    // Takes primitive values rather than whole Anime/Episode objects because the
    // two callers don't share an Episode type: PlayerViewModel's currentEpisode is
    // the legacy eu.kanade.tachiyomi.data.database.models.Episode
    // (preview_url, underscore), while the background path's getEpisode.await()
    // returns the domain tachiyomi.domain.episode.model.Episode (previewUrl,
    // camelCase) - unifying THAT would be its own, separate refactor. Each caller
    // extracts its own fields using whichever accessor its own type actually has;
    // this function only owns what happens once those values exist.
    //
    // positionMs is optional and defaults to leaving the existing value alone -
    // only the background path needs to seed a fresh resume position as part of
    // this same update; the foreground path has its own separate, continuous
    // position-tracking timer and was never touching this field here at all.
    // <-- AM (SHARED_SESSION_SYNC_FIX)
    // AM (ARTWORK_FIRST_EPISODE_INPUT_FIX) -->
    /** Everything the artwork flow resolves from - a change in any of it re-resolves. */
    // AM (ADULT_NOTIFICATIONS) -->
    /**
     * Whether what this session shows is 18+. The session's entry decides for
     * everything played in it: an 18+ entry - a merge, typically - covers every
     * episode in its list, a queued episode of another entry included. Past
     * that, the entry the title names ([titleEntryId], for a queued episode)
     * answers for itself.
     */
    private suspend fun isSessionAdult(sessionAnimeId: Long, titleEntryId: Long?): Boolean {
        if (isAdultContent.await(sessionAnimeId)) return true
        return titleEntryId != null && titleEntryId != sessionAnimeId && isAdultContent.await(titleEntryId)
    }
    // <-- AM (ADULT_NOTIFICATIONS)

    private data class ArtworkInputs(
        val sessionKey: SessionKey?,
        val animeThumbnailUrl: String?,
        val episodePreviewUrl: String?,
        // AM (ADULT_NOTIFICATIONS)
        val titleEntryId: Long?,
    )
    // <-- AM (ARTWORK_FIRST_EPISODE_INPUT_FIX)

    fun syncSessionState(
        // AM (CONTENT_AGNOSTIC_SESSION) -->
        // Was (animeId, episodeId). Callers build the key themselves, which is
        // what makes this the one function an external session also writes
        // through rather than a second, parallel sync path - the exact drift
        // SHARED_SESSION_SYNC_FIX above exists to prevent.
        sessionKey: SessionKey,
        // <-- AM (CONTENT_AGNOSTIC_SESSION)
        animeTitle: String,
        episodeTitle: String,
        animeThumbnailUrl: String?,
        episodePreviewUrl: String?,
        positionMs: Int? = null,
        // AM (ADULT_NOTIFICATIONS): the entry [animeTitle] names, when it is not
        // the session's own (a queued episode of another entry).
        titleEntryId: Long? = null,
    ) {
        updateState {
            it.copy(
                sessionKey = sessionKey,
                animeTitle = animeTitle,
                episodeTitle = episodeTitle,
                animeThumbnailUrl = animeThumbnailUrl,
                episodePreviewUrl = episodePreviewUrl,
                // AM (ADULT_NOTIFICATIONS)
                titleEntryId = titleEntryId,
                // AM (A_POSITION_BELONGS_TO_ONE_SESSION) -->
                // Carried only while the session is the same one.
                //
                // "Keep what is there" is right for a caller that has no newer
                // position to offer about the SAME session - which is why the
                // foreground path passes null, having its own position timer.
                // It is never right across a session change: this function
                // repoints sessionKey at the episode being switched TO, and the
                // old number then described that new episode. The holder would
                // report, say, 46s for an episode that had not loaded a frame.
                //
                // Harmless where a reader checks the key and the key has just
                // changed; not harmless on reinit after process death, where the
                // key genuinely matches what is being resumed and that stale
                // number is taken as the resume point - an episode never opened
                // starting part way in. The notification and the dummy pip read
                // this too, and showed the same wrong position.
                //
                // Zero rather than null: there is no position in a session that
                // has not played yet, and the first tick overwrites it.
                positionMs = positionMs
                    ?: it.positionMs.takeIf { _ -> it.sessionKey == sessionKey }
                    ?: 0,
                // <-- AM (A_POSITION_BELONGS_TO_ONE_SESSION)
            )
        }
    }

    /** Tears down the player and MediaSession. Only called when playback genuinely ends. */
    fun release() {
        // AM (BLUETOOTH_DISCONNECT_PAUSE_FIX) -->
        unregisterAudioRouteObserver()
        // <-- AM (BLUETOOTH_DISCONNECT_PAUSE_FIX)
        // Stop every callback before native teardown. Swipe dismissal can arrive
        // while a reattached session is still rebuilding its observers; closing
        // mpv first lets their final events call back into a released player.
        holderScope.cancel()
        playerObserverScope.cancel()
        mediaSession?.setCallback(null)
        mediaSession?.release()
        mediaSession = null
        // AM (NATIVE_PLAYER_LEAK_FIX) -->
        // Was `_player?.isExiting = true` directly, bypassing the real release().
        // MPVPlayer.release() guards itself against a repeat call (now
        // `if (isReleased) return`), so that permanently disarmed the real
        // teardown - mpv.close()/surface release never ran, leaking the native
        // mpv/GPU context every time. Confirmed via dumpsys meminfo: Native Heap
        // and EGL mtrack ballooned and never recovered (not a Java-heap leak, so
        // GC never touched it).
        //
        // The same leak class resurfaced later through a different door:
        // PlayerViewModel's onPause()-driven foreground toggle used to share
        // this same field, poisoning release()'s guard on every ordinary close
        // too. See MPVPlayer's ISEXITING_SPLIT_FIX for that one. The actual
        // close is below ViewModel/companion teardown so no stream outlives it.
        // <-- AM (NATIVE_PLAYER_LEAK_FIX)
        // AM (STALE_HOLDER_STATE_FIX) -->
        // Clearing the player reference and session state here (not just marking
        // isReleased) matters because this holder can outlive any single PlayerActivity
        // instance and be reused by a fast reopen (e.g. tapping the always-on
        // notification) before the Service's own onDestroy() gets around to running -
        // stopService() from PlayerActivity.onDestroy() is asynchronous, so there's a
        // real window where a reopen binds to this same still-alive holder before it's
        // torn down. Without clearing _state here too, needsInit() on that reopen would
        // see the stale animeId/episodeId still "matching" and skip reinitializing
        // entirely, leaving playback permanently stuck against an already-released
        // player.
        // AM (SERVICE_OWNED_VIEWMODEL) -->
        // Bypassing ViewModelProvider entirely (see that property's own removal
        // notes) means Android never calls onCleared() automatically anymore -
        // this is now the one place that reliably corresponds to "the session is
        // genuinely, permanently over," so it's the correct place to call it
        // manually, once, before dropping the reference. Requires onCleared()
        // explicitly widened to public in PlayerViewModel - an override with no
        // explicit modifier inherits the parent's (protected) visibility rather
        // than defaulting to public, unlike a fresh declaration.
        _viewModel?.onCleared()
        _viewModel = null
        // <-- AM (SERVICE_OWNED_VIEWMODEL)
        clipPlayback = null
        // AM (POOLED_PLAYER_INSTANCES): idle instances go with the session, and
        // only here - this is the one place a close is not racing something
        // still rendering.
        _instancePool?.releaseAll()
        _instancePool = null
        _player?.release()
        _player = null
        _state.value = PlayerMediaState()
        // <-- AM (STALE_HOLDER_STATE_FIX)
        // AM (SYNCHRONOUS_HOLDER_LOOKUP_FIX) -->
        // Guarded: only clear if this is genuinely still the current holder - a
        // stale instance's release() running after a newer holder has already
        // self-registered (an unlikely but possible ordering during rapid
        // Service restarts) must never wipe out that newer, genuinely live
        // registration.
        if (current === this) {
            current = null
            // AM (STREAMING_PLAYBACK_SIGNAL) -->
            // The session is over; nothing is streaming. Cleared here rather than
            // only in the ViewModel so an abrupt teardown can't leave the
            // downloader permanently throttled.
            setStreamingPlaybackActive(false)
            // <-- AM (STREAMING_PLAYBACK_SIGNAL)
            // AM (PLAYBACK_STARVED_SIGNAL) -->
            setPlaybackStarved(false)
            // <-- AM (PLAYBACK_STARVED_SIGNAL)
            // AM (MEASURED_BANDWIDTH_SHARE) -->
            setPlaybackBufferFill(null)
            // <-- AM (MEASURED_BANDWIDTH_SHARE)
        }
        // <-- AM (SYNCHRONOUS_HOLDER_LOOKUP_FIX)
    }

    /** Minimal state a reattaching [PlayerActivity] needs to reconstruct its UI on create/resume. */
    data class PlayerMediaState(
        // AM (CONTENT_AGNOSTIC_SESSION) -->
        // Was `animeId: Long?` + `episodeId: Long?` stored directly. The pair is
        // now carried as one opaque [SessionKey] so every consumer that only
        // compares sessions (needsInit()'s holder fallback, the artwork flow's
        // re-resolve trigger, the Service's notification observer) compares keys
        // and stops caring what kind of content is loaded.
        //
        // animeId/episodeId survive below as derived reads, deliberately - they
        // are honest about what they mean now ("the library ids, if this is a
        // library session") instead of pretending every session has them. The
        // remaining read sites get migrated onto the key itself as the playback
        // interfaces land; these accessors are the bridge, not the destination.
        val sessionKey: SessionKey? = null,
        // <-- AM (CONTENT_AGNOSTIC_SESSION)
        val paused: Boolean = true,
        val positionMs: Int = 0,
        val durationMs: Int = 0,
        val animeTitle: String = "",
        val episodeTitle: String = "",
        // AM (ARTWORK_SOURCE_OF_TRUTH_FIX) -->
        // Populated from the SAME already-resolved anime/episode objects
        // syncHolderSessionState() uses for the titles above (see PlayerViewModel),
        // not from a second, independent DB read. The artwork flow below used to call
        // getAnime.await(animeId)/getEpisode.await(episodeId) itself, which for local
        // sources can race against LocalSource's own dynamic thumbnail_url resolution
        // (see LocalSource.getSAnime()/getOldAnimeDetails() - thumbnail_url is found
        // via coverManager.find() when an anime is fetched THROUGH the source, not
        // guaranteed present on a raw AnimeRepository.getAnimeById() row) - the exact
        // path that already works correctly everywhere else in the app (playlist,
        // episode list) resolves it once and holds onto that reference; a second,
        // independent read has no reason to see the same result. Reusing the
        // already-correct value here instead of re-deriving it removes that
        // discrepancy entirely rather than papering over it with a retry.
        // <-- AM (ARTWORK_SOURCE_OF_TRUTH_FIX)
        val animeThumbnailUrl: String? = null,
        val episodePreviewUrl: String? = null,
        // AM (WAIT_FOR_COMPLETE_DATA_FIX) -->
        // Moved from a PlayerMediaHolder-private var into the shared state itself so
        // PlayerBackgroundPlaybackService's own notification-text writer
        // (updateEpisodeInfo(), a completely separate Android API surface from
        // MediaSession - the actual posted Notification's title/subtitle, not
        // MediaSession's metadata) can gate on the exact same "has resolution
        // genuinely finished for this episode" signal pushLiveMediaState() already
        // does. Without this, the notification's visible TEXT updated instantly on
        // every switch while its artwork waited - technically two different Android
        // systems, but perceived by anyone looking at the notification as one thing
        // updating incrementally, which is exactly the behavior this whole fix
        // exists to eliminate everywhere, not just within MediaSession's own fields.
        // <-- AM (WAIT_FOR_COMPLETE_DATA_FIX)
        // AM (CONTENT_AGNOSTIC_SESSION) -->
        // Was `Pair<Long?, Long?>` mirroring the animeId/episodeId pair; now the
        // same [SessionKey] the resolution ran for, compared the same way.
        // <-- AM (CONTENT_AGNOSTIC_SESSION)
        val resolvedSessionKey: SessionKey? = null,
        // AM (ADULT_NOTIFICATIONS) -->
        /** The entry [animeTitle] names, when it is not the session's own. */
        val titleEntryId: Long? = null,
        /**
         * Whether that entry is 18+ (see IsAdultContent). Written only together
         * with [resolvedSessionKey], so a reader that gates on that key - both
         * notification writers do - never sees one session's verdict with
         * another's title.
         */
        val adultContent: Boolean = false,
        // <-- AM (ADULT_NOTIFICATIONS)
    ) {
        // AM (CONTENT_AGNOSTIC_SESSION) -->
        /** The library ids of this session, or null when it isn't a library one. */
        val animeId: Long? get() = sessionKey.libraryAnimeId
        val episodeId: Long? get() = sessionKey.libraryEpisodeId
        // <-- AM (CONTENT_AGNOSTIC_SESSION)
    }

    // AM (PUBLISHED_WHEN_BUILT) -->
    // Last in the class, because assigning this runs its collectors here and now:
    // MainActivity's reads this holder before the constructor has returned, and a
    // property declared further down is still null to it.
    init {
        // AM (SYNCHRONOUS_HOLDER_LOOKUP_FIX) -->
        current = this
        // <-- AM (SYNCHRONOUS_HOLDER_LOOKUP_FIX)
    }
    // <-- AM (PUBLISHED_WHEN_BUILT)
}
// <-- AM (SERVICE_OWNED_PLAYER)
