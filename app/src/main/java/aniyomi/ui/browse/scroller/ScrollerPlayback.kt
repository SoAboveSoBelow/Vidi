package aniyomi.ui.browse.scroller

import android.content.Context
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import aniyomi.player.clip.ClipVideoResolver
import animiru.domain.player.model.ControlAction
import animiru.domain.player.model.ControlAnchor
import animiru.domain.player.model.ControlInput
import animiru.domain.player.model.ControlSurface
import animiru.domain.player.service.ControlBindingPreferences
import animiru.domain.player.service.GesturePreferences
import animiru.domain.player.service.PlayerPreferences
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.ui.player.components.HosterState
import eu.kanade.tachiyomi.ui.player.controls.components.RotationCycle
import animiru.domain.player.model.AudioChannels
import animiru.domain.player.service.AdvancedPlayerPreferences
import animiru.domain.player.service.AudioPreferences
import animiru.domain.player.model.Decoder
// AM (MANUAL_QUALITY_PINS)
import animiru.domain.player.model.VideoQuality
// AM (ONE_ADAPTIVE_TIMELINE)
import eu.kanade.tachiyomi.data.media.AdaptiveTimeline
import eu.kanade.tachiyomi.data.media.MediaProxyServer
import eu.kanade.tachiyomi.data.media.TimelineTail
// AM (ONE_ADAPTIVE_TIMELINE)
import eu.kanade.tachiyomi.data.media.TimelineRendition
import eu.kanade.tachiyomi.ui.player.controls.components.sheets.MoreSheetSettings
import animiru.domain.player.model.Decoder.Companion.getDecoderFromValue
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.connection.SyncPreferences
import eu.kanade.domain.track.interactor.TrackEpisode
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.domain.episode.model.toDbEpisode
import eu.kanade.tachiyomi.data.database.models.Episode as DbEpisode
import eu.kanade.tachiyomi.ui.player.LibraryProgressStore
import eu.kanade.tachiyomi.ui.player.PlaybackProgressStore
import eu.kanade.tachiyomi.ui.player.SessionKey
// AM (SHARED_PLAYER_GESTURES) -->
import eu.kanade.tachiyomi.ui.player.PlayerUpdates
import eu.kanade.tachiyomi.ui.player.components.MAX_BRIGHTNESS
import eu.kanade.tachiyomi.ui.player.components.MIN_BRIGHTNESS
import eu.kanade.tachiyomi.ui.player.domain.AudioManager as PlayerAudioManager
import eu.kanade.tachiyomi.ui.player.domain.VideoZoomState
// <-- AM (SHARED_PLAYER_GESTURES)
import eu.kanade.tachiyomi.ui.player.mpv.MPVPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
// AM (SCROLLER_CARD_DOWNLOAD) -->
import eu.kanade.presentation.anime.components.EpisodeDownloadAction
import eu.kanade.tachiyomi.data.download.model.Download
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import tachiyomi.source.local.isLocal
// <-- AM (SCROLLER_CARD_DOWNLOAD)
// AM (MANUAL_QUALITY_PINS)
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.app.di.appGraph
import mihon.domain.source.interactor.UpdateAnimeFromRemote
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.anime.model.Anime
import tachiyomi.domain.episode.interactor.GetEpisode
import tachiyomi.domain.episode.interactor.GetEpisodesByAnimeId
import tachiyomi.domain.episode.interactor.UpdateEpisode
import tachiyomi.domain.episode.model.Episode
import tachiyomi.domain.history.interactor.UpsertHistory
import tachiyomi.domain.history.model.HistoryOrigin
// AM (A_FEED_CAN_MOVE_ON)
import tachiyomi.i18n.aniyomi.AYMR

// AM (BROWSE_SCROLLER) -->
/**
 * Playback for the browse scroller.
 *
 * Each card owns its own mpv instance for as long as it is near the card being
 * looked at, holding its video paused on the first frame, so arriving at a
 * card is an unpause of something already on screen.
 *
 * Ownership sits with the card, deliberately. A previous version had this
 * class keep a window of instances and release whatever fell out of it, and
 * every symptom that produced came from that one decision: a card's player
 * could be released while a load for it was still resolving, so the load
 * landed on a closed instance and nothing ever played; a card could draw a
 * surface for an instance that had just been released, which is a black box;
 * and scrolling back could leave a card holding no instance at all. A card
 * acquiring and releasing its own player cannot get into any of those states,
 * because the thing that decides a player should exist is the same thing that
 * draws it.
 */
class ScrollerPlaybackState internal constructor(
    // AM (AN_ENTRY_DOES_NOT_OPEN_PLAYING) -->
    /**
     * Whether this feed is the whole of its screen, as a source's listing is.
     *
     * The starting value of [feedInViewport], so that an entry's feed is
     * suppressed from the moment it is built rather than from the moment its
     * layout first reports - a feed that must not open playing cannot start
     * out allowed to play and be corrected.
     */
    private val feedIsWholeScreen: Boolean,
    // <-- AM (AN_ENTRY_DOES_NOT_OPEN_PLAYING)
    // AM (FEEDS_SHARE_THEIR_PLAYERS)
    sharedPool: ScrollerPlayerPool,
    private val resolver: ClipVideoResolver,
    private val detailsFetcher: ScrollerDetailsFetcher,
    // AM (SESSION_KEYED_TEMP_POSITIONS) -->
    /**
     * The app's own episode fetch and episode read, for naming what a card
     * plays - see [resolveSessionKey]. The fetch is the same single-flighted
     * interactor the anime screen and the library job use, so a card and the
     * screen opened straight after it share one round trip rather than making
     * two.
     */
    private val getEpisodesByAnimeId: GetEpisodesByAnimeId,
    private val updateAnimeFromRemote: UpdateAnimeFromRemote,
    // <-- AM (SESSION_KEYED_TEMP_POSITIONS)
    // AM (SCROLLER_WRITES_WATCH_PROGRESS) -->
    /** What [LibraryProgressStore] needs to write an episode's progress. */
    private val getEpisode: GetEpisode,
    private val updateEpisode: UpdateEpisode,
    private val upsertHistory: UpsertHistory,
    private val syncPreferences: SyncPreferences,
    private val basePreferences: BasePreferences,
    // AM (SCROLLER_MARKS_SEEN) -->
    /**
     * For pushing a finished entry to its trackers, the same way the player
     * does when an episode completes.
     */
    private val trackEpisode: TrackEpisode,
    private val trackPreferences: TrackPreferences,
    // <-- AM (SCROLLER_MARKS_SEEN)
    // <-- AM (SCROLLER_WRITES_WATCH_PROGRESS)
    private val context: Context,
    private val playerPreferences: PlayerPreferences,
    private val gesturePreferences: GesturePreferences,
    // AM (SCROLLER_MORE): what the More sheet's settings are remembered in -
    // the same two the player writes, so a choice made on a card is the choice
    // everywhere.
    private val advancedPreferences: AdvancedPlayerPreferences,
    private val audioPreferences: AudioPreferences,
    // AM (CONTROL_BINDINGS)
    private val controlBindingPreferences: ControlBindingPreferences,
    // AM (ENTRY_SCROLLER) -->
    /**
     * Which feed this is - see [ScrollerSession.FeedKey].
     *
     * Every id below is a CARD id, not always an entry id: a source's listing
     * feed keys its cards by entry, an entry's episode feed by episode. The
     * two never share a state, and this tag is what keeps the things they do
     * share - the session's retained measurements and frames, and the media
     * proxy's owner names - in separate spaces.
     */
    private val feedTag: String,
    // AM (A_SEARCH_IS_A_PAGE): what its measurements are kept under - see FeedKey.
    private val shapesTag: String,
    // <-- AM (ENTRY_SCROLLER)
) {

    /**
     * MPVPlayer takes this as a constructor argument and does not keep it, so
     * it is carried here for MpvSurface, which needs the same value.
     */
    val videoOutput: String = sharedPool.videoOutput

    // AM (FEEDS_SHARE_THEIR_PLAYERS): this feed's hold on them, by its own card ids.
    private val pool = sharedPool.Feed(onEvict = ::onSlotEvicted)

    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private var progressJob: Job? = null

    // AM (A_A_WATCHED_SECOND_SURVIVES_A_REAPPLY): the card and instance
    // [progressJob] is counting for, so re-applying the play state does not
    // restart its tick - see applyPlayState.
    private var progressTarget: Pair<Long, ScrollerPlayer>? = null

    /**
     * Per-card watchers, so a card handing its instance back takes its own
     * polling with it. Left running, they go on reading properties from an
     * instance that has been stopped and reassigned to a different card.
     */
    private val watchJobs = mutableMapOf<Long, MutableList<Job>>()

    /**
     * AM (BROWSE_SCROLLER_FRAME_WATCH): which instance each card's watchers
     * are pointed at.
     *
     * Watching is per card AND per instance, because the pool reassigns
     * instances between cards. Without this, a card whose slot was taken kept
     * watchers running against an instance now holding someone else's file -
     * and they went on writing to that card: the other card's first rendered
     * frame became this card's placeholder, and the other card's aspect ratio
     * became this card's height, measured and cached for the session so it
     * could never be corrected.
     */
    private val watchOwners = mutableMapOf<Long, ScrollerPlayer>()

    /** The card being looked at, which is the only one playing. */
    var activeAnimeId by mutableStateOf<Long?>(null)
        private set

    /** Bumped when a card's player appears or goes away, so cards redraw. */
    var poolRevision by mutableIntStateOf(0)
        private set

    var isMuted by mutableStateOf(ScrollerSession.isMuted)
        private set

    // AM (A_FEED_KEEPS_THE_SCREEN_AWAKE) -->
    /**
     * Whether the feed has a clip actually playing right now.
     *
     * The feed is a video surface like the player's, and the display timeout
     * knows nothing about either: the player holds FLAG_KEEP_SCREEN_ON while it
     * plays (see SystemAwakeOverlay) and the feed held nothing, so a card
     * watched without a touch dimmed and then locked underneath itself.
     *
     * Not "a card is active". A card the user paused is a card nobody is
     * watching, and the timeout belongs back with the system for it. Read off
     * the instance's own pause property rather than from the places that write
     * it, so a pause from a tap, the card's controls, a control binding or lost
     * audio focus all count the same.
     */
    var isPlayingClip by mutableStateOf(false)
        private set

    /** Follows the playing instance's pause state - see [isPlayingClip]. */
    private var awakeJob: Job? = null
    // <-- AM (A_FEED_KEEPS_THE_SCREEN_AWAKE)

    init {
        // AM (BROWSE_SCROLLER_RETENTION): started here rather than from a
        // player instance, because the session needs an application context
        // and this is the nearest owner that has one.
        ScrollerSession.startObserving(context)
        // AM (FEEDS_SHARE_THEIR_PLAYERS): a feed opens on some card, whichever it is.
        pool.prepare(1)
    }

    /**
     * Each card's media aspect ratio, so the box is as tall as its content is
     * at the screen's width.
     *
     * Best source first: a listing that states its dimensions
     * ([ScrollerFeedMedia]) gives this before anything loads. Otherwise the
     * card's own instance is asked once its file is open, and the cover's own
     * shape stands in until then.
     */
    val aspectRatios = mutableStateMapOf<Long, Float>().apply {
        putAll(ScrollerSession.aspectRatios(shapesTag))
    }

    /**
     * Ids whose ratio came from the media itself rather than from a cover.
     *
     * Compose-observable, because the initial gate needs to know when enough
     * cards have been measured to start drawing, and a plain set cannot be
     * observed.
     */
    private val measured = mutableStateMapOf<Long, Boolean>().apply {
        ScrollerSession.aspectRatios(shapesTag).keys.forEach { put(it, true) }
    }

    /** True once a card's height comes from its media rather than its cover. */
    fun isMeasured(animeId: Long): Boolean = measured[animeId] == true

    /**
     * Cards whose instance has actually rendered something.
     *
     * A TextureView with nothing decoded into it yet is an opaque black
     * rectangle, and it is composed as soon as the player exists - so drawing
     * it before this is what made cards further down the feed show as black
     * screens. The cover stays on top until the card is in here.
     */
    private val framesReady = mutableStateMapOf<Long, Boolean>()

    fun hasFrame(animeId: Long): Boolean = framesReady[animeId] == true

    fun playerFor(animeId: Long): ScrollerPlayer? {
        // Reading poolRevision is what subscribes a card to the pool changing.
        @Suppress("UNUSED_EXPRESSION")
        poolRevision
        return pool.get(animeId)
    }

    fun onCoverAspectRatio(animeId: Long, ratio: Float) {
        if (!ratio.isFinite() || ratio <= 0f) return
        if (isMeasured(animeId) || aspectRatios.containsKey(animeId)) return
        aspectRatios[animeId] = ratio
    }

    private fun setAspectRatio(animeId: Long, ratio: Float) {
        measured[animeId] = true
        aspectRatios[animeId] = ratio
        ScrollerSession.aspectRatios(shapesTag)[animeId] = ratio
    }

    fun setActive(animeId: Long?) {
        // AM (BROWSE_SCROLLER_FULLSCREEN_HOLDS_ACTIVE) -->
        // Nothing takes the active card from a card that is expanded.
        //
        // The feed goes on composing underneath the fullscreen view, and a
        // rotation re-measures it - so the viewport settled on a different
        // card, that card became active, and the active card is the one that
        // plays: the expanded clip was paused and some other card started
        // playing behind it. Which card the viewport happens to cover while
        // something is expanded over it is not a statement about what the
        // user is watching.
        if (fullscreenAnimeId != null && animeId != fullscreenAnimeId) return
        // <-- AM (BROWSE_SCROLLER_FULLSCREEN_HOLDS_ACTIVE)
        if (activeAnimeId == animeId) return
        activeAnimeId = animeId
        // AM (BROWSE_SCROLLER_CONTROLS): the controls belong to the card they
        // were opened on, and that card is no longer the one being looked at.
        if (controlsForAnimeId != animeId) hideControls()
        // AM (A_A_ONE_DISPATCHER_FOR_A_CARD): so does a sheet.
        if (openSheet?.first != animeId) closeSheet()
        applyPlayState()
    }

    // AM (A_A_FEED_BEHIND_A_SCREEN_IS_NOT_BEING_WATCHED) -->
    /**
     * Whether the feed's own screen is the one in front.
     *
     * A card keeps playing while something is layered over it otherwise - a
     * video opened fullscreen from the feed has the feed still running
     * underneath it, with two decoders live and the one nobody can see still
     * holding audio focus. The feed's screen reports this from its own
     * lifecycle, which is the only thing that knows.
     */
    private var screenInFront = true

    fun setScreenInFront(inFront: Boolean) {
        if (screenInFront == inFront) return
        screenInFront = inFront
        applyPlayState()
    }
    // <-- AM (A_A_FEED_BEHIND_A_SCREEN_IS_NOT_BEING_WATCHED)

    // AM (AN_ENTRY_DOES_NOT_OPEN_PLAYING) -->
    /**
     * Whether the feed is what its screen is showing.
     *
     * An episode feed is part of an entry screen rather than the whole of it:
     * the cover, the description and the episode header sit above it, and
     * while the user is up there the feed is in the same position a feed
     * behind another screen is - loaded, ready, and not being watched. A card
     * playing under the description is the entry playing itself at someone
     * reading it.
     *
     * Deliberately NOT a condition on which card is active. The active card is
     * what the load window is centred on, so suppressing playback by clearing
     * it would also stop the feed preparing itself, and the card the user
     * scrolls to would have to resolve and load from nothing at the moment
     * they arrive. The cards stay loaded and paused on their first frame
     * exactly as they are in a feed whose screen is in the background, and
     * come up to speed the instant this turns over.
     *
     * The browse feed never sets this, because its feed IS its screen.
     */
    private var feedInViewport = feedIsWholeScreen

    fun setFeedInViewport(inViewport: Boolean) {
        if (feedInViewport == inViewport) return
        feedInViewport = inViewport
        applyPlayState()
    }
    // <-- AM (AN_ENTRY_DOES_NOT_OPEN_PLAYING)

    /** Exactly one instance plays: the card being looked at, if it is loaded. */
    private fun applyPlayState() {
        // AM (A_A_FEED_BEHIND_A_SCREEN_IS_NOT_BEING_WATCHED): nothing is the
        // active card while the feed is not the screen in front.
        // AM (AN_ENTRY_DOES_NOT_OPEN_PLAYING): nor while the feed is not what
        // that screen is showing - unless a card is expanded, which is the
        // user watching it outright and says nothing about the feed behind.
        val active = activeAnimeId.takeIf {
            screenInFront && (fullscreenAnimeId != null || feedInViewport)
        }
        // AM (A_FEED_CAN_MOVE_ON): before anything is played, so a card starts
        // knowing whether it repeats.
        applyLoops()
        // AM (A_CARD_IS_TOLD_ONLY_WHAT_CHANGED)
        pool.forEach { id, player -> player.setRole(watched = id == active, muted = isMuted) }

        // AM (A_A_WATCHED_SECOND_SURVIVES_A_REAPPLY) -->
        // Restarted only when the card being watched, or the instance under it,
        // actually changes.
        //
        // This cancelled and relaunched the tick on every call, which was
        // harmless while the only callers were arrival and departure. It is not
        // now that acquire routes through here: a card acquires once per step of
        // the load window, so during a slow scroll the one-second tick was being
        // restarted faster than it could fire - and that tick is what counts
        // watched seconds, resolves the session key and writes progress, so a
        // card could be watched indefinitely and cross none of those thresholds.
        val activeId = active
        val activePlayer = activeId?.let { pool.get(it) }
        val target = if (activeId != null && activePlayer != null) activeId to activePlayer else null
        if (target == progressTarget && progressJob?.isActive == true) return
        progressTarget = target
        // AM (A_FEED_KEEPS_THE_SCREEN_AWAKE): with the same target, so the
        // follower is re-pointed exactly when the watched instance changes, and
        // before the early return below, so a feed that has stopped playing
        // anything stops holding the screen on.
        followPlayingForScreenAwake(active)
        // AM (A_A_ADAPTS_ON_EVERY_SURFACE): with the same target, so the card
        // being priced and polled is the card being watched.
        followActiveForAdaptiveQuality(activeId, activePlayer)
        progressJob?.cancel()
        if (activeId == null || activePlayer == null) return
        // <-- AM (A_A_WATCHED_SECOND_SURVIVES_A_REAPPLY)
        progressJob = scope.launch {
            while (true) {
                delay(PROGRESS_TICK_MS)
                activePlayer.notePosition()
                // AM (SESSION_KEYED_TEMP_POSITIONS) -->
                // Time spent watching, counted here, and NOT the clip's own
                // position: every card loops (see ScrollerPlayer's prepare),
                // so its position wraps and a clip shorter than the threshold
                // could never cross it however long it was watched - which is
                // every clip a feed of short loops is made of.
                if (activePlayer.isPaused) continue
                val watched = (watchedSeconds[activeId] ?: 0) + 1
                watchedSeconds[activeId] = watched
                // A card watched this long is one worth remembering, and only
                // now is it worth a round trip to find out what it is playing.
                // Scrolling past a card never reaches here, so the feed does
                // not fetch episode lists for entries nobody chose.
                if (activePlayer.sessionKey == null && watched >= MIN_WATCHED_SECONDS) {
                    resolveSessionKey(activeId, activePlayer)
                }
                // AM (SCROLLER_WRITES_WATCH_PROGRESS): only past the threshold,
                // which is also the only point at which a store exists.
                if (watched >= MIN_WATCHED_SECONDS) writeProgress(activeId, activePlayer, watched)
                // <-- AM (SESSION_KEYED_TEMP_POSITIONS)
            }
        }
    }

    // AM (A_FEED_KEEPS_THE_SCREEN_AWAKE) -->
    /**
     * Keeps [isPlayingClip] on [active]'s pause state while it is the playing
     * card, and false whenever there is no playing card.
     *
     * Event-driven rather than polled: the progress tick beside this one would
     * have answered too, a second late, and a second of a dimming screen is the
     * symptom itself. [active] without an instance yet is not playing; the
     * acquire that gives it one calls applyPlayState again, which lands here.
     */
    private fun followPlayingForScreenAwake(active: Long?) {
        awakeJob?.cancel()
        awakeJob = null
        val player = active?.let { pool.get(it) }
        if (player == null) {
            isPlayingClip = false
            return
        }
        isPlayingClip = !player.isPaused
        awakeJob = scope.launch {
            player.player.eventFlow
                .filterIsInstance<MPVPlayer.Event.PauseChanged>()
                .collect { isPlayingClip = !it.paused }
        }
    }
    // <-- AM (A_FEED_KEEPS_THE_SCREEN_AWAKE)

    /**
     * Works out how tall [anime]'s card should be, without giving it a player.
     *
     * Run over a far wider range than the players are, because this is what
     * decides geometry and geometry has to be right before a card is seen. A
     * player measures its own video exactly, but players exist only either
     * side of the card being looked at, so leaving it to them means every card
     * keeps the shape of its cover until the moment it is reached and then
     * resizes under the user. Resolution is cached, and the probe reads a
     * container header or a playlist rather than decoding, so this costs no
     * decoder and no playback.
     */
    suspend fun prepareGeometry(anime: Anime, source: AnimeSource) =
        prepareGeometry(ScrollerCardRef.ofEntry(anime), source)

    suspend fun prepareGeometry(card: ScrollerCardRef, source: AnimeSource) {
        if (isMeasured(card.id)) return

        // Best case: the listing already stated it, and nothing is fetched.
        card.statedMedia()?.aspectRatio?.let {
            setAspectRatio(card.id, it)
            return
        }

        // AM (A_SPECULATIVE_RESOLVES_YIELD_TO_REAL_ONES): nothing is waiting on
        // an aspect ratio - the list draws and refines when one arrives - so
        // this yields the source's request budget to loads that are.
        val playable = resolver.resolve(card, source, speculative = true)
            as? ClipVideoResolver.Result.Playable
            ?: return
        if (isMeasured(card.id)) return
        ScrollerAspectProbe.probe(context, playable.url, playable.headers, playable.httpSource?.client)
            ?.let { setAspectRatio(card.id, it) }
    }

    /**
     * Gives [anime] a player and loads its video, held on the first frame.
     *
     * Called by the card itself, and safe to call again: a card already
     * holding a loaded player does nothing.
     */
    suspend fun acquire(anime: Anime, source: AnimeSource, tier: MPVPlayer.CacheTier) =
        acquire(ScrollerCardRef.ofEntry(anime), source, tier)

    suspend fun acquire(card: ScrollerCardRef, source: AnimeSource, tier: MPVPlayer.CacheTier) {
        val anime = card.anime
        // AM (BROWSE_SCROLLER_RETENTION): this card is back before its
        // retention ran out, so there is nothing to tear down and nothing to
        // reload - the instance below is still holding its file.
        retainJobs.remove(card.id)?.cancel()
        val held = pool.get(card.id)
        // AM (FEEDS_SHARE_THEIR_PLAYERS): waits here where one is still being
        // built, and gets none only where the feed is gone.
        val player = pool.acquire(card.id) ?: return
        // AM (A_CARD_DRAWS_ONLY_ITS_OWN_CHANGES): not for a card asking again
        // for the instance it is already drawing.
        if (player !== held) poolRevision++
        // AM (SCROLLER_PRELOAD_TIERS): before the already-loaded return below,
        // because a card moving from two ahead to one ahead without its file
        // changing is exactly the case the tier exists to serve.
        player.setPreloadTier(tier)
        // AM (A_AUDIBILITY_IS_DECIDED_IN_ONE_PLACE): through applyPlayState,
        // which is already the one thing that decides which card may hold audio
        // focus. This computed `card.id == activeAnimeId` itself - the same
        // predicate written a second time, which is how a newly pooled instance
        // could be brought to a state the feed's own rule disagreed with.
        applyPlayState()

        // AM (SESSION_KEYED_TEMP_POSITIONS): before the load, which reads the
        // key to resume from. Local only here - an entry whose episodes have
        // never been fetched has no stored position either, so there is
        // nothing this could find by going to the network.
        watchedCards[card.id] = card to source
        // AM (ENTRY_SCROLLER): an entry card already holds its episode, so
        // this costs no read at all; a listing card looks its own up.
        (card.episode ?: storedEpisode(anime.id))?.let { episode ->
            resolvedCards += card.id
            val key = SessionKey.Library(animeId = anime.id, episodeId = episode.id)
            player.sessionKey = key
            // AM (SCROLLER_WRITES_WATCH_PROGRESS)
            if (mayPersist(episode)) progressStoreFor(card.id, key, episode)
        }

        // AM (BROWSE_SCROLLER_FRAME_WATCH) -->
        // Before the already-loaded check below, not after it.
        //
        // The frame-ready flag this sets is the only thing that takes the
        // placeholder off a card, and it is set nowhere else. Sitting under
        // that check, it was skipped by exactly the cards that adopt an
        // instance which already holds their file - which the retention above
        // makes the ordinary way back to a card rather than a rare one - so
        // the card played underneath a cover it could never drop. The same
        // mistake one gate further down is what the comment below records.
        //
        // Idempotent per instance, so the card's own effect re-running (it is
        // keyed on whether the card has a player, which this call's own
        // poolRevision bump flips) re-affirms the watchers instead of
        // cancelling live ones and starting again.
        watchPlayback(card.id, player)
        // <-- AM (BROWSE_SCROLLER_FRAME_WATCH)

        // AM (SCROLLER_QUALITY): a card adopting an instance that already holds
        // its file resolves nothing below, so its renditions come from the
        // resolve that happened the first time round. Only when this card has
        // none recorded: an instance retained across a scroll keeps playing
        // whatever was picked on it, and the cache remembers the pick it was
        // picked over.
        if (!playables.containsKey(card.id)) {
            (resolver.cached(card.id) as? ClipVideoResolver.Result.Playable)
                ?.let { playables[card.id] = it }
        }

        if (player.isLoaded) {
            applyPlayState()
            return
        }

        // AM (DOWNLOADED_CLIP_PLAYS_FROM_DISK): with the card's episode row,
        // so a downloaded one plays from disk - a listing card's is the entry's
        // stored one, which the resolver cannot read itself.
        val playable = resolver.resolve(
            card = card,
            source = source,
            storedEpisode = card.episode ?: storedEpisode(card.anime.id),
        ) as? ClipVideoResolver.Result.Playable
            ?: return

        // The card may have been disposed while that resolved, in which case
        // its player is gone and loading would be pointed at a closed
        // instance - which is what made cards stay blank.
        if (pool.get(card.id) !== player) return

        // The watchers were started above, before the already-loaded check and
        // therefore before this load is issued, which is what they need: see
        // watchPlayback, whose subscription has to exist before the event it
        // waits for is emitted. Previously they were started here, after the
        // resolve - gated first on the ratio being unknown, then on the file
        // not being loaded - and each of those gates in turn left the
        // frame-ready flag unset on some class of card, with a placeholder
        // drawn over its playing video. There is no gate left to get wrong.
        // AM (SCROLLER_QUALITY): kept so the card can say what it is playing
        // and what else it could play - see setQuality.
        playables[card.id] = playable
        // AM (A_PAIRS_AUDIO_IS_CACHED_TOO)
        val audioUrl = cacheableAudioUrl(card.id, playable)
        val videoUrl = timelinePartUrl(card.id, playable)
        // AM (SCROLLER_TIMELINE): loaded as a timeline where a switch could
        // ever happen, because the tail of a timeline is what a switch replaces
        // - see beginTimeline.
        val timeline = beginTimeline(card.id, player, playable, videoUrl, audioUrl)
        player.loadPaused(
            key = card.id,
            url = timeline ?: videoUrl,
            audioUrl = audioUrl,
            httpHeaderFields = playable.httpHeaderFields,
            // AM (SCROLLER_PINNED_AUDIO)
            pinnedAudioTimeline = timeline != null,
        )
        applyPlayState()
        // AM (ONE_ADAPTIVE_TIMELINE): this card may already be the watched one,
        // in which case its timeline did not exist when it became so.
        followActiveForAdaptiveQuality(progressTarget?.first, progressTarget?.second)
    }

    // AM (SESSION_KEYED_TEMP_POSITIONS) -->
    /**
     * The entry and source behind each card holding an instance, so a card
     * that turns out to be watched can be named without the caller that
     * started it still being around.
     */
    private val watchedCards = mutableMapOf<Long, Pair<ScrollerCardRef, AnimeSource>>()

    /**
     * Seconds each card has actually been watched for, accumulated across its
     * loops and across scrolling away and back.
     */
    private val watchedSeconds = mutableMapOf<Long, Int>()

    /**
     * The key [animeId]'s position is stored under, from episodes already in
     * the database. Null when the entry has none yet.
     *
     * The first episode in source order: a feed card plays the entry's media,
     * and for the entries a feed is built from that is the entry's one
     * episode. An entry with a real episode list behind it would need the card
     * to say which of them it is playing, which is what episode selection in
     * the feed would bring with it.
     */
    private suspend fun storedEpisode(animeId: Long): Episode? =
        getEpisodesByAnimeId.await(animeId).minByOrNull { it.sourceOrder }

    // AM (SCROLLER_WRITES_WATCH_PROGRESS) -->
    /**
     * Whether this card's progress may be written to its episode row.
     *
     * An episode already watched keeps a PERSISTED position only when the user
     * asked for that. This governs the episode row alone: the resume store is
     * temp memory, which the player's own resume takes before it considers
     * seen state at all (see RESUME_PRIORITY_SYSTEM - a position that recent is
     * in progress, whatever the row says), and which the player writes without
     * consulting this setting either. A card writes there unconditionally for
     * the same reason: the entry you were just watching should open where you
     * left it.
     */
    private fun mayPersist(episode: Episode): Boolean =
        !episode.seen || playerPreferences.preserveWatchingPosition.get()

    /**
     * Cards whose episodes have been found, so the lookup runs once.
     *
     * Only a card that actually resolved is recorded: a lookup that failed -
     * no episodes yet, or a fetch that errored - is worth trying again on a
     * later tick.
     */
    private val resolvedCards = mutableSetOf<Long>()
    // <-- AM (SCROLLER_WRITES_WATCH_PROGRESS)

    // AM (SCROLLER_WRITES_WATCH_PROGRESS) -->
    /**
     * Each watched card's progress writer, keyed by entry.
     *
     * The app's own [LibraryProgressStore] rather than a feed-shaped copy: a
     * card past the watched threshold is watching the episode, so the episode's
     * progress is written the way watching it anywhere else writes it. The
     * store mutates the episode object it holds, which is why one is built per
     * card and kept rather than rebuilt per tick.
     */
    private val progressStores = mutableMapOf<Long, Pair<DbEpisode, PlaybackProgressStore>>()

    /**
     * Builds [animeId]'s progress writer over [episode], once.
     *
     * Its history rows are marked [HistoryOrigin.Feed], which is what lets the
     * history screen separate cards seen here from episodes genuinely watched
     * - and what stops a card scrolled past from taking the row of one. See
     * HistoryOrigin, and history.sq's upsert for the rule itself.
     */
    private fun progressStoreFor(animeId: Long, key: SessionKey.Library, episode: Episode) {
        if (progressStores.containsKey(animeId)) return
        val dbEpisode = episode.toDbEpisode()
        progressStores[animeId] = dbEpisode to LibraryProgressStore(
            episode = dbEpisode,
            sessionKey = key,
            context = context,
            getEpisode = getEpisode,
            updateEpisode = updateEpisode,
            upsertHistory = upsertHistory,
            playerPreferences = playerPreferences,
            syncPreferences = syncPreferences,
            isIncognito = { basePreferences.incognitoMode.get() },
            // The feed resolves no trackers of its own, and this only widens
            // what incognito still saves - so it says no rather than guessing.
            hasTrackers = { false },
            // AM (HISTORY_ORIGIN)
            historyOrigin = HistoryOrigin.Feed,
        )
    }

    /**
     * Writes the watched card's progress to its episode.
     *
     * `writeSeenState = false` always: the player owns seen, and marks it when
     * an episode genuinely finishes. A feed card loops, so it reaches its own
     * end every few seconds without that meaning anything.
     */
    private suspend fun writeProgress(animeId: Long, player: ScrollerPlayer, watched: Int) {
        val (episode, store) = progressStores[animeId] ?: return
        // AM (HISTORY_ORIGIN): history records that this was seen at all, which
        // is true whatever the position rules below decide. Once per card per
        // session - the store guards the repeat itself.
        // AM (A_HISTORY_HAS_A_THRESHOLD): null, because the feed applies its
        // own threshold before reaching here (MIN_WATCHED_SECONDS) - there is
        // no second one for the store to impose.
        store.recordWatched(watchedSeconds = null)

        // AM (SCROLLER_MARKS_SEEN) -->
        // Position against the entry's length, the same measure the player
        // marks an episode seen by - a card showing a regular episode has to
        // reach the same conclusion the player would, including when the
        // viewer gets there by seeking. This was accumulated watch time, which
        // for a 24-minute episode in the feed meant twenty minutes of real
        // time before it counted and nothing at all for a seek: the feed would
        // never agree with the player about the same episode.
        //
        // Furthest position reached, not the current one, because a looping
        // card's position returns to zero: sampled once a second, the top of a
        // short clip is a window the poll can step straight over.
        //
        // A wrap counts outright: the entry played to its end and started
        // again, which is the whole of it watched however the samples landed.
        // Recognised as END to START specifically, not as any backward jump -
        // the feed has a seekbar, and seeking back would otherwise read as a
        // completed lap and mark the entry seen for having watched none of it.
        val length = player.durationSeconds
        val position = player.positionSeconds
        val previous = lastSampledPosition[animeId]
        lastSampledPosition[animeId] = position
        val wrapped = previous != null &&
            length > 0f &&
            position < WRAP_EDGE_SECONDS &&
            previous >= length - WRAP_EDGE_SECONDS
        val furthest = maxOf(furthestPosition[animeId] ?: 0f, position)
        furthestPosition[animeId] = furthest

        val threshold = playerPreferences.progressPreference.get()
        val completed = wrapped || (length > 0f && furthest >= length * threshold)
        if (completed && !episode.seen && seenMarked.add(animeId)) {
            episode.seen = true
            episode.last_second_seen = 0L
            store.savePosition(writeSeenState = true)
            // An entry finished here is finished, so its trackers hear the
            // same thing they would have heard from the player. TrackEpisode
            // returns on its own for an entry with no trackers and skips any
            // tracker already past this episode, so there is nothing to gate
            // here beyond the two preferences the player also checks.
            if (!basePreferences.incognitoMode.get() && trackPreferences.autoUpdateTrack.get()) {
                trackEpisode.await(context, animeId, episode.episode_number.toDouble())
            }
            return
        }
        // <-- AM (SCROLLER_MARKS_SEEN)

        // Re-checked per write, not only when the store was built: the setting
        // can be turned off while a card is still being watched. The player
        // reaches the same answer from the other end - it writes freely and
        // zeroes on teardown - which a card has no equivalent of, so this is
        // the gate rather than an exit path.
        if (episode.seen && !playerPreferences.preserveWatchingPosition.get()) return
        episode.last_second_seen = player.positionSeconds.toLong() * 1000L
        length.takeIf { it > 0f }?.let {
            episode.total_seconds = it.toLong() * 1000L
        }
        store.savePosition(writeSeenState = false)
    }

    // AM (SCROLLER_MARKS_SEEN) -->
    /** Cards already marked seen, so the threshold fires once per card. */
    private val seenMarked = mutableSetOf<Long>()

    /** Furthest position each card has reached, which a loop resets. */
    private val furthestPosition = mutableMapOf<Long, Float>()

    /** Each card's previous sample, for spotting a loop turning over. */
    private val lastSampledPosition = mutableMapOf<Long, Float>()
    // <-- AM (SCROLLER_MARKS_SEEN)
    // <-- AM (SCROLLER_WRITES_WATCH_PROGRESS)

    /**
     * Finds [animeId]'s episodes so its position has somewhere to live, then
     * hands the key to the card.
     *
     * Uses the app's own episode fetch rather than inserting a row of its own:
     * it is single-flighted, so the anime screen opened straight after this
     * card joins this same request instead of making a second one, and the
     * rows it writes are the rows that screen would have written anyway.
     *
     * [ScrollerDetailsFetcher] still writes no episodes, and nothing here runs
     * for a card scrolled past - what changed is that a card actually watched
     * now produces the same episode rows opening the entry would have.
     *
     * AM (A_KNOWN_EPISODE_NEEDS_NO_REQUEST) -->
     * The local rows are tried BEFORE the fetch, and the fetch happens only
     * when there are none. All this needs is an episode id to key a position
     * against, and an entry watched before already has one stored.
     *
     * This is what makes MIN_WATCHED_SECONDS affordable to lower. That constant
     * gates this function as well as the progress write, and it has to: a
     * history row needs an episode id, and the id used to arrive only by
     * network. So every second shaved off the threshold used to buy coverage
     * accuracy at the price of an episode-list request per card that newly
     * crossed it - landing on the request budget, which is the cost that
     * matters (see SourceRequestBudget). Measured on one 9-page walk of a
     * heavily-viewed listing, roughly 63 cards sat below the old threshold;
     * had they all been in the 3-5s band they would have been 63 requests
     * against a 60-per-120s budget, enough to drain it on a single walk.
     * Local-first leaves only genuinely new cards able to spend it.
     *
     * The trade, deliberately taken: a card watched briefly no longer refreshes
     * that entry's episode list, so newly added episodes wait for whatever
     * refreshes it next (opening the entry, or a library update). The scroller
     * wants an id to write a position against, not a current list.
     * <-- AM (A_KNOWN_EPISODE_NEEDS_NO_REQUEST)
     */
    private fun resolveSessionKey(cardId: Long, player: ScrollerPlayer) {
        if (cardId in resolvedCards) return
        if (sessionKeyJobs[cardId]?.isActive == true) return
        val (card, source) = watchedCards[cardId] ?: return
        val anime = card.anime
        sessionKeyJobs[cardId] = scope.launch {
            // AM (SCROLLER_CARD_DOWNLOAD): the lookup is episodeFor's now,
            // shared with the card's download button.
            val episode = episodeFor(card, source) ?: return@launch
            resolvedCards += cardId
            val key = SessionKey.Library(animeId = anime.id, episodeId = episode.id)
            // The instance may have been reassigned while the lookup above
            // suspended - a local read suspends too, and a miss still fetches -
            // in which case this key belongs to a card it is no longer playing.
            if (pool.get(cardId) !== player) return@launch
            player.sessionKey = key
            // AM (SCROLLER_WRITES_WATCH_PROGRESS)
            if (mayPersist(episode)) progressStoreFor(cardId, key, episode)
        }
    }

    // AM (SCROLLER_CARD_DOWNLOAD) -->
    /**
     * The episode [card] plays, fetched from the source and written where it
     * is not in the database yet.
     *
     * One lookup for everything that needs a card's episode row: its session
     * key once watched, and its download button. A browse result has no rows
     * until something asks, and the rows this writes are the ones a download
     * then queues.
     */
    private suspend fun episodeFor(card: ScrollerCardRef, source: AnimeSource): Episode? {
        // AM (ENTRY_SCROLLER): an entry card's episode is the row the screen
        // is already showing - nothing to look up or fetch.
        // AM (A_KNOWN_EPISODE_NEEDS_NO_REQUEST)
        card.episode?.let { return it }
        storedEpisode(card.anime.id)?.let { return it }
        updateAnimeFromRemote.awaitEpisodesUpdate(
            source = source,
            anime = card.anime,
            fetchEpisodes = true,
        )
        return storedEpisode(card.anime.id)
    }

    private val downloadManager by lazy { context.appGraph.downloadManager }
    private val downloadCache by lazy { context.appGraph.downloadCache }

    /** A listing card's download, for the indicator the entry screen's rows draw. */
    data class CardDownload(
        val state: Download.State,
        val progress: Int,
        // AM (ENCRYPT_ONE)
        val episodeId: Long? = null,
    ) {
        companion object {
            val None = CardDownload(Download.State.NOT_DOWNLOADED, 0)
        }
    }

    /**
     * The download state of the episode a listing card plays.
     *
     * Read the way the entry screen reads a row's: a queued download's own
     * status and progress while it is in the queue, the download cache once it
     * is not. The cache's change signal is what turns a finished download or a
     * deletion into a new answer, as it does for the entry screen. Nothing is
     * fetched to answer this - an entry without rows has nothing downloaded.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun downloadState(anime: Anime): Flow<CardDownload> = getEpisodesByAnimeId.subscribe(anime.id)
        .map { episodes -> episodes.minByOrNull { it.sourceOrder } }
        .distinctUntilChanged()
        .flatMapLatest { episode ->
            if (episode == null) return@flatMapLatest flowOf(CardDownload.None)
            combine(downloadManager.queueState, downloadCache.changes) { queue, _ ->
                queue.firstOrNull { it.episode.id == episode.id }
            }
                .distinctUntilChanged()
                .flatMapLatest { queued ->
                    if (queued != null) {
                        combine(queued.statusFlow, queued.progressFlow) { status, progress ->
                            CardDownload(status, progress, episode.id)
                        }
                    } else {
                        flowOf(
                            CardDownload(
                                state = if (isDownloaded(anime, episode)) {
                                    Download.State.DOWNLOADED
                                } else {
                                    Download.State.NOT_DOWNLOADED
                                },
                                progress = 0,
                                episodeId = episode.id,
                            ),
                        )
                    }
                }
        }
        .flowOn(Dispatchers.IO)

    /** The entry screen's own test - see AnimeViewModel's row states. */
    private fun isDownloaded(anime: Anime, episode: Episode): Boolean = if (anime.isLocal()) {
        downloadManager.isLocalEpisodeDownloaded(episode.url)
    } else {
        downloadManager.isEpisodeDownloaded(
            episode.name,
            episode.scanlator,
            episode.url,
            anime.ogTitle,
            anime.source,
        )
    }

    /**
     * Runs the indicator's [action] on the episode a listing card plays.
     *
     * On the feed's scope rather than the card's: starting one can mean
     * fetching the entry's episodes first, and a card scrolled away mid-fetch
     * must not take the download it asked for with it. What the indicator
     * offers here is what DownloadManager does by itself - start, start now,
     * cancel, delete. The quality sheet is the button's to open - see
     * [heldDownload] - and the trash is the entry screen's.
     */
    fun runDownloadAction(anime: Anime, source: AnimeSource, action: EpisodeDownloadAction) {
        scope.launch {
            val episode = episodeFor(ScrollerCardRef.ofEntry(anime), source) ?: return@launch
            when (action) {
                EpisodeDownloadAction.START -> {
                    val failed = downloadManager.getQueuedDownloadOrNull(episode.id)
                        ?.status == Download.State.ERROR
                    downloadManager.downloadEpisodes(anime, listOf(episode))
                    // The entry screen's retry: an errored download is still
                    // queued, so queueing it again is not what restarts it.
                    if (failed) downloadManager.startDownloads()
                }
                EpisodeDownloadAction.START_NOW -> downloadManager.startDownloadNow(episode.id)
                EpisodeDownloadAction.CANCEL -> downloadManager.getQueuedDownloadOrNull(episode.id)
                    ?.let { downloadManager.cancelQueuedDownloads(listOf(it)) }
                // AM (PLANNED_DOWNLOADS)
                EpisodeDownloadAction.HOLD -> downloadManager.getQueuedDownloadOrNull(episode.id)
                    ?.let { downloadManager.holdQueuedDownloads(listOf(it)) }
                EpisodeDownloadAction.DELETE -> downloadManager.deleteEpisodes(listOf(episode), anime, source)
                else -> Unit
            }
        }
    }
    // <-- AM (SCROLLER_CARD_DOWNLOAD)

    // AM (SCROLLER_DOWNLOAD_HOLD) -->
    /** What holding a listing card's download button opens the quality sheet on. */
    data class HeldDownload(
        val episode: Episode,
        /** Whether there is a copy already, downloaded or trashed - the entry screen's own test. */
        val replacesExisting: Boolean,
    )

    /** Null where the source gave no episode to ask about. */
    suspend fun heldDownload(anime: Anime, source: AnimeSource): HeldDownload? {
        val episode = episodeFor(ScrollerCardRef.ofEntry(anime), source) ?: return null
        return withContext(Dispatchers.IO) {
            HeldDownload(
                episode = episode,
                replacesExisting = isDownloaded(anime, episode) ||
                    downloadManager.isEpisodeTrashed(episode, anime, source),
            )
        }
    }
    // <-- AM (SCROLLER_DOWNLOAD_HOLD)

    /** In-flight key resolutions, so a tick a second does not stack them up. */
    private val sessionKeyJobs = mutableMapOf<Long, Job>()
    // <-- AM (SESSION_KEYED_TEMP_POSITIONS)

    /**
     * Starts watching for the file to open BEFORE the load is issued.
     *
     * MPVPlayer's event flow has no replay buffer, so a collector that
     * subscribes after the event has been emitted never sees it. Subscribing
     * afterwards is why the measured aspect ratio almost never arrived and
     * cards kept the shape of their cover. The poll is a backstop for the case
     * where the event is missed anyway.
     */
    private fun watchPlayback(animeId: Long, player: ScrollerPlayer) {
        // AM (BROWSE_SCROLLER_FRAME_WATCH): already watching this card ON THIS
        // INSTANCE, so there is nothing to restart. Identity, not presence: a
        // card whose instance was reassigned underneath it has watchers
        // pointed at another card's file and must have them rebuilt.
        if (watchOwners[animeId] === player) return
        watchJobs.remove(animeId)?.forEach { it.cancel() }
        watchOwners[animeId] = player
        val jobs = mutableListOf<Job>()
        watchJobs[animeId] = jobs
        // The one that must always run: until this fires the surface is a
        // black rectangle, so the card shows a placeholder, and after it the
        // card shows its own video.
        jobs += scope.launch {
            // PlaybackRestart rather than FileLoaded: the file being open is
            // not a frame existing.
            player.player.eventFlow
                .filterIsInstance<MPVPlayer.Event.PlaybackRestart>()
                .first()
            framesReady[animeId] = true
            // AM (CLIP_RELOAD_ONCE): it played, so the latch is released and
            // a later failure on this card gets its own reload.
            reloadedOnce.remove(animeId)
        }

        // Backstop for the same event being missed. The flow has no replay
        // buffer, and a missed PlaybackRestart means a placeholder sits over a
        // playing card for as long as it is on screen - which has happened
        // twice now, so it is worth polling for rather than trusting.
        jobs += scope.launch {
            repeat(FRAME_POLL_ATTEMPTS) {
                delay(FRAME_POLL_INTERVAL_MS)
                if (framesReady[animeId] == true) return@launch
                if (player.hasRenderedFrame()) {
                    framesReady[animeId] = true
                    return@launch
                }
            }
        }

        // AM (CLIP_RELOAD_ONCE) -->
        // mpv saying the file failed is what starts a card over, and nothing
        // else does.
        //
        // The timeout this replaces - "no frame after six seconds, so reload"
        // - punished a card that was merely slow: a large clip on a weak
        // connection renders late and was restarted for it, which is the one
        // thing a reload must not do. An EndFile carrying a file_error is not
        // a guess about whether something is wrong, and it is the same signal
        // the player acts on (see PlayerViewModel.endFile).
        //
        // Releasing the instance is the whole action. The card's own effect is
        // keyed on whether it has a player, so losing one makes it ask for
        // another - the self-healing path already documented at that call
        // site - and because a failed resolution is no longer cached, that ask
        // resolves afresh. Once per load, as the player allows itself.
        jobs += scope.launch {
            player.player.eventFlow
                .filterIsInstance<MPVPlayer.Event.EndFile>()
                .collect { event ->
                    if (event.node.asMap()?.get("file_error") == null) return@collect
                    if (pool.get(animeId) !== player) return@collect
                    if (!reloadedOnce.add(animeId)) return@collect
                    // Off this job, because hardRelease cancels this card's
                    // watchers - this one among them - and must not be running
                    // inside one of them when it does.
                    scope.launch {
                        resolver.invalidate(animeId)
                        hardRelease(animeId)
                    }
                }
        }
        // <-- AM (CLIP_RELOAD_ONCE)

        // AM (A_FEED_CAN_MOVE_ON)
        jobs += scope.launch { player.ended.collect { onCardEnded(animeId, player) } }

        // The rest is only worth doing for a card whose shape is still a
        // guess from its cover.
        if (isMeasured(animeId)) return

        jobs += scope.launch {
            player.player.eventFlow
                .filterIsInstance<MPVPlayer.Event.FileLoaded>()
                .first()
            player.videoAspectRatio()?.let { setAspectRatio(animeId, it) }
        }
        jobs += scope.launch {
            repeat(ASPECT_POLL_ATTEMPTS) {
                delay(ASPECT_POLL_INTERVAL_MS)
                if (isMeasured(animeId)) return@launch
                player.videoAspectRatio()?.let {
                    setAspectRatio(animeId, it)
                    return@launch
                }
            }
        }
    }

    // AM (CLIP_RELOAD_ONCE) -->
    /**
     * Cards that have already been given one reload for this load.
     *
     * A latch, not a count, and the same one the player keeps: see
     * PlayerViewModel's currentFileReachedEof, which lets a failure after a
     * file has played re-resolve exactly once and then falls through to
     * ordinary error handling. Cleared when the card renders, so its next
     * failure gets its own reload.
     */
    private val reloadedOnce = mutableSetOf<Long>()

    // AM (BROWSE_SCROLLER_RETENTION) -->
    /** Per-card timers: how long a card's file is kept after the card goes. */
    private val retainJobs = mutableMapOf<Long, Job>()

    /**
     * Called by a card leaving the window, or leaving composition entirely.
     *
     * The card's file is kept open and paused for [RETAIN_MS] rather than
     * stopped outright, because the commonest way for a card to leave
     * composition is the user opening the entry it is showing - and coming
     * straight back to a card that has to resolve, load and decode again is
     * the feed losing its place for several seconds over a few seconds away.
     *
     * Nothing is leaked by waiting: the pool reclaims a retained slot before
     * it takes one from a card on screen (see ScrollerPlayerPool.acquire), so
     * scrolling on is never slowed by what was left behind, and the timer
     * below is what ends it when the user does not come back.
     */
    fun release(animeId: Long) {
        if (pool.get(animeId) == null) return
        if (animeId == fullscreenAnimeId) return
        if (retainJobs.containsKey(animeId)) return

        // AM (SCROLLER_PRELOAD_TIERS): a card nobody is drawing any more has no
        // claim on the feed's bandwidth, however close to the viewport it was
        // when it last pulled. Retention keeps its file open, not its budget.
        //
        // After the retain, not before: retaining is what pauses the card, and
        // the tier of an entry still playing is Playing whatever this says.
        val retained = pool.get(animeId)
        pool.retain(animeId)
        retained?.setPreloadTier(MPVPlayer.CacheTier.Far)
        poolRevision++
        if (animeId == activeAnimeId) progressJob?.cancel()
        if (animeId == controlsForAnimeId) hideControls()
        // AM (A_A_ONE_DISPATCHER_FOR_A_CARD): a card without an instance draws
        // no controls to host its sheet, and one left open would come back up
        // on its own the moment the card is given an instance again.
        if (openSheet?.first == animeId) closeSheet()

        retainJobs[animeId] = scope.launch {
            delay(RETAIN_MS)
            retainJobs.remove(animeId)
            hardRelease(animeId)
        }
    }

    // AM (A_A_THE_WINDOW_OWNS_THE_INSTANCES) -->
    /**
     * Releases every card holding an instance that is not in [window].
     *
     * The one way a card in the feed gives its instance back: the feed's
     * window says which cards are near the one being watched, and a card
     * leaving composition says nothing about that - see BrowseSourceScroller.
     * [release] still refuses the expanded card, so an empty window is how a
     * feed leaving gives back everything but what is being watched outright.
     */
    fun keepOnly(window: Set<Long>) {
        pool.ids().filterNot { it in window }.forEach(::release)
        // AM (FEEDS_SHARE_THEIR_PLAYERS): the one the next step of the window
        // needs, so that it is there by then.
        if (window.isNotEmpty()) pool.prepare(window.size + 1)
    }
    // <-- AM (A_A_THE_WINDOW_OWNS_THE_INSTANCES)

    /** The pool took a retained card's slot for someone else. */
    private fun onSlotEvicted(animeId: Long) {
        retainJobs.remove(animeId)?.cancel()
        hardRelease(animeId)
    }

    /**
     * Actually hands the instance back - see ScrollerPlayerPool, which keeps
     * it alive to be loaded with something else rather than destroying it.
     *
     * This card's own watchers are cancelled first, so none of them can call
     * into an instance that is being stopped underneath them.
     */
    private fun hardRelease(animeId: Long) {
        watchJobs.remove(animeId)?.forEach { it.cancel() }
        // AM (BROWSE_SCROLLER_FRAME_WATCH)
        watchOwners.remove(animeId)
        // AM (SESSION_KEYED_TEMP_POSITIONS): with the instance. A fetch still
        // in flight is for a card that is no longer playing, and its own
        // completion check would drop the key anyway.
        sessionKeyJobs.remove(animeId)?.cancel()
        watchedCards.remove(animeId)
        watchedSeconds.remove(animeId)
        // AM (SCROLLER_WRITES_WATCH_PROGRESS) -->
        progressStores.remove(animeId)
        resolvedCards.remove(animeId)
        // AM (SCROLLER_MARKS_SEEN) -->
        seenMarked.remove(animeId)
        furthestPosition.remove(animeId)
        lastSampledPosition.remove(animeId)
        // <-- AM (SCROLLER_MARKS_SEEN)
        // <-- AM (SCROLLER_WRITES_WATCH_PROGRESS)
        framesReady.remove(animeId)
        // AM (A_FEED_CAN_MOVE_ON): as the quality pick below does.
        loopChoices.remove(animeId)
        if (endedCardId == animeId) endedCardId = null
        // AM (SCROLLER_QUALITY): the pick goes with the instance, which is what
        // makes it last as long as the player's own does and no longer.
        playables.remove(animeId)
        // AM (SCROLLER_TIMELINE)
        // AM (ONE_ADAPTIVE_TIMELINE): before the instance goes back to the pool,
        // so nothing this card's timeline started can reach the next card's.
        timelines.remove(animeId)?.let { timeline ->
            timeline.stop()
            if (followedTimeline === timeline) followedTimeline = null
        }
        releaseRegistrations(animeId)
        pool.release(animeId)
        poolRevision++
    }
    // <-- AM (BROWSE_SCROLLER_RETENTION)

    suspend fun fetchDetails(anime: Anime, source: AnimeSource) = detailsFetcher.fetch(anime, source)

    // AM (ENTRY_SCROLLER) -->
    /**
     * Nothing to fetch for an entry card: the creator and tags a listing card
     * fetches are the ENTRY's, and the screen hosting an episode feed has
     * already loaded them. A request per card here would buy the card nothing
     * and spend the source's budget on it.
     */
    suspend fun fetchDetails(card: ScrollerCardRef, source: AnimeSource) {
        if (card.episode != null) return
        detailsFetcher.fetch(card.anime, source)
    }
    // <-- AM (ENTRY_SCROLLER)

    fun toggleMuted(animeId: Long) {
        // The process-background rebuild has no active id until the viewport
        // happens to report again. The card whose sound button was pressed is
        // unambiguously the intended owner; without this every player gets
        // mayHoldAudioFocus=false and unmute can never produce sound.
        if (activeAnimeId != animeId) setActive(animeId)
        val muted = !isMuted
        isMuted = muted
        // AM (BROWSE_SCROLLER_MUTE_PERSISTS): written through to the session,
        // which is where a newly built playback reads it from. Nothing wrote
        // it before, so ScrollerSession.isMuted stayed at its initial true
        // however often the feed was unmuted - and every playback built after
        // that (opening an entry and coming back, the process going to the
        // background) started muted again and then disagreed with the button
        // the user was looking at.
        ScrollerSession.isMuted = muted
        // Every instance, not just the playing one: an instance paused now is
        // the one that will be playing shortly.
        pool.forEach { id, player ->
            player.setMuted(muted, mayHoldAudioFocus = id == activeAnimeId)
        }
    }

    // AM (BROWSE_SCROLLER_CONTROLS) -->
    /**
     * The card whose transport controls are up, if any.
     *
     * A tap used to pause outright, which made the commonest gesture in the
     * feed the one no other player gives it: everywhere else a tap asks for
     * the controls and the controls decide what happens. Only one card's are
     * ever up, because only one card is ever being looked at.
     */
    var controlsForAnimeId by mutableStateOf<Long?>(null)
        private set

    /** The card expanded to fullscreen, if any - see ScrollerFullscreenPlayer. */
    var fullscreenAnimeId by mutableStateOf<Long?>(null)
        private set

    /** True while the seekbar's thumb is being dragged. */
    var isSeeking by mutableStateOf(false)
        private set

    /** Where the thumb is during a drag, which is not yet where the file is. */
    var seekPosition by mutableFloatStateOf(0f)
        private set

    /** The controlled card's position, duration and play state, polled while shown. */
    var controlsPosition by mutableFloatStateOf(0f)
        private set
    var controlsDuration by mutableFloatStateOf(0f)
        private set
    var controlsReadAhead by mutableFloatStateOf(0f)
        private set
    var controlsPaused by mutableStateOf(false)
        private set

    private var controlsPollJob: Job? = null

    /** How long the controls wait before hiding, the player's own setting. */
    val controlsTimeToDisappearMs: Int get() = playerPreferences.playerTimeToDisappear.get()

    // AM (SHARED_PLAYER_GESTURES) -->
    /**
     * What the expanded view's gestures move, for the half of them that are not
     * already here.
     *
     * Seeking and play/pause were, because the expanded view has had the
     * player's own controls over the card from the start. The zoom, the volume
     * and the brightness are what a swipe and a pinch need, and they are kept
     * here rather than in the composable for the same reason the rest is: the
     * view is a Dialog that is torn down and rebuilt - a rotation, a step to
     * the next card - and state inside it would not survive that, so a pinch
     * would be undone by turning the phone.
     *
     * Only the expanded view reads them. A card in the feed is a card in a
     * list: it scrolls, so a vertical drag on it belongs to the list, and
     * there is no room on one for a volume slider anyway.
     */
    val zoom = VideoZoomState { update -> playerUpdate = update }

    /** The readout the controls put over the video - "1.4x" and the like. */
    var playerUpdate by mutableStateOf<PlayerUpdates>(PlayerUpdates.None)

    private val audio = PlayerAudioManager(context)

    val maxVolume: Int get() = audio.getMaxVolume()

    var currentVolume by mutableIntStateOf(audio.getVolume())
        private set

    /**
     * The expanded view's brightness, as the player stores it:
     * BRIGHTNESS_OVERRIDE_NONE until a gesture sets one, so until then the
     * screen is left at whatever the system says.
     */
    var currentBrightness by mutableFloatStateOf(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
        private set

    var isVolumeSliderShown by mutableStateOf(false)
        private set
    var isBrightnessSliderShown by mutableStateOf(false)
        private set

    /**
     * What a horizontal drag has moved by: where it started and by how much,
     * both in seconds, or null when no drag is seeking.
     *
     * The controls' own readout - the one that says "+01:20" over the video -
     * is drawn from this, the same pair the player keeps in its playback data.
     */
    var gestureSeekAmount by mutableStateOf<Pair<Int, Int>?>(null)
        private set

    fun changeVolumeTo(volume: Int) {
        val newVolume = volume.coerceIn(0..maxVolume)
        audio.setVolume(newVolume)
        currentVolume = newVolume
    }

    fun changeBrightnessTo(brightness: Float) {
        currentBrightness = brightness.coerceIn(MIN_BRIGHTNESS, MAX_BRIGHTNESS)
    }

    fun displayVolumeSlider(show: Boolean) {
        isVolumeSliderShown = show
    }

    fun displayBrightnessSlider(show: Boolean) {
        isBrightnessSliderShown = show
    }

    /**
     * Called as the expanded view closes: the sliders and the readout belong to
     * it, and the zoom is a thing done to one card rather than to the feed.
     */
    private fun resetExpandedViewState() {
        isVolumeSliderShown = false
        isBrightnessSliderShown = false
        gestureSeekAmount = null
        playerUpdate = PlayerUpdates.None
        zoom.reset()
    }
    // <-- AM (SHARED_PLAYER_GESTURES)

    /**
     * A single tap, by where it landed.
     *
     * [onPlayPauseSpot] is a tap where the play/pause button sits, and it
     * pauses or resumes outright with no controls raised: it is the gesture
     * the feed is used with most, and putting a panel of chrome over the clip
     * every time someone wants to stop it is the thing that makes a feed
     * tiring.
     *
     * Everywhere else raises the controls, or puts them away again. That is
     * the whole rest of the card rather than the outer thirds it used to be:
     * the middle third was a band the full height of the clip, so a tap on
     * the seekbar's own row - someone wanting to see where they are - paused
     * instead of showing them.
     */
    fun onTap(animeId: Long, onPlayPauseSpot: Boolean) {
        if (onPlayPauseSpot) {
            togglePlayPause(animeId)
            return
        }
        if (controlsForAnimeId == animeId) hideControls() else showControls(animeId)
    }

    fun showControls(animeId: Long) {
        if (pool.get(animeId) == null) return
        controlsForAnimeId = animeId
        startControlsPoll(animeId)
    }

    fun hideControls() {
        controlsForAnimeId = null
        isSeeking = false
        // The fullscreen player draws the same readouts, so the poll stops
        // only when nothing is left to read them.
        if (fullscreenAnimeId == null) stopControlsPoll()
    }

    /**
     * Reads position, duration and play state off the card being controlled.
     *
     * Polled rather than observed: mpv's own property events are per-instance
     * and this needs one card's at a time, so a poll that follows whichever
     * card is being controlled is both simpler and the thing that stops when
     * nobody is looking.
     */
    private fun startControlsPoll(animeId: Long) {
        controlsPollJob?.cancel()
        controlsPollJob = scope.launch {
            while (true) {
                val player = pool.get(animeId)
                if (player == null) {
                    // AM (ENTRY_SCROLLER) -->
                    // The expanded card waits rather than closing. A card can
                    // be between instances for a moment now that the expanded
                    // view can be moved to another card (see
                    // [moveFullscreenTo]) - and this rule, written when
                    // fullscreen could only ever start on a card that already
                    // held one, read that instant as the card being gone and
                    // closed the whole view on the first tick after a step.
                    //
                    // A card that is really gone is the HOST's call: it closes
                    // the view when the card has left the feed, which is a
                    // fact about the listing rather than a timing guess.
                    if (fullscreenAnimeId == animeId) {
                        delay(CONTROLS_TICK_MS)
                        continue
                    }
                    // <-- AM (ENTRY_SCROLLER)
                    hideControls()
                    exitFullscreen()
                    return@launch
                }
                if (!isSeeking) controlsPosition = player.positionSeconds
                controlsDuration = player.durationSeconds
                // This is already an absolute, clamped cache endpoint on the
                // combined timeline - not position plus an estimated duration.
                controlsReadAhead = player.bufferedPositionSeconds
                controlsPaused = player.isPaused
                delay(CONTROLS_TICK_MS)
            }
        }
    }

    private fun stopControlsPoll() {
        controlsPollJob?.cancel()
        controlsPollJob = null
    }

    /** The controls' own play/pause button, which is now the only tap that pauses. */
    fun togglePlayPause(animeId: Long) {
        val player = pool.get(animeId) ?: return
        // AM (A_FEED_CAN_MOVE_ON): playing a finished card plays it again.
        if (endedCardId == animeId) {
            rewindEnded()
            player.play()
        } else {
            player.togglePaused()
        }
        controlsPaused = player.isPaused
    }

    // AM (A_A_SEEK_IS_COMMITTED_ONCE) -->
    /**
     * Dragging the seekbar thumb: the readout follows the thumb and nothing is
     * issued until it is let go - see [onSeekFinished].
     *
     * This used to seek the file on every call, and every call is a pointer
     * event: one drag of the thumb was a stream of real mpv seeks, folded onto
     * two instances for a pair. The player's own seekbar does not do that - its
     * PlayerEvent.Seek updates the seek position and its SeekFinished issues
     * the one seek (PlayerViewModel) - and this is now the same.
     */
    fun previewSeek(seconds: Float) {
        isSeeking = true
        seekPosition = seconds
        controlsPosition = seconds
    }

    fun onSeekFinished(animeId: Long, seconds: Float) {
        pool.get(animeId)?.let { player -> seekCard(animeId, player) { seekTo(seconds) } }
        controlsPosition = seconds
        seekPosition = seconds
        isSeeking = false
    }
    // <-- AM (A_A_SEEK_IS_COMMITTED_ONCE)

    /**
     * Expands a card to the real player's own controls over its own instance.
     *
     * Nothing is handed to PlayerActivity: a feed's episodes are transient and
     * never written to the database (see ClipVideoResolver), and a card's
     * separate audio track and per-source http headers have no place to travel
     * on an external playback request. The surface moves instead - mpv keeps
     * its SurfaceTexture across views by design (see MpvSurface's
     * PERSISTENT_SURFACE_ARCHITECTURE notes), so the same instance goes on
     * playing the same frame at full size.
     */
    fun enterFullscreen(animeId: Long) {
        if (pool.get(animeId) == null) return
        fullscreenAnimeId = animeId
        // AM (BROWSE_SCROLLER_FULLSCREEN_HOLDS_ACTIVE): the expanded card is
        // the one being watched, whatever the feed's own viewport says, and
        // setActive refuses to move it for as long as this is set.
        // AM (A_FEED_CAN_MOVE_ON): a card left at its end is opened from its
        // start, not stepped away from the moment it is expanded.
        val hadEnded = endedCardId == animeId
        if (hadEnded) rewindEnded()
        if (activeAnimeId != animeId || hadEnded) {
            activeAnimeId = animeId
            applyPlayState()
        } else {
            // AM (A_FEED_CAN_MOVE_ON): being expanded is part of the loop rule.
            applyLoops()
        }
        controlsForAnimeId = null
        // AM (A_A_ONE_DISPATCHER_FOR_A_CARD): the card's sheet was hosted by
        // the card, which stops drawing its controls while expanded.
        closeSheet()
        startControlsPoll(animeId)
    }

    // AM (ENTRY_SCROLLER) -->
    /**
     * Moves the expanded view to another card, for the player's own
     * previous/next buttons.
     *
     * Unlike [enterFullscreen] this does NOT require the target to hold an
     * instance yet: the step scrolls the feed, and the card picks up an
     * instance through its own effects a moment later. Refusing until then
     * would make the button do nothing on exactly the cards it is for - the
     * ones at the edge of the window - and the expanded view shows the
     * player's spinner in the meantime.
     */
    fun moveFullscreenTo(cardId: Long) {
        if (fullscreenAnimeId == null || fullscreenAnimeId == cardId) return
        fullscreenAnimeId = cardId
        // AM (BROWSE_SCROLLER_FULLSCREEN_HOLDS_ACTIVE): the expanded card is
        // the one being watched, so the pin moves with it.
        activeAnimeId = cardId
        // AM (A_FEED_CAN_MOVE_ON): the card being left starts over if it is come
        // back to, rather than being at its end and moving straight on again.
        rewindEnded()
        applyPlayState()
        controlsForAnimeId = null
        // AM (A_A_ONE_DISPATCHER_FOR_A_CARD)
        closeSheet()
        startControlsPoll(cardId)
    }
    // <-- AM (ENTRY_SCROLLER)

    fun exitFullscreen() {
        if (fullscreenAnimeId == null) return
        fullscreenAnimeId = null
        isSeeking = false
        // AM (A_FEED_CAN_MOVE_ON): back in the feed, where a card repeats.
        followLoopRule()
        // AM (A_A_ONE_DISPATCHER_FOR_A_CARD): a sheet opened in the expanded
        // view belongs to it, and the card underneath did not open one.
        closeSheet()
        // AM (SHARED_PLAYER_GESTURES)
        resetExpandedViewState()
        if (controlsForAnimeId == null) stopControlsPoll()
    }
    // <-- AM (BROWSE_SCROLLER_CONTROLS)

    /**
     * The same preferences the real player's gestures use, so a double tap in
     * the feed does what a double tap in the player does - including doing
     * nothing, where that is what the user set.
     *
     * AM (BROWSE_SCROLLER_CONTROLS): except in the centre, which expands the
     * card to fullscreen. The centre gesture's own default is PlayPause, and
     * pausing is what the controls are now for.
     */
    fun onDoubleTap(animeId: Long, zone: TapZone) {
        val player = pool.get(animeId) ?: return
        if (zone == TapZone.Center) {
            enterFullscreen(animeId)
            return
        }
        // AM (CONTROL_BINDINGS): the feed reads the scroller surface's own layout
        // rather than the player's, so the two can diverge once the editor exists.
        // Their defaults are still derived from the same legacy keys, which is what
        // they shared before.
        val anchor = when (zone) {
            TapZone.Left -> ControlAnchor.ScreenLeft
            TapZone.Center -> ControlAnchor.ScreenCenter
            TapZone.Right -> ControlAnchor.ScreenRight
        }
        val action = controlBindingPreferences.layout(ControlSurface.Scroller)
            .get()
            .action(anchor, ControlInput.DoubleTap)
        // AM (ENTRY_SCROLLER): through the one dispatcher, which is also what
        // resolves a seeded default back to the action it stands for. This
        // matched the stored action directly before, so a zone holding a
        // seeded default - which is what the defaults ARE - fell through to
        // the else and the gesture did nothing.
        dispatchControl(animeId, action)
    }

    // AM (ENTRY_SCROLLER) -->
    /**
     * Performs a bound control action on [cardId].
     *
     * One dispatcher for everything that drives a feed's playback - the card's
     * own gestures and the expanded view's controls - because they are the same
     * question asked from two places, and two answers to it is how the expanded
     * view came to draw a previous/next button that did nothing.
     *
     * [onStep] is how the feed moves between cards, which is the only part of
     * this a feed cannot answer by itself: what "next" means is the hosting
     * feed's business (an entry's episodes, or the cards in view). Null where
     * there is nothing to step, as on a card's own gesture.
     */
    //
    // AM (A_A_ONE_DISPATCHER_FOR_A_CARD): and now everything a card's controls
    // can do, on both surfaces. This answered five actions, and the expanded
    // view's seeded buttons - which is every button it has, since a resolved
    // row reaches a host as its custom button - came here for all of them: loop,
    // rotation, quality and the overflow did nothing there. The events the
    // controls raise for an unresolved slot are routed here as well, so the
    // card, the expanded view and the gestures cannot answer one action three
    // ways again.
    fun dispatchControl(cardId: Long, action: ControlAction, onStep: ((Boolean) -> Unit)? = null) {
        when (ControlAction.identity(action)) {
            ControlAction.SeekBackward -> pool.get(cardId)?.let { player ->
                seekCard(cardId, player) { seekBy(-gesturePreferences.skipLengthPreference.get()) }
            }
            ControlAction.SeekForward -> pool.get(cardId)?.let { player ->
                seekCard(cardId, player) { seekBy(gesturePreferences.skipLengthPreference.get()) }
            }
            // AM (A_A_ONE_DISPATCHER_FOR_A_CARD): the controls' own toggle,
            // which also keeps their play state in step; this flipped the
            // instance alone and left the button showing the old state.
            ControlAction.PlayPause -> togglePlayPause(cardId)
            // Not gated on the card holding an instance: a step is how the
            // expanded view reaches a card that does not have one yet.
            ControlAction.PreviousEpisode -> onStep?.invoke(false)
            ControlAction.NextEpisode -> onStep?.invoke(true)
            // AM (SCROLLER_MUTE): the feed's own mute, which is audio focus for
            // this card rather than an mpv property - see toggleMuted.
            ControlAction.Mute -> toggleMuted(cardId)
            // AM (A_A_ONE_DISPATCHER_FOR_A_CARD) -->
            ControlAction.ToggleLoop -> toggleLoop(cardId)
            // AM (A_FEED_CAN_MOVE_ON)
            ControlAction.ToggleAutoPlay -> toggleAutoPlay(cardId)
            // Only the expanded view applies an orientation (its overlay), so a
            // card in the feed has nothing to rotate.
            ControlAction.CycleRotation -> if (cardId == fullscreenAnimeId) cycleRotation()
            // Both sheets act on the card's instance, so a card still waiting
            // for one - the expanded view's spinner - has nothing to show.
            ControlAction.VideoQuality -> if (pool.get(cardId) != null) showSheet(cardId, CardSheet.Quality)
            ControlAction.Overflow -> if (pool.get(cardId) != null) showSheet(cardId, CardSheet.More)
            // <-- AM (A_A_ONE_DISPATCHER_FOR_A_CARD)
            // Custom keys, screenshots, panels, pip, casting and None: a feed
            // instance has no session for any of them, and a screenshot of a
            // card is not worth doing.
            else -> Unit
        }
    }
    // <-- AM (ENTRY_SCROLLER)

    // AM (A_A_ONE_DISPATCHER_FOR_A_CARD) -->
    /** The sheets a card's controls open, on either surface. */
    enum class CardSheet { Quality, More }

    /**
     * The sheet open on a card, if any.
     *
     * Held here rather than by whichever surface opened it: the card and the
     * expanded view each kept their own flag, so the same action opened a
     * different sheet depending on where it was pressed - the card's overflow
     * opened its quality sheet - and the expanded view's was lost with its
     * Dialog on a rotation. Either surface draws it for the card it is
     * showing; the card stops drawing its controls while expanded, so the two
     * never draw it at once.
     */
    var openSheet by mutableStateOf<Pair<Long, CardSheet>?>(null)
        private set

    fun isSheetOpen(cardId: Long, sheet: CardSheet): Boolean = openSheet == (cardId to sheet)

    private fun showSheet(cardId: Long, sheet: CardSheet) {
        openSheet = cardId to sheet
    }

    fun closeSheet() {
        openSheet = null
    }

    /**
     * What a card's toggle rows show, keyed the way the controls read toggles
     * (see TopRightPlayerControls.switchChecked): by the seeded row's id.
     *
     * The session player learns these from its Lua, which observes mpv; a card
     * runs no Lua, so its controls had nothing to say whether it loops or makes
     * sound and drew both buttons in one fixed state. The feed owns both
     * answers, so it gives them.
     */
    fun controlToggleStates(cardId: Long): Map<Long, Boolean> = buildMap {
        ControlAction.nativeButtonId(ControlAction.ToggleLoop)?.let { put(it, isLooping(cardId)) }
        ControlAction.nativeButtonId(ControlAction.Mute)?.let { put(it, isMuted) }
        // AM (A_FEED_CAN_MOVE_ON)
        ControlAction.nativeButtonId(ControlAction.ToggleAutoPlay)
            ?.let { put(it, playerPreferences.autoplayEnabled.get()) }
    }
    // <-- AM (A_A_ONE_DISPATCHER_FOR_A_CARD)

    enum class TapZone { Left, Center, Right }

    /**
     * Routes the url through the app's own media cache proxy, so bytes already
     * fetched for a card are still there when the feed comes back to it.
     *
     * The cache key is the entry, not the episode: a feed's episodes are
     * transient objects never written to the database, so they have no id to
     * key on. The owner is per card as well, because several cards hold files
     * open at once and one shared owner would mean each new card tearing down
     * another's registration.
     */
    private fun cacheableUrl(animeId: Long, result: ClipVideoResolver.Result.Playable): String =
        // AM (CLIP_PLAYBACK): shared with the real player, under one content
        // key - see ClipVideoResolver.cacheableUrl.
        ClipVideoResolver.cacheableUrl(
            context = context,
            retainMaxBytes = playerPreferences.retainRecentEpisodeMediaMaxBytes.get(),
            animeId = animeId,
            playable = result,
            owner = proxyOwner(animeId),
        )

    // AM (A_PAIRS_AUDIO_IS_CACHED_TOO): the card's audio, under the same entry
    // key family the player reads - see ClipVideoResolver.cacheableAudioUrl.
    private fun cacheableAudioUrl(animeId: Long, result: ClipVideoResolver.Result.Playable): String? =
        ClipVideoResolver.cacheableAudioUrl(
            context = context,
            retainMaxBytes = playerPreferences.retainRecentEpisodeMediaMaxBytes.get(),
            animeId = animeId,
            playable = result,
            owner = proxyOwner(animeId),
        )

    private fun proxyOwner(animeId: Long) = "browse-scroller-$feedTag-$animeId"

    // AM (THE_FEED_RELEASES_BY_OWNER) -->
    /**
     * Drops the proxy registrations of [animeId]'s clip, its audio's with them.
     *
     * By owner. This called release() with the owner's name, but release()
     * takes a registration's key - a random id the owner maps to - so it
     * matched nothing and every clip the feed ever loaded stayed registered
     * for the life of the process. That was harmless only while nothing asked
     * what is registered; the cache now does, to know what is being played.
     */
    private fun releaseRegistrations(animeId: Long) {
        MediaProxyServer.releaseOwner(proxyOwner(animeId))
        MediaProxyServer.releaseOwner(ClipVideoResolver.audioOwner(proxyOwner(animeId)))
        // AM (SCROLLER_TIMELINE): the parts this card registered, which are
        // owners of their own precisely so they outlive each other.
        timelineOwners.remove(animeId)?.forEach { MediaProxyServer.releaseOwner(it) }
    }

    // AM (SCROLLER_CONTROLS_SURFACE) -->
    /**
     * Which way round an expanded card is, for the rotation button.
     *
     * Held here rather than on the player's playback data: an expanded card is
     * not a session, and the overlay that applies this is the same one
     * PlayerScreen uses - see OrientationOverlay.
     */
    var orientation: Int? by mutableStateOf(null)
        private set

    fun cycleRotation() {
        orientation = RotationCycle.next(orientation)
    }

    // AM (A_A_ONE_DISPATCHER_FOR_A_CARD): neither of the things the loop rule
    // reads is snapshot state, so nothing drawing it heard a toggle. Bumped by
    // whatever changes one.
    private var loopRevision by mutableIntStateOf(0)

    // AM (A_FEED_CAN_MOVE_ON) -->
    /**
     * What the loop button was set to, for the cards it was pressed on. The
     * card's rather than its instance's: an instance is handed from card to
     * card, and took the setting along with it.
     */
    private val loopChoices = mutableMapOf<Long, Boolean>()

    /**
     * Whether [cardId] repeats: what its loop button says, and otherwise yes -
     * except expanded with auto-play on, where it plays once and the next card
     * follows. The one answer to that, which [applyLoops] carries out.
     */
    private fun loops(cardId: Long): Boolean = loopChoices[cardId]
        ?: (cardId != fullscreenAnimeId || !playerPreferences.autoplayEnabled.get())

    /** Brings every instance to [loops], and a finished card that repeats after all back to its start. */
    private fun applyLoops() {
        pool.forEach { id, player -> player.setLoopEnabled(loops(id)) }
        if (endedCardId?.let(::loops) == true) rewindEnded()
    }

    /** [applyLoops], playing on where that is what a finished card is now to do. */
    private fun followLoopRule() {
        if (endedCardId?.let(::loops) == true) applyPlayState() else applyLoops()
    }

    /**
     * The card that has played to its end and is held there, if any.
     *
     * State rather than an event, because what follows can have to wait: the
     * next card may be on a page of the listing that is still loading.
     */
    var endedCardId by mutableStateOf<Long?>(null)
        private set

    private fun onCardEnded(cardId: Long, player: ScrollerPlayer) {
        if (pool.get(cardId) !== player || player.isLooping) return
        endedCardId = cardId
        // The tick samples once a second, and the last sample of a short clip
        // can fall short of the watched threshold.
        val watched = watchedSeconds[cardId] ?: 0
        if (watched >= MIN_WATCHED_SECONDS) scope.launch { writeProgress(cardId, player, watched) }
    }

    /** Puts the finished card back at its start, still paused. */
    private fun rewindEnded() {
        val cardId = endedCardId ?: return
        endedCardId = null
        val player = pool.get(cardId) ?: return
        player.seekTo(0f)
        // AM (A_CARD_IS_TOLD_ONLY_WHAT_CHANGED): it was stopped by its own end,
        // not by the feed, so being the watched card has to play it again.
        player.forgetRole()
    }

    /** Seeks a card, and plays it on if it was held at its end: that pause was mpv's, not the viewer's. */
    private fun seekCard(cardId: Long, player: ScrollerPlayer, seek: ScrollerPlayer.() -> Unit) {
        player.seek()
        if (endedCardId != cardId) return
        endedCardId = null
        player.play()
    }

    /** The player's own switch, on the player's own setting. */
    private fun toggleAutoPlay(cardId: Long) {
        val enabled = !playerPreferences.autoplayEnabled.get()
        playerPreferences.autoplayEnabled.set(enabled)
        // Asking to move on is asking this card not to repeat.
        if (enabled) loopChoices.remove(cardId)
        loopRevision++
        playerUpdate = PlayerUpdates.ShowTextResource(
            if (enabled) AYMR.strings.enable_auto_play else AYMR.strings.disable_auto_play,
        )
        followLoopRule()
    }
    // <-- AM (A_FEED_CAN_MOVE_ON)

    /** Whether [cardId] is looping, which every card in the feed does until asked not to. */
    fun isLooping(cardId: Long): Boolean {
        @Suppress("UNUSED_EXPRESSION")
        loopRevision
        return loops(cardId)
    }

    fun toggleLoop(cardId: Long) {
        if (pool.get(cardId) == null) return
        // AM (A_FEED_CAN_MOVE_ON)
        loopChoices[cardId] = !loops(cardId)
        loopRevision++
        followLoopRule()
    }
    // <-- AM (SCROLLER_CONTROLS_SURFACE)

    // AM (SCROLLER_MORE) -->
    /**
     * The More sheet's settings, applied to one card's instance.
     *
     * The same three sequences the player runs - see MoreSheetSettings - against
     * whichever instance this card is holding, so a decoder or channel layout
     * chosen on a card means what it means everywhere else.
     */
    fun decoderFor(cardId: Long): Decoder =
        getDecoderFromValue(pool.get(cardId)?.player?.mpv?.getPropertyString("hwdec-current") ?: "auto")

    fun applyDecoder(cardId: Long, decoder: Decoder) {
        val mpv = pool.get(cardId)?.player?.mpv ?: return
        MoreSheetSettings.applyDecoder(mpv::setPropertyString, decoder)
    }

    // AM (ONE_STATS_PAGE): not per card - every instance follows the
    // preference, the pooled ones this feed is not showing included.
    fun applyStatisticsPage(page: Int) {
        MoreSheetSettings.applyStatisticsPage(preferences = advancedPreferences, page = page)
    }

    fun applyAudioChannels(cardId: Long, channels: AudioChannels) {
        val mpv = pool.get(cardId)?.player?.mpv ?: return
        MoreSheetSettings.applyAudioChannels(mpv::setPropertyString, audioPreferences, channels)
    }
    // <-- AM (SCROLLER_MORE)

    // AM (SCROLLER_TIMELINE) -->
    // AM (ONE_ADAPTIVE_TIMELINE) -->
    /**
     * Each card's timeline, which is the player's - see AdaptiveTimeline.
     *
     * This held a copy of the player's timeline: its setup, its pass reading
     * every rendition's tables, its poll holding the buffer and asking whether
     * to switch. The copy had drifted from the original and never made the
     * handover of the buffer to disk, so a card that played fine priced as
     * starving. What is left here is what only a card has: how it mints a
     * part's url, how its cache is set, and how a switch is applied to it.
     */
    private val timelines = mutableMapOf<Long, AdaptiveTimeline>()

    /** Per-part proxy owners, so a new part does not replace the playing one's. */
    private val timelineOwners = mutableMapOf<Long, MutableSet<String>>()

    /**
     * The timeline being priced and polled, which is the card being watched -
     * only that card is playing, and pricing the rest of the window would
     * spend the request budget on cards nobody is watching.
     */
    private var followedTimeline: AdaptiveTimeline? = null

    private var timelinePartSerial = 0

    private fun timelineFor(animeId: Long, player: ScrollerPlayer): AdaptiveTimeline =
        timelines.getOrPut(animeId) {
            val mpv = player.player.mpv
            AdaptiveTimeline(
                property = { mpv.getPropertyDouble(it) },
                setProperty = { name, value -> mpv.setPropertyString(name, value) },
                command = { mpv.command(*it.toTypedArray()) },
                positionSeconds = { player.positionSeconds.toDouble() },
                scope = scope,
                client = context.appGraph.networkHelper.client,
                playerPreferences = playerPreferences,
                register = { rendition, throttled -> partUrlFor(animeId, rendition, throttled) },
                holdDepthOnDisk = { holds -> player.setProxyHoldsDepth(holds) },
                isReading = { pool.get(animeId) === player },
                switchTo = { rendition, lead ->
                    setQuality(animeId, rendition.hosterIndex, rendition.videoIndex, leadSeconds = lead)
                },
            )
        }

    /**
     * The part url for [rendition] of [animeId]'s card, resolved the way the
     * card resolves any rendition - or the card's own playable, unresolved
     * again, when that is the rendition asked for.
     */
    private suspend fun partUrlFor(
        animeId: Long,
        rendition: TimelineRendition,
        throttled: Boolean,
    ): String? {
        val playable = playables[animeId] ?: return null
        val target = if (rendition.hosterIndex == playable.hosterIndex &&
            rendition.videoIndex == playable.videoIndex
        ) {
            playable
        } else {
            val source = watchedCards[animeId]?.second ?: return null
            resolver.switched(playable, source, rendition.hosterIndex, rendition.videoIndex) ?: return null
        }
        return timelinePartUrl(animeId, target, throttled)
    }

    /**
     * Points the pricing and polling at the card being watched.
     *
     * Called when the watched card changes and again once a card's load has
     * set its timeline up - a card can become the watched one before that, and
     * there was nothing to follow yet. Following is idempotent, so calling it
     * for the card already followed is how a timeline begun again gets its
     * pricing back.
     */
    private fun followActiveForAdaptiveQuality(animeId: Long?, player: ScrollerPlayer?) {
        val next = if (animeId != null && player != null && pool.get(animeId) === player) {
            timelines[animeId]
        } else {
            null
        }
        if (next !== followedTimeline) followedTimeline?.unfollow()
        followedTimeline = next
        next?.follow()
    }
    // <-- AM (ONE_ADAPTIVE_TIMELINE)

    /**
     * Registers one part of [animeId]'s timeline and returns its url.
     *
     * An owner of its own, because an owner holds one registration at a time
     * and replaces it on the next: registering a new rendition under the card's
     * own owner would drop the mapping mpv is still reading the playing part
     * through.
     */
    private fun timelinePartUrl(
        animeId: Long,
        playable: ClipVideoResolver.Result.Playable,
        // AM (ONE_ADAPTIVE_TIMELINE): see AdaptiveTimeline's register.
        throttled: Boolean = false,
    ): String {
        val owner = "${proxyOwner(animeId)}-t${++timelinePartSerial}"
        timelineOwners.getOrPut(animeId) { mutableSetOf() }.add(owner)
        return ClipVideoResolver.cacheableUrl(
            context = context,
            retainMaxBytes = playerPreferences.retainRecentEpisodeMediaMaxBytes.get(),
            animeId = animeId,
            playable = playable,
            owner = owner,
            // AM (ONE_ADAPTIVE_TIMELINE)
            throttled = throttled,
        )
    }

    /**
     * The `edl://` url to load [videoUrl] as a timeline, or null to load it as
     * the single file it has always been.
     *
     * Null for everything a switch cannot happen on: a card with one rendition,
     * a card whose media the listing stated, a local url, and a pair - a pair's
     * audio is a second instance rather than a stream of this file, so there is
     * no par to pin it in.
     *
     * AM (ONE_ADAPTIVE_TIMELINE): the setup is AdaptiveTimeline.begin, the
     * player's own. What is left here is the one thing it cannot know, which
     * is that a pair is not a timeline.
     */
    private suspend fun beginTimeline(
        animeId: Long,
        player: ScrollerPlayer,
        playable: ClipVideoResolver.Result.Playable,
        videoUrl: String,
        audioUrl: String?,
    ): String? {
        val timeline = timelineFor(animeId, player)
        val ready = playable.hosterStates.getOrNull(playable.hosterIndex) as? HosterState.Ready
        val video = ready?.videoList?.getOrNull(playable.videoIndex)
        if (audioUrl != null || ready == null || video == null) {
            // Reset all the same: the instance's decoder bounds and cache stick
            // across loads, and this card follows whatever the slot held last.
            // AM (MANUAL_QUALITY_PINS): the card is the item a pick lasts for.
            timeline.reset(animeId)
            return null
        }
        return timeline.begin(
            // AM (MANUAL_QUALITY_PINS)
            item = animeId,
            playing = TimelineRendition(video, playable.hosterIndex, playable.videoIndex),
            renditions = ready.videoList,
            audioUrl = videoUrl,
        )
    }
    // <-- AM (SCROLLER_TIMELINE)

    // AM (SCROLLER_QUALITY) -->
    /**
     * What each card holding an instance is playing, renditions included.
     *
     * A state map because the quality sheet reads it: a switch has to redraw
     * the row that is ticked. Dropped with the card's instance, which is what
     * makes a pick last exactly as long as it does in the player - the length
     * of this playback and no longer.
     */
    val playables = mutableStateMapOf<Long, ClipVideoResolver.Result.Playable>()

    /** The renditions [animeId] can be switched between, empty where it cannot. */
    fun qualitiesFor(animeId: Long): List<HosterState> =
        playables[animeId]?.hosterStates.orEmpty()

    /** Where the playing rendition sits in [qualitiesFor]. */
    fun selectedQuality(animeId: Long): Pair<Int, Int> =
        playables[animeId]?.let { it.hosterIndex to it.videoIndex } ?: (-1 to -1)

    // AM (MANUAL_QUALITY_PINS) -->
    /** Whether the quality setting is Adaptive, so the sheet offers it. */
    fun adaptsQuality(): Boolean = playerPreferences.videoQuality.get() == VideoQuality.ADAPTIVE

    /** Whether [animeId]'s quality was picked by hand - see AdaptiveTimeline.pinned. */
    fun qualityPinned(animeId: Long): StateFlow<Boolean>? = timelines[animeId]?.pinned

    /**
     * The viewer's own pick, from the quality sheet: [setQuality], with auto
     * quality told to leave it alone for as long as this card is loaded.
     * Pinned even where the pick is what is already playing - tapping it says
     * to keep it.
     */
    fun pickQuality(animeId: Long, hosterIndex: Int, videoIndex: Int) {
        timelines[animeId]?.pin()
        setQuality(animeId, hosterIndex, videoIndex)
    }

    /** The sheet's Adaptive row: hand [animeId]'s quality back to auto quality. */
    fun adaptQuality(animeId: Long) {
        timelines[animeId]?.unpin()
    }
    // <-- AM (MANUAL_QUALITY_PINS)

    /**
     * Plays [animeId] at another of its renditions, from where it is now.
     *
     * The same operation the player's quality sheet performs, done the way
     * this surface loads anything: resolve the rendition's url, register it
     * under its own content key, and reload the clip at the position it had
     * reached. The registration is re-made rather than released first - an
     * owner holds one at a time and replaces it - so there is no instant where
     * the card's url maps to nothing.
     *
     * Silent where the rendition cannot be resolved: the card goes on playing
     * what it was playing, which is better than a card that stops because a
     * quality nobody has to have did not come back.
     */
    fun setQuality(
        animeId: Long,
        hosterIndex: Int,
        videoIndex: Int,
        // AM (A_A_ADAPTS_ON_EVERY_SURFACE): where the boundary goes, for a
        // switch the connection was priced for. A viewer's own pick has no
        // lead to honour and takes the tail's own minimum, as it always did.
        leadSeconds: Double? = null,
    ) {
        val lead = leadSeconds ?: TimelineTail.MIN_LEAD_SECONDS
        val playable = playables[animeId] ?: return
        if (playable.hosterIndex == hosterIndex && playable.videoIndex == videoIndex) return
        val source = watchedCards[animeId]?.second ?: return
        val player = pool.get(animeId) ?: return

        scope.launch {
            val switched = resolver.switched(playable, source, hosterIndex, videoIndex) ?: return@launch
            // The card may have been handed its instance away while that
            // resolved, in which case this would load into someone else's.
            if (pool.get(animeId) !== player) return@launch

            playables[animeId] = switched

            // AM (SCROLLER_TIMELINE): the player's handover, on a card. The
            // reload below is the fallback it has there too - a pair, or a load
            // that never became a timeline.
            // AM (ONE_ADAPTIVE_TIMELINE): through the one implementation, as the
            // player's own switch is. Nothing about the play state changes when
            // a tail is replaced, so there is nothing to re-apply after it.
            val timeline = timelines[animeId]
            val rendition = (switched.hosterStates.getOrNull(hosterIndex) as? HosterState.Ready)
                ?.videoList?.getOrNull(videoIndex)
                ?.let { TimelineRendition(it, hosterIndex, videoIndex) }
            if (timeline != null && rendition != null && timeline.replace(rendition, lead)) return@launch

            val resumeAt = player.positionSeconds.toDouble().takeIf { it > 0.0 }
            player.reloadAt(
                key = animeId,
                url = timelinePartUrl(animeId, switched),
                // AM (A_PAIRS_AUDIO_IS_CACHED_TOO)
                audioUrl = cacheableAudioUrl(animeId, switched),
                httpHeaderFields = switched.httpHeaderFields,
                resumeAt = resumeAt,
            )
            applyPlayState()
        }
    }
    // <-- AM (SCROLLER_QUALITY)
    // <-- AM (THE_FEED_RELEASES_BY_OWNER)

    internal fun pauseAll() = pool.forEach { _, player -> player.pause() }

    internal fun releaseAll() {
        watchJobs.values.flatten().forEach { it.cancel() }
        watchJobs.clear()
        // AM (BROWSE_SCROLLER_FRAME_WATCH)
        watchOwners.clear()
        // AM (BROWSE_SCROLLER_RETENTION)
        retainJobs.values.forEach { it.cancel() }
        retainJobs.clear()
        // AM (SESSION_KEYED_TEMP_POSITIONS)
        sessionKeyJobs.values.forEach { it.cancel() }
        sessionKeyJobs.clear()
        watchedCards.clear()
        watchedSeconds.clear()
        // AM (SCROLLER_WRITES_WATCH_PROGRESS) -->
        progressStores.clear()
        resolvedCards.clear()
        // AM (SCROLLER_MARKS_SEEN) -->
        seenMarked.clear()
        furthestPosition.clear()
        lastSampledPosition.clear()
        // <-- AM (SCROLLER_MARKS_SEEN)
        // <-- AM (SCROLLER_WRITES_WATCH_PROGRESS)
        progressJob?.cancel()
        // AM (ONE_ADAPTIVE_TIMELINE)
        timelines.values.forEach { it.stop() }
        timelines.clear()
        followedTimeline = null
        // AM (A_A_WATCHED_SECOND_SURVIVES_A_REAPPLY)
        progressTarget = null
        // AM (A_FEED_KEEPS_THE_SCREEN_AWAKE): released with the instances it
        // follows - nothing is playing once they are gone.
        awakeJob?.cancel()
        awakeJob = null
        isPlayingClip = false
        // AM (BROWSE_SCROLLER_CONTROLS)
        controlsPollJob?.cancel()
        scope.cancel()
        // AM (FEEDS_SHARE_THEIR_PLAYERS): the instances are ScrollerSession's to destroy.
        pool.forEach { id, _ -> releaseRegistrations(id) }
    }
}

// AM (ENTRY_SCROLLER) -->
/**
 * Builds the scroller's playback for as long as [source] is being browsed.
 *
 * [feedKey] is what separates two feeds of the same source - see
 * [ScrollerSession.FeedKey].
 */
@Composable
fun rememberScrollerPlayback(
    source: AnimeSource?,
    feedKey: ScrollerSession.FeedKey?,
    // AM (AN_ENTRY_DOES_NOT_OPEN_PLAYING): false for a feed with a screen
    // above it - see ScrollerPlaybackState.feedIsWholeScreen.
    feedIsWholeScreen: Boolean = true,
): ScrollerPlaybackState? {
    // <-- AM (ENTRY_SCROLLER)
    val context = LocalContext.current
    // AM (BROWSE_SCROLLER_SESSION_INVALIDATION) -->
    // Keyed on the session's revision as well as the source.
    //
    // The process going to the background releases every instance and throws
    // the playback away (ScrollerSession.clear), but it does not destroy the
    // activity - so a feed on screen when that happens comes back still
    // holding the state it remembered, with a cancelled scope and released
    // mpv instances behind it. Reading the revision here is what makes that
    // invalidation reach this composition: it recomposes, builds a fresh
    // state, and the cards acquire again.
    val revision = ScrollerSession.revision
    // <-- AM (BROWSE_SCROLLER_SESSION_INVALIDATION)
    // Every composable call below runs unconditionally, whatever [source] is:
    // an early return before remember()/DisposableEffect() would change the
    // call site's slot layout if source ever went from null to non-null.
    return remember(source?.id, feedKey, revision) {
        source?.let {
            if (feedKey == null) return@let null
            ScrollerSession.playback(feedKey) {
                val graph = context.appGraph
                ScrollerPlaybackState(
                    // AM (AN_ENTRY_DOES_NOT_OPEN_PLAYING)
                    feedIsWholeScreen = feedIsWholeScreen,
                    // AM (FEEDS_SHARE_THEIR_PLAYERS)
                    sharedPool = ScrollerSession.pool(graph),
                    resolver = ClipVideoResolver(
                        episodeLoader = graph.episodeLoader,
                        hosterLoader = graph.hosterLoader,
                        // AM (DOWNLOADED_CLIP_PLAYS_FROM_DISK)
                        downloadManager = graph.downloadManager,
                        // AM (A_SPECULATIVE_RESOLVES_YIELD_TO_REAL_ONES)
                        requestBudget = graph.sourceRequestBudget,
                    ),
                    // AM (A_BROWSE_HAS_A_REQUEST_BUDGET)
                    detailsFetcher = ScrollerDetailsFetcher(graph.updateAnime, graph.sourceRequestBudget),
                    // AM (SESSION_KEYED_TEMP_POSITIONS)
                    getEpisodesByAnimeId = graph.getEpisodesByAnimeId,
                    updateAnimeFromRemote = graph.updateAnimeFromRemote,
                    // AM (SCROLLER_WRITES_WATCH_PROGRESS)
                    getEpisode = graph.getEpisode,
                    updateEpisode = graph.updateEpisode,
                    upsertHistory = graph.upsertHistory,
                    syncPreferences = graph.syncPreferences,
                    basePreferences = graph.basePreferences,
                    // AM (SCROLLER_MARKS_SEEN)
                    trackEpisode = graph.trackEpisode,
                    trackPreferences = graph.trackPreferences,
                    context = context,
                    playerPreferences = graph.playerPreferences,
                    gesturePreferences = graph.gesturePreferences,
                    // AM (SCROLLER_MORE)
                    advancedPreferences = graph.advancedPlayerPreferences,
                    audioPreferences = graph.audioPreferences,
                    controlBindingPreferences = graph.controlBindingPreferences,
                    // AM (ENTRY_SCROLLER)
                    feedTag = feedKey.tag,
                    // AM (A_SEARCH_IS_A_PAGE)
                    shapesTag = feedKey.shapesTag,
                )
            }
        }
    }
}

/** How often a playing card's position is written down. */
private const val PROGRESS_TICK_MS = 1_000L

// AM (SESSION_KEYED_TEMP_POSITIONS)
/** Below this many seconds watched, a card was scrolled past rather than watched. */
// AM (A_KNOWN_EPISODE_NEEDS_NO_REQUEST): 5 -> 3. Lowered because
// resolveSessionKey no longer requests anything for an entry whose episodes are
// already stored, so the threshold costs history rows rather than requests. The
// measured reason to lower it: a 9-page walk of a heavily-viewed listing
// recorded 0.71 of entries viewed at the median and 0.88 at best, never 0.90,
// because a card held under this many seconds writes no history row at all - so
// a page can be functionally exhausted and still read as 88% covered.
private const val MIN_WATCHED_SECONDS = 3

// AM (SCROLLER_MARKS_SEEN)
/** How close to an end a sample counts as at it, when spotting a loop. */
private const val WRAP_EDGE_SECONDS = 1.5f

// AM (BROWSE_SCROLLER_CONTROLS)
/** How often the controls' readouts are refreshed while they are up. */
private const val CONTROLS_TICK_MS = 250L

// AM (BROWSE_SCROLLER_RETENTION)
/**
 * How long a card's file stays open after the card goes away.
 *
 * Long enough to cover opening an entry, reading it and coming back, which is
 * the trip this exists for; short enough that a feed left on an entry is not
 * still holding decoders when the user returns to something else.
 */
private const val RETAIN_MS = 120_000L

private const val FRAME_POLL_ATTEMPTS = 40
private const val FRAME_POLL_INTERVAL_MS = 150L

private const val ASPECT_POLL_ATTEMPTS = 20
private const val ASPECT_POLL_INTERVAL_MS = 150L
// <-- AM (BROWSE_SCROLLER)
