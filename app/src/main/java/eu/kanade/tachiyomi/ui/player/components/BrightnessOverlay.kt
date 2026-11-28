package eu.kanade.tachiyomi.ui.player.components

import android.view.Window
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.annotation.FloatRange
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import cafe.adriel.voyager.navigator.currentOrThrow
import mihon.app.di.appGraph
import kotlin.math.abs

@Composable
fun BrightnessOverlay(
    @FloatRange(from = -1.0, to = 1.0) brightness: Float,
    modifier: Modifier = Modifier,
    // AM (SHARED_PLAYER_GESTURES) -->
    /**
     * The window the brightness is applied to. Null means the activity's,
     * which is every caller but one: the scroller's expanded view is a Dialog,
     * and a dialog has a window of its own - setting the activity's while one
     * is in front changes nothing anybody can see.
     */
    window: Window? = null,
    /**
     * Whether leaving writes the brightness back to the player's preference.
     * False for a surface whose brightness is its own: a swipe on one card
     * should not become the brightness the next episode opens at.
     */
    persist: Boolean = true,
    // <-- AM (SHARED_PLAYER_GESTURES)
) {
    val activity = LocalActivity.currentOrThrow
    val context = LocalContext.current
    val playerPreferences = remember { context.appGraph.playerPreferences }
    // AM (SHARED_PLAYER_GESTURES)
    val target = window ?: activity.window

    LaunchedEffect(Unit) {
        if (brightness == WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE) {
            target.attributes = target.attributes.apply {
                screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            }
        } else if (brightness < 0f) {
            target.attributes = target.attributes.apply {
                screenBrightness = 0f
            }
        }
    }

    LaunchedEffect(brightness) {
        if (brightness == WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE) {
            target.attributes = target.attributes.apply {
                screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            }
            return@LaunchedEffect
        }

        target.attributes = target.attributes.apply {
            screenBrightness = brightness.coerceIn(0f, MAX_BRIGHTNESS)
        }
    }

    DisposableEffect(brightness) {
        onDispose {
            // AM (SHARED_PLAYER_GESTURES)
            if (persist &&
                playerPreferences.rememberPlayerBrightness.get() &&
                brightness != WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            ) {
                playerPreferences.playerBrightnessValue.set(brightness)
            }
        }
    }

    if (brightness in MIN_BRIGHTNESS..0f) {
        val brightnessAlpha = remember(brightness) {
            abs(brightness)
        }

        Canvas(
            modifier = modifier
                .fillMaxSize()
                .graphicsLayer {
                    alpha = brightnessAlpha
                },
        ) {
            drawRect(Color.Black)
        }
    }
}

const val MIN_BRIGHTNESS = -0.75f
const val MAX_BRIGHTNESS = 1f
