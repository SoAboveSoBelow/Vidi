package eu.kanade.tachiyomi.data.media

import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat

/**
 * AM (A_A_ADAPTS_ON_EVERY_SURFACE) -->
 *
 * Decides when a live timeline should change rendition, and to which.
 *
 * This was private to PlayerViewModel, which meant the feed could switch
 * quality - the handover is [TimelineTail], which both surfaces drive - and
 * could not decide to. A card played whatever it was given until somebody
 * opened the sheet and said otherwise, on a surface whose whole point is that
 * nobody is holding it.
 *
 * Nothing in here knows what a Video is, or a hoster, or a card. A rendition is
 * a [Candidate]: a content key to price against, a height, and a place in the
 * one quality order there is. [payload] is whatever the surface needs to hand
 * back to itself when a switch is called for, and [apply] is that surface's own
 * handover - loadVideo on the player, setQuality on the feed - which is the
 * piece that genuinely differs and the only piece that does.
 */
class AdaptiveQuality<T>(
    private val tail: TimelineTail,
    /** The depth the viewer asked to hold, which every threshold is a fraction of. */
    private val bufferDepthSeconds: () -> Double,
    /** Whether the viewer has asked for this to happen at all. */
    private val isEnabled: () -> Boolean,
    /** The surface's own seamless handover, at the lead the boundary was placed at. */
    private val apply: suspend (Candidate<T>, Double) -> Unit,
    /**
     * AM (USABLE_QUALITY): the tallest rendition worth playing on this device
     * right now, or null where nothing limits it - PlayableRenditions
     * .ceilingHeight. Asked on every poll, because what it depends on moves:
     * the surface (picture-in-picture), the device's measured pace, and its
     * thermal state.
     */
    private val ceilingHeight: () -> Int? = { null },
) {

    /**
     * One rendition a selection may choose between.
     *
     * [rank] is where it sits in the one quality order, counting from the best
     * at zero - RenditionTimeline.orderedByQuality, the order the quality sheet
     * draws, so "better" here and "higher up the sheet" are the same statement
     * rather than two that can disagree.
     */
    class Candidate<T>(
        val contentKey: String,
        val height: Int,
        val rank: Int,
        /** What to call it in a log line. */
        val name: String,
        val payload: T,
    )

    /**
     * Every rendition a selection may choose between, best first, and only
     * those whose tables were actually read.
     *
     * A rendition that could not be indexed is left out rather than carried as
     * an unpriceable candidate: there is no honest cost for it, and a selection
     * that cannot price a rendition must not reach for it.
     *
     * Volatile and settable because indexing publishes after each rendition
     * rather than at the end, so a selection made while indexing is still
     * running chooses among what is ready instead of among nothing.
     */
    @Volatile
    var candidates: List<Candidate<T>> = emptyList()

    /** The last thing said about a switch, so a standing state is said once. */
    private var note: String? = null

    fun reset() {
        candidates = emptyList()
        note = null
    }

    /**
     * The best rendition the measured rate can carry from [from] onwards, or
     * null when nothing measured says it can carry any of them.
     *
     * This answers what the connection supports and nothing else. It does not
     * decide whether to act on the answer - a rendition worth switching to is
     * not the same as a switch worth making, and the buffer thresholds and the
     * deadline test are what stand between the two.
     *
     * Taken in the order [candidates] is already in, which is the one quality
     * order there is: the same function and the same evidence the quality sheet
     * draws with. It ranked by height once, and then briefly by a mean measured
     * off each rendition's own tables - a better number and still the wrong
     * thing to be, because it gave this decision a private order the sheet
     * could not see, so the two could rank one pair of renditions opposite ways
     * and an up-switch here would have been a down-switch in the list the
     * viewer was looking at.
     */
    fun supported(from: Double): Candidate<T>? {
        // AM (USABLE_QUALITY): nothing above what is worth playing here, which
        // the connection may well be able to carry and the device not.
        val ceiling = ceilingHeight()
        val priceable = candidates.filter { ceiling == null || it.height <= ceiling }
        if (priceable.isEmpty()) return null

        // The rate of the registration that is actually being served, which is
        // the part now playing. Every rendition of one title comes off one host
        // in the ordinary case, so this is the rate the incoming one will see as
        // well - and where it is not, the proxy has no sample for that host and
        // says so.
        val servingUrl = tail.parts.lastOrNull()?.second ?: return null
        val rate = MediaProxyServer.servedBytesPerSecond(
            proxyUrl = servingUrl,
            connections = RATE_CONNECTIONS,
            maxAgeNanos = RATE_ANY_AGE,
        ) ?: return null
        val budget = rate * BANDWIDTH_FRACTION

        // The span the proxy is asked to hold ahead of the reader, which is the
        // horizon a selection has to hold over: a rendition the connection can
        // carry across exactly that much is one whose buffer can be kept full.
        // Floored at the switch's own fetch, so a viewer who has set a very
        // shallow buffer is still priced over more than a keyframe or two.
        val window = maxOf(bufferDepthSeconds(), TimelineTail.AHEAD_SECONDS)

        var cheapest: Candidate<T>? = null
        var cheapestCost = Long.MAX_VALUE
        for (candidate in priceable) {
            val cost = Mp4Index.cached(candidate.contentKey)
                ?.costOf(from, from + window)
                ?: continue
            if (cost.bytesPerSecond <= budget) return candidate
            if (cost.bytesPerSecond < cheapestCost) {
                cheapest = candidate
                cheapestCost = cost.bytesPerSecond
            }
        }
        return cheapest
    }

    /**
     * The furthest out a switch boundary may be placed, in seconds past the
     * reader.
     *
     * The end of the span held on local storage, because that is what a
     * boundary has to sit inside to have anything fetched towards it - and never
     * nearer than the minimum lead, for a viewer whose buffer is shallower than
     * that.
     */
    private fun maxLeadSeconds(): Double = maxOf(bufferDepthSeconds(), TimelineTail.MIN_LEAD_SECONDS)

    /**
     * The lead a switch to [wanted] has to be placed at for its first seconds
     * to be there when the reader arrives, or null where no placement inside
     * the buffer would be.
     *
     * Priced rather than judged. This asked whether the incoming rendition's
     * first seconds would arrive inside a FIXED four-second lead and answered
     * yes or no - and the answer was no, because at one connection's share of
     * the measured rate those bytes take longer than four seconds for anything
     * worth switching up to. Selection admitted a rendition at one and a half
     * times its bitrate while this demanded five and a half, so the two never
     * agreed and the quality never climbed. Where the boundary goes is the
     * answer, not whether a particular boundary works.
     */
    private fun leadFor(wanted: Candidate<T>, reader: Double): Double? {
        val servingUrl = tail.parts.lastOrNull()?.second ?: return null
        val rate = MediaProxyServer.servedBytesPerSecond(
            proxyUrl = servingUrl,
            connections = DEADLINE_CONNECTIONS,
            maxAgeNanos = RATE_ANY_AGE,
        ) ?: return null
        val budget = rate * BANDWIDTH_FRACTION
        if (budget <= 0.0) return null
        val index = Mp4Index.cached(wanted.contentKey) ?: return null

        val cap = maxLeadSeconds()
        var lead = TimelineTail.MIN_LEAD_SECONDS
        repeat(LEAD_PASSES) {
            val boundary = reader + lead
            val cost = index.costOf(boundary, boundary + TimelineTail.AHEAD_SECONDS) ?: return null
            val needed = cost.bytes / budget
            if (needed <= lead) return lead
            if (needed > cap) return null
            lead = needed
        }
        return lead
    }

    /**
     * The rendition to change to now and the lead its boundary needs, or null
     * to stay as we are.
     *
     * [supported] says what the connection can carry; this says whether acting
     * on that is worth the change, and the two thresholds it applies are
     * asymmetric on purpose - the same asymmetry as media3's. Going up on a
     * thin buffer spends bandwidth the buffer needs and risks a stall for a
     * picture nobody asked to be sharper. Going down while the buffer is deep
     * throws away quality to solve a problem the buffer is already solving.
     *
     * As fractions of the viewer's own depth rather than media3's absolute ten
     * and twenty-five seconds. Those are numbers about a particular buffer:
     * media3's load control holds fifty, so they are a fifth of it and a half
     * of it. Carried across as seconds they would be nonsense here - someone
     * holding a twenty-second buffer could never satisfy a twenty-five-second
     * test and so could never down-switch.
     */
    private fun pending(reader: Double): Pair<Candidate<T>, Double>? {
        // The last part, not the part under the reader: the selection as it
        // already stands is whatever the timeline is heading to, and a boundary
        // that has been placed is a decision that has been made. Comparing
        // against what is on screen instead would find the same difference on
        // every poll for as long as the reader took to arrive at the boundary,
        // and issue the same switch again and again - each one taking over the
        // boundary of the last and throwing away the bytes fetched for it.
        val committedKey = MediaProxyServer.contentKeyOf(
            tail.parts.lastOrNull()?.second ?: return null,
        ) ?: return null
        val committed = candidates.firstOrNull { it.contentKey == committedKey } ?: return null

        val wanted = supported(reader + TimelineTail.MIN_LEAD_SECONDS) ?: return null
        if (wanted.contentKey == committed.contentKey) return null

        val held = tail.heldAheadSeconds(reader) ?: return null
        val depth = bufferDepthSeconds()

        // AM (USABLE_QUALITY): what is committed is above what this device can
        // play right now. That is not a connection getting slower, where the
        // bytes already held are worth riding out: every second of them is a
        // second played behind the audio. So it goes at the first boundary
        // there is, whatever the buffer holds.
        val ceiling = ceilingHeight()
        val overCeiling = ceiling != null && committed.height > ceiling

        // Where the boundary has to go for this switch's own prefetch to be
        // there when the reader arrives. Only an up-switch has anything to
        // arrive: a down-switch appends after what is loaded and the bytes
        // already on disk cover the wait.
        //
        // AM (A_DOWN_SWITCH_RIDES_OUT_WHAT_IS_HELD): so it is placed at the end
        // of those bytes, which is what that sentence always said and what the
        // minimum lead it was given did not do. The reader here is mpv's cache
        // end, and since the depth moved to disk that is a few seconds past the
        // playhead rather than the end of what is held - so a boundary at the
        // minimum lead past it cut the held stretch of the warm rendition off,
        // stopped topping it up, and left the reader waiting at the boundary on
        // the first bytes of one nothing had fetched yet. Placed past what is
        // held, the warm rendition plays out what it already has and the
        // incoming one has that long to arrive.
        val lead = if (wanted.rank < committed.rank) {
            leadFor(wanted, reader)
        } else if (overCeiling) {
            TimelineTail.MIN_LEAD_SECONDS
        } else {
            maxOf(held, TimelineTail.MIN_LEAD_SECONDS)
        }

        // Why a wanted switch did not happen is the only thing worth saying
        // here. A switch that does happen says so itself, and a steady state
        // where nothing is wanted is not news. What is hard to diagnose from
        // outside is a rendition the connection supports that never arrives.
        val blocked = when {
            // Up and down are places in the one order rather than a measure of
            // their own. By height these were not even exhaustive: two
            // renditions at one height took neither branch and switched with no
            // buffer test at all. Two places in a list are never equal.
            wanted.rank < committed.rank -> when {
                held < depth * UP_BUFFER_FRACTION ->
                    "buffer is %.1fs of the %.0fs it would take".format(held, depth * UP_BUFFER_FRACTION)
                lead == null ->
                    "its first ${TimelineTail.AHEAD_SECONDS}s would not arrive inside the " +
                        "%.0fs buffer a boundary can be placed in".format(maxLeadSeconds())
                else -> null
            }
            // Nothing to place going down: the bytes already on disk play at
            // the quality they were fetched at, and the new rendition takes
            // over when they run out.
            wanted.rank > committed.rank ->
                "buffer is %.1fs, deep enough to ride it out".format(held)
                    .takeIf { held >= depth * DOWN_BUFFER_FRACTION && !overCeiling }
            // Unreachable: distinct renditions hold distinct places. Kept so
            // the when stays exhaustive over a comparison rather than over the
            // two cases that happen to matter.
            else -> null
        }

        val said = "${wanted.contentKey}/$blocked"
        if (said != note) {
            note = said
            if (blocked != null) {
                logcat(LogPriority.INFO) {
                    "AdaptiveQuality: holding off ${wanted.name}(${wanted.height}) - $blocked"
                }
            }
        }
        if (blocked != null || lead == null) return null
        return wanted to lead
    }

    /**
     * Acts on [pending], if the viewer has asked for that to happen.
     *
     * Through the surface's own handover rather than straight at the timeline.
     * That call is what keeps the rest of the app's idea of the current quality
     * true - the sheet's selection, the hoster state, the resolved-link cache -
     * and a switch that bypassed it would leave the quality sheet naming a
     * rendition that stopped playing minutes ago.
     */
    suspend fun applyPending(reader: Double) {
        if (!isEnabled()) return
        val (wanted, lead) = pending(reader) ?: return
        note = null

        logcat(LogPriority.INFO) {
            "AdaptiveQuality: switching to ${wanted.name}(${wanted.height}) at a %.1fs lead".format(lead)
        }
        apply(wanted, lead)
    }

    companion object {
        /**
         * Fraction of the measured rate a rendition is allowed to need.
         *
         * media3's DEFAULT_BANDWIDTH_FRACTION, unchanged at 0.7, and for the
         * reason it is 0.7 there: the estimate is of what has been delivered,
         * not of what is guaranteed, so a rendition picked to need all of it
         * starves the moment the rate dips.
         */
        const val BANDWIDTH_FRACTION = 0.7

        /**
         * How many connections to the source a sustained rate is asked about.
         *
         * One. The obvious answer is two - the player's read and the ahead-fetch
         * - and it is wrong, because the depth was moved into the proxy: the
         * player reads what it needs off local storage over loopback and opens
         * nothing upstream unless the proxy has fallen behind the reader. In the
         * state this is predicting, one fetcher is pulling bytes and nothing
         * else is.
         */
        const val RATE_CONNECTIONS = 1

        /**
         * How old an estimate a sustained-rate selection will accept: any age.
         *
         * A full buffer fetches nothing, and a link nothing is being pulled over
         * produces no samples, so any expiry at all means the rate reads unknown
         * for exactly as long as the buffer stays healthy - which is the one
         * state in which an up-switch is safe to make.
         */
        const val RATE_ANY_AGE = Long.MAX_VALUE

        /**
         * Buffer below which an up-switch is not worth making, as a fraction of
         * the depth the viewer asked for. media3's ten seconds against fifty.
         */
        const val UP_BUFFER_FRACTION = 0.2

        /**
         * Buffer above which a down-switch is deferred, as the same fraction.
         * media3's twenty-five seconds against that same fifty.
         */
        const val DOWN_BUFFER_FRACTION = 0.5

        /**
         * Connections the lead is priced against.
         *
         * Two, and here the obvious answer is the right one: while a replacement
         * is being fetched the rendition being replaced is still being held
         * ahead, so both are pulling from the same source at once.
         */
        const val DEADLINE_CONNECTIONS = 2

        /**
         * How many times the lead is priced before it is taken as settled.
         *
         * Two: one pass to price the span at the shortest lead there is, and one
         * at the lead that implied.
         */
        const val LEAD_PASSES = 2

        /** How often a live timeline is topped up and asked whether to switch. */
        const val POLL_MS = 2000L

        /** How long speculative rendition indexing waits for playback to settle. */
        const val INDEX_DELAY_MS = 2000L
    }
}
// <-- AM (A_A_ADAPTS_ON_EVERY_SURFACE)
