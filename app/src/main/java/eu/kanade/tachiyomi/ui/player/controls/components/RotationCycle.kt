package eu.kanade.tachiyomi.ui.player.controls.components

import android.content.pm.ActivityInfo
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.ScreenLockLandscape
import androidx.compose.material.icons.filled.ScreenLockPortrait
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.ui.graphics.vector.ImageVector
import animiru.domain.player.model.ControlAction

/**
 * The rotation control's three states - auto, landscape, portrait - and the icon
 * each one shows.
 *
 * The player and the scroller each carried their own two-state landscape/portrait
 * toggle, which is one state machine written twice and no way to get back to the
 * device's own rotation once either had been touched. Both now step through this.
 */
object RotationCycle {
    const val AUTO = ActivityInfo.SCREEN_ORIENTATION_USER
    const val LANDSCAPE = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    const val PORTRAIT = ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT

    /**
     * An orientation outside the cycle - one of the fixed values the orientation
     * preference can start playback at, or UNSPECIFIED while an episode loads -
     * enters the cycle at the state after whichever way the screen is already
     * facing, so the first press never looks like it did nothing.
     */
    fun next(current: Int?): Int = when (current) {
        AUTO -> LANDSCAPE
        LANDSCAPE, ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
        ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
        -> PORTRAIT
        PORTRAIT, ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
        ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT,
        -> AUTO
        else -> LANDSCAPE
    }

    fun icon(current: Int?): ImageVector = when (current) {
        LANDSCAPE, ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
        ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
        -> Icons.Default.ScreenLockLandscape
        PORTRAIT, ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
        ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT,
        -> Icons.Default.ScreenLockPortrait
        else -> Icons.Default.ScreenRotation
    }
}

/**
 * A control slot's icon, with the rotation control's three states folded in. Every
 * other action answers exactly as [controlActionIcon] does; rotation is the one
 * control whose icon is a function of state rather than of the action alone, and a
 * seeded row reaches here as a custom button, so the state has to be resolved
 * through [ControlAction.identity] and not by matching the action directly.
 *
 * AM (A_A_SEEDED_BOTTOM_BUTTONS_ACT): mute is the other one. [toggled] is its
 * row's toggle state where the host reports one - the session's Lua from mpv's
 * own mute, a feed card from the feed's - and the icon says what the sound is:
 * off while muted, on while not. Null where nothing has reported yet, which
 * draws the action's own icon as it always has.
 */
fun slotIcon(action: ControlAction, currentOrientation: Int?, toggled: Boolean? = null): ImageVector? =
    when (ControlAction.identity(action)) {
        ControlAction.CycleRotation -> RotationCycle.icon(currentOrientation)
        ControlAction.Mute -> if (toggled == false) {
            Icons.AutoMirrored.Filled.VolumeUp
        } else {
            controlActionIcon(action)
        }
        else -> controlActionIcon(action)
    }
