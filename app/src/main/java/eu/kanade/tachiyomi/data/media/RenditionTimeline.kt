package eu.kanade.tachiyomi.data.media

import java.util.Locale

/**
 * AM (ADAPTIVE_TIMELINE) -->
 *
 * Builds the EDL that lets one episode play as a single timeline whose video
 * comes from more than one rendition.
 *
 * The point of the EDL is that mpv's timeline demuxer feeds every part of it
 * into one decoder: the parts are separate demuxers, but the streams they
 * export are the same virtual streams, so a rendition boundary is a change of
 * codec parameters on a stream that is already playing rather than a new file.
 * The patched mpv in the fork compares those parameters by value and sends the
 * new parameter sets along in band, so a boundary between two renditions of one
 * stream does not tear the decoder down. ExoPlayer/media3 does the same thing
 * with DecoderReuseEvaluation and a SampleQueue that spans renditions.
 *
 * This file only lays the parts out. Nothing here knows about HLS, mp4 or any
 * other container: a part is a URL and a time range, and whatever ffmpeg can
 * demux can be a part.
 *
 * <-- AM (ADAPTIVE_TIMELINE)
 */
object RenditionTimeline {

    /**
     * Whether an episode with more than one usable rendition is loaded as a
     * timeline rather than as a single file.
     *
     * Off falls every entry back to loading a single file and switching
     * quality by reloading it.
     */
    const val ENABLED = true

    /** A source and the stretch of the timeline it covers. */
    data class Part(
        val url: String,
        val startSeconds: Double? = null,
        val lengthSeconds: Double? = null,
    )

    /**
     * Returns the `edl://` URL for a timeline whose audio comes from
     * [audioSource] for its whole length and whose video comes from [video].
     *
     * Two pars, not one. A par is an independent chain of parts, so pinning the
     * audio to a single source means a video rendition change never crosses the
     * audio stream at all - there is no audio boundary to gap, drain or resync.
     * It is the same separation DASH gets from having audio in its own
     * adaptation set, done here without re-serving anything.
     *
     * The audio par comes first so that the default track selection picks its
     * audio; the video par's own video track has to be selected explicitly
     * (both sources are muxed, so each par contributes one of each).
     */
    fun edlUrl(audioSource: String, video: List<Part>): String? {
        if (audioSource.isBlank() || video.isEmpty()) return null
        if (video.any { it.url.isBlank() }) return null
        return buildString {
            // mpv makes a chapter per part; the viewer should not see a join as
            // a chapter mark in the seek bar.
            append("edl://!no_chapters;")
            append(part(Part(url = audioSource)))
            append(";!new_stream;!no_chapters;")
            append(video.joinToString(separator = ";") { part(it) })
        }
    }

    /** Index of the video par in the EDL above, for timeline-replace-tail. */
    const val VIDEO_PAR = 1

    private fun part(part: Part): String = buildString {
        append(escape(part.url))
        part.startSeconds?.let { append(",start=").append(seconds(it)) }
        part.lengthSeconds?.let { append(",length=").append(seconds(it)) }
    }

    /**
     * The frame height a rendition plays at.
     *
     * [declared] is `Video.resolution`, which only an extension that bothers
     * ever sets - nothing in the app populates it, so it is null for almost
     * every source. The quality the viewer actually picks is the label, so
     * that is what this reads when the field is empty: "1080p", "720p (hls)",
     * "Server 2 - 480p".
     */
    fun heightOf(label: String, declared: Int?): Int? {
        declared?.takeIf { it in MIN_HEIGHT..MAX_HEIGHT }?.let { return it }
        LABEL_HEIGHT.find(label)?.groupValues?.get(1)?.toIntOrNull()
            ?.takeIf { it in MIN_HEIGHT..MAX_HEIGHT }
            ?.let { return it }
        return BARE_HEIGHT.findAll(label)
            .mapNotNull { it.value.toIntOrNull() }
            .filter { it in MIN_HEIGHT..MAX_HEIGHT }
            .maxOrNull()
    }

    private const val MIN_HEIGHT = 144
    private const val MAX_HEIGHT = 4320

    /** "1080p", "1080P", "1080 p" - the usual way a quality is labelled. */
    private val LABEL_HEIGHT = Regex("""(\d{3,4})\s*[pP]\b""")

    /** A bare number, for labels that give the height without the p. */
    private val BARE_HEIGHT = Regex("""\d{3,4}""")

    /**
     * The frame size the decoder has to be configured for, given every
     * rendition the timeline may reach.
     *
     * MediaCodec allocates its output buffers at configure time, so a decoder
     * sized for the rendition that happens to be first stalls when a larger one
     * arrives. Configuring it for the largest up front is what makes the
     * boundary free; it is the same thing media3 does in
     * MediaCodecVideoRenderer.getCodecMaxValues() over the whole track group.
     *
     * Only the height is known here, so the width is taken as 16:9 of it,
     * rounded up to a macroblock. Content wider than its height implies is
     * letterboxed into the same frame, so this is the frame size, not the
     * picture's aspect.
     */
    fun maxFrameSize(heights: List<Int>): Pair<Int, Int>? {
        val height = heights.filter { it > 0 }.maxOrNull() ?: return null
        val width = (height * 16 + 8) / 9
        return roundUpToMacroblock(width) to roundUpToMacroblock(height)
    }

    private fun roundUpToMacroblock(value: Int) = (value + 15) / 16 * 16

    /**
     * mpv's length-prefixed form, which ends the field by count rather than by
     * delimiter, so a URL holding a comma or a semicolon survives the parse.
     */
    private fun escape(value: String): String =
        "%${value.toByteArray(Charsets.UTF_8).size}%$value"

    private fun seconds(value: Double): String = String.format(Locale.ROOT, "%.3f", value)
}
