// AM (SHARED_PLAYER_GESTURES) -->
package eu.kanade.tachiyomi.ui.player.controls

import android.view.WindowManager
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.exp

/**
 * The player's drag gestures, as a modifier any surface can wear.
 *
 * This is the arbiter that used to live inside GestureHandler, moved out whole
 * when the scroller's expanded view needed the same gestures. Nothing about it
 * was specific to a player session - it is pointer arithmetic over a seekable
 * video - but it reached into PlayerViewModel for every value and every effect,
 * which is what made it unusable anywhere else. Those reads are parameters now
 * and the loop is unchanged.
 *
 * Deliberately not reimplemented per surface. The one property that makes pinch
 * work here is that a SINGLE loop owns every pointer (see the note on the
 * second-finger branch below), and two loops arbitrating the same pointers
 * would put that back the way it was before pinch zoom existed.
 */

/**
 * What a drag has been committed to. [Undecided] lasts until the drag clears touch
 * slop; [Zoom] is entered the instant a second finger lands and is never left while
 * any finger is still down, so lifting one finger mid-pinch cannot hand the
 * remainder of the gesture to the seek bar. [Pan] is the one-finger drag that
 * replaces seek and the sliders while the video is zoomed in.
 */
private enum class DragMode { Undecided, Seek, Slider, SwitchEpisode, Pan, Zoom }

/** Zoom per unit of wheel travel, as an exponent. */
private const val SCROLL_ZOOM_SENSITIVITY = 0.15f

/** How long the wheel must be idle before the detent pull fires. */
private const val SCROLL_SETTLE_MS = 200L

/**
 * The volume and brightness a vertical drag moves.
 *
 * Both are the device's rather than the video's, which is why neither can be a
 * value passed in once: the drag reads them live, and the two hosts keep them
 * in different places.
 */
interface PlayerSliderGestures {
    val maxVolume: Int

    /** How far past 100% mpv's own volume may be pushed, or 0 for not at all. */
    val volumeBoostCap: Int

    fun currentVolume(): Int
    fun currentMpvVolume(): Int?

    /** The stored brightness, or BRIGHTNESS_OVERRIDE_NONE when nothing is set. */
    fun currentBrightness(): Float

    /** The system brightness, used as the starting point when nothing is set. */
    fun systemBrightness(): Float

    fun changeVolumeTo(volume: Int)
    fun changeMpvVolumeTo(volume: Int)
    fun changeBrightnessTo(brightness: Float)
    fun showVolumeSlider()
    fun showBrightnessSlider()
}

/** The seek a horizontal drag performs, in whole seconds. */
interface PlayerSeekGestures {
    fun position(): Int
    fun duration(): Int

    /** A drag has committed to seeking, from [fromPosition]. */
    fun onSeekBegin(fromPosition: Int)

    /** The drag has moved: [toPosition] is where it would land. */
    fun onSeekDrag(fromPosition: Int, toPosition: Int)

    /**
     * Fingers up: commit.
     *
     * No position is handed over, deliberately. What the drag landed on is
     * whatever the host last accepted from [onSeekDrag] - already clamped, and
     * not updated at all while the drag pushed past either end - so recomputing
     * it here from the final finger position would commit a value the host
     * refused.
     */
    fun onSeekEnd()

    /** A second finger landed: drop the seek without committing it. */
    fun onSeekCancel()
}

/** The zoom a pinch, a pan or a scroll wheel applies. */
interface PlayerZoomGestures {
    fun currentZoom(): Float
    fun transformBy(scaleFactor: Float = 1f, deltaXFraction: Float = 0f, deltaYFraction: Float = 0f)

    /** Fingers up: pull onto a detent. True when an animation started. */
    fun settle(): Boolean
}

/**
 * Scroll-wheel zoom, for the desktop-ish cases (ChromeOS, Waydroid, a tablet with
 * a mouse). Its own node rather than part of the arbiter below: a wheel is not a
 * pointer that goes down and up, so it has no gesture to arbitrate and nothing to
 * take away from the touch path.
 */
fun Modifier.playerWheelZoom(
    enabled: Boolean,
    zoom: PlayerZoomGestures,
    haptics: HapticFeedback,
    // AM (SHARED_PLAYER_GESTURES)
    surface: Any? = Unit,
) = this.pointerInput(enabled, surface) {
    if (!enabled) return@pointerInput

    awaitPointerEventScope {
        var scrolled = false
        while (true) {
            // The timeout is armed only after a scroll. A wheel has no release, so
            // the detent pull needs "the wheel stopped" as its trigger - but waking
            // every interval when nothing is happening would be a poll, so the plain
            // await is used until there is actually something to settle.
            val event = if (scrolled) {
                withTimeoutOrNull(SCROLL_SETTLE_MS) { awaitPointerEvent() }
            } else {
                awaitPointerEvent()
            }
            if (event == null) {
                scrolled = false
                if (zoom.settle()) {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
                continue
            }
            if (event.type != PointerEventType.Scroll) continue
            val delta = event.changes.fold(0f) { total, change -> total + change.scrollDelta.y }
            if (delta == 0f) continue
            event.changes.forEach { it.consume() }
            // Exponential so each notch is the same proportional step whatever the
            // current zoom, the way a pinch already behaves.
            zoom.transformBy(scaleFactor = exp(-delta * SCROLL_ZOOM_SENSITIVITY))
            scrolled = true
        }
    }
}

/**
 * One arbiter for every drag gesture, replacing the separate horizontal seek /
 * vertical slider / swipe-switch detectors this once was.
 *
 * They had to be merged to make pinch work at all. Each of those detectors claims
 * the gesture off the FIRST pointer down, before a second finger exists; by the
 * time a pinch is recognisable the seek detector is already past slop and
 * consuming, and a detectTransformGestures node added alongside them never sees
 * usable pointers. Checking a pointer-count flag inside the old callbacks would
 * not fix it either - the flag can only be set after the seek has already
 * committed and moved the position, so every pinch would flash a seek first.
 *
 * Owning all the pointers in one loop is what makes "two fingers means zoom"
 * enforceable: the second down is observed directly and aborts the single-finger
 * gesture before it commits.
 *
 * [onSwitch] is what a vertical swipe past the threshold does - the next or
 * previous episode in the player, the next or previous card in a feed.
 *
 * AM (SHARED_PLAYER_GESTURES): [surface] is what these gestures are acting on,
 * and is part of the detector's identity. The handlers below are captured when
 * the node starts and are NOT re-read on recomposition, which is correct for
 * the player - its handlers go through one view model for the whole session -
 * and wrong for a feed, where every card has handlers of its own built around
 * its own id. Stepping the expanded view to the next card left the detector
 * holding the previous card's: its first swipe stepped, and from then on every
 * gesture went to a card nobody was looking at, so a second swipe asked to step
 * to where the feed already was and did nothing at all. Passing the card id
 * here restarts the detector with that card's handlers.
 */
@Suppress("CyclomaticComplexMethod", "LongMethod", "LongParameterList")
fun Modifier.playerDragGestures(
    enabled: Boolean,
    horizontalSeek: Boolean,
    volumeBrightness: Boolean,
    verticalSwipeSwitch: Boolean,
    pinchZoom: Boolean,
    swapVolumeBrightness: Boolean,
    haptics: HapticFeedback,
    seek: PlayerSeekGestures,
    sliders: PlayerSliderGestures,
    zoom: PlayerZoomGestures,
    onSwitch: (next: Boolean) -> Unit,
    // AM (SHARED_PLAYER_GESTURES)
    surface: Any? = Unit,
) = this.pointerInput(
    enabled,
    verticalSwipeSwitch,
    horizontalSeek,
    volumeBrightness,
    pinchZoom,
    // AM (SHARED_PLAYER_GESTURES)
    surface,
) {
    if (!enabled) return@pointerInput

    val touchSlop = viewConfiguration.touchSlop
    val switchThreshold = size.height * 0.15f

    awaitEachGesture {
        val firstDown = awaitFirstDown(requireUnconsumed = false)
        var mode = DragMode.Undecided
        var pointerId = firstDown.id
        var lastPosition = firstDown.position
        var slopX = 0f
        var slopY = 0f

        // Seek
        var startingPosition = 0
        var startingX = 0f

        // Volume / brightness
        var startingY = 0f
        var mpvVolumeStartingY = 0f
        var originalVolume = sliders.currentVolume()
        var originalMPVVolume = sliders.currentMpvVolume()
        var originalBrightness = sliders.currentBrightness()
        val brightnessGestureSens = 0.001f
        val volumeGestureSens = 0.001f * sliders.maxVolume
        val mpvVolumeGestureSens = 0.001f * sliders.volumeBoostCap

        // Swipe to switch episode
        var totalDragAmount = 0f

        // Pinch
        var previousCentroid = Offset.Zero
        var previousSpread = 0f

        val isIncreasingVolumeBoost: (Float) -> Boolean = {
            sliders.volumeBoostCap > 0 &&
                sliders.currentVolume() == sliders.maxVolume &&
                (sliders.currentMpvVolume() ?: 100) - 100 < sliders.volumeBoostCap &&
                it < 0
        }
        val isDecreasingVolumeBoost: (Float) -> Boolean = {
            sliders.volumeBoostCap > 0 &&
                sliders.currentVolume() == sliders.maxVolume &&
                (sliders.currentMpvVolume() ?: 100) - 100 in 1..sliders.volumeBoostCap &&
                it > 0
        }

        fun beginSlider(point: Offset) {
            startingY = 0f
            mpvVolumeStartingY = 0f
            originalVolume = sliders.currentVolume()
            originalMPVVolume = sliders.currentMpvVolume()
            originalBrightness = sliders.currentBrightness()
                .takeUnless { it == WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
                ?: sliders.systemBrightness()
            lastPosition = point
        }

        fun dragSlider(point: Offset, amount: Float) {
            val changeVolume: () -> Unit = {
                if (isIncreasingVolumeBoost(amount) || isDecreasingVolumeBoost(amount)) {
                    if (mpvVolumeStartingY == 0f) {
                        startingY = 0f
                        originalVolume = sliders.currentVolume()
                        mpvVolumeStartingY = point.y
                    }
                    sliders.changeMpvVolumeTo(
                        calculateNewVerticalGestureValue(
                            originalMPVVolume ?: 100,
                            mpvVolumeStartingY,
                            point.y,
                            mpvVolumeGestureSens,
                        )
                            .coerceIn(100..sliders.volumeBoostCap + 100),
                    )
                } else {
                    if (startingY == 0f) {
                        mpvVolumeStartingY = 0f
                        originalMPVVolume = sliders.currentMpvVolume()
                        startingY = point.y
                    }
                    sliders.changeVolumeTo(
                        calculateNewVerticalGestureValue(
                            originalVolume,
                            startingY,
                            point.y,
                            volumeGestureSens,
                        ),
                    )
                }
                sliders.showVolumeSlider()
            }
            val changeBrightness: () -> Unit = {
                if (startingY == 0f) startingY = point.y
                sliders.changeBrightnessTo(
                    calculateNewVerticalGestureValue(
                        originalBrightness,
                        startingY,
                        point.y,
                        brightnessGestureSens,
                    ),
                )
                sliders.showBrightnessSlider()
            }
            if (swapVolumeBrightness) {
                if (point.x > size.width / 2) changeBrightness() else changeVolume()
            } else {
                if (point.x < size.width / 2) changeBrightness() else changeVolume()
            }
        }

        fun dragSeek(point: Offset) {
            val current = point.x
            val target = calculateNewHorizontalGestureValue(startingPosition, startingX, current, 0.15f)
            seek.onSeekDrag(startingPosition, target)
        }

        /** Drops an in-flight single-finger gesture WITHOUT committing it. */
        fun abandonSingleFinger() {
            if (mode == DragMode.Seek) seek.onSeekCancel()
            totalDragAmount = 0f
        }

        while (true) {
            val event = awaitPointerEvent()
            val pressed = event.changes.filter { it.pressed }
            if (pressed.isEmpty()) break

            // A second finger commits the rest of this gesture to Zoom, whether or
            // not zoom is enabled: falling back to seek mid-pinch is the behaviour
            // worth preventing either way.
            if (mode != DragMode.Zoom && pressed.size >= 2) {
                abandonSingleFinger()
                mode = DragMode.Zoom
                previousCentroid = centroidOf(pressed)
                previousSpread = spreadOf(pressed, previousCentroid)
                event.changes.forEach { it.consume() }
                continue
            }

            if (mode == DragMode.Zoom) {
                if (pinchZoom && pressed.size >= 2) {
                    val centroid = centroidOf(pressed)
                    val spread = spreadOf(pressed, centroid)
                    val panChange = centroid - previousCentroid
                    val scale = if (previousSpread > 0f && spread > 0f) {
                        spread / previousSpread
                    } else {
                        1f
                    }
                    if (size.width > 0 && size.height > 0) {
                        zoom.transformBy(
                            scaleFactor = scale,
                            deltaXFraction = panChange.x / size.width,
                            deltaYFraction = panChange.y / size.height,
                        )
                    }
                    previousCentroid = centroid
                    previousSpread = spread
                }
                event.changes.forEach { it.consume() }
                continue
            }

            val tracked = pressed.firstOrNull { it.id == pointerId }
            if (tracked == null) {
                val replacement = pressed.first()
                pointerId = replacement.id
                lastPosition = replacement.position
                continue
            }
            val change = tracked
            val delta = change.position - lastPosition
            lastPosition = change.position

            if (mode == DragMode.Undecided) {
                slopX += delta.x
                slopY += delta.y
                if (abs(slopX) < touchSlop && abs(slopY) < touchSlop) continue
                // Read straight off the state, NOT collected into composition: the
                // zoom changes on every pointer event, so subscribing here recomposed
                // the host at pointer rate for a value only this loop reads.
                if (zoom.currentZoom() > 1f) {
                    // Zoomed in, one finger moves the picture. Seek and the sliders
                    // come back when the zoom is released.
                    mode = DragMode.Pan
                } else if (abs(slopX) > abs(slopY)) {
                    if (!horizontalSeek) continue
                    mode = DragMode.Seek
                    startingPosition = seek.position()
                    startingX = change.position.x
                    seek.onSeekBegin(startingPosition)
                } else if (verticalSwipeSwitch) {
                    mode = DragMode.SwitchEpisode
                    totalDragAmount = 0f
                } else {
                    if (!volumeBrightness) continue
                    mode = DragMode.Slider
                    beginSlider(change.position)
                }
                change.consume()
                continue
            }

            when (mode) {
                DragMode.Seek -> {
                    val currentPosition = seek.position()
                    val atStart = currentPosition <= 0 && delta.x < 0
                    val atEnd = currentPosition >= seek.duration() && delta.x > 0
                    if (!atStart && !atEnd) dragSeek(change.position)
                }
                DragMode.Slider -> dragSlider(change.position, delta.y)
                DragMode.SwitchEpisode -> totalDragAmount += delta.y
                DragMode.Pan -> if (size.width > 0 && size.height > 0) {
                    zoom.transformBy(
                        deltaXFraction = delta.x / size.width,
                        deltaYFraction = delta.y / size.height,
                    )
                }
                else -> Unit
            }
            change.consume()
        }

        when (mode) {
            DragMode.Seek -> seek.onSeekEnd()
            DragMode.SwitchEpisode -> {
                if (totalDragAmount <= -switchThreshold) {
                    onSwitch(true)
                } else if (totalDragAmount >= switchThreshold) {
                    onSwitch(false)
                }
            }
            // The pull onto a detent happens HERE, on release, not during the pinch -
            // so the zoom is free to pass through fill on its way somewhere else, and
            // only a release nearby is captured.
            DragMode.Zoom, DragMode.Pan -> {
                if (zoom.settle()) {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
            }
            else -> Unit
        }
    }
}

/** Mean position of the pointers currently down. */
private fun centroidOf(changes: List<PointerInputChange>): Offset {
    if (changes.isEmpty()) return Offset.Zero
    var sum = Offset.Zero
    changes.forEach { sum += it.position }
    return sum / changes.size.toFloat()
}

/**
 * Mean distance of the pointers from [centroid] - the figure whose ratio between
 * two events is the pinch's scale factor.
 */
private fun spreadOf(changes: List<PointerInputChange>, centroid: Offset): Float {
    if (changes.isEmpty()) return 0f
    var total = 0f
    changes.forEach { total += (it.position - centroid).getDistance() }
    return total / changes.size
}
// <-- AM (SHARED_PLAYER_GESTURES)
