package eu.kanade.tachiyomi.data.media

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import logcat.LogPriority
import okhttp3.OkHttpClient
import tachiyomi.core.common.util.system.logcat

// AM (ADAPTIVE_TIMELINE) -->
/**
 * One episode playing as a timeline whose video part can be replaced underneath
 * the decoder, and the one implementation of that replacement.
 *
 * AM (ONE_QUALITY_HANDOVER): this was PlayerViewModel's, and the feed could not
 * reach it - so a card changed quality by reloading the file at the position it
 * had got to, which is the same operation done worse: a visible stop, the
 * buffer thrown away, and the new rendition fetched cold from the playhead. Two
 * ways to do one thing, one of them strictly worse. The mechanism is here now
 * and both surfaces drive it.
 *
 * Deliberately not the prepared-instance handover the player falls back to.
 * That one needs a second video decoder for the length of the switch, and the
 * feed holds ScrollerPlayerPool.CAPACITY cards open against a MediaCodec
 * ceiling - a seventh decoder is not there to borrow. Replacing the tail needs
 * none: the parts are separate demuxers feeding the one decoder, so a boundary
 * is a change of codec parameters on a stream that is already playing.
 *
 * Nothing here knows what a rendition is, how one is chosen, or how its url
 * came to exist. It is handed a url that already plays and told where the
 * change may start; registering that url, and deciding it was worth asking for,
 * belong to whoever owns those questions.
 *
 * [property] reads an mpv property, [command] runs an mpv command and
 * [positionSeconds] is where playback has got to - the three things this needs
 * from an instance it deliberately does not hold.
 *
 * <-- AM (ADAPTIVE_TIMELINE)
 */
class TimelineTail(
    private val property: (String) -> Double?,
    private val command: (List<String>) -> Unit,
    private val positionSeconds: () -> Double?,
    private val scope: CoroutineScope,
    private val client: OkHttpClient,
    // AM (SCROLLER_PINNED_AUDIO): no par to choose any more. Both surfaces load
    // RenditionTimeline.edlUrl, with the audio pinned to a par of its own, so
    // the tail replaced is always the video par's.
) {

    /**
     * The parts as mpv was last told them: start time and the url that plays
     * from it, ascending.
     *
     * Public because holding a buffer ahead of the reader has to know which
     * rendition covers the seconds it is about to fetch. While a change is
     * pending that is two different files - the one being read now, up to the
     * boundary, and the one taking over after it.
     */
    @Volatile
    var parts: List<Pair<Double, String>> = emptyList()
        private set

    /** The switch point most recently placed, so a later switch can respect it. */
    var boundary: Double? = null
        private set

    /** True while the loaded file is a timeline whose tail can be replaced. */
    var isActive: Boolean = false
        private set

    /** Records the timeline mpv has just been told to load. */
    fun begin(videoUrl: String) {
        isActive = true
        boundary = null
        parts = listOf(0.0 to videoUrl)
    }

    /** Forgets it, for a load that is not a timeline or a player going away. */
    fun reset() {
        isActive = false
        parts = emptyList()
        boundary = null
    }

    /**
     * Switches the playing timeline to [url] without reloading anything.
     *
     * The switch point is the end of what is loaded, no nearer than
     * [leadSeconds] past the reader: the bytes already fetched play out at the
     * quality they were fetched at, and the new rendition takes over where they
     * run out. That is the same rule in both directions, and it is why nothing
     * has to be thrown away or waited for.
     *
     * Returns false only when this load is not a timeline at all, which is the
     * one case where the caller should fall back to reloading. A timeline that
     * cannot carry out the switch returns true regardless: a reload drops
     * everything buffered and re-fetches from the new position, which is worse
     * than the switch simply not happening, and it is what made a failed switch
     * look like the timeline throwing away loaded data.
     */
    fun replace(url: String, leadSeconds: Double = MIN_LEAD_SECONDS): Boolean {
        if (!isActive) {
            logcat(LogPriority.INFO) { "AdaptiveTimeline: not a timeline load, falling back" }
            return false
        }

        // Past the end of the loaded bytes, so what is loaded keeps playing at
        // the quality it was loaded at and keeps growing until the boundary -
        // see MIN_LEAD_SECONDS, and the caller's own lead for why a switch may
        // be placed further out than that minimum.
        val position = positionSeconds() ?: 0.0
        val cacheEnd = property("demuxer-cache-time")?.takeIf { it > position }
        // Only still committed if the reader has not already passed it. The
        // playhead is the wrong test: the reader runs ahead of it, and a
        // boundary it has already crossed belongs to the part now being read,
        // so reusing it would cut that part at its own start and leave nothing
        // in it.
        val committed = boundary?.takeIf { it > maxOf(position, cacheEnd ?: position) }
        val fresh = (cacheEnd ?: position) + leadSeconds

        val reason: String
        var from: Double
        if (committed == null) {
            from = fresh
            reason = "nothing pending, placed past the loaded bytes"
        } else if (fresh < committed) {
            // The pending boundary is further out than this switch needs to go,
            // and nothing has been watched from it, so it is dropped and the
            // new rendition applies sooner.
            from = fresh
            reason = "moved earlier from $committed, which was ${committed - position}s out"
        } else {
            // A boundary can never usefully move later: the rendition queued at
            // the pending one is a choice that has since been changed, so
            // appending after it would play a stretch of something nobody wants
            // and delay what they asked for. Taking the boundary over replaces
            // that tail instead - the pending rendition never plays at all.
            //
            // Always reachable: committed is only committed while it is ahead of
            // the reader, so replacing the tail from it cuts nothing that has
            // been read.
            from = committed
            reason = "took over the pending boundary at $committed, " +
                "dropping the rendition queued there"
        }

        // Never leave a part too short to hold a keyframe. Only applies when a
        // part is being appended after an existing boundary; taking one over
        // replaces that part rather than following it, so there is no short
        // part to create.
        val previous = parts.lastOrNull()?.first
        if (previous != null && previous < from && from - previous < MIN_PART_SECONDS) {
            from = previous + MIN_PART_SECONDS
        }

        val duration = property("duration") ?: 0.0

        logcat(LogPriority.INFO) {
            "AdaptiveTimeline: replacing tail at $from - $reason " +
                "(position $position, loaded to ${cacheEnd ?: -1.0}) of $duration"
        }
        // Recorded before the work below as well as after it, so a second
        // switch arriving while this one is still resolving sees a boundary
        // close to the one that is about to be set rather than a stale one.
        boundary = from

        // Snap the boundary onto a keyframe of the rendition being switched
        // to, so the incoming part begins with a frame that stands on its own
        // instead of one the decoder has to run up to from an earlier
        // keyframe, discarding frames at the moment of the handover.
        //
        // Off the player's thread: every rendition is indexed when the timeline
        // is set up, so this is normally a map lookup, but a rendition that
        // arrived late still has a moov to read and that is a fetch.
        scope.launch(Dispatchers.IO) {
            val index = Mp4Index.index(
                url = url,
                client = client,
                contentKey = MediaProxyServer.contentKeyOf(url),
            )

            // Against the reader as it is now, not as it was when the boundary
            // was worked out: indexing a rendition for the first time is a
            // fetch, and the reader keeps moving through it. mpv would apply
            // this floor itself, but it would apply it after the snap - moving
            // the boundary off its keyframe and leaving a fragment of the
            // rendition being replaced.
            val readerNow = property("demuxer-cache-time") ?: cacheEnd ?: position
            val floored = maxOf(from, readerNow + MPV_MIN_PART_SECONDS + COMMAND_SLACK)
            if (floored > from) {
                logcat(LogPriority.INFO) {
                    "AdaptiveTimeline: held $from off the reader at $readerNow, now $floored"
                }
            }

            // AM (ADAPTIVE_QUALITY_PART_FLOOR) -->
            // The minimum part length again, now that the boundary is where it
            // is actually going to be.
            //
            // It was applied above to `from`, before the two steps that are
            // free to move the boundary later - the floor against the reader
            // and the snap onto a keyframe. Both move it forward, and moving
            // it forward past the previous boundary is what makes this
            // necessary: a switch that took over the pending boundary skipped
            // the length check on the grounds that it replaces that part
            // rather than following it, which stops being true the moment the
            // reader floor pushes the boundary beyond it. The takeover becomes
            // an append, and the part left behind is as short as the distance
            // the floor moved - two seconds, against a six second minimum,
            // with nothing left to catch it.
            //
            // Read fresh rather than reusing `previous`: an earlier switch's
            // own boundary is recorded at the end of this block, so a rapid
            // sequence of switches is exactly when the value from before the
            // suspension point is stale.
            //
            // The part this boundary truncates is the last one that starts
            // before it, which is not always the last one there is. A switch
            // can place its boundary EARLIER than a pending one - that is the
            // "moved earlier from" branch above, taken whenever the loaded
            // bytes now end sooner than the boundary already queued - and then
            // the pending part is dropped and the part being cut is the one
            // before it. Measuring against the last part in the list instead
            // compared the new boundary with a start that sits after it, found
            // it smaller, and concluded there was nothing to protect: six
            // second parts came out five seconds long.
            val previousNow = parts.lastOrNull { it.first < floored }?.first
            val target = if (previousNow != null &&
                floored - previousNow < MIN_PART_SECONDS
            ) {
                logcat(LogPriority.INFO) {
                    "AdaptiveTimeline: $floored would leave a " +
                        "${floored - previousNow}s part after $previousNow, " +
                        "holding it to ${previousNow + MIN_PART_SECONDS}"
                }
                previousNow + MIN_PART_SECONDS
            } else {
                floored
            }
            // <-- AM (ADAPTIVE_QUALITY_PART_FLOOR)

            val snapped = index
                ?.keyframeAtOrAfter(target)
                ?.takeIf { it > target && it - target < MIN_LEAD_SECONDS }
            if (snapped != null) {
                logcat(LogPriority.INFO) {
                    "AdaptiveTimeline: snapped $target to keyframe $snapped"
                }
            }
            val placed = snapped ?: target
            boundary = placed

            // What mpv is about to be told, so the thing holding the buffer
            // knows which rendition covers which seconds. The tail goes with
            // the parts it replaces.
            // AM (SWITCH_STOPS_OUTGOING_FETCH): the outgoing rendition's
            // ahead-fetch was asked for the whole depth past the reader, and
            // nothing told it the rendition now stops at [placed]: it kept
            // streaming that rendition for seconds that will never play - at 4K,
            // the bandwidth the incoming rendition needed. Stopped here; the next
            // hold asks it again only up to the boundary, and what is already
            // held is kept.
            parts.lastOrNull()?.second
                ?.takeIf { it != url }
                ?.let { MediaProxyServer.cancelFetchAhead(it) }
            parts = parts.filter { it.first < placed } + (placed to url)

            // The bytes the incoming rendition is about to be read from, pulled
            // down before the handover rather than at it. mpv opens the
            // replacement part and seeks it to the boundary, but it reads
            // nothing from it until the boundary arrives - so left alone, the
            // first read of the new rendition is a cold network fetch at the
            // one instant the buffer is no longer being topped up.
            if (index != null) {
                val range = index.byteRangeFor(placed, placed + AHEAD_SECONDS)
                if (range != null) {
                    logcat(LogPriority.INFO) {
                        "AdaptiveTimeline: fetching ahead ${range.last - range.first + 1} bytes " +
                            "for $placed-${placed + AHEAD_SECONDS}"
                    }
                    MediaProxyServer.fetchAhead(url, range.first, range.last)
                }
            }

            command(
                listOf(
                    "timeline-replace-tail",
                    RenditionTimeline.VIDEO_PAR.toString(),
                    placed.toString(),
                    url,
                    duration.toString(),
                ),
            )
        }

        return true
    }

    /**
     * How many seconds past [reader] the proxy is holding, across parts, or
     * null when the tables needed to measure it are not there.
     *
     * Walks the parts, because a switch is pending whenever two renditions
     * cover the span ahead and each half is held in its own file. Stops at the
     * first stretch that is not held: what is behind a hole does not protect a
     * reader that has to get through the hole first.
     */
    fun heldAheadSeconds(reader: Double): Double? {
        var measured = false
        var at = reader
        var total = 0.0

        for ((n, part) in parts.withIndex()) {
            val partEnd = parts.getOrNull(n + 1)?.first ?: Double.MAX_VALUE
            if (partEnd <= at) continue
            val from = maxOf(at, part.first)

            val index = MediaProxyServer.contentKeyOf(part.second)
                ?.let { Mp4Index.cached(it) }
                ?: break
            val offset = index.offsetAt(from) ?: break
            val heldTo = index.timeAtOffset(offset + MediaProxyServer.heldBytesFrom(part.second, offset))
                ?: break
            measured = true
            if (heldTo <= from) break

            val reached = minOf(heldTo, partEnd)
            total += reached - from
            if (reached < partEnd) break
            at = partEnd
        }
        return if (measured) total else null
    }

    /**
     * Has the proxy hold [from]..[to] of the timeline, part by part.
     *
     * A span that crosses a switch point spans two files, and each half has to
     * be asked for against its own rendition's tables - the same second is a
     * different byte offset in each.
     */
    fun holdAhead(from: Double, to: Double) {
        for ((n, part) in parts.withIndex()) {
            val partStart = part.first
            val partEnd = parts.getOrNull(n + 1)?.first ?: Double.MAX_VALUE
            val spanFrom = maxOf(from, partStart)
            val spanTo = minOf(to, partEnd)
            if (spanTo <= spanFrom) continue

            val index = Mp4Index.cached(MediaProxyServer.contentKeyOf(part.second) ?: continue)
                ?: continue
            val range = index.byteRangeFor(spanFrom, spanTo) ?: continue
            MediaProxyServer.fetchAhead(part.second, range.first, range.last)
        }
    }

    companion object {
        /**
         * The closest a boundary is ever placed, in seconds past the reader.
         *
         * Not at the end of the buffer: there the reader stops pulling the old
         * rendition the moment the switch is queued, and mpv opens the
         * replacement part lazily - when it reaches the boundary. The connect
         * and seek for the new source then run while the only thing left to
         * play is a buffer that is no longer being topped up, and it drains.
         * Ahead of the buffer, the old rendition keeps filling right up to the
         * boundary and the new source opens with everything from the playhead
         * to it still in hand. A switch may be placed further out than this
         * when its own prefetch needs longer to arrive.
         */
        const val MIN_LEAD_SECONDS = 4.0

        /**
         * How much of the timeline mpv is allowed to hold, in seconds, while
         * the depth lives on local storage instead.
         *
         * A boundary cannot be placed inside bytes mpv has already read, so a
         * deep mpv cache put every switch point a whole buffer away. The depth
         * is not given up, it is moved: MediaProxyServer.fetchAhead holds the
         * viewer's own buffer on disk and mpv reads its few seconds from there
         * over loopback.
         */
        const val MPV_CACHE_SECONDS = 6.0

        /**
         * The floor mpv puts under a part it creates, mirrored here.
         *
         * demux_timeline's MIN_PART_LENGTH keeps a replacement boundary at
         * least this far past the reader, so a boundary asked for any closer
         * comes back moved - off the keyframe it was snapped to, and leaving a
         * sliver of the rendition that was supposed to be dropped.
         */
        const val MPV_MIN_PART_SECONDS = 2.0

        /**
         * Shortest part a switch may create, in seconds.
         *
         * A part shorter than the rendition's keyframe interval can contain no
         * keyframe at all, and a part with nothing decodable in it is the
         * corrupt stretch you get from switching rapidly. Redundant exactly
         * when the keyframe snap below succeeds, which needs an index and a
         * keyframe within a lead of the floored boundary; where either is
         * missing this is all that stands between the switch and a part with no
         * keyframe in it.
         */
        const val MIN_PART_SECONDS = 6.0

        /**
         * How many seconds of the incoming rendition are fetched to local
         * storage before the handover, starting at the switch point.
         *
         * Enough that the decoder has somewhere to read from while the new
         * source's own reads catch up, and no more: these bytes are fetched in
         * competition with the rendition still playing.
         */
        const val AHEAD_SECONDS = 8.0

        /**
         * Slack over mpv's own minimum part length, for the time between
         * reading where the reader is and mpv acting on the command.
         */
        const val COMMAND_SLACK = 0.5
    }
}
