package eu.kanade.tachiyomi.ui.player.controls

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeGestures
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.kanade.presentation.player.components.LeftSideOvalShape
import eu.kanade.presentation.player.components.RightSideOvalShape
import eu.kanade.presentation.theme.playerRippleConfiguration
import eu.kanade.tachiyomi.ui.player.Panels
import eu.kanade.tachiyomi.ui.player.PlayerViewModel
import eu.kanade.tachiyomi.ui.player.controls.components.DoubleTapSeekTriangles
import kotlinx.coroutines.delay
import mihon.app.di.appGraph
import tachiyomi.i18n.aniyomi.AYMR
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.util.collectAsState
import kotlin.time.Duration.Companion.milliseconds

// AM (DOUBLE_TAP_ZONE) -->
/** The side a double-tap seek runs on. The middle fifth is neither, hence null. */
private enum class SeekZone { Left, Right }
// <-- AM (DOUBLE_TAP_ZONE)

@Composable
fun GestureHandler(
    modifier: Modifier = Modifier,
    viewModel: PlayerViewModel,
    interactionSource: MutableInteractionSource,
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val playerPreferences = remember { context.appGraph.playerPreferences }
    val gesturePreferences = remember { context.appGraph.gesturePreferences }
    val audioPreferences = remember { context.appGraph.audioPreferences }
    val brightnessManager = remember { context.appGraph.brightnessManager }

    val allowGesturesInPanels by playerPreferences.allowGestures.collectAsState()
    val horizontalGesture by gesturePreferences.gestureHorizontalSeek.collectAsState()
    val gestureVolumeBrightness by gesturePreferences.gestureVolumeBrightness.collectAsState()
    val swapVolumeBrightness by gesturePreferences.swapVolumeBrightness.collectAsState()
    val showSeekbar by gesturePreferences.showSeekBar.collectAsState()
    val volumeBoostingCap by audioPreferences.volumeBoostCap.collectAsState()
    // AM (SWIPE_SWITCH) -->
    val verticalSwipeSwitch by gesturePreferences.gestureVerticalSwipeSwitch.collectAsState()
    // <-- AM (SWIPE_SWITCH)
    // AM (PINCH_ZOOM) -->
    val pinchZoom by gesturePreferences.gesturePinchZoom.collectAsState()
    // <-- AM (PINCH_ZOOM)

    val uiData by viewModel.uiData.collectAsStateWithLifecycle()
    val stateData by viewModel.stateData.collectAsStateWithLifecycle()
    val playbackData by viewModel.playbackData.collectAsStateWithLifecycle()

    val position by viewModel.propFlow<Int>("time-pos").collectAsStateWithLifecycle()
    val duration by viewModel.propFlow<Int>("duration").collectAsStateWithLifecycle()
    val currentMPVVolume by viewModel.propFlow<Int>("volume").collectAsStateWithLifecycle()

    var isDoubleTapSeeking by remember { mutableStateOf(false) }
    var isLongPressing by remember { mutableStateOf(false) }

    // AM (DOUBLE_TAP_ZONE) -->
    // The zone the running double-tap seek was started in, or null when no seek
    // is running. Without it, the repeat-tap branch in onPress dispatches every
    // tap by position across all three zones, so a seek started on the right
    // turns the whole screen live: a tap in the middle fires the centre gesture
    // (PlayPause by default) and a tap on the left seeks back, undoing the skip.
    // Only the zone that started the seek continues it.
    var doubleTapSeekZone by remember { mutableStateOf<SeekZone?>(null) }
    // <-- AM (DOUBLE_TAP_ZONE)

    LaunchedEffect(playbackData.doubleTapSeekAmount) {
        delay(800.milliseconds)
        isDoubleTapSeeking = true
        viewModel.updateSeekAmount(0)
        viewModel.updateSeekText(null)
        delay(100.milliseconds)
        viewModel.hideSeekBar()
    }

    // AM (SHARED_PLAYER_GESTURES) -->
    // The player's side of the shared arbiter: every call the loop used to make
    // on the view model directly, in the same order and with the same arguments.
    //
    // Not remembered. Each of these closes over values read from state above, so
    // one kept across recompositions would go on answering with the position,
    // volume and preferences of the composition that built it.
    val seekGestures = object : PlayerSeekGestures {
        override fun position(): Int = position ?: 0

        override fun duration(): Int = duration ?: 0

        override fun onSeekBegin(fromPosition: Int) = viewModel.updateIsSeeking(true)

        override fun onSeekDrag(fromPosition: Int, toPosition: Int) {
            viewModel.updateGestureSeekAmount(
                Pair(
                    fromPosition,
                    (toPosition - fromPosition)
                        .coerceIn(0 - fromPosition, ((duration ?: 0) - fromPosition)),
                ),
            )
            viewModel.updateSeekPos(toPosition.toFloat().coerceIn(0f, duration?.toFloat() ?: 0f))
            if (showSeekbar) viewModel.showSeekBar()
        }

        override fun onSeekEnd() {
            viewModel.updateIsSeeking(false)
            viewModel.seekTo(playbackData.seekPosition.toInt().coerceIn(0, duration ?: 0))
            viewModel.updateGestureSeekAmount(null)
            viewModel.hideSeekBar()
        }

        override fun onSeekCancel() {
            viewModel.updateIsSeeking(false)
            viewModel.updateGestureSeekAmount(null)
            viewModel.hideSeekBar()
        }
    }

    val sliderGestures = object : PlayerSliderGestures {
        override val maxVolume: Int get() = stateData.maxVolume
        override val volumeBoostCap: Int get() = volumeBoostingCap
        override fun currentVolume(): Int = playbackData.currentVolume
        override fun currentMpvVolume(): Int? = currentMPVVolume
        override fun currentBrightness(): Float = playbackData.currentBrightness
        override fun systemBrightness(): Float = brightnessManager.getCurrentBrightness()
        override fun changeVolumeTo(volume: Int) = viewModel.changeVolumeTo(volume)
        override fun changeMpvVolumeTo(volume: Int) = viewModel.changeMPVVolumeTo(volume)
        override fun changeBrightnessTo(brightness: Float) = viewModel.changeBrightnessTo(brightness)
        override fun showVolumeSlider() = viewModel.displayVolumeSlider(true)
        override fun showBrightnessSlider() = viewModel.displayBrightnessSlider(true)
    }

    val zoomGestures = object : PlayerZoomGestures {
        override fun currentZoom(): Float = viewModel.videoZoom.value
        override fun transformBy(scaleFactor: Float, deltaXFraction: Float, deltaYFraction: Float) =
            viewModel.transformVideoBy(scaleFactor, deltaXFraction, deltaYFraction)

        override fun settle(): Boolean = viewModel.settleVideoZoom()
    }
    // <-- AM (SHARED_PLAYER_GESTURES)

    Box(
        modifier = modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeGestures)
            .pointerInput(Unit) {
                // AM (DOUBLE_TAP_ZONE): the zone split, in one place instead of
                // repeated as bare x comparisons in each handler.
                fun zoneOf(x: Float): SeekZone? = when {
                    x > size.width * 3 / 5 -> SeekZone.Right
                    x < size.width * 2 / 5 -> SeekZone.Left
                    else -> null
                }

                detectTapGestures(
                    onTap = {
                        if (isDoubleTapSeeking) return@detectTapGestures
                        if (uiData.controlsShown) viewModel.hideControls() else viewModel.showControls()
                    },
                    onDoubleTap = {
                        if (uiData.isControlsLocked || isDoubleTapSeeking) return@detectTapGestures
                        when (zoneOf(it.x)) {
                            SeekZone.Right -> {
                                if (!playbackData.isSeekingForwards) viewModel.updateSeekAmount(0)
                                viewModel.handleRightDoubleTap()
                                // AM (DOUBLE_TAP_ZONE)
                                doubleTapSeekZone = SeekZone.Right
                                isDoubleTapSeeking = true
                            }
                            SeekZone.Left -> {
                                if (playbackData.isSeekingForwards) viewModel.updateSeekAmount(0)
                                viewModel.handleLeftDoubleTap()
                                // AM (DOUBLE_TAP_ZONE)
                                doubleTapSeekZone = SeekZone.Left
                                isDoubleTapSeeking = true
                            }
                            // The centre gesture is a one-shot: it starts no seek,
                            // so it claims no zone either.
                            null -> viewModel.handleCenterDoubleTap()
                        }
                    },
                    onPress = {
                        if (uiData.panelShown != Panels.None && !allowGesturesInPanels) {
                            viewModel.setPanel(Panels.None)
                        }
                        val press = PressInteraction.Press(
                            it.copy(x = if (it.x > size.width * 3 / 5) it.x - size.width * 0.6f else it.x),
                        )
                        // AM (DOUBLE_TAP_ZONE): a repeat tap only continues the seek
                        // when it lands in the zone that started it. Anything else
                        // ends the seek mode and falls through to onTap, which then
                        // toggles the controls as an ordinary tap would.
                        val zone = zoneOf(it.x)
                        if (!uiData.isControlsLocked &&
                            isDoubleTapSeeking &&
                            playbackData.doubleTapSeekAmount != 0 &&
                            zone != null &&
                            zone == doubleTapSeekZone
                        ) {
                            when (zone) {
                                SeekZone.Right -> {
                                    if (!playbackData.isSeekingForwards) viewModel.updateSeekAmount(0)
                                    viewModel.handleRightDoubleTap()
                                }
                                SeekZone.Left -> {
                                    if (playbackData.isSeekingForwards) viewModel.updateSeekAmount(0)
                                    viewModel.handleLeftDoubleTap()
                                }
                            }
                        } else {
                            isDoubleTapSeeking = false
                            doubleTapSeekZone = null
                        }
                        interactionSource.emit(press)
                        tryAwaitRelease()
                        if (isLongPressing) {
                            isLongPressing = false
                        }
                        interactionSource.emit(PressInteraction.Release(press))
                    },
                    onLongPress = {
                        if (uiData.isControlsLocked) return@detectTapGestures
                        if (!isLongPressing) {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            isLongPressing = true
                            viewModel.handleLongPress()
                        }
                    },
                )
            }
            // AM (SHARED_PLAYER_GESTURES) -->
            // The wheel and the drag arbiter are PlayerDragGestures' now, so the
            // scroller's expanded view runs the same ones. What was here is that
            // file, unchanged; what is here is the player's answers to it.
            .playerWheelZoom(
                enabled = !uiData.isControlsLocked && pinchZoom,
                zoom = zoomGestures,
                haptics = haptics,
            )
            .playerDragGestures(
                enabled = !uiData.isControlsLocked,
                horizontalSeek = horizontalGesture,
                volumeBrightness = gestureVolumeBrightness,
                verticalSwipeSwitch = verticalSwipeSwitch,
                pinchZoom = pinchZoom,
                swapVolumeBrightness = swapVolumeBrightness,
                haptics = haptics,
                seek = seekGestures,
                sliders = sliderGestures,
                zoom = zoomGestures,
                onSwitch = { next -> viewModel.nextEpisode(next = next) },
            ),
            // <-- AM (SHARED_PLAYER_GESTURES)
    )
}

@Composable
fun DoubleTapToSeekOvals(
    amount: Int,
    text: String?,
    interactionSource: MutableInteractionSource,
    modifier: Modifier = Modifier,
) {
    val alpha by animateFloatAsState(if (amount == 0) 0f else 0.2f, label = "double_tap_animation_alpha")
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = if (amount > 0) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        CompositionLocalProvider(
            LocalRippleConfiguration provides playerRippleConfiguration,
        ) {
            if (amount != 0 || text != null) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(0.4f), // 2 fifths
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(if (amount > 0) RightSideOvalShape else LeftSideOvalShape)
                            .background(Color.White.copy(alpha))
                            .indication(interactionSource, ripple()),
                    )
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        DoubleTapSeekTriangles(isForward = amount > 0)
                        Text(
                            text = text ?: pluralStringResource(AYMR.plurals.seconds, amount, amount),
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center,
                            color = Color.White,
                        )
                    }
                }
            }
        }
    }
}

fun calculateNewVerticalGestureValue(originalValue: Int, startingY: Float, newY: Float, sensitivity: Float): Int {
    return originalValue + ((startingY - newY) * sensitivity).toInt()
}

fun calculateNewVerticalGestureValue(originalValue: Float, startingY: Float, newY: Float, sensitivity: Float): Float {
    return originalValue + ((startingY - newY) * sensitivity)
}

fun calculateNewHorizontalGestureValue(originalValue: Int, startingX: Float, newX: Float, sensitivity: Float): Int {
    return originalValue + ((newX - startingX) * sensitivity).toInt()
}

fun calculateNewHorizontalGestureValue(originalValue: Float, startingX: Float, newX: Float, sensitivity: Float): Float {
    return originalValue + ((newX - startingX) * sensitivity)
}
