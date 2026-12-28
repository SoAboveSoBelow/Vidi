package eu.kanade.tachiyomi.data.media

import eu.kanade.tachiyomi.animesource.model.Video
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat

/**
 * AM (PLANNED_DECIMATION) -->
 *
 * A lower frame rate as a step of the quality ladder, applied the way a
 * rendition switch is: decided ahead and placed at a point, never reacting to
 * a lag that has already happened.
 *
 * A rendition this device cannot decode at its own rate plays with a steady
 * share of its frames skipped before decode - frames nothing references, so
 * the rest decode exactly as they would have - sized from what the device
 * decodes at that rendition's size (DecoderCapabilities.capacityFps: measured
 * by PlaybackPace where it has been, otherwise declared).
 *
 * Sized to leave [HEADROOM] of that capacity spare, not to use all of it. A
 * rendition with time to spare wins back any lag by itself - video that falls
 * behind (a decoder recreated at a quality switch, a scheduling hiccup) is
 * decoded and shown faster than real time until it is level with the audio,
 * which is how 1080 recovers. A rendition decoded at exactly the device's rate
 * has nothing to recover with, and stays behind for good: the slow motion at
 * 4K. Decimating to below capacity gives it the same margin.
 *
 * The schedule follows the timeline's parts: each part's share takes effect at
 * the part's start, which is where the rendition it plays takes over - so a
 * switch to a rendition that needs decimating is decimated from its first
 * frame. A change of plan for the part playing now (the device measured
 * differently, or cooled down) takes effect [LEAD_SECONDS] ahead of the
 * playhead, past what the decoder has already been fed. mpv holds the schedule
 * by timestamp (the fork's video-decimate), so a seek back into a part gets
 * that part's share.
 *
 * A switch to a rendition of another frame size rebuilds the decoder, and for
 * the length of that rebuild nothing new reaches the screen: video comes out of
 * it behind the audio by that much (mpv measures it, decoder-rebuild-time). A
 * rendition with time to spare decodes ahead and is level again within a few
 * frames - which is why 720 to 1080 drops nothing. One planned at its steady
 * share has only [HEADROOM]'s margin to recover with, and recovers so slowly
 * that nearly every frame meanwhile is late and dropped: the 4K switches. So a
 * part entered across a rebuild is planned in two steps - [MAX_RECOVERY_SKIP]
 * from its start, for exactly as long as recovering the measured gap takes at
 * that share, then its steady share. It is placed ahead like everything else
 * here, at the switch, not reacting to the lag once it is on screen.
 *
 * Which rendition plays where is AdaptiveTimeline's and the player's to say;
 * how much to skip is this. A rendition with time to spare is planned at zero,
 * and nothing is skipped.
 */
object DecimationPlan {

    /**
     * How far ahead of the playhead a change for the playing part takes
     * effect. mpv feeds its decoder a few frames ahead of the screen, so this
     * is past anything already fed, and short enough that the change is still
     * the one wanted when it lands.
     */
    private const val LEAD_SECONDS = 0.5

    /**
     * The share of measured capacity a decimated rendition is planned to use.
     * The rest is the margin it recovers from a lag with: at 0.9, a lag drains
     * at a tenth of real time.
     */
    private const val HEADROOM = 0.9

    /**
     * The share skipped while a part entered across a decoder rebuild recovers
     * the gap. The skip takes only frames nothing references, and in the GOP
     * structures sources use (IBBP, B-pyramids) those are at most about half;
     * asking for more than the stream has gets what it has.
     */
    private const val MAX_RECOVERY_SKIP = 0.5

    /**
     * The rebuild gap assumed until mpv has measured one on this device: a
     * decoder rebuild at a switch measured 85-95 ms on the reference device
     * (Qualcomm OMX, baseline build) with nothing else in the way.
     */
    private const val FALLBACK_REBUILD_SECONDS = 0.1

    /** The plan last sent: each part's start and share, for the load identified by [planFor]. */
    private var sent: List<Pair<Double, Double>>? = null
    private var planFor: Pair<Double, String>? = null

    /** The share skipped in the part playing now, for PlaybackPace to measure against. */
    @Volatile
    var currentFraction: Double = 0.0
        private set

    /**
     * The share of [video]'s frames to skip: none where this device decodes it
     * at its own rate, otherwise what brings the decoding down to what it
     * sustains.
     */
    fun fractionFor(video: Video): Double {
        val (rate, capacity) = rateAndCapacity(video) ?: return 0.0
        // A capacity PlaybackPace is testing is planned at all of it, with no
        // margin: holding that is the measurement.
        probedFps(video, rate)?.let { return (1.0 - it / rate).coerceIn(0.0, 1.0) }
        if (capacity >= rate) return 0.0
        return (1.0 - capacity * HEADROOM / rate).coerceIn(0.0, 1.0)
    }

    private fun probedFps(video: Video, rate: Double): Double? {
        val format = PlayableRenditions.formatOf(video) ?: return null
        val mime = format.mime ?: return null
        val width = format.width?.takeIf { it > 0 } ?: return null
        return PlaybackPace.probedFps(mime, width, format.height, rate)
    }

    private fun rateAndCapacity(video: Video): Pair<Double, Double>? {
        val format = PlayableRenditions.formatOf(video) ?: return null
        val rate = format.frameRate?.takeIf { it > 0.0 } ?: return null
        val capacity = DecoderCapabilities.capacityFps(format) ?: return null
        return rate to capacity
    }

    /**
     * The recovery step for a part that opens with a decoder rebuild: the share
     * to skip and for how many seconds of content, or null where none is
     * needed (time to spare) or none can help (no margin even at the most that
     * can be skipped).
     *
     * Recovering a gap of g seconds at skip share f takes the decoder g / s of
     * real time, where s = capacity * HEADROOM / ((1 - f) * rate) - 1 is how
     * much faster than real time it then decodes; over that time it covers
     * g + g / s seconds of content, which is what the step spans.
     */
    private fun recoveryFor(video: Video, steady: Double): Pair<Double, Double>? {
        if (steady <= 0.0) return null
        val (rate, capacity) = rateAndCapacity(video) ?: return null
        val share = maxOf(steady, MAX_RECOVERY_SKIP)
        val speed = capacity * HEADROOM / ((1.0 - share) * rate) - 1.0
        if (speed <= 0.0) return null
        val gap = PlaybackPace.rebuildSeconds()?.takeIf { it > 0.0 } ?: FALLBACK_REBUILD_SECONDS
        return share to gap * (1.0 + 1.0 / speed)
    }

    /** Whether going from [from] to [to] changes the frame size, which rebuilds the decoder. */
    private fun rebuildsDecoder(from: Video, to: Video): Boolean {
        val a = PlayableRenditions.formatOf(from) ?: return from.videoUrl != to.videoUrl
        val b = PlayableRenditions.formatOf(to) ?: return from.videoUrl != to.videoUrl
        return a.height != b.height || (a.width != null && b.width != null && a.width != b.width)
    }

    /**
     * Brings mpv's schedule in line with [parts] - start and rendition of each
     * timeline part, ascending; one part from 0 for a load that is not a
     * timeline - at playhead [position]. Cheap when nothing changed, so it is
     * called once a second.
     */
    fun refresh(parts: List<Pair<Double, Video>>, position: Double, command: (List<String>) -> Unit) {
        if (parts.isEmpty()) return
        val identity = parts.first().first to parts.first().second.videoUrl
        val plan = buildList {
            parts.forEachIndexed { index, (from, video) ->
                val steady = fractionFor(video)
                val recovery = parts.getOrNull(index - 1)
                    ?.takeIf { rebuildsDecoder(it.second, video) }
                    ?.let { recoveryFor(video, steady) }
                val next = parts.getOrNull(index + 1)?.first ?: Double.MAX_VALUE
                if (recovery != null) {
                    add(from to recovery.first)
                    if (from + recovery.second < next) add(from + recovery.second to steady)
                } else {
                    add(from to steady)
                }
            }
        }
        val current = plan.indexOfLast { it.first <= position }.coerceAtLeast(0)
        currentFraction = plan[current].second

        val fresh = identity != planFor
        if (!fresh && plan == sent) return

        // Each command replaces whatever mpv holds from its point on, so the
        // playing part goes first and every later part's start after it.
        val currentFrom = if (fresh) plan[current].first else maxOf(plan[current].first, position + LEAD_SECONDS)
        command(listOf("video-decimate", plan[current].second.toString(), currentFrom.toString()))
        for (index in current + 1 until plan.size) {
            command(listOf("video-decimate", plan[index].second.toString(), plan[index].first.toString()))
        }
        logcat(LogPriority.INFO) {
            "DecimationPlan: " + plan.drop(current).joinToString { (from, fraction) ->
                "%.0f%% from %.2f".format(fraction * 100, from)
            }
        }
        sent = plan
        planFor = identity
    }

    /** Forgets the plan, for a player going away; the next load is planned afresh. */
    fun reset() {
        sent = null
        planFor = null
        currentFraction = 0.0
    }
}
// <-- AM (PLANNED_DECIMATION)
