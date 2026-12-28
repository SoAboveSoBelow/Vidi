package eu.kanade.tachiyomi.data.media

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil

/**
 * AM (PLAYABLE_ON_THIS_DEVICE) -->
 *
 * What a rendition is, as far as a decoder cares: its codec, its frame size and
 * its frame rate. Any of them may be unknown - a label gives a height and
 * nothing else, a file's own tables give all of it.
 *
 * [mime] is a MediaFormat mime type ("video/avc"), not a fourcc, so it can be
 * asked of MediaCodecList directly.
 */
/** MediaFormat.MIMETYPE_VIDEO_AV1, which is API 29 where this app runs from 26. */
internal const val MIME_AV1 = "video/av01"

data class StreamFormat(
    val mime: String?,
    val width: Int?,
    val height: Int,
    val frameRate: Double?,
) {
    companion object {
        /** The mime type of an mp4 sample entry or an HLS CODECS entry, by its four-character prefix. */
        fun mimeOfFourcc(fourcc: String): String? = when (fourcc.take(4).lowercase()) {
            "avc1", "avc3" -> MediaFormat.MIMETYPE_VIDEO_AVC
            // Dolby Vision profiles 5 and 8 carry an HEVC base layer, which is
            // what the decoder is asked to play.
            "hvc1", "hev1", "dvh1", "dvhe" -> MediaFormat.MIMETYPE_VIDEO_HEVC
            "av01" -> MIME_AV1
            "vp09" -> MediaFormat.MIMETYPE_VIDEO_VP9
            "vp08" -> MediaFormat.MIMETYPE_VIDEO_VP8
            "mp4v" -> MediaFormat.MIMETYPE_VIDEO_MPEG4
            else -> null
        }
    }
}

/**
 * Whether this device can play a [StreamFormat] in real time.
 *
 * Asked of the hardware decoders, because that is what mpv plays through
 * (hwdec=mediacodec): a rendition beyond every hardware decoder falls back to
 * software, and a frame size or rate the hardware cannot sustain is exactly the
 * case software cannot either. A codec with no hardware decoder at all is the
 * one case this has no answer for - software is then the only path there is,
 * and what it can sustain is not something the platform reports.
 *
 * The test is media3's, MediaCodecInfo.isVideoSizeAndRateSupportedV21 with its
 * performance-point coverage on API 29+: a decoder that declares performance
 * points is held to them, because they are the rates the vendor says the
 * decoder sustains; one that declares none falls back to
 * areSizeAndRateSupported, the codec's stated limits. Both orientations are
 * tried, as media3 does, because a decoder's limits are stated for landscape
 * and a portrait frame is the same work.
 */
object DecoderCapabilities {

    /**
     * AM (USABLE_QUALITY): PLAYABLE is "usable" - it holds at least
     * [FLOOR_FPS] (or its own rate, where that is lower) - which a rendition
     * that has to drop frames to keep up can still be.
     */
    enum class Verdict { PLAYABLE, UNPLAYABLE, UNKNOWN }

    // AM (USABLE_QUALITY) -->
    /**
     * The lowest shown frame rate a rendition is usable at, where its own rate
     * is higher: below it the rendition is not worth playing, whatever its
     * resolution.
     *
     * 24 fps has been accepted cinema motion for a century, but that is motion
     * shot for 24 with the motion blur that goes with it. A high-frame-rate
     * source decimated down is shot with short exposures, and LIVE-YT-HFR
     * (Madhusudana et al., IEEE Access 2021) found camera motion at low frame
     * rates suffers judder and strobing - so a decimated source is held to 30.
     * A source whose own rate is lower is held to that rate, never decimated.
     */
    const val FLOOR_FPS = 30.0

    /**
     * The shown frame rate above which resolution is worth more than frames.
     *
     * Debattista et al. (Computer Graphics Forum 2018) gave viewers a fixed
     * budget to split between resolution and frame rate: they spent it on
     * frame rate until about 40 fps, and on resolution after. A rendition that
     * holds this is in the tier PlayableRenditions.ceilingHeight ranks by
     * resolution; one that holds only [FLOOR_FPS] is behind every one that
     * does.
     */
    const val CROSSOVER_FPS = 40.0

    /** Highest rate a decoder's declared limits are searched to. */
    private const val MAX_SEARCHED_FPS = 480

    /** Declared sustained rates by mime and frame size, worked out once each. */
    private val declared = ConcurrentHashMap<String, Double>()
    // <-- AM (USABLE_QUALITY)

    /**
     * The frame rate an unstated rate is priced at. A rendition whose rate is
     * not known is only called playable if it would be playable at this, the
     * highest rate sources actually publish at.
     */
    private const val HIGHEST_PUBLISHED_FPS = 120.0

    /** AM (USABLE_QUALITY): the slowest rate sources publish at, film's 24000/1001. */
    private const val LOWEST_PUBLISHED_FPS = 23.976

    /** The mime types sources serve video in, for a format whose codec is not known. */
    private val COMMON_MIMES = listOf(
        MediaFormat.MIMETYPE_VIDEO_AVC,
        MediaFormat.MIMETYPE_VIDEO_HEVC,
        MediaFormat.MIMETYPE_VIDEO_VP9,
        MIME_AV1,
    )

    /** Hardware decoders by mime type, read once: the list cannot change while the process lives. */
    private val hardwareDecoders: Map<String, List<MediaCodecInfo.VideoCapabilities>> by lazy {
        runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { !it.isEncoder && it.isHardware() }
                .flatMap { info ->
                    info.supportedTypes.mapNotNull { type ->
                        val video = runCatching { info.getCapabilitiesForType(type).videoCapabilities }
                            .getOrNull()
                            ?: return@mapNotNull null
                        type.lowercase() to video
                    }
                }
                .groupBy({ it.first }, { it.second })
        }.onFailure {
            logcat(LogPriority.WARN, it) { "DecoderCapabilities: could not read the codec list" }
        }.getOrDefault(emptyMap())
    }

    private fun MediaCodecInfo.isHardware(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return isHardwareAccelerated && !isAlias
        // Before Q the platform does not say. This is media3's pre-Q answer
        // (MediaCodecUtil.isSoftwareOnly): the software codecs the platform and
        // the common vendors ship, and anything outside the omx./c2. naming.
        val name = name.lowercase()
        val software = name.startsWith("omx.google.") ||
            name.startsWith("omx.ffmpeg.") ||
            (name.startsWith("omx.sec.") && name.contains(".sw.")) ||
            name == "omx.qcom.video.decoder.hevcswvdec" ||
            name.startsWith("c2.android.") ||
            name.startsWith("c2.google.") ||
            (!name.startsWith("omx.") && !name.startsWith("c2."))
        return !software
    }

    fun verdict(format: StreamFormat): Verdict {
        if (format.height <= 0) return Verdict.UNKNOWN
        // Only the height is known: the frame is taken as 16:9 of it, the same
        // assumption RenditionTimeline.maxFrameSize sizes the decoder with.
        val width = format.width?.takeIf { it > 0 } ?: ((format.height * 16 + 8) / 9)
        val height = format.height

        val mimes = format.mime?.let { listOf(it.lowercase()) } ?: COMMON_MIMES
        val withHardware = mimes.filter { hardwareDecoders[it].orEmpty().isNotEmpty() }
        if (withHardware.isEmpty()) return Verdict.UNKNOWN

        val rate = format.frameRate?.takeIf { it > 0.0 }
        return if (format.mime != null) {
            known(withHardware.single(), width, height, rate)
        } else {
            // The codec is unknown, so the answer has to hold whichever it is.
            val each = withHardware.map { known(it, width, height, rate) }
            when {
                each.all { it == Verdict.PLAYABLE } -> Verdict.PLAYABLE
                each.all { it == Verdict.UNPLAYABLE } -> Verdict.UNPLAYABLE
                else -> Verdict.UNKNOWN
            }
        }
    }

    // AM (USABLE_QUALITY) -->
    private fun known(mime: String, width: Int, height: Int, rate: Double?): Verdict {
        val decoders = hardwareDecoders[mime].orEmpty()
        if (decoders.isEmpty()) return Verdict.UNKNOWN
        if (decoders.none { it.fits(width, height) }) return Verdict.UNPLAYABLE
        if (rate != null) {
            val sustained = sustainedFps(mime, width, height, rate)
            return if (sustained >= minOf(rate, FLOOR_FPS)) Verdict.PLAYABLE else Verdict.UNPLAYABLE
        }
        // No rate: usable only if it would be at the highest rate there is,
        // since a source can be that fast and nothing here says it is not.
        val sustained = sustainedFps(mime, width, height, HIGHEST_PUBLISHED_FPS)
        if (sustained >= HIGHEST_PUBLISHED_FPS) return Verdict.PLAYABLE
        // Nor usable at the slowest rate anything is published at, so not at
        // whatever rate this one turns out to have. In between is for its
        // tables to settle.
        if (sustained < LOWEST_PUBLISHED_FPS) return Verdict.UNPLAYABLE
        return Verdict.UNKNOWN
    }

    /**
     * The frame rate [format] would be shown at here: its own rate where this
     * device sustains it, otherwise the rate it sustains - which mpv's decoder
     * framedrop holds by skipping frames nothing references. Null where
     * nothing can be said. With the codec unknown, the lowest answer among the
     * codecs it could be.
     */
    fun achievableFps(format: StreamFormat): Double? {
        val rate = format.frameRate?.takeIf { it > 0.0 } ?: HIGHEST_PUBLISHED_FPS
        return capacityFps(format)?.let { minOf(rate, it) }
    }

    /**
     * How many frames a second this device decodes at [format]'s size -
     * measured off playback where it has been, otherwise declared. What
     * DecimationPlan sizes a planned decimation by. Null where nothing can be
     * said; with the codec unknown, the lowest among the codecs it could be.
     */
    fun capacityFps(format: StreamFormat): Double? {
        if (format.height <= 0) return null
        val width = format.width?.takeIf { it > 0 } ?: ((format.height * 16 + 8) / 9)
        val rate = format.frameRate?.takeIf { it > 0.0 } ?: HIGHEST_PUBLISHED_FPS
        val mimes = (format.mime?.let { listOf(it.lowercase()) } ?: COMMON_MIMES)
            .filter { hardwareDecoders[it].orEmpty().isNotEmpty() }
        if (mimes.isEmpty()) return null
        return mimes.minOf { sustainedFps(it, width, format.height, rate) }
    }

    /**
     * What this device sustains for a frame size: measured off playback where
     * it has been (PlaybackPace), else what its hardware decoders declare.
     */
    private fun sustainedFps(mime: String, width: Int, height: Int, rate: Double): Double =
        PlaybackPace.measuredFps(mime, width, height, rate) ?: declaredFps(mime, width, height)

    /** What this device's hardware decoders declare for a size, before anything was measured. */
    fun declaredCapacityFps(mime: String, width: Int, height: Int): Double = declaredFps(mime, width, height)

    /** The highest rate any hardware decoder declares it sustains for the size, 0 where none fits it. */
    private fun declaredFps(mime: String, width: Int, height: Int): Double =
        declared.getOrPut("$mime|${width}x$height") {
            hardwareDecoders[mime].orEmpty().maxOfOrNull { it.maxSustainedFps(width, height) }?.toDouble() ?: 0.0
        }

    /** Searched rather than read: a decoder states whether it covers a rate, not which rates it covers. */
    private fun MediaCodecInfo.VideoCapabilities.maxSustainedFps(width: Int, height: Int): Int {
        if (!sustains(width, height, 1.0)) return 0
        var low = 1
        var high = MAX_SEARCHED_FPS
        while (low < high) {
            val mid = (low + high + 1) / 2
            if (sustains(width, height, mid.toDouble())) low = mid else high = mid - 1
        }
        return low
    }
    // <-- AM (USABLE_QUALITY)

    private fun MediaCodecInfo.VideoCapabilities.fits(width: Int, height: Int): Boolean =
        isSizeSupported(width, height) || isSizeSupported(height, width)

    private fun MediaCodecInfo.VideoCapabilities.sustains(width: Int, height: Int, rate: Double): Boolean =
        sustainsOriented(width, height, rate) || sustainsOriented(height, width, rate)

    private fun MediaCodecInfo.VideoCapabilities.sustainsOriented(width: Int, height: Int, rate: Double): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val points = supportedPerformancePoints
            if (!points.isNullOrEmpty()) {
                val wanted = MediaCodecInfo.VideoCapabilities.PerformancePoint(width, height, ceil(rate).toInt())
                return points.any { it.covers(wanted) }
            }
        }
        return runCatching { areSizeAndRateSupported(width, height, rate) }.getOrDefault(false)
    }
}
// <-- AM (PLAYABLE_ON_THIS_DEVICE)
