package eu.kanade.tachiyomi.data.media

import logcat.LogPriority
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import tachiyomi.core.common.util.system.logcat
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil

/**
 * AM (ADAPTIVE_TIMELINE) -->
 *
 * Turns an mp4 into something addressable: where its keyframes are in time, and
 * which bytes hold the samples between any two of them.
 *
 * Two things need this. A rendition change has to land on a keyframe, or the
 * decoder starts the incoming part at the keyframe before the cut and throws
 * frames away until it reaches it, at exactly the moment of the handover. And
 * the bytes for the seconds just after that cut have to be fetchable before the
 * playhead arrives, which means knowing which bytes they are.
 *
 * Everything here is read from the file's own tables rather than derived from a
 * frame rate or a bitrate: `stts` holds each sample's duration, `stss` lists the
 * sync samples, and `stsc` + `stco`/`co64` + `stsz`/`stz2` together say where
 * every sample sits. A nominal 60fps and an average bitrate would answer both
 * questions approximately, and approximately is a corrupt frame at the join.
 *
 * Byte ranges here are ranges of the file, not of the video track. The samples
 * of a progressive mp4 are interleaved, so the span covering a stretch of video
 * also covers the audio alongside it - which is the right thing to fetch, since
 * both are wanted at the same moment.
 *
 * Only the moov is fetched, and only once per rendition; requests go through the
 * local proxy, so even that one fetch is shared with playback.
 *
 * <-- AM (ADAPTIVE_TIMELINE)
 */
object Mp4Index {

    /**
     * What one rendition's tables say.
     *
     * [keyframeTimes] and [keyframeOffsets] are the same samples in the same
     * order: entry n is a sync sample's decode time in seconds and the file
     * offset its first byte sits at. [endOffset] is one past the last sample of
     * the track, so the final keyframe has a range too, and [durationSeconds] is
     * its counterpart in time - the point past the last keyframe that a span
     * running off the end of the table is measured against.
     */
    class Index(
        val keyframeTimes: DoubleArray,
        val keyframeOffsets: LongArray,
        val endOffset: Long,
        val durationSeconds: Double,
        // AM (PLAYABLE_ON_THIS_DEVICE): the track's codec, frame size and
        // average frame rate, read from the same moov - see PlayableRenditions.
        val format: StreamFormat? = null,
    ) {

        /**
         * AM (ADAPTIVE_TIMELINE_COST) -->
         *
         * What a stretch of this rendition costs: the [bytes] it occupies, and
         * the [seconds] of playback those bytes actually buy.
         *
         * The two travel together because they are not independent. A caller
         * that asks for eight seconds does not get eight seconds - the count is
         * taken between keyframes - and dividing the bytes by what was asked for
         * rather than by what was measured reintroduces, in miniature, the same
         * error as reading a bitrate off the whole file.
         *
         * <-- AM (ADAPTIVE_TIMELINE_COST)
         */
        class Span(val bytes: Long, val seconds: Double) {

            /**
             * Rounded up, so a rendition is never reported as cheaper than the
             * file says it is. The rules that read this compare a cost against a
             * rate they do not control, and the direction to err in is the one
             * that leaves a switch untaken.
             */
            val bytesPerSecond: Long =
                if (seconds <= 0.0) 0L else ceil(bytes / seconds).toLong()
        }

        /** The first keyframe at or after [time], or null if there is none that late. */
        fun keyframeAtOrAfter(time: Double): Double? =
            keyframeTimes.getOrNull(atOrAfter(time))

        // AM (ADAPTIVE_TIMELINE_COST) -->
        /**
         * What [from] up to [to] of this rendition costs, and the span the
         * answer really covers.
         *
         * Starts at the keyframe at or after [from], where [byteRangeFor] starts
         * at the one before it. That one exists because a decoder told to begin
         * mid-GOP needs the keyframe ahead of it, which makes those bytes a cost
         * of seeking to that instant rather than a cost of the seconds being
         * asked about. A timeline part begins on a keyframe of its own
         * rendition, so for a part there is nothing before it to pay for.
         *
         * Null when the tables cannot answer: no keyframes at all, [from] past
         * the end of them, or a file whose offsets do not increase across the
         * span. Null is unknown and has to be read as unknown - never as cheap,
         * and never as zero.
         */
        fun costOf(from: Double, to: Double): Span? {
            if (keyframeTimes.isEmpty() || to <= from) return null
            val first = atOrAfter(from)
            if (first >= keyframeTimes.size) return null

            // At least one keyframe interval, so a span shorter than the gap
            // between two of them still has something to measure rather than
            // dividing by zero. It overstates what was asked for, which is the
            // safe direction for both callers: a cost that reads high defers a
            // switch instead of taking one on a figure the file cannot support.
            val last = atOrAfter(to).coerceAtLeast(first + 1)

            val fromOffset = keyframeOffsets[first]
            val toOffset = keyframeOffsets.getOrNull(last) ?: endOffset
            val fromTime = keyframeTimes[first]
            val toTime = keyframeTimes.getOrNull(last) ?: durationSeconds
            if (toOffset <= fromOffset || toTime <= fromTime) return null
            return Span(toOffset - fromOffset, toTime - fromTime)
        }
        // <-- AM (ADAPTIVE_TIMELINE_COST)

        /**
         * The bytes of this file that hold [from] up to [to].
         *
         * Starts at the keyframe at or before [from], because that is the first
         * byte a decoder asked to begin at [from] actually needs, and ends just
         * before the keyframe at or after [to].
         */
        fun byteRangeFor(from: Double, to: Double): LongRange? {
            if (keyframeTimes.isEmpty()) return null
            val firstKeyframe = (atOrAfter(from) - 1).coerceAtLeast(0)
            val start = keyframeOffsets.getOrNull(firstKeyframe) ?: return null
            val end = keyframeOffsets.getOrNull(atOrAfter(to)) ?: endOffset
            if (end <= start) return null
            return start until end
        }

        // AM (ADAPTIVE_QUALITY) -->
        /**
         * Where in the file [time] is read from, and what time a given byte has
         * been read up to - the two directions of the same table.
         *
         * Both answer with the keyframe at or before, which is what makes them
         * a round trip that cannot overstate: [offsetAt] gives the first byte a
         * decoder starting at [time] needs, and [timeAtOffset] gives the last
         * instant that is certainly complete by the time that byte has arrived.
         * Asking "how much is held from here" means doing both, and a pair that
         * rounded outwards in both directions would report a buffer deeper than
         * the one on disk.
         */
        fun offsetAt(time: Double): Long? {
            if (keyframeOffsets.isEmpty()) return null
            return keyframeOffsets.getOrNull((atOrAfter(time) - 1).coerceAtLeast(0))
        }

        /** The decode time of the last keyframe starting at or before [offset]. */
        fun timeAtOffset(offset: Long): Double? {
            if (keyframeOffsets.isEmpty()) return null
            val at = keyframeOffsets.binarySearch(offset)
            val index = if (at >= 0) at else -(at + 1) - 1
            if (index < 0) return null
            return keyframeTimes.getOrNull(index)
        }
        // <-- AM (ADAPTIVE_QUALITY)

        /** Index of the first keyframe at or after [time]; size when none is. */
        private fun atOrAfter(time: Double): Int {
            val at = keyframeTimes.binarySearch(time)
            return if (at >= 0) at else -(at + 1)
        }
    }

    /**
     * Keyed on the content, not on the URL it was reached through.
     *
     * Every rendition change mints a fresh proxy registration, so the same
     * rendition arrives under a URL it has never been seen under before -
     * keying on that meant re-parsing the tables on every single switch, and
     * re-fetching the moov the first time each new URL appeared.
     */
    private val cache = ConcurrentHashMap<String, Index>()

    /** A moov larger than this is not worth pulling over to index. */
    private const val MAX_MOOV_BYTES = 8L * 1024 * 1024

    /** How much to read when walking the box headers. */
    private const val HEADER_BYTES = 16

    fun cached(contentKey: String): Index? = cache[contentKey]

    /**
     * Reads the sample tables of whatever [url] serves, caching them under
     * [contentKey].
     *
     * [contentKey] identifies the content, so a rendition indexed once stays
     * indexed however many URLs it is later reached under. A null key falls
     * back to the URL, which is correct but caches nothing useful across
     * registrations.
     */
    fun index(
        url: String,
        client: OkHttpClient,
        contentKey: String?,
        // AM (PLAYABLE_ON_THIS_DEVICE): for an upstream url read directly
        // rather than through the proxy, which adds a registration's own.
        headers: Headers? = null,
    ): Index? {
        val key = contentKey ?: url
        cache[key]?.let { return it }
        return try {
            val moov = findMoov(url, client, headers) ?: return null
            val index = parseMoov(moov) ?: return null
            if (index.keyframeTimes.isEmpty()) return null
            cache[key] = index
            logcat(LogPriority.INFO) {
                val times = index.keyframeTimes
                "Mp4Index: $key, ${times.size} keyframes, first gap " +
                    "${if (times.size > 1) times[1] - times[0] else 0.0}s, " +
                    "addressable to ${index.endOffset} bytes over ${index.durationSeconds}s"
            }
            index
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Mp4Index: could not index $key" }
            null
        }
    }

    /** Walks the top level boxes and returns the moov's bytes. */
    private fun findMoov(url: String, client: OkHttpClient, headers: Headers?): ByteArray? {
        var offset = 0L
        while (true) {
            val header = fetch(url, offset, offset + HEADER_BYTES - 1, client, headers) ?: return null
            if (header.size < 8) return null
            var size = readU32(header, 0)
            var headerSize = 8L
            if (size == 1L) {
                if (header.size < 16) return null
                size = readU64(header, 8)
                headerSize = 16L
            }
            if (size < headerSize) return null
            val type = String(header, 4, 4, Charsets.US_ASCII)
            if (type == "moov") {
                val body = size - headerSize
                if (body <= 0 || body > MAX_MOOV_BYTES) return null
                return fetch(url, offset + headerSize, offset + size - 1, client, headers)
            }
            offset += size
        }
    }

    /**
     * Finds the first video track in [moov] and turns its sample tables into
     * keyframe times and the byte offsets that go with them.
     */
    private fun parseMoov(moov: ByteArray): Index? {
        for (trak in children(moov, 0, moov.size, "trak")) {
            val mdia = children(moov, trak.first, trak.second, "mdia").firstOrNull() ?: continue

            val hdlr = children(moov, mdia.first, mdia.second, "hdlr").firstOrNull() ?: continue
            // handler type sits 8 bytes past the box body's start
            if (hdlr.second - hdlr.first < 12) continue
            if (String(moov, hdlr.first + 8, 4, Charsets.US_ASCII) != "vide") continue

            val mdhd = children(moov, mdia.first, mdia.second, "mdhd").firstOrNull() ?: continue
            val version = moov[mdhd.first].toInt() and 0xFF
            val timescale = if (version == 1) {
                readU32(moov, mdhd.first + 20)
            } else {
                readU32(moov, mdhd.first + 12)
            }
            if (timescale <= 0) continue

            val minf = children(moov, mdia.first, mdia.second, "minf").firstOrNull() ?: continue
            val stbl = children(moov, minf.first, minf.second, "stbl").firstOrNull() ?: continue
            val stts = children(moov, stbl.first, stbl.second, "stts").firstOrNull() ?: continue

            val sizes = sampleSizes(moov, stbl) ?: continue
            val offsets = sampleOffsets(moov, stbl, sizes) ?: continue
            val endOffset = if (sizes.isEmpty()) {
                0L
            } else {
                offsets[sizes.size - 1] + sizes[sizes.size - 1]
            }
            // AM (ADAPTIVE_TIMELINE_COST): read here rather than from mpv's
            // duration, because a span is measured against this rendition's own
            // table and the two can disagree by a frame at the tail.
            val durationSeconds = trackSeconds(moov, stts, timescale)
            // AM (PLAYABLE_ON_THIS_DEVICE)
            val format = formatOf(moov, stbl, stts, durationSeconds)

            // No stss means every sample is a sync sample, so the first one is
            // the only honest answer to "where may I cut" - which is to say the
            // caller should not move the boundary at all.
            val stss = children(moov, stbl.first, stbl.second, "stss").firstOrNull()
                ?: return Index(DoubleArray(0), LongArray(0), endOffset, durationSeconds, format)

            return keyframes(moov, stts, stss, timescale, offsets, endOffset, durationSeconds, format)
        }
        return null
    }

    /**
     * Decode times and file offsets of the samples [stss] names.
     *
     * Decode time rather than presentation time: a `ctts` offset can put them a
     * few frames apart, which does not matter for choosing where to cut, and
     * reading `ctts` would double the size of what has to be fetched.
     */
    private fun keyframes(
        moov: ByteArray,
        stts: Pair<Int, Int>,
        stss: Pair<Int, Int>,
        timescale: Long,
        offsets: LongArray,
        endOffset: Long,
        durationSeconds: Double,
        format: StreamFormat?,
    ): Index {
        val syncCount = readU32(moov, stss.first + 4).toInt()
        if (syncCount <= 0) return Index(DoubleArray(0), LongArray(0), endOffset, durationSeconds, format)

        val entryCount = readU32(moov, stts.first + 4).toInt()
        val times = DoubleArray(syncCount)
        val bytes = LongArray(syncCount)

        // Walk the sample numbers and the duration runs together; both are
        // ascending, so one pass over each is enough.
        var run = 0
        var runFirstSample = 1L
        var runStartTicks = 0L
        var runCount = if (entryCount > 0) readU32(moov, stts.first + 8) else 0L
        var runDelta = if (entryCount > 0) readU32(moov, stts.first + 12) else 0L

        var kept = 0
        for (n in 0 until syncCount) {
            val sample = readU32(moov, stss.first + 8 + n * 4)
            while (run < entryCount - 1 && sample >= runFirstSample + runCount) {
                runStartTicks += runCount * runDelta
                runFirstSample += runCount
                run++
                runCount = readU32(moov, stts.first + 8 + run * 8)
                runDelta = readU32(moov, stts.first + 12 + run * 8)
            }
            // stss is one-based; a sample it names that the offset tables do not
            // cover is a malformed file, and dropping the entry is better than
            // reporting a byte offset of zero for it.
            val offset = offsets.getOrNull((sample - 1).toInt()) ?: continue
            times[kept] = (runStartTicks + (sample - runFirstSample) * runDelta).toDouble() / timescale
            bytes[kept] = offset
            kept++
        }
        return Index(times.copyOf(kept), bytes.copyOf(kept), endOffset, durationSeconds, format)
    }

    // AM (PLAYABLE_ON_THIS_DEVICE) -->
    /**
     * The video track's codec, frame size and average frame rate.
     *
     * The codec is the first `stsd` sample entry's type and the frame size is
     * that visual sample entry's own width and height - the coded frame the
     * decoder is configured for, not `tkhd`'s display size, which a pixel
     * aspect or a rotation can make differ from it. The rate is the sample
     * count over the track's length, from the same `stts` the keyframe times
     * are read from: an average, which for the variable-rate file is below its
     * peak, but the decoder's limits are stated as sustained rates too.
     */
    private fun formatOf(
        moov: ByteArray,
        stbl: Pair<Int, Int>,
        stts: Pair<Int, Int>,
        durationSeconds: Double,
    ): StreamFormat? {
        val stsd = children(moov, stbl.first, stbl.second, "stsd").firstOrNull() ?: return null
        // version/flags and entry_count, then the first entry's size and type,
        // then the visual sample entry's 24 bytes of reserved and predefined
        // fields before width and height.
        val entry = stsd.first + 8
        if (entry + 36 > stsd.second) return null
        val fourcc = String(moov, entry + 4, 4, Charsets.US_ASCII)
        val width = readU16(moov, entry + 32)
        val height = readU16(moov, entry + 34)
        if (height <= 0) return null

        val entryCount = readU32(moov, stts.first + 4).toInt()
        val rate = if (entryCount > 0 && stts.first + 8L + entryCount.toLong() * 8 <= stts.second &&
            durationSeconds > 0.0
        ) {
            var samples = 0L
            for (n in 0 until entryCount) samples += readU32(moov, stts.first + 8 + n * 8)
            samples / durationSeconds
        } else {
            null
        }
        return StreamFormat(
            mime = StreamFormat.mimeOfFourcc(fourcc),
            width = width.takeIf { it > 0 },
            height = height,
            frameRate = rate,
        )
    }

    private fun readU16(buf: ByteArray, at: Int): Int =
        ((buf[at].toInt() and 0xFF) shl 8) or (buf[at + 1].toInt() and 0xFF)
    // <-- AM (PLAYABLE_ON_THIS_DEVICE)

    // AM (ADAPTIVE_TIMELINE_COST) -->
    /**
     * The track's own length, summed from the `stts` duration runs.
     *
     * [Index.costOf] needs a time to put against [Index.endOffset] when a span
     * runs past the last keyframe, and `stts` is where that number already is -
     * the same table the keyframe times themselves are built from, so the two
     * cannot drift apart.
     */
    private fun trackSeconds(moov: ByteArray, stts: Pair<Int, Int>, timescale: Long): Double {
        val entryCount = readU32(moov, stts.first + 4).toInt()
        if (entryCount <= 0) return 0.0
        if (stts.first + 8L + entryCount.toLong() * 8 > stts.second) return 0.0
        var ticks = 0L
        for (n in 0 until entryCount) {
            val count = readU32(moov, stts.first + 8 + n * 8)
            val delta = readU32(moov, stts.first + 12 + n * 8)
            ticks += count * delta
        }
        return ticks.toDouble() / timescale
    }
    // <-- AM (ADAPTIVE_TIMELINE_COST)

    /** Every sample's size in bytes, from `stsz` or the packed `stz2`. */
    private fun sampleSizes(moov: ByteArray, stbl: Pair<Int, Int>): LongArray? {
        children(moov, stbl.first, stbl.second, "stsz").firstOrNull()?.let { stsz ->
            val uniform = readU32(moov, stsz.first + 4)
            val count = readU32(moov, stsz.first + 8)
            if (count <= 0 || count > Int.MAX_VALUE) return null
            val sizes = LongArray(count.toInt())
            if (uniform > 0) {
                sizes.fill(uniform)
                return sizes
            }
            if (stsz.first + 12L + count * 4 > stsz.second) return null
            for (n in sizes.indices) {
                sizes[n] = readU32(moov, stsz.first + 12 + n * 4)
            }
            return sizes
        }

        // stz2 packs the same numbers into 4, 8 or 16 bit fields.
        val stz2 = children(moov, stbl.first, stbl.second, "stz2").firstOrNull() ?: return null
        val fieldBits = moov[stz2.first + 7].toInt() and 0xFF
        val count = readU32(moov, stz2.first + 8)
        if (count <= 0 || count > Int.MAX_VALUE) return null
        val at = stz2.first + 12
        val bytesNeeded = when (fieldBits) {
            4 -> (count + 1) / 2
            8 -> count
            16 -> count * 2
            else -> return null
        }
        if (at + bytesNeeded > stz2.second) return null

        val sizes = LongArray(count.toInt())
        for (n in sizes.indices) {
            sizes[n] = when (fieldBits) {
                4 -> {
                    val byte = moov[at + n / 2].toInt() and 0xFF
                    (if (n % 2 == 0) byte shr 4 else byte and 0x0F).toLong()
                }
                8 -> (moov[at + n].toInt() and 0xFF).toLong()
                else -> ((moov[at + n * 2].toLong() and 0xFF) shl 8) or
                    (moov[at + n * 2 + 1].toLong() and 0xFF)
            }
        }
        return sizes
    }

    /**
     * Where each sample starts, from `stsc` and `stco`/`co64`.
     *
     * `stsc` says how many samples each run of chunks holds and `stco` says
     * where each chunk begins; samples inside a chunk are contiguous, so their
     * offsets are the chunk's base plus the sizes of the samples before them.
     */
    private fun sampleOffsets(
        moov: ByteArray,
        stbl: Pair<Int, Int>,
        sizes: LongArray,
    ): LongArray? {
        val stsc = children(moov, stbl.first, stbl.second, "stsc").firstOrNull() ?: return null

        val co64 = children(moov, stbl.first, stbl.second, "co64").firstOrNull()
        val stco = co64 ?: children(moov, stbl.first, stbl.second, "stco").firstOrNull() ?: return null
        val wide = co64 != null
        val chunkCount = readU32(moov, stco.first + 4).toInt()
        if (chunkCount <= 0) return null
        val chunkWidth = if (wide) 8 else 4
        if (stco.first + 8L + chunkCount.toLong() * chunkWidth > stco.second) return null

        val runs = readU32(moov, stsc.first + 4).toInt()
        if (runs <= 0) return null
        if (stsc.first + 8L + runs.toLong() * 12 > stsc.second) return null

        val offsets = LongArray(sizes.size)
        var sample = 0
        var run = 0
        var chunk = 1

        while (sample < sizes.size && chunk <= chunkCount) {
            // The run a chunk belongs to is the last one whose first_chunk is
            // not past it; runs are ascending and every chunk after the last
            // run's first_chunk belongs to that run.
            while (run < runs - 1 && chunk >= readU32(moov, stsc.first + 8 + (run + 1) * 12)) {
                run++
            }
            val perChunk = readU32(moov, stsc.first + 12 + run * 12).toInt()
            if (perChunk <= 0) return null

            var at = if (wide) {
                readU64(moov, stco.first + 8 + (chunk - 1) * 8)
            } else {
                readU32(moov, stco.first + 8 + (chunk - 1) * 4)
            }
            for (n in 0 until perChunk) {
                if (sample >= sizes.size) break
                offsets[sample] = at
                at += sizes[sample]
                sample++
            }
            chunk++
        }
        // A track whose tables do not reach its own sample count is malformed;
        // the offsets past that point would all read as zero.
        return if (sample < sizes.size) null else offsets
    }

    /** Body ranges of every [type] box directly inside the given range. */
    private fun children(buf: ByteArray, from: Int, to: Int, type: String): List<Pair<Int, Int>> {
        val found = mutableListOf<Pair<Int, Int>>()
        var at = from
        while (at + 8 <= to) {
            var size = readU32(buf, at)
            var headerSize = 8
            if (size == 1L) {
                if (at + 16 > to) break
                size = readU64(buf, at + 8)
                headerSize = 16
            }
            if (size < headerSize) break
            val end = at + size.toInt()
            if (end > to) break
            if (String(buf, at + 4, 4, Charsets.US_ASCII) == type) {
                found.add(Pair(at + headerSize, end))
            }
            at = end
        }
        return found
    }

    private fun fetch(url: String, from: Long, to: Long, client: OkHttpClient, headers: Headers?): ByteArray? {
        val builder = Request.Builder().url(url)
        if (headers != null) builder.headers(headers)
        val request = builder
            .header("Range", "bytes=$from-$to")
            .build()
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) null else response.body.bytes()
        }
    }

    private fun readU32(buf: ByteArray, at: Int): Long =
        ((buf[at].toLong() and 0xFF) shl 24) or
            ((buf[at + 1].toLong() and 0xFF) shl 16) or
            ((buf[at + 2].toLong() and 0xFF) shl 8) or
            (buf[at + 3].toLong() and 0xFF)

    private fun readU64(buf: ByteArray, at: Int): Long =
        (readU32(buf, at) shl 32) or readU32(buf, at + 4)
}
