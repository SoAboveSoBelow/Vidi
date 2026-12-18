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

    // AM (SCROLLER_TIMELINE) -->
    /**
     * The `edl://` URL for a timeline of one par, whose parts carry both
     * streams.
     *
     * The two-par form above pins audio to a source of its own so a video
     * rendition change never crosses the audio stream. That costs a second
     * registration of the same upstream, and it costs the caller a track
     * selection - both pars are muxed, so the video has to be pointed at the
     * right one explicitly.
     *
     * A feed card pays neither. Its renditions are the same content in the same
     * container, so one par switching both streams at the boundary is what a
     * chaptered EDL already does, and the tracks it exports are the ones a
     * single file exports - which is what every card is loaded as today.
     */
    fun onePartEdl(url: String): String? {
        if (url.isBlank()) return null
        return "edl://!no_chapters;" + part(Part(url = url))
    }

    /** The only par of [onePartEdl], for timeline-replace-tail. */
    const val SINGLE_PAR = 0
    // <-- AM (SCROLLER_TIMELINE)

    private fun part(part: Part): String = buildString {
        append(escape(part.url))
        part.startSeconds?.let { append(",start=").append(seconds(it)) }
        part.lengthSeconds?.let { append(",length=").append(seconds(it)) }
    }

    /**
     * AM (ADAPTIVE_QUALITY) -->
     *
     * [items] in the order a viewer reads as best-first, each paired with its
     * index in the list it came from.
     *
     * Nothing ordered a quality list before this: the sheet rendered
     * `videoList` in whatever order the extension returned it, and
     * HosterLoader.selectBestVideo is "best" only in the sense of first
     * `preferred` and then first valid - a list position, not a quality. So a
     * source that listed 4K third showed it third.
     *
     * The index travels with the item because the position in the source's own
     * list is the address of a rendition: the sheet's selection, the video
     * state alongside it and loadVideo's arguments are all that index. Ordering
     * the underlying list instead would reorder what "first valid" means and
     * quietly change which quality plays by default, which is the extension's
     * `preferred` flag to decide, not this.
     *
     * Declared bitrate first, and only when every rendition declares one.
     * `Video.bitrate` is the byte rate a source states and the one number that
     * is a quality across renditions of the same content - and nothing in the
     * app read it until now. Where some declare it and some do not there is
     * nothing to compare them on, so the whole list falls to the height; mixing
     * the two would rank a stated bitrate against a parsed pixel count.
     *
     * Not the measured mean that [supportedRendition] ranks by: that reads a
     * rendition's own tables, and the tables cost a moov fetch per rendition.
     * The sheet is drawn before the viewer has chosen anything, so paying for
     * every rendition to draw it is a worse trade than reading the label.
     *
     * Stable, so renditions that cannot be read at all keep the source's order
     * and sit below the ones that can.
     *
     * <-- AM (ADAPTIVE_QUALITY)
     */
    fun <T> orderedByQuality(
        items: List<T>,
        label: (T) -> String,
        resolution: (T) -> Int?,
        bitrate: (T) -> Int?,
    ): List<IndexedValue<T>> {
        val indexed = items.withIndex().toList()
        if (indexed.size < 2) return indexed

        val bitrates = indexed.map { bitrate(it.value) }
        if (bitrates.all { it != null && it > 0 }) {
            return indexed.sortedByDescending { bitrates[it.index] }
        }
        return indexed.sortedByDescending { heightOf(label(it.value), resolution(it.value)) ?: 0 }
    }

    /**
     * The index in [items] of the rendition a quality target asks for, or null
     * where there is nothing to pick from.
     *
     * AM (A_A_ONE_RULE_FOR_WHICH_ONE): the rule itself, so that everything
     * choosing a rendition chooses the same way. A null [targetHeight] is
     * Adaptive and takes the best there is; a fixed target takes the nearest at
     * or below it, and the lowest on offer where a source has nothing that low -
     * going over being the lesser wrong, since the alternative is refusing to
     * play what there is.
     *
     * It lived in the loader, where only the loader could reach it, and the HLS
     * master narrowing grew its own answer: the highest BANDWIDTH, every time,
     * which is a second quality decision taken below the preference and
     * invisible to it.
     */
    fun <T> pickForTarget(
        items: List<T>,
        label: (T) -> String,
        resolution: (T) -> Int?,
        bitrate: (T) -> Int?,
        targetHeight: Int?,
    ): Int? {
        if (items.isEmpty()) return null
        val ordered = orderedByQuality(items, label, resolution, bitrate).map { it.index }
        if (targetHeight == null) return ordered.firstOrNull()

        val heights = ordered.mapNotNull { index ->
            heightOf(label(items[index]), resolution(items[index]))?.let { index to it }
        }
        if (heights.isEmpty()) return ordered.firstOrNull()

        return (
            heights.filter { it.second <= targetHeight }.maxByOrNull { it.second }
                ?: heights.minByOrNull { it.second }
            )?.first
    }

    /**
     * The frame height a rendition plays at.
     *
     * [declared] is `Video.resolution`, which only an extension that bothers
     * ever sets - nothing in the app populates it, so it is null for almost
     * every source. The quality the viewer actually picks is the label, so
     * that is what this reads when the field is empty: "1080p", "720p (hls)",
     * "Server 2 - 480p".
     *
     * AM (ADAPTIVE_QUALITY): the forms that carry no height at all are read
     * too, because this is what sizes the decoder. A label of "4K" has no three
     * or four digit number in it, so every pattern below missed it and the
     * answer was null - and a rendition with no height is dropped from the
     * timeline's candidates entirely, which is why the best rendition a source
     * offered was the one that could never be switched to. A "1920x1080" label
     * was worse than missed: the bare-number pass took the largest number in it
     * and called 1920 the height.
     */
    fun heightOf(label: String, declared: Int?): Int? {
        declared?.takeIf { it in MIN_HEIGHT..MAX_HEIGHT }?.let { return it }
        LABEL_HEIGHT.find(label)?.groupValues?.get(1)?.toIntOrNull()
            ?.takeIf { it in MIN_HEIGHT..MAX_HEIGHT }
            ?.let { return it }
        // The height of a "widthxheight" pair, before the bare-number pass can
        // take the width for it.
        FRAME_SIZE.find(label)?.groupValues?.get(2)?.toIntOrNull()
            ?.takeIf { it in MIN_HEIGHT..MAX_HEIGHT }
            ?.let { return it }
        WORD_HEIGHT.firstOrNull { (form, _) -> form.containsMatchIn(label) }
            ?.let { return it.second }
        return BARE_HEIGHT.findAll(label)
            .mapNotNull { it.value.toIntOrNull() }
            .filter { it in MIN_HEIGHT..MAX_HEIGHT }
            .maxOrNull()
    }

    // AM (A_A_A_QUALITY_IS_A_RUNG_NOT_A_PIXEL_COUNT) -->
    /**
     * The quality a rendition belongs to, spelled the way a source spells one,
     * or null where there is nothing to read.
     *
     * The thing being named here is a RUNG, not a measurement. Sources publish
     * on a ladder - 360p, 480p, 720p, 1080p - and a label is the rung, however
     * the frame is actually cropped: a 1920x804 cinemascope master is 1080p to
     * everyone who has ever picked a quality, and a 640x480 file is 480p even
     * though no 16:9 rung has that shape. So anything derived from a frame is
     * snapped onto the ladder before it is called a quality.
     *
     * Without this the labels collected from real files were pixel heights -
     * 804p, 816p, 1072p - and a selector built from them listed a different
     * entry per crop. That is what "every quality that could exist" looks like
     * from the outside: not a ladder, a histogram.
     *
     * By pixel count rather than by height alone, and in log space, so a frame
     * is compared to each rung by how far it is from that rung's own area
     * rather than by a dimension the crop has already moved. [heightOf]'s
     * answer is passed through the same snap, so a source label of "1080p" and
     * a file measuring 1920x804 land on the same rung and the selector offers
     * one entry for both.
     */
    fun qualityLabelOf(width: Int, height: Int): String? {
        if (width <= 0 || height <= 0) return null
        val area = width.toLong() * height.toLong()
        val rung = QUALITY_LADDER.minByOrNull { candidate ->
            val candidateArea = candidate.toLong() * (candidate * 16L / 9L)
            kotlin.math.abs(kotlin.math.ln(area.toDouble() / candidateArea.toDouble()))
        } ?: return null
        return "${rung}p"
    }

    /** [qualityLabelOf] for something that already states a height. */
    fun qualityLabelOf(label: String, declared: Int?): String? {
        val read = heightOf(label, declared) ?: return null
        val rung = QUALITY_LADDER.minByOrNull { kotlin.math.abs(it - read) } ?: return null
        return "${rung}p"
    }

    /**
     * Whether [label] is already a rung and needs no snapping.
     *
     * The test a record uses to tell a quality it wrote from one written before
     * this rule existed: a canonical label snaps to itself, and anything else -
     * "804p" off a cropped frame, "1080p (hls)" off a source - does not. That is
     * what lets a reindex correct what it recorded earlier without re-probing
     * every file it has ever seen.
     */
    fun isQualityLabel(label: String): Boolean = qualityLabelOf(label, null) == label

    /**
     * The rungs sources actually publish on.
     *
     * 540 and 576 are left out deliberately: they exist, but they sit close
     * enough to 480 and 720 that including them turns one rung into three for
     * content that is neither, which is the problem this list exists to avoid.
     */
    private val QUALITY_LADDER = intArrayOf(144, 240, 360, 480, 720, 1080, 1440, 2160, 4320)
    // <-- AM (A_A_A_QUALITY_IS_A_RUNG_NOT_A_PIXEL_COUNT)

    private const val MIN_HEIGHT = 144
    private const val MAX_HEIGHT = 4320

    /** "1080p", "1080P", "1080 p" - the usual way a quality is labelled. */
    private val LABEL_HEIGHT = Regex("""(\d{3,4})\s*[pP]\b""")

    /** A bare number, for labels that give the height without the p. */
    private val BARE_HEIGHT = Regex("""\d{3,4}""")

    /** "1920x1080", "1280 X 720" - the height is the second number. */
    private val FRAME_SIZE = Regex("""(\d{3,4})\s*[xX\u00d7]\s*(\d{3,4})""")

    /**
     * Labels that name a format rather than a height.
     *
     * Only the ones that mean exactly one height. "2K" is left out on purpose:
     * it is 2048 wide in DCI and 1440 tall in common use, so there is no height
     * it can be read as without guessing which the source meant, and a wrong
     * height here sizes the decoder wrongly. An unread label is a rendition
     * left out of the candidates, which costs a switch; a misread one is a
     * decoder configured too small for the frames that arrive.
     */
    private val WORD_HEIGHT: List<Pair<Regex, Int>> = listOf(
        "8k" to 4320,
        "4k" to 2160,
        "uhd" to 2160,
        "fhd" to 1080,
        "hd" to 720,
        "sd" to 480,
    ).map { (word, height) -> wordForm(word) to height }

    /**
     * The word as a label writes it: on its own, rather than inside another
     * word, so "hd" does not match the "hd" in "uhd" and "4k" does not match a
     * source whose name happens to contain it.
     */
    private fun wordForm(word: String): Regex =
        Regex("""(?<![a-zA-Z0-9])$word(?![a-zA-Z0-9])""", RegexOption.IGNORE_CASE)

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
