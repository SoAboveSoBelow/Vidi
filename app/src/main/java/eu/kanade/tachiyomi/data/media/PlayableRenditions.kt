package eu.kanade.tachiyomi.data.media

import eu.kanade.tachiyomi.animesource.model.Video
import logcat.LogPriority
import okhttp3.Headers
import okhttp3.OkHttpClient
import tachiyomi.core.common.util.system.logcat
import java.util.concurrent.ConcurrentHashMap

/**
 * AM (PLAYABLE_ON_THIS_DEVICE) -->
 *
 * Which renditions this device can play, for everything that offers or picks a
 * quality to be watched here: the selection every playing surface goes through,
 * the quality sheet, the adaptive timeline and the HLS master narrowing.
 *
 * Not for anything that is not played here. A download may be watched on
 * another device, and a cast plays on another device entirely, so neither asks.
 *
 * A rendition's format is known to the degree something has read it. A label
 * gives a height; a file's own tables ([Mp4Index]) give the codec, the frame
 * size and the frame rate. What is learned is kept against the upstream url, so
 * a rendition read once - by [probe], or by the timeline indexing it - is never
 * read again for this.
 */
object PlayableRenditions {

    private val formats = ConcurrentHashMap<String, StreamFormat>()

    /** Records what [url]'s tables say, from wherever they were read. */
    fun record(url: String, format: StreamFormat?) {
        if (format == null || url.isEmpty()) return
        formats[url] = format
    }

    /** What is known about [video]'s format: its tables if read, else its label's height. */
    fun formatOf(video: Video): StreamFormat? {
        video.videoUrl.takeIf { it.isNotEmpty() }?.let { url -> formats[url]?.let { return it } }
        val height = RenditionTimeline.heightOf(video.videoTitle, video.resolution) ?: return null
        return StreamFormat(mime = null, width = null, height = height, frameRate = null)
    }

    fun verdict(video: Video): DecoderCapabilities.Verdict {
        val format = formatOf(video) ?: return DecoderCapabilities.Verdict.UNKNOWN
        // AM (USABLE_QUALITY): a stream measured falling short with nothing in
        // it to skip is held to what it was measured at, whatever its format
        // says the device sustains.
        val measured = PlaybackPace.streamFps(video.videoUrl)
        val rate = format.frameRate?.takeIf { it > 0.0 }
        val floor = minOf(rate ?: DecoderCapabilities.FLOOR_FPS, DecoderCapabilities.FLOOR_FPS)
        if (measured != null && measured < floor) {
            return DecoderCapabilities.Verdict.UNPLAYABLE
        }
        return DecoderCapabilities.verdict(format)
    }

    fun isUnplayable(video: Video): Boolean = verdict(video) == DecoderCapabilities.Verdict.UNPLAYABLE

    /**
     * Whether [video] - resolved, with a url - can be played here, reading its
     * tables when nothing cheaper can say.
     *
     * Only a rendition the label cannot settle is read: one whose frame size is
     * within reach but whose frame rate decides it. Anything the label already
     * answers costs nothing, and so does a playlist, whose variants the master
     * narrowing judges from the master's own attributes.
     *
     * Unknown is playable. A wrong yes is the slow playback this exists to
     * prevent, but a wrong no refuses a rendition that would have played, and
     * only the tables can tell those apart.
     *
     * Blocking: call it from an IO context.
     */
    fun probe(video: Video, headers: Headers?, client: OkHttpClient): Boolean {
        val verdict = verdict(video)
        if (verdict != DecoderCapabilities.Verdict.UNKNOWN) return verdict == DecoderCapabilities.Verdict.PLAYABLE
        val url = video.videoUrl.takeIf { it.startsWith("http") } ?: return true
        if (isManifest(url)) return true

        val index = Mp4Index.index(url = url, client = client, contentKey = null, headers = headers)
        record(url, index?.format)
        val read = verdict(video)
        logcat(LogPriority.INFO) {
            "PlayableRenditions: \"${video.videoTitle}\" read as ${formats[url]}, $read"
        }
        return read != DecoderCapabilities.Verdict.UNPLAYABLE
    }

    // AM (USABLE_QUALITY) -->
    /** The rate [video] would be shown at here - see DecoderCapabilities.achievableFps. */
    private fun achievableFps(video: Video, format: StreamFormat): Double? {
        val byFormat = DecoderCapabilities.achievableFps(format)
        val byStream = PlaybackPace.streamFps(video.videoUrl)
        return listOfNotNull(byFormat, byStream).minOrNull()
    }

    /**
     * The tallest of [videos] worth choosing on its own, or null where none
     * can be judged: the height an adaptive selection should aim at.
     *
     * Renditions are ranked, best first, by:
     * 1. holding [DecoderCapabilities.CROSSOVER_FPS] (or their own rate, where
     *    lower) - below it frame rate is worth more than resolution;
     * 2. the resolution that can be seen where they are drawn
     *    ([PlaybackViewport]) - a rendition taller than the surface or the eye
     *    shows no more than one at that height;
     * 3. the rate they are shown at;
     * 4. their height - where everything above is equal, the taller one costs
     *    nothing and downscales cleaner.
     *
     * So a phone with a 1080-line screen picks 1080 at a full 120 over 4K
     * dropping to 45, a tablet keeps 4K while it holds about 40, and a
     * picture-in-picture window takes the smaller rendition everywhere. A
     * rendition that is not usable at all is never chosen.
     */
    fun ceilingHeight(videos: List<Video>): Int? =
        ceilingOf(videos.mapNotNull { video -> formatOf(video)?.let { video to it } }) { video, format ->
            (verdict(video) != DecoderCapabilities.Verdict.UNPLAYABLE) to achievableFps(video, format)
        }

    /** [ceilingHeight] for formats with no Video behind them - an HLS master's variants. */
    fun ceilingHeightOfFormats(formats: List<StreamFormat>): Int? =
        ceilingOf(formats.map { it to it }) { _, format ->
            (DecoderCapabilities.verdict(format) != DecoderCapabilities.Verdict.UNPLAYABLE) to
                DecoderCapabilities.achievableFps(format)
        }

    private class Ranked(val height: Int, val holdsCrossover: Boolean, val seen: Int, val fps: Double)

    private fun <T> ceilingOf(
        items: List<Pair<T, StreamFormat>>,
        judge: (T, StreamFormat) -> Pair<Boolean, Double?>,
    ): Int? {
        val ranked = items.mapNotNull { (item, format) ->
            val (usable, achievable) = judge(item, format)
            if (!usable) return@mapNotNull null
            val rate = format.frameRate?.takeIf { it > 0.0 }
            // Unknown is taken at its own rate, as unknown is taken as playable
            // everywhere else: a wrong no refuses what would have played.
            val fps = achievable ?: rate ?: DecoderCapabilities.CROSSOVER_FPS
            val width = format.width?.takeIf { it > 0 } ?: ((format.height * 16 + 8) / 9)
            val seen = PlaybackViewport.usefulLines(width, format.height)
                ?.let { minOf(format.height, it) }
                ?: format.height
            Ranked(
                height = format.height,
                holdsCrossover = fps >= minOf(rate ?: fps, DecoderCapabilities.CROSSOVER_FPS),
                seen = seen,
                fps = fps,
            )
        }
        return ranked.maxWithOrNull(
            compareBy<Ranked>({ it.holdsCrossover }, { it.seen }, { it.fps }, { it.height }),
        )?.height
    }
    // <-- AM (USABLE_QUALITY)

    private fun isManifest(url: String): Boolean {
        val path = url.substringBefore('?').lowercase()
        return path.endsWith(".m3u8") || path.endsWith(".mpd")
    }
}
// <-- AM (PLAYABLE_ON_THIS_DEVICE)
