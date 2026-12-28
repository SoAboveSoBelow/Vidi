package eu.kanade.tachiyomi.data.media

import android.content.Context
import android.graphics.Point
import android.os.Build
import android.view.WindowManager
import kotlin.math.atan
import kotlin.math.max
import kotlin.math.min

/**
 * AM (USABLE_QUALITY) -->
 *
 * How much of a rendition's resolution can actually be seen: the lower of a
 * technical limit and a human one.
 *
 * The technical limit is the physical pixels the video is drawn into - the
 * player surface as it is right now, which is smaller in picture-in-picture, in
 * split screen and in a player that is not full screen. A rendition taller than
 * that is downscaled to it.
 *
 * The human limit is the detail an eye resolves across that surface at viewing
 * distance. 20/20 acuity is one arcminute, about 60 pixels per degree; that is
 * a population baseline rather than a ceiling (20/15 to 20/10 is roughly 80 to
 * 120), so [PIXELS_PER_DEGREE] sits above it and no sharp-eyed viewer has detail
 * taken away. Viewing distance cannot be measured, so it is assumed per device
 * class at the near end of the usual range, which again errs towards
 * resolution.
 *
 * What this returns is a cap on how much resolution is worth in the trade
 * against frame rate - see PlayableRenditions.ceilingHeight - not a filter. A
 * rendition above it is still the better one when it costs nothing, since a
 * higher rendition is streamed at a higher bitrate and downscales cleaner.
 */
object PlaybackViewport {

    /**
     * Pixels per degree a viewer is credited with resolving. Above 20/20's 60
     * on purpose: see the class comment.
     */
    private const val PIXELS_PER_DEGREE = 90.0

    /** Assumed viewing distance for a phone, at the near end of the usual range. */
    private const val PHONE_DISTANCE_MM = 250.0

    /** Assumed viewing distance for a tablet, at the near end of the usual range. */
    private const val TABLET_DISTANCE_MM = 350.0

    /** Android's own tablet threshold: smallestScreenWidthDp of 600 and up. */
    private const val TABLET_SMALLEST_WIDTH_DP = 600

    /** Densities outside this are a known Android misreport, and are replaced by densityDpi. */
    private val PLAUSIBLE_DPI = 100f..1000f

    private const val MM_PER_INCH = 25.4

    @Volatile
    private var context: Context? = null

    /**
     * The player surface in physical pixels while one is live, or null when
     * nothing is playing in the player - then the full display is assumed,
     * which is also the right answer for a download, watched later.
     */
    @Volatile
    var surface: Pair<Int, Int>? = null

    fun install(context: Context) {
        this.context = context.applicationContext
    }

    /**
     * The lines of a [videoWidth]x[videoHeight] rendition that can be seen
     * where it is drawn, or null where the device cannot be read.
     */
    fun usefulLines(videoWidth: Int, videoHeight: Int): Int? {
        val context = context ?: return null
        if (videoWidth <= 0 || videoHeight <= 0) return null
        val (surfaceWidth, surfaceHeight) = surface ?: fullDisplay(context) ?: return null

        // The video fitted into the surface: the height it is actually drawn at.
        val drawnPixels = min(surfaceHeight.toDouble(), surfaceWidth.toDouble() * videoHeight / videoWidth)
        if (drawnPixels <= 0.0) return null

        val metrics = context.resources.displayMetrics
        val dpi = ((metrics.xdpi + metrics.ydpi) / 2f)
            .takeIf { it in PLAUSIBLE_DPI }
            ?: metrics.densityDpi.toFloat()
        val drawnMm = drawnPixels / dpi * MM_PER_INCH
        val distanceMm = if (context.resources.configuration.smallestScreenWidthDp >= TABLET_SMALLEST_WIDTH_DP) {
            TABLET_DISTANCE_MM
        } else {
            PHONE_DISTANCE_MM
        }
        val degrees = Math.toDegrees(2.0 * atan(drawnMm / 2.0 / distanceMm))
        val eyeLines = degrees * PIXELS_PER_DEGREE

        return min(drawnPixels, eyeLines).toInt()
    }

    /** The whole display, landscape, in physical pixels. */
    private fun fullDisplay(context: Context): Pair<Int, Int>? {
        val windowManager = context.getSystemService(WindowManager::class.java) ?: return null
        val (width, height) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.maximumWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            val size = Point()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealSize(size)
            size.x to size.y
        }
        if (width <= 0 || height <= 0) return null
        return max(width, height) to min(width, height)
    }
}
// <-- AM (USABLE_QUALITY)
