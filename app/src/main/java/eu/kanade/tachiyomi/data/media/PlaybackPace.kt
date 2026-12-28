package eu.kanade.tachiyomi.data.media

import android.content.Context
import android.content.SharedPreferences
import android.media.MediaFormat
import android.os.Build
import android.os.PowerManager
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.ceil

/**
 * AM (USABLE_QUALITY) -->
 *
 * How many frames a second this device actually decodes at each format,
 * measured off playback, so quality and decimation decisions rest on evidence
 * rather than on what a decoder declares.
 *
 * Fed one [Sample] a second by the player. Only sustained behaviour counts - a
 * stretch of [WINDOW] consecutive samples of one format with no seek, pause or
 * buffering in it - and what is measured is frames decoded, not frames shown,
 * so a planned decimation (DecimationPlan) is part of the reading rather than
 * mistaken for frames lost:
 *
 * - **Overload**: video behind the audio by more than a frame on every sample.
 *   A switch or a scheduling hiccup leaves video behind too, but a rendition
 *   with time to spare decodes faster than real time until it is level again,
 *   within a second or two, so neither is mistaken for the device being unable
 *   to keep up. What is recorded is the rate frames were decoded at, which is
 *   what the device sustains at that size.
 * - **Dropping at the planned rate**: in sync, but more than one frame lost
 *   after decode across a window while a decimation is planned - losses at
 *   the margin's edge come a frame every second or few, not every second. The plan was sized to leave
 *   a margin and there is none: the decoder delivers what was asked only just
 *   in time, and the frames it misses are dropped at the screen. That margin
 *   is what a rendition recovers from a quality switch with, so this counts as
 *   an overload too, recorded at the rate frames were actually delivered.
 * - **Clean**: in sync with no frames lost after decode. At full rate that
 *   clears an earlier record for the format. Under a planned decimation it says
 *   only that the reduced rate holds, so after [PROBE_AFTER] clean windows in a
 *   row a higher capacity is put to the test: the plan decodes at all of it,
 *   with no margin, for one window. Clean, and it is recorded - the plan goes
 *   back to keeping its margin below the new figure. Dropping, and the window
 *   is recorded as the overload it is, and later probes stay under the rate
 *   that failed. Testing a capacity at a margin below it would prove only the
 *   lower rate, and walk the record up past what the device sustains. That is
 *   how a device that has cooled down, or was measured on a bad day, gets its
 *   rate back. A probe never goes past what the decoder declares.
 *
 * Where an overload is recorded decides what it means:
 *
 * - With no decimation planned yet, or frames skipped under the one planned,
 *   it is a fact about this device and this format, kept across sessions under
 *   (codec, frame size, frame rate) - never under one video, which is how a
 *   single bad replay once hid 4K for good. DecimationPlan sizes the next plan
 *   from it.
 * - With a decimation planned and nothing skipped, the stream had no frames
 *   that could be: a fact about that stream, kept for its url for this session
 *   only.
 * - With the device reporting thermal throttling, it is a fact about now: kept
 *   only while the throttling lasts.
 */
object PlaybackPace {

    /** Consecutive one-second samples a behaviour has to hold for before it counts. */
    private const val WINDOW = 5

    /** How close to the audio a clean window has to stay, in seconds. */
    private const val IN_SYNC_SECONDS = 0.05

    /**
     * Frames a second that may be lost after decode in a clean window, as a
     * share of the format's rate: a frame or two to vsync jitter is not the
     * device failing to keep up.
     */
    private const val JITTER_FRACTION = 0.05

    /** Clean windows in a row under a planned decimation before capacity is probed upward. */
    private const val PROBE_AFTER = 6

    /** How far a probe raises the recorded capacity at most, as a share of the format's rate. */
    private const val PROBE_STEP = 0.1

    /** A probe smaller than this many frames a second is not worth the drops a failed one costs. */
    private const val MIN_PROBE_FPS = 1.0

    /** A position step larger than this many times the wall-clock step is a seek, not playback. */
    private const val SEEK_FACTOR = 3.0

    /**
     * Records kept by this device, measured on its hardware decoder only.
     *
     * Named apart from the "playback_pace" store that came before it, which
     * took samples whatever was decoding: a stretch mpv had fallen back to
     * software decoding for was recorded as what the hardware sustains, and
     * every later plan skipped frames the hardware never needed to skip.
     * Nothing in that store can be told apart, so none of it is read.
     */
    private const val STORE = "playback_pace_hw"

    /** Not a format key ("mime|WxH|fps"), so it cannot collide with one. */
    private const val REBUILD_KEY = "decoder_rebuild_seconds"

    /** One reading of mpv's own counters. Null fields are ones mpv did not answer. */
    class Sample(
        val wallNanos: Long,
        val playing: Boolean,
        val position: Double?,
        val containerFps: Double?,
        val frameDrops: Long?,
        val decoderDrops: Long?,
        val avsync: Double?,
        val width: Int?,
        val height: Int?,
        val codec: String?,
        /** The upstream url of the rendition playing, for a per-stream record. */
        val url: String?,
        /** The share DecimationPlan has planned skipped in the part playing. */
        val plannedFraction: Double,
        /**
         * Whether mpv is decoding on the hardware decoder (hwdec-current names
         * one). The capacity measured here is the hardware's, so software
         * decoding is no sample of it at all.
         */
        val hardware: Boolean,
    )

    /** One second of playback. */
    private class Step(val decodedFps: Double, val voDrops: Long, val skipped: Long, val avsync: Double)

    @Volatile
    private var context: Context? = null

    private val store: SharedPreferences? by lazy {
        context?.getSharedPreferences(STORE, Context.MODE_PRIVATE)
    }

    /** Overloads recorded under thermal throttling, by format key. */
    private val throttled = ConcurrentHashMap<String, Double>()

    /** The capacity each format was last probed up to, until it holds or fails. */
    private val probing = ConcurrentHashMap<String, Double>()

    /** The lowest probed capacity each format failed at this session; later probes stay under it. */
    private val failedProbes = ConcurrentHashMap<String, Double>()

    /** Overloads of a stream with nothing to skip, by upstream url, for this session. */
    private val streams = ConcurrentHashMap<String, Double>()

    private var previous: Sample? = null
    private val steps = ArrayDeque<Step>()
    private var cleanWindows = 0

    fun install(context: Context) {
        this.context = context.applicationContext
    }

    /**
     * The rate this device is measured to decode a format at, or null where
     * nothing has been measured that limits it.
     */
    fun measuredFps(mime: String, width: Int, height: Int, frameRate: Double): Double? {
        val key = keyOf(mime, width, height, frameRate)
        val temporary = throttled[key]?.takeIf {
            if (isThrottling()) {
                true
            } else {
                throttled.remove(key)
                false
            }
        }
        return listOfNotNull(persisted(key), temporary).minOrNull()
    }

    /**
     * The gap mpv last measured a decoder rebuild at a quality switch leaving
     * on this device (its decoder-rebuild-time), in seconds, kept across
     * sessions; null before one was ever measured.
     */
    fun rebuildSeconds(): Double? =
        lastRebuild ?: persisted(REBUILD_KEY)?.also { lastRebuild = it }

    /** Records a rebuild gap mpv measured; DecimationPlan sizes recovery from it. */
    fun recordRebuild(seconds: Double) {
        if (seconds <= 0.0 || seconds == lastRebuild) return
        lastRebuild = seconds
        persist(REBUILD_KEY, seconds)
        logcat(LogPriority.INFO) { "PlaybackPace: decoder rebuild at a switch took %.0f ms".format(seconds * 1e3) }
    }

    @Volatile
    private var lastRebuild: Double? = null

    /** The rate a particular stream was measured at, where it had nothing to skip. */
    fun streamFps(url: String): Double? = streams[url]

    fun offer(sample: Sample) {
        if (!sample.hardware) {
            reset()
            return
        }
        val last = previous
        previous = sample
        if (last == null || !continues(last, sample)) {
            steps.clear()
            cleanWindows = 0
            return
        }

        val wallSeconds = (sample.wallNanos - last.wallNanos) / 1e9
        val frameDrops = sample.frameDrops ?: return
        val decoderDrops = sample.decoderDrops ?: return
        val position = sample.position ?: return
        val containerFps = sample.containerFps ?: return
        val skipped = decoderDrops - (last.decoderDrops ?: return)
        val voDrops = frameDrops - (last.frameDrops ?: return)
        // Frames the plan skips are skipped before decode, inside the decoder,
        // and no counter sees them: the share planned is taken off here, or the
        // decoder is credited with every frame of the content it never touched.
        val decoded = ((position - (last.position ?: return)) * containerFps * (1.0 - sample.plannedFraction) -
            skipped) / wallSeconds
        steps.addLast(
            Step(
                decodedFps = decoded.coerceAtLeast(0.0),
                voDrops = voDrops,
                skipped = skipped,
                avsync = sample.avsync ?: 0.0,
            ),
        )
        if (steps.size < WINDOW) return

        val frameSeconds = 1.0 / containerFps
        val jitter = containerFps * JITTER_FRACTION
        when {
            steps.all { it.avsync > frameSeconds } -> {
                recordOverload(
                    sample,
                    steps.map { it.decodedFps }.average(),
                    skippable = sample.plannedFraction <= 0.0 || steps.any { it.skipped > 0 },
                )
                steps.clear()
                cleanWindows = 0
            }
            sample.plannedFraction > 0.0 &&
                steps.all { abs(it.avsync) < IN_SYNC_SECONDS } &&
                steps.sumOf { it.voDrops } > 1 -> {
                recordOverload(
                    sample,
                    steps.map { it.decodedFps - it.voDrops }.average(),
                    skippable = true,
                )
                steps.clear()
                cleanWindows = 0
            }
            // Under a plan, clean means no frame lost at all: the plan exists to
            // leave a margin, and jitter-sized losses are that margin missing.
            steps.all {
                abs(it.avsync) < IN_SYNC_SECONDS &&
                    it.voDrops <= (if (sample.plannedFraction > 0.0) 0.0 else jitter)
            } -> {
                recordClean(sample)
                steps.clear()
            }
            else -> {
                steps.removeFirst()
                cleanWindows = 0
            }
        }
    }

    /** Forgets the stretch in progress, for when the player goes away. */
    fun reset() {
        previous = null
        steps.clear()
        cleanWindows = 0
    }

    /**
     * Whether [next] continues [last] as one stretch of steady playback of one
     * format at one planned rate: both readable, still playing, no seek in
     * between and no decoder reinitialization (which resets mpv's counters).
     */
    private fun continues(last: Sample, next: Sample): Boolean {
        if (!last.playing || !next.playing) return false
        if (last.plannedFraction != next.plannedFraction) return false
        val key = formatKey(last) ?: return false
        if (key != formatKey(next) || last.url != next.url) return false
        val lastPosition = last.position ?: return false
        val nextPosition = next.position ?: return false
        val lastFrameDrops = last.frameDrops ?: return false
        val nextFrameDrops = next.frameDrops ?: return false
        val lastDecoderDrops = last.decoderDrops ?: return false
        val nextDecoderDrops = next.decoderDrops ?: return false
        if (nextFrameDrops < lastFrameDrops || nextDecoderDrops < lastDecoderDrops) return false
        val wallSeconds = (next.wallNanos - last.wallNanos) / 1e9
        if (wallSeconds <= 0.0) return false
        val step = nextPosition - lastPosition
        return step >= 0.0 && step <= wallSeconds * SEEK_FACTOR
    }

    private fun recordOverload(sample: Sample, decodedFps: Double, skippable: Boolean) {
        val key = formatKey(sample) ?: return
        val throttling = isThrottling()
        when {
            !skippable -> sample.url?.let { url -> streams[url] = minOf(streams[url] ?: Double.MAX_VALUE, decodedFps) }
            throttling -> throttled[key] = decodedFps
            else -> {
                probing.remove(key)?.let { probe ->
                    failedProbes[key] = minOf(failedProbes[key] ?: Double.MAX_VALUE, probe)
                }
                persist(key, decodedFps)
            }
        }
        logcat(LogPriority.INFO) {
            "PlaybackPace: sustained overload of $key decoding %.1f fps (%.0f%% planned skipped) - recorded %s".format(
                decodedFps,
                sample.plannedFraction * 100,
                when {
                    !skippable -> "for this stream only, nothing in it could be skipped"
                    throttling -> "while the device is throttling"
                    else -> "for this device"
                },
            )
        }
    }

    private fun recordClean(sample: Sample) {
        val key = formatKey(sample) ?: return
        if (isThrottling()) return
        val rate = sample.containerFps ?: return
        probing[key]?.let { probed ->
            // The window that just held was planned at the probed capacity with
            // no margin: that capacity is now a measurement.
            probing.remove(key)
            cleanWindows = 0
            if (probed >= rate) {
                runCatching { store?.edit()?.remove(key)?.apply() }
            } else {
                persist(key, probed)
            }
            logcat(LogPriority.INFO) { "PlaybackPace: $key held %.1f fps with no margin, recorded".format(probed) }
            return
        }
        if (sample.plannedFraction <= 0.0) {
            cleanWindows = 0
            if (persisted(key) == null) return
            runCatching { store?.edit()?.remove(key)?.apply() }
            logcat(LogPriority.INFO) { "PlaybackPace: $key held full rate in sync, record cleared" }
            return
        }
        if (++cleanWindows < PROBE_AFTER) return
        cleanWindows = 0
        val mime = mimeOfCodec(sample.codec) ?: return
        val declared = DecoderCapabilities.declaredCapacityFps(mime, sample.width ?: return, sample.height ?: return)
        val current = persisted(key) ?: declared
        // Never past what the decoder declares, nor past a rate a probe this
        // session already failed at - halfway there instead, so a capacity just
        // under the declared one is closed in on rather than overshot and
        // re-measured every half minute.
        val ceiling = minOf(declared, failedProbes[key] ?: Double.MAX_VALUE)
        if (ceiling - current < MIN_PROBE_FPS) return
        val probed = minOf(current + rate * PROBE_STEP, current + (ceiling - current) / 2)
        probing[key] = probed
        logcat(LogPriority.INFO) {
            "PlaybackPace: $key held its planned rate in sync, testing %.1f fps with no margin".format(probed)
        }
    }

    /** The capacity being tested for [mime] at this size, while a probe runs. */
    fun probedFps(mime: String, width: Int, height: Int, frameRate: Double): Double? =
        probing[keyOf(mime, width, height, frameRate)]

    private fun persisted(key: String): Double? =
        runCatching { store?.getFloat(key, Float.NaN) }.getOrNull()?.toDouble()?.takeUnless { it.isNaN() }

    private fun persist(key: String, fps: Double) {
        runCatching { store?.edit()?.putFloat(key, fps.toFloat())?.apply() }
    }

    private fun formatKey(sample: Sample): String? {
        val mime = mimeOfCodec(sample.codec) ?: return null
        val width = sample.width?.takeIf { it > 0 } ?: return null
        val height = sample.height?.takeIf { it > 0 } ?: return null
        val rate = sample.containerFps?.takeIf { it > 0.0 } ?: return null
        return keyOf(mime, width, height, rate)
    }

    private fun keyOf(mime: String, width: Int, height: Int, frameRate: Double): String =
        "${mime.lowercase()}|${maxOf(width, height)}x${minOf(width, height)}|${ceil(frameRate).toInt()}"

    /** The mime type of an mpv/FFmpeg codec name, as DecoderCapabilities asks by. */
    private fun mimeOfCodec(codec: String?): String? = when (codec?.lowercase()) {
        "h264" -> MediaFormat.MIMETYPE_VIDEO_AVC
        "hevc" -> MediaFormat.MIMETYPE_VIDEO_HEVC
        "vp9" -> MediaFormat.MIMETYPE_VIDEO_VP9
        "vp8" -> MediaFormat.MIMETYPE_VIDEO_VP8
        "av1" -> MIME_AV1
        "mpeg4" -> MediaFormat.MIMETYPE_VIDEO_MPEG4
        else -> null
    }

    private fun isThrottling(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val power = context?.getSystemService(PowerManager::class.java) ?: return false
        return power.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE
    }
}
// <-- AM (USABLE_QUALITY)
