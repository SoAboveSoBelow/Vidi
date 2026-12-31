package aniyomi.ui.browse.scroller

import animiru.domain.player.model.ControlAction
import animiru.domain.player.model.ControlBinding
import animiru.domain.player.model.ControlSurface
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
// AM (MANUAL_QUALITY_PINS)
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
// AM (A_FEED_CAN_MOVE_ON)
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import eu.kanade.tachiyomi.ui.player.PlayerViewModel
import eu.kanade.tachiyomi.ui.player.PlayerViewModel.PlayerEvent
import eu.kanade.tachiyomi.ui.player.components.BrightnessOverlay
import eu.kanade.tachiyomi.ui.player.components.FeedVideoSurfaceBox
import eu.kanade.tachiyomi.ui.player.components.MpvSurface
import eu.kanade.tachiyomi.ui.player.controls.LocalPlayerButtonsClickEvent
import eu.kanade.tachiyomi.ui.player.Sheets
import eu.kanade.tachiyomi.ui.player.components.OrientationOverlay
import eu.kanade.tachiyomi.ui.player.controls.MiddlePlayerControls
import eu.kanade.tachiyomi.ui.player.controls.components.sheets.MoreSheet
import eu.kanade.tachiyomi.ui.player.controls.components.ControlAvailability
import eu.kanade.tachiyomi.ui.player.controls.PlayerControls
// AM (SHARED_PLAYER_GESTURES) -->
import eu.kanade.tachiyomi.ui.player.controls.PlayerSeekGestures
import eu.kanade.tachiyomi.ui.player.controls.PlayerSliderGestures
import eu.kanade.tachiyomi.ui.player.controls.PlayerZoomGestures
import eu.kanade.tachiyomi.ui.player.controls.playerDragGestures
import eu.kanade.tachiyomi.ui.player.controls.playerWheelZoom
// <-- AM (SHARED_PLAYER_GESTURES)
// AM (MANUAL_QUALITY_PINS)
import eu.kanade.tachiyomi.ui.player.components.AdaptiveChoice
import eu.kanade.tachiyomi.ui.player.components.HosterState
import eu.kanade.tachiyomi.ui.player.components.QualitySheet
import eu.kanade.tachiyomi.ui.player.controls.TopRightPlayerControls
import eu.kanade.tachiyomi.ui.player.controls.components.SeekbarWithTimers
import kotlinx.coroutines.delay
import mihon.app.di.appGraph
import tachiyomi.presentation.core.util.collectAsState
import kotlin.time.Duration.Companion.milliseconds

// AM (BROWSE_SCROLLER_CONTROLS) -->
/**
 * The feed's transport controls, which are the player's own.
 *
 * Nothing here is a feed-shaped reimplementation of a seekbar or a play
 * button: [MiddlePlayerControls] and [SeekbarWithTimers] are the same
 * composables PlayerControls lays out, driven from [ScrollerPlaybackState]
 * instead of from a PlayerViewModel. A card and the real player therefore
 * cannot drift apart in look or in behaviour, and a change to either
 * component lands in both places at once.
 *
 * The mute toggle follows the sound rather than the controls:
 * while the feed is muted it stays on the card whether the controls are up or
 * not - a muted clip has to say so, and the button that fixes it has to be
 * reachable without a gesture first - and once the sound is on it hides with
 * everything else. It keeps its place at the bottom-end corner either way.
 */
@Composable
fun ScrollerCardControls(
    playback: ScrollerPlaybackState,
    animeId: Long,
    modifier: Modifier = Modifier,
) {
    val visible = playback.controlsForAnimeId == animeId

    // The same reset the real player uses: any button press restarts the
    // timeout rather than letting it run out under an active hand.
    var resetControls by remember { mutableStateOf(false) }

    // AM (SCROLLER_QUALITY) -->
    // What this card can be played at, which the top-right slot renders from
    // and the sheet draws. Read here because both of them need it and they sit
    // in different parts of the layout: the slot inside the revealed controls,
    // the sheet outside them, since the controls time out while it is open.
    // AM (A_CARD_DRAWS_ONLY_ITS_OWN_CHANGES)
    val qualities by remember(playback, animeId) {
        derivedStateOf(referentialEqualityPolicy()) { playback.qualitiesFor(animeId) }
    }
    val switchable = switchableQualities(qualities)
    // <-- AM (SCROLLER_QUALITY)

    LaunchedEffect(visible, playback.controlsPaused, playback.isSeeking, resetControls) {
        if (visible && !playback.controlsPaused && !playback.isSeeking) {
            delay(playback.controlsTimeToDisappearMs.milliseconds)
            playback.hideControls()
        }
    }

    CompositionLocalProvider(
        LocalPlayerButtonsClickEvent provides { resetControls = !resetControls },
        LocalContentColor provides Color.White,
    ) {
        Box(modifier = modifier.fillMaxSize()) {
            AnimatedVisibility(
                visible = visible,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.fillMaxSize(),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0f to Color.Black.copy(alpha = 0.55f),
                                0.35f to Color.Transparent,
                                0.65f to Color.Transparent,
                                1f to Color.Black.copy(alpha = 0.55f),
                            ),
                        ),
                ) {
                    MiddlePlayerControls(
                        // AM (CONTROL_BINDINGS): the feed draws the centre only, so it
                        // passes the one entry rather than the player's Middle region.
                        entries = listOf(ControlBinding(tap = ControlAction.PlayPause)),
                        isStopped = false,
                        isLoading = false,
                        isLoadingEpisode = false,
                        controlsShown = visible,
                        areControlsLocked = false,
                        showLoadingCircle = false,
                        paused = playback.controlsPaused,
                        gestureSeekAmount = null,
                        hasPrevious = false,
                        hasNext = false,
                        showMediaButtons = false,
                        // AM (CONTROL_BINDINGS): nothing here is video-dependent -
                        // the feed binds play/pause and nothing else.
                        availability = ControlAvailability(),
                        // AM (A_A_ONE_DISPATCHER_FOR_A_CARD)
                        onAction = { action -> playback.dispatchControl(animeId, action) },
                        // AM (ENTRY_SCROLLER): the expand gesture, which the
                        // button was covering once the controls were up - the
                        // middle of a card is both the play/pause button and
                        // where expanding is double-tapped.
                        onPlayPauseDoubleClick = {
                            playback.onDoubleTap(animeId, ScrollerPlaybackState.TapZone.Center)
                        },
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier.align(Alignment.Center),
                    )

                    // AM (SCROLLER_QUALITY): the player's top-right cluster,
                    // one slot of it, drawn inside the revealed controls and
                    // over the video exactly as the centre is. Not a button of
                    // the feed's own in a corner of the card: that one floated
                    // free of the controls it belongs to, and it re-asked in an
                    // `if` the question ControlAvailability already answers -
                    // quality is a slot only for an online episode, which for a
                    // card is one with renditions behind it.
                    TopRightPlayerControls(
                        entries = listOf(ControlBinding(tap = ControlAction.VideoQuality)),
                        customButtons = emptyList(),
                        customToggleStates = emptyMap(),
                        autoPlayEnabled = false,
                        availability = ControlAvailability(isEpisodeOnline = switchable),
                        // AM (A_A_ONE_DISPATCHER_FOR_A_CARD): every action the
                        // row raises, not "open the quality sheet" for all of
                        // them - the row's overflow is always drawn, and it
                        // opened quality rather than the More sheet the expanded
                        // view's overflow opens.
                        onAction = { action -> playback.dispatchControl(animeId, action) },
                        modifier = Modifier.align(Alignment.TopEnd),
                    )
                }
            }

            // AM (SCROLLER_QUALITY)
            ScrollerQualitySheet(
                playback = playback,
                animeId = animeId,
                qualities = qualities,
                // AM (A_A_ONE_DISPATCHER_FOR_A_CARD)
                shown = playback.isSheetOpen(animeId, ScrollerPlaybackState.CardSheet.Quality),
                onDismiss = playback::closeSheet,
            )
            // <-- AM (SCROLLER_QUALITY)

            // AM (A_A_ONE_DISPATCHER_FOR_A_CARD): the expanded view's More
            // sheet, in its own window for the reason the quality sheet is -
            // a card is too small to hold a list, so it is not drawn on it.
            ScrollerMoreSheet(
                playback = playback,
                animeId = animeId,
                shown = playback.isSheetOpen(animeId, ScrollerPlaybackState.CardSheet.More),
                onDismiss = playback::closeSheet,
            )

            // The sound button and the seekbar share one bottom-end stack, so
            // the button is in the same corner it has always been in when it
            // is the only thing showing, and sits directly above the seekbar
            // when the controls are up - rather than being somewhere else in
            // each of the two states.
            Column(
                horizontalAlignment = Alignment.End,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .fillMaxWidth(),
            ) {
                AnimatedVisibility(
                    // A muted card always offers its sound button. In
                    // particular, do not depend on activeAnimeId: process
                    // recreation clears it before the viewport reports again,
                    // which used to remove the only direct way back to sound.
                    visible = visible || playback.isMuted,
                    enter = fadeIn(),
                    exit = fadeOut(),
                ) {
                    IconButton(
                        // AM (A_A_ONE_DISPATCHER_FOR_A_CARD)
                        onClick = { playback.dispatchControl(animeId, ControlAction.Mute) },
                        modifier = Modifier.padding(ScrollerSoundButtonPadding),
                    ) {
                        Icon(
                            imageVector = if (playback.isMuted) {
                                Icons.AutoMirrored.Filled.VolumeOff
                            } else {
                                Icons.AutoMirrored.Filled.VolumeUp
                            },
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(ScrollerSoundIconSize),
                        )
                    }
                }

                AnimatedVisibility(
                    visible = visible,
                    enter = fadeIn(),
                    exit = fadeOut(),
                ) {
                    ScrollerSeekbar(
                        playback = playback,
                        animeId = animeId,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}

// AM (SCROLLER_QUALITY) -->
/**
 * The player's quality sheet for one card, in a window of its own.
 *
 * A card is a few hundred dp of video and the sheet is a list to read and pick
 * from, so it is not drawn on the card: a Popup is measured against the window
 * rather than the feed item, the video keeps playing above it, and the
 * LazyColumn underneath cannot take its drags. Focusable, so PlayerSheet's own
 * BackHandler gets the back press.
 *
 * One composable because both surfaces show it - a card in the feed and the
 * same card expanded - and a sheet that behaved differently between them would
 * be two sheets.
 */
@Composable
private fun ScrollerQualitySheet(
    playback: ScrollerPlaybackState,
    animeId: Long,
    qualities: List<HosterState>,
    shown: Boolean,
    onDismiss: () -> Unit,
) {
    if (!shown) return

    // A hoster that never answered before the winner cancelled its siblings is
    // a row that expands to nothing rather than one this surface can load on
    // demand, which is why onClickHoster only expands.
    //
    // A snapshot list, so toggling a row recomposes the sheet without a second
    // piece of state to say that it changed.
    val expanded = remember(animeId, qualities.size) {
        mutableStateListOf(
            *Array(qualities.size) { it == playback.selectedQuality(animeId).first },
        )
    }
    var dismissing by remember(animeId) { mutableStateOf(false) }
    // AM (MANUAL_QUALITY_PINS) -->
    val pinnedFlow = remember(animeId) { playback.qualityPinned(animeId) }
    val pinned = pinnedFlow?.collectAsState()?.value ?: false
    val adaptive = if (playback.adaptsQuality()) {
        AdaptiveChoice(
            selected = !pinned,
            onClick = {
                playback.adaptQuality(animeId)
                dismissing = true
            },
        )
    } else {
        null
    }
    // <-- AM (MANUAL_QUALITY_PINS)

    Popup(
        alignment = Alignment.BottomCenter,
        properties = PopupProperties(focusable = true),
        onDismissRequest = onDismiss,
    ) {
        QualitySheet(
            isLoadingHosters = false,
            hosterState = qualities,
            expandedState = expanded,
            selectedVideoIndex = playback.selectedQuality(animeId),
            onClickHoster = { index -> expanded[index] = !expanded[index] },
            onClickVideo = { hosterIdx, videoIdx ->
                // AM (MANUAL_QUALITY_PINS): the viewer's pick, not a switch.
                playback.pickQuality(animeId, hosterIdx, videoIdx)
                dismissing = true
            },
            displayHosters = Pair(false, false),
            onDismissRequest = {
                dismissing = false
                onDismiss()
            },
            dismissSheet = dismissing,
            // AM (MANUAL_QUALITY_PINS)
            adaptive = adaptive,
        )
    }
}

/**
 * The player's More sheet for one card, in a window of its own.
 *
 * AM (SCROLLER_MORE): the same sheet, not a feed-shaped version of it. Its
 * decoder, statistics page and channel layout are properties of whatever
 * instance is playing, and a card has one; its sleep timer and filters panel
 * need a session and a panel host, which a card has not, so those two buttons
 * are left out - see MoreSheet.
 */
@Composable
private fun ScrollerMoreSheet(
    playback: ScrollerPlaybackState,
    animeId: Long,
    shown: Boolean,
    onDismiss: () -> Unit,
) {
    if (!shown) return

    val context = LocalContext.current
    val graph = remember { context.appGraph }
    val statisticsPage by graph.advancedPlayerPreferences.playerStatisticsPage.collectAsState()
    val audioChannels by graph.audioPreferences.audioChannels.collectAsState()
    // Read from the instance rather than a preference, as the player does:
    // hwdec-current is what mpv actually ended up using.
    var decoder by remember(animeId) { mutableStateOf(playback.decoderFor(animeId)) }

    Popup(
        alignment = Alignment.BottomCenter,
        properties = PopupProperties(focusable = true),
        onDismissRequest = onDismiss,
    ) {
        MoreSheet(
            statisticsPage = statisticsPage,
            audioChannels = audioChannels,
            selectedDecoder = decoder,
            onSelectDecoder = {
                playback.applyDecoder(animeId, it)
                decoder = playback.decoderFor(animeId)
            },
            remainingTime = 0,
            onStatisticsPageChange = { playback.applyStatisticsPage(it) },
            onAudioChannelsChange = { playback.applyAudioChannels(animeId, it) },
            onDismissRequest = onDismiss,
        )
    }
}

/** Whether [qualities] holds more than one rendition to choose between. */
private fun switchableQualities(qualities: List<HosterState>): Boolean =
    qualities.any { it is HosterState.Ready && it.videoList.size > 1 }
// <-- AM (SCROLLER_QUALITY)

/** The sound button's own spacing, unchanged from where it has always sat. */
private val ScrollerSoundButtonPadding = 6.dp
private val ScrollerSoundIconSize = 22.dp

/**
 * The player's seekbar over one card's instance.
 *
 * Chapters are empty and the timers are never inverted: a feed clip has
 * neither, and passing the real player's own defaults keeps the component
 * call honest rather than inventing a feed variant of it.
 */
@Composable
private fun ScrollerSeekbar(
    playback: ScrollerPlaybackState,
    animeId: Long,
    modifier: Modifier = Modifier,
) {
    SeekbarWithTimers(
        playerPosition = playback.controlsPosition,
        seekPosition = playback.seekPosition,
        isGestureSeeking = false,
        isSeeking = playback.isSeeking,
        duration = playback.controlsDuration,
        remaining = (playback.controlsDuration - playback.controlsPosition).coerceAtLeast(0f),
        readAheadValue = playback.controlsReadAhead,
        // AM (A_A_SEEK_IS_COMMITTED_ONCE): the thumb moves the readout and the
        // release moves the file, as the player's own seekbar does.
        onValueChange = { playback.previewSeek(it) },
        onValueChangeFinished = { playback.onSeekFinished(animeId, it) },
        timersInverted = Pair(false, false),
        positionTimerOnClick = {},
        durationTimerOnCLick = {},
        chapters = emptyList(),
        modifier = modifier,
    )
}

/**
 * A card expanded to fullscreen, over the card's own mpv instance.
 *
 * The instance is not handed anywhere and nothing is reloaded: the card's
 * surface leaves composition and this one adopts the same SurfaceTexture,
 * which is exactly what MpvSurface's persistent-texture contract is for. The
 * clip goes on playing, from the same position, with its separate audio track
 * and its source's http headers intact - none of which survives a handoff to
 * PlayerActivity, whose requests carry an episode row or a bare uri and
 * nothing else.
 *
 * The controls are [PlayerControls] itself, driven from the feed's own state.
 * Track sheets, panels, speed, pip, rotation, aspect and episode navigation
 * are not shown, because this is one standalone instance rather than a player
 * session and there is nothing behind those buttons to open.
 */
@Composable
fun ScrollerFullscreenPlayer(
    playback: ScrollerPlaybackState,
    player: ScrollerPlayer?,
    animeId: Long,
    title: String,
    videoOutput: String,
    // AM (ENTRY_SCROLLER) -->
    /** The clip's shape, which the surface is pinned to - see FeedVideoSurfaceBox. */
    aspect: Float,
    /**
     * Steps the feed one card, which is what the player's own previous/next
     * buttons do here: through the entry's episodes in an episode feed, and
     * through the cards in view in a listing feed. Null leaves the buttons out.
     */
    onStep: ((next: Boolean) -> Unit)? = null,
    hasPrevious: Boolean = false,
    hasNext: Boolean = false,
    // <-- AM (ENTRY_SCROLLER)
) {
    var resetControls by remember { mutableStateOf(false) }
    // AM (BROWSE_SCROLLER_CONTROLS): hidden to begin with, as the real player
    // opens - expanding a clip is to see the clip, and chrome over it on
    // arrival is something to dismiss before that can happen.
    var controlsShown by remember { mutableStateOf(false) }

    // AM (SHARED_PLAYER_GESTURES) -->
    // The expanded view's side of the shared arbiter. The preferences are the
    // player's own, read the same way GestureHandler reads them, so a gesture
    // turned off for the player is off here too.
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val gesturePreferences = remember { context.appGraph.gesturePreferences }
    val playerPreferences = remember { context.appGraph.playerPreferences }
    val brightnessManager = remember { context.appGraph.brightnessManager }
    val gestureVolumeBrightness by gesturePreferences.gestureVolumeBrightness.collectAsState()
    val swapVolumeBrightness by gesturePreferences.swapVolumeBrightness.collectAsState()
    val pinchZoom by gesturePreferences.gesturePinchZoom.collectAsState()

    // AM (SHARED_PLAYER_GESTURES) -->
    // The settings the controls themselves read. PlayerViewModel seeds exactly
    // these fields from exactly these preferences; the expanded view runs the
    // same controls without a view model, so it has to seed them too - left at
    // their defaults they were not "unset", they were a second set of answers
    // disagreeing with the player's.
    // AM (SCROLLER_QUALITY) -->
    // The two controls the feed owns rather than the player: a quality sheet,
    // which the card has and this did not, and mute, which is the feed's idea
    // and has no place in the player's bindings at all.
    val qualities = playback.qualitiesFor(animeId)
    val switchable = switchableQualities(qualities)
    // <-- AM (SCROLLER_QUALITY)

    // AM (A_A_ONE_DISPATCHER_FOR_A_CARD): the rows, which is what says that a
    // seeded loop or mute row draws as a toggle - read the way the player reads
    // them, so the two surfaces draw the same row the same way.
    val customButtons by remember { context.appGraph.getCustomButtons.subscribeAll() }
        .collectAsState(initial = emptyList())

    val reduceMotion by playerPreferences.reduceMotion.collectAsState()
    val displayVolumeAsPercentage by playerPreferences.displayVolPer.collectAsState()
    val showLoadingCirclePref by playerPreferences.showLoadingCircle.collectAsState()
    val smoothSeeking by gesturePreferences.playerSmoothSeek.collectAsState()
    val showSeekBarOnGesture by gesturePreferences.showSeekBar.collectAsState()

    // Seeded from the preference and then session state, which is what the
    // player does with it: tapping the duration flips it for the sitting, and
    // the setting is what it starts as.
    var invertDuration by remember { mutableStateOf(playerPreferences.invertDuration.get()) }
    // <-- AM (SHARED_PLAYER_GESTURES)

    // AM (A_A_HELD_EDGE_IS_NOT_A_SEEK): the arbiter needs a seek to call, and
    // never calls it here - horizontal seek is off for this view (see the
    // playerDragGestures call below), and Seek is the only mode that reaches
    // any of these. Inert rather than a second implementation of a seek path
    // the scroller does not have.
    val seekGestures = object : PlayerSeekGestures {
        override fun position(): Int = playback.controlsPosition.toInt()
        override fun duration(): Int = playback.controlsDuration.toInt()
        override fun onSeekBegin(fromPosition: Int) = Unit
        override fun onSeekDrag(fromPosition: Int, toPosition: Int) = Unit
        override fun onSeekEnd() = Unit
        override fun onSeekCancel() = Unit
    }

    val sliderGestures = object : PlayerSliderGestures {
        override val maxVolume: Int get() = playback.maxVolume

        // No boost here: that is mpv's own volume past 100%, and this view
        // shows one clip's instance rather than a session that owns it.
        override val volumeBoostCap: Int get() = 0

        override fun currentVolume(): Int = playback.currentVolume
        override fun currentMpvVolume(): Int? = null
        override fun currentBrightness(): Float = playback.currentBrightness
        override fun systemBrightness(): Float = brightnessManager.getCurrentBrightness()
        override fun changeVolumeTo(volume: Int) = playback.changeVolumeTo(volume)
        override fun changeMpvVolumeTo(volume: Int) = Unit
        override fun changeBrightnessTo(brightness: Float) = playback.changeBrightnessTo(brightness)
        override fun showVolumeSlider() = playback.displayVolumeSlider(true)
        override fun showBrightnessSlider() = playback.displayBrightnessSlider(true)
    }

    val zoomGestures = object : PlayerZoomGestures {
        override fun currentZoom(): Float = playback.zoom.videoZoom.value
        override fun transformBy(scaleFactor: Float, deltaXFraction: Float, deltaYFraction: Float) =
            playback.zoom.transformVideoBy(scaleFactor, deltaXFraction, deltaYFraction)

        override fun settle(): Boolean = playback.zoom.settleVideoZoom()
    }
    // <-- AM (SHARED_PLAYER_GESTURES)

    // AM (A_FEED_CAN_MOVE_ON) -->
    // Auto-play here is the feed's own step, taken when the card finishes.
    // Keyed on everything it depends on, so a card that ends before the next
    // one exists moves on once the listing has loaded it.
    val autoPlayEnabled by playerPreferences.autoplayEnabled.collectAsState()
    val currentOnStep by rememberUpdatedState(onStep)
    val hasEnded = playback.endedCardId == animeId
    LaunchedEffect(animeId, hasEnded, hasNext, autoPlayEnabled, playback.isSeeking) {
        if (hasEnded && hasNext && autoPlayEnabled && !playback.isSeeking) currentOnStep?.invoke(true)
    }
    // <-- AM (A_FEED_CAN_MOVE_ON)

    LaunchedEffect(controlsShown, playback.controlsPaused, playback.isSeeking, resetControls) {
        if (controlsShown && !playback.controlsPaused && !playback.isSeeking) {
            delay(playback.controlsTimeToDisappearMs.milliseconds)
            controlsShown = false
        }
    }

    Dialog(
        onDismissRequest = playback::exitFullscreen,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnClickOutside = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        // Immersive, like the player: the clip is the whole screen for as long
        // as this is up, and the bars come back when it closes.
        val view = LocalView.current
        LaunchedEffect(view) {
            val window = (view.parent as? DialogWindowProvider)?.window ?: return@LaunchedEffect
            WindowCompat.setDecorFitsSystemWindows(window, false)
            WindowCompat.getInsetsController(window, view).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            // AM (ENTRY_SCROLLER) -->
            // Pinned to the clip's shape, exactly as the card draws it. It
            // used to be a fillMaxSize surface, which is the container's shape
            // rather than the video's: mpv drew into a buffer of the wrong
            // proportions (stretched), and that buffer was a different size
            // from the card's, so expanding and collapsing reallocated it and
            // showed the old one squashed into the new bounds on the way.
            // Same geometry both sides, so expanding is a change of scale and
            // nothing else.
            if (player != null) {
                // AM (SHARED_PLAYER_GESTURES): the pinch rides on this box's
                // layer, exactly as the player's rides on its own.
                FeedVideoSurfaceBox(aspect = aspect, zoom = playback.zoom) {
                    MpvSurface(
                        player = player.player,
                        videoOutput = videoOutput,
                        onSurfaceAttachedChanged = player::onSurfaceAttachedChanged,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            // <-- AM (ENTRY_SCROLLER)

            // AM (SHARED_PLAYER_GESTURES): the player's own brightness overlay,
            // pointed at THIS window - a dialog has its own, and the activity's
            // attributes do not reach the screen while one is in front. Nothing
            // is persisted: a swipe here is about this clip, not about what the
            // next episode opens at.
            BrightnessOverlay(
                brightness = playback.currentBrightness,
                window = (LocalView.current.parent as? DialogWindowProvider)?.window,
                persist = false,
            )

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(animeId) {
                        detectTapGestures(
                            onTap = { controlsShown = !controlsShown },
                            onDoubleTap = { offset ->
                                val third = size.width / 3f
                                val zone = when {
                                    offset.x < third -> ScrollerPlaybackState.TapZone.Left
                                    offset.x > third * 2f -> ScrollerPlaybackState.TapZone.Right
                                    else -> ScrollerPlaybackState.TapZone.Center
                                }
                                // Centre collapses rather than expanding
                                // again, so the gesture that opened this is
                                // also the one that closes it.
                                if (zone == ScrollerPlaybackState.TapZone.Center) {
                                    playback.exitFullscreen()
                                } else {
                                    playback.onDoubleTap(animeId, zone)
                                }
                            },
                        )
                    }
                    // AM (SHARED_PLAYER_GESTURES) -->
                    // The player's own drag gestures, the same arbiter running
                    // over this card instead of a session: vertical moves
                    // volume or brightness, two fingers zoom and pan, and a
                    // vertical swipe steps the feed where the player would step
                    // the episode. Every preference that governs them there
                    // governs them here, because they are literally the same
                    // code - see PlayerDragGestures. Horizontal seek is the one
                    // exception - see AM (A_A_HELD_EDGE_IS_NOT_A_SEEK) below.
                    .playerWheelZoom(
                        enabled = pinchZoom,
                        zoom = zoomGestures,
                        haptics = haptics,
                        // AM (SHARED_PLAYER_GESTURES)
                        surface = animeId,
                    )
                    .playerDragGestures(
                        enabled = true,
                        // AM (A_A_HELD_EDGE_IS_NOT_A_SEEK): never, whatever the
                        // player's horizontal-seek setting says. The scroller's
                        // seek is the double tap on an edge, bound per zone in
                        // its own control layout; a drag that seeks as well put
                        // a second seek under the same edge, and a finger held
                        // there to begin a double tap crossed slop on its own
                        // jitter and seeked instead. The seekbar is still the
                        // way to scrub.
                        horizontalSeek = false,
                        volumeBrightness = gestureVolumeBrightness,
                        // AM (ENTRY_SCROLLER) -->
                        // A vertical swipe steps the feed, which is what the
                        // player's episode switch means here - and it does so
                        // whatever the player's switch-on-swipe setting says,
                        // because this is not that gesture: the feed IS a
                        // vertical pager, a drag moves between its cards
                        // everywhere else in it, and an expanded card is still
                        // one of its cards. Honouring a setting that is off by
                        // default would make the expanded view the one place
                        // in the feed where swiping does nothing.
                        //
                        // The player's own precedence then applies unchanged:
                        // a vertical drag that steps cards is not also moving
                        // volume or brightness, exactly as in the real player
                        // with that setting on.
                        verticalSwipeSwitch = onStep != null,
                        pinchZoom = pinchZoom,
                        swapVolumeBrightness = swapVolumeBrightness,
                        haptics = haptics,
                        seek = seekGestures,
                        sliders = sliderGestures,
                        zoom = zoomGestures,
                        onSwitch = { next -> onStep?.invoke(next) },
                        // AM (SHARED_PLAYER_GESTURES): every handler above is
                        // this card's, so the detector is this card's too -
                        // see playerDragGestures.
                        surface = animeId,
                    ),
                // <-- AM (SHARED_PLAYER_GESTURES)
            )

            CompositionLocalProvider(
                LocalPlayerButtonsClickEvent provides { resetControls = !resetControls },
                LocalContentColor provides Color.White,
            ) {
                PlayerControls(
                    stateData = PlayerViewModel.PlayerStateData(
                        // AM (SHARED_PLAYER_GESTURES): a real figure now, since
                        // the volume slider the swipe raises is drawn against it.
                        maxVolume = playback.maxVolume,
                        // AM (SCROLLER_QUALITY): still a condition rather than a
                        // binding - the quality slot is in this surface's layout,
                        // and a card with one rendition has nothing to switch to.
                        isEpisodeOnline = switchable,
                        isPipAvailable = false,
                        // AM (ENTRY_SCROLLER)
                        hasPreviousEpisode = hasPrevious,
                        hasNextEpisode = hasNext,
                    ),
                    uiData = PlayerViewModel.PlayerUiData(
                        animeTitle = title,
                        // AM (A_A_ONE_DISPATCHER_FOR_A_CARD): what the card's
                        // toggle rows are showing - see controlToggleStates.
                        customButtons = customButtons,
                        customToggleStates = playback.controlToggleStates(animeId),
                        // AM (A_FEED_CAN_MOVE_ON)
                        autoPlayEnabled = autoPlayEnabled,
                        controlsShown = controlsShown,
                        // AM (SHARED_PLAYER_GESTURES): and while a drag is
                        // seeking, if the player's own setting says so.
                        seekBarShown = controlsShown ||
                            (showSeekBarOnGesture && playback.gestureSeekAmount != null),
                        // AM (ENTRY_SCROLLER): stepping to a card whose
                        // instance is not up yet shows the player's own
                        // spinner rather than closing the expanded view - when
                        // the setting allows a spinner at all.
                        showLoadingCircle = player == null && showLoadingCirclePref,
                        playerTimeToDisappearMs = playback.controlsTimeToDisappearMs,
                        // AM (SHARED_PLAYER_GESTURES) -->
                        // The sliders and the zoom readout a gesture raises.
                        // The controls put them away themselves, through the
                        // events handled below, so nothing here times them.
                        isVolumeSliderShown = playback.isVolumeSliderShown,
                        isBrightnessSliderShown = playback.isBrightnessSliderShown,
                        playerUpdate = playback.playerUpdate,
                        // The settings the controls read, from the preferences
                        // PlayerViewModel reads them from.
                        swapVolumeAndBrightness = swapVolumeBrightness,
                        displayVolumeAsPercentage = displayVolumeAsPercentage,
                        reduceMotion = reduceMotion,
                        invertDuration = invertDuration,
                        smoothSeeking = smoothSeeking,
                        // No boost: mpv's volume past 100% belongs to a session
                        // that owns the instance, and the slider draws a boost
                        // range whenever this is non-zero.
                        boostCap = 0,
                        // <-- AM (SHARED_PLAYER_GESTURES)
                    ),
                    playbackData = PlayerViewModel.PlayerPlaybackData(
                        paused = playback.controlsPaused,
                        // AM (A_A_ONE_DISPATCHER_FOR_A_CARD): what the rotation
                        // button draws from, which this never passed - so it
                        // showed "auto" whichever way the card was locked.
                        currentOrientation = playback.orientation,
                        position = playback.controlsPosition.toInt(),
                        duration = playback.controlsDuration.toInt(),
                        // AM (SHARED_PLAYER_GESTURES) -->
                        currentVolume = playback.currentVolume,
                        currentBrightness = playback.currentBrightness,
                        isSeeking = playback.isSeeking,
                        seekPosition = playback.seekPosition,
                        // What a horizontal drag reads out over the video -
                        // "+01:20" against where it started. The controls draw
                        // it from these two, so without them the gesture moved
                        // the clip with nothing on screen saying by how much.
                        gestureSeekAmount = playback.gestureSeekAmount,
                        isGestureSeeking = playback.gestureSeekAmount != null,
                        // <-- AM (SHARED_PLAYER_GESTURES)
                    ),
                    onBack = playback::exitFullscreen,
                    onPlayerEvent = { event ->
                        // AM (A_A_ONE_DISPATCHER_FOR_A_CARD): every event that
                        // names a control is handed to the feed's dispatcher as
                        // that control, so this decides nothing about what a
                        // control does - see dispatchControl.
                        fun dispatch(action: ControlAction) = playback.dispatchControl(animeId, action, onStep)
                        when (event) {
                            is PlayerEvent.PlayPause -> dispatch(ControlAction.PlayPause)
                            // AM (A_A_SEEK_IS_COMMITTED_ONCE)
                            is PlayerEvent.Seek -> playback.previewSeek(event.position.toFloat())
                            is PlayerEvent.SeekFinished ->
                                playback.onSeekFinished(animeId, event.position.toFloat())
                            // AM (ENTRY_SCROLLER) -->
                            // The feed's own step: the player's previous/next,
                            // over the cards the feed holds rather than a
                            // session's playlist.
                            is PlayerEvent.NextEpisode -> dispatch(
                                if (event.next) ControlAction.NextEpisode else ControlAction.PreviousEpisode,
                            )
                            /*
                             * A slot holding one of the SEEDED defaults, which
                             * is what the defaults are: stored as a custom
                             * button carrying its Lua row's id, so the player
                             * asks for it by id and not by the action it
                             * draws. That is why previous and next appeared
                             * here and did nothing - they never arrived as
                             * NextEpisode at all.
                             *
                             * Resolved back to the action it stands for and
                             * handed to the feed's own dispatcher, which is
                             * also what the card's gestures use.
                             */
                            // AM (SHARED_PLAYER_GESTURES) -->
                            // The controls put away what a gesture raised:
                            // both sliders and the zoom readout are hidden by
                            // the controls' own timers, which reach the host
                            // as these three events.
                            is PlayerEvent.ShowVolumeSlider ->
                                playback.displayVolumeSlider(event.show)
                            is PlayerEvent.ShowBrightnessSlider ->
                                playback.displayBrightnessSlider(event.show)
                            // AM (SCROLLER_MUTE): the feed's mute, which is
                            // audio focus for this card - see toggleMuted.
                            is PlayerEvent.ToggleMute -> dispatch(ControlAction.Mute)
                            // AM (SCROLLER_CONTROLS_SURFACE): the other two this
                            // surface's rows carry. Loop is the card's own
                            // ClipPlayback switch, the same one the player
                            // toggles; rotation is applied by the overlay below.
                            is PlayerEvent.ToggleLoop -> dispatch(ControlAction.ToggleLoop)
                            is PlayerEvent.CycleRotation -> dispatch(ControlAction.CycleRotation)
                            // AM (SCROLLER_QUALITY): the sheets this view has.
                            // Everything else still falls through below.
                            is PlayerEvent.SetSheet -> when (event.sheet) {
                                Sheets.QualityTracks -> dispatch(ControlAction.VideoQuality)
                                // AM (SCROLLER_MORE)
                                Sheets.More -> dispatch(ControlAction.Overflow)
                                else -> Unit
                            }
                            is PlayerEvent.ShowPlayerUpdate ->
                                playback.playerUpdate = event.update
                            // Tapping the duration flips it for the sitting,
                            // as it does in the player.
                            is PlayerEvent.ToggleDurationTimer ->
                                invertDuration = !invertDuration
                            // <-- AM (SHARED_PLAYER_GESTURES)
                            is PlayerEvent.ExecuteCustomButtonById -> dispatch(
                                ControlAction.nativeActionForButtonId(event.id) ?: ControlAction.None,
                            )
                            // <-- AM (ENTRY_SCROLLER)
                            // Everything else addresses a player session -
                            // sheets, panels, pip, casting - which a feed card
                            // is not part of.
                            else -> Unit
                        }
                    },
                    mpvVolume = null,
                    readAhead = playback.controlsReadAhead,
                    remaining = (playback.controlsDuration - playback.controlsPosition)
                        .coerceAtLeast(0f)
                        .toInt(),
                    playbackSpeed = null,
                    // AM (ENTRY_SCROLLER) -->
                    showMediaButtons = onStep != null,
                    // Collapsing, for the same reason the card expands on it:
                    // the centre of the surface is where the gesture lives and
                    // the button is what sits on top of it.
                    onPlayPauseDoubleClick = playback::exitFullscreen,
                    // <-- AM (ENTRY_SCROLLER)
                    // AM (SCROLLER_CONTROLS_SURFACE): this surface's own rows -
                    // see ControlBindingPreferences, where they are seeded.
                    surface = ControlSurface.Scroller,
                )

                // AM (SCROLLER_CONTROLS_SURFACE): the player's own overlay, for
                // the rotation button in the row above.
                OrientationOverlay(orientation = playback.orientation)

                // AM (SCROLLER_MUTE): mute is a bound button now - a
                // bottom-bar option in the controls list, off by default - so
                // this view does not place one of its own. See
                // ControlAction.Mute and ScrollerPlaybackState.dispatchControl.
                ScrollerQualitySheet(
                    playback = playback,
                    animeId = animeId,
                    qualities = qualities,
                    // AM (A_A_ONE_DISPATCHER_FOR_A_CARD)
                    shown = playback.isSheetOpen(animeId, ScrollerPlaybackState.CardSheet.Quality),
                    onDismiss = playback::closeSheet,
                )

                // AM (SCROLLER_MORE)
                ScrollerMoreSheet(
                    playback = playback,
                    animeId = animeId,
                    // AM (A_A_ONE_DISPATCHER_FOR_A_CARD)
                    shown = playback.isSheetOpen(animeId, ScrollerPlaybackState.CardSheet.More),
                    onDismiss = playback::closeSheet,
                )
                // <-- AM (SCROLLER_QUALITY)
            }
        }
    }
}
// <-- AM (BROWSE_SCROLLER_CONTROLS)
