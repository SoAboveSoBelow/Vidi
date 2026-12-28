package eu.kanade.tachiyomi.data.media

import animiru.domain.player.model.VideoQuality
import animiru.domain.player.service.PlayerPreferences
import eu.kanade.tachiyomi.animesource.model.Video
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
// AM (MANUAL_QUALITY_PINS) -->
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
// <-- AM (MANUAL_QUALITY_PINS)
import kotlinx.coroutines.launch
import logcat.LogPriority
import okhttp3.OkHttpClient
import tachiyomi.core.common.util.system.logcat
import kotlin.coroutines.coroutineContext

// AM (ONE_ADAPTIVE_TIMELINE) -->
/**
 * One rendition of what is playing: the video, and where it sits in the hoster
 * list it came from, which is what both surfaces load a quality by.
 */
class TimelineRendition(
    val video: Video,
    val hosterIndex: Int,
    val videoIndex: Int,
)

/**
 * A playback loaded as a rendition timeline, from setting it up to switching
 * its quality - the whole of it, for the player and the feed alike.
 *
 * The player had this, and the feed had a copy of it: the timeline setup, the
 * pass that reads every rendition's tables, the poll that holds the buffer and
 * asks whether to switch. The copies had already drifted - the feed's index
 * reads were not marked as yielding to playback, and a card whose tables could
 * not be read kept a timeline nothing could fetch for - and the feed never made
 * the handover of its buffer to disk at all. Each drift was a behaviour one
 * surface had and the other did not, for no reason either could give.
 *
 * What a surface supplies is only what genuinely differs between them: how it
 * mints a proxy url for a rendition, how it sets its own mpv cache, and how it
 * applies a switch so that the rest of its idea of the current quality stays
 * true. Everything else is here once.
 *
 * Not thread-confined: [begin] and [replace] are called from whatever context
 * the surface loads in, and the work below runs on the IO dispatcher.
 */
class AdaptiveTimeline(
    private val property: (String) -> Double?,
    private val setProperty: (String, String) -> Unit,
    command: (List<String>) -> Unit,
    private val positionSeconds: () -> Double?,
    private val scope: CoroutineScope,
    private val client: OkHttpClient,
    private val playerPreferences: PlayerPreferences,
    /**
     * A proxy url for [TimelineRendition], under an owner of its own so the
     * parts do not replace one another, or null where it cannot be proxied.
     * `throttled` is true for a registration that exists only to read the
     * rendition's tables, which must yield to what is playing.
     */
    private val register: suspend (rendition: TimelineRendition, throttled: Boolean) -> String?,
    /**
     * Sets the surface's own mpv cache: true once the proxy can hold the depth
     * on disk, so mpv holds only [TimelineTail.MPV_CACHE_SECONDS]; false to
     * give mpv the viewer's whole buffer back.
     */
    private val holdDepthOnDisk: (Boolean) -> Unit,
    /** Whether mpv's reader belongs to this timeline right now. */
    private val isReading: () -> Boolean = { true },
    /** The surface's own switch to [TimelineRendition], at the lead given. */
    switchTo: suspend (TimelineRendition, Double) -> Unit,
) {

    private val tail = TimelineTail(
        property = property,
        command = command,
        positionSeconds = positionSeconds,
        scope = scope,
        client = client,
    )

    private val adaptive = AdaptiveQuality<TimelineRendition>(
        tail = tail,
        bufferDepthSeconds = { playerPreferences.networkBufferSeconds.get().toDouble() },
        // AM (MANUAL_QUALITY_PINS): and not while the viewer has picked one.
        isEnabled = { playerPreferences.videoQuality.get() == VideoQuality.ADAPTIVE && !_pinned.value },
        apply = { candidate, lead -> switchTo(candidate.payload, lead) },
        // AM (USABLE_QUALITY)
        ceilingHeight = { PlayableRenditions.ceilingHeight(renditions) },
    )

    val isActive: Boolean get() = tail.isActive

    /** What is playing and what it could switch to, as of [begin]. */
    private var playing: TimelineRendition? = null
    private var renditions: List<Video> = emptyList()

    // AM (PLANNED_DECIMATION): the rendition behind each url the tail has put
    // in the timeline, which are proxy registrations rather than the videos'
    // own urls.
    private val videoOfUrl = java.util.concurrent.ConcurrentHashMap<String, Video>()

    /**
     * The timeline's parts as the renditions that play them - start and
     * video, ascending - or null while this is not a timeline. What
     * DecimationPlan schedules by.
     */
    fun plannedParts(): List<Pair<Double, Video>>? {
        if (!tail.isActive) return null
        return tail.parts.mapNotNull { (from, url) -> videoOfUrl[url]?.let { from to it } }
            .takeIf { it.isNotEmpty() }
    }

    // AM (MANUAL_QUALITY_PINS) -->
    /**
     * Whether the viewer has picked a quality by hand for what is playing, so
     * nothing here switches away from it.
     *
     * Media3's model, which is the reference here: a quality picked in its
     * track selection dialog is an override that turns adaptation off for that
     * track group until "Auto" is picked again, and a new media item - whose
     * track groups are new - starts adaptive again. So a pick belongs to the
     * item it was made on: it survives every reload of that item, a pick that
     * could not be made seamlessly included, and ends when another item
     * begins, or when the viewer picks Adaptive in the sheet ([unpin]).
     *
     * The setting being something other than Adaptive is a separate thing and
     * stays one: there is nothing to pin against when nothing adapts.
     */
    private val _pinned = MutableStateFlow(false)
    val pinned: StateFlow<Boolean> = _pinned.asStateFlow()

    /** What is playing, by the surface's own key for it - see [begin]. */
    @Volatile
    private var item: Any? = null

    /** The item [_pinned] was set on. */
    @Volatile
    private var pinnedItem: Any? = null

    /** Called by the surface for a quality the viewer picked by hand. */
    fun pin() {
        val current = item ?: return
        pinnedItem = current
        _pinned.value = true
    }

    /** Called by the surface when the viewer picks Adaptive again. */
    fun unpin() {
        pinnedItem = null
        _pinned.value = false
    }

    /** Ends a pin made on some other item than [next]. */
    private fun enterItem(next: Any) {
        item = next
        if (pinnedItem != next) unpin()
    }
    // <-- AM (MANUAL_QUALITY_PINS)

    /**
     * Bumped by every [stop], so work started for one timeline cannot act on
     * the next - the depth handover above all, which is a write to an mpv
     * instance that may already be playing something else.
     */
    @Volatile
    private var generation = 0

    // Volatile because the surfaces call in from different threads: the player
    // loads on IO, the feed on the main thread, and the work runs on IO.
    @Volatile
    private var indexJob: Job? = null

    @Volatile
    private var indexDone = false

    @Volatile
    private var pollJob: Job? = null

    /**
     * Sets this load up as a timeline, and returns the `edl://` url to load -
     * or null to load [audioUrl] as the single file it has always been.
     *
     * Null for anything that is not a plain remote file with at least one other
     * usable rendition behind it.
     *
     * Two pars: [audioUrl] carries the sound for the whole of the load, and a
     * second registration of the playing rendition is the video par a switch
     * replaces - see RenditionTimeline.edlUrl, and the surface's own track
     * selection, which plays RenditionTimeline.trackIdOf of each.
     *
     * [reset]s first whatever the answer.
     */
    suspend fun begin(
        // AM (MANUAL_QUALITY_PINS): the surface's key for what is playing - an
        // episode in the player, a card in the feed - so a pick made on it
        // lasts exactly as long as it does.
        item: Any,
        playing: TimelineRendition,
        renditions: List<Video>,
        audioUrl: String,
    ): String? {
        reset(item)

        if (!RenditionTimeline.ENABLED) return null
        if (!audioUrl.startsWith("http")) return null

        val currentHeight = RenditionTimeline.heightOf(playing.video.videoTitle, playing.video.resolution)
        if (currentHeight == null) {
            logcat(LogPriority.INFO) {
                "AdaptiveTimeline: declined, no height in \"${playing.video.videoTitle}\""
            }
            return null
        }

        // Every rendition the timeline could reach, so the decoder can be sized
        // for the largest of them up front.
        val heights = renditions
            .filterIndexed { index, _ -> index != playing.videoIndex }
            .filter { it.videoUrl.startsWith("http") }
            // AM (PLAYABLE_ON_THIS_DEVICE): nothing this device cannot play is
            // somewhere the timeline may go, so the decoder is not sized for it.
            .filterNot { PlayableRenditions.isUnplayable(it) }
            .mapNotNull { RenditionTimeline.heightOf(it.videoTitle, it.resolution) }
        if (heights.isEmpty()) {
            logcat(LogPriority.INFO) {
                "AdaptiveTimeline: declined, nothing to switch to among " +
                    renditions.joinToString { it.videoTitle }
            }
            return null
        }

        // The video par needs a url of its own: mpv's EDL parser deduplicates
        // parts by url, and both pars sharing one source would give them one
        // shared demuxer, which a segment switch then seeks out from under the
        // other par. A second registration of the same upstream is a different
        // loopback url for the same cached bytes.
        val videoUrl = register(playing, false)
        if (videoUrl == null || videoUrl == audioUrl) {
            logcat(LogPriority.INFO) { "AdaptiveTimeline: declined, no second URL" }
            return null
        }

        val edl = RenditionTimeline.edlUrl(
            audioSource = audioUrl,
            video = listOf(RenditionTimeline.Part(url = videoUrl)),
        ) ?: return null

        // MediaCodec allocates its output buffers at configure time, so a
        // decoder sized for whichever rendition happens to be first cannot take
        // a larger one later. Configuring it for the largest up front is what
        // makes a rendition change free, and it is the same thing media3 does in
        // MediaCodecVideoRenderer.getCodecMaxValues() over the whole track group.
        //
        // Set as a property rather than folded into the loadfile options string:
        // vd-lavc-o is a key-value list whose value holds the same comma that
        // separates those options, and the quoted form did not survive that
        // parse.
        val maxFrame = RenditionTimeline.maxFrameSize(heights + currentHeight)
        if (maxFrame != null) {
            setProperty("vd-lavc-o", "max_width=${maxFrame.first},max_height=${maxFrame.second}")
        }

        tail.begin(videoUrl)
        videoOfUrl.clear()
        videoOfUrl[videoUrl] = playing.video
        this.playing = playing
        this.renditions = renditions

        logcat(LogPriority.INFO) {
            "AdaptiveTimeline: ${playing.video.videoTitle}($currentHeight) over " +
                "${heights.size} other renditions, decoder bounds " +
                "${maxFrame?.first}x${maxFrame?.second}, mpv holding the viewer's " +
                "${playerPreferences.networkBufferSeconds.get()}s until the playing " +
                "rendition is indexed"
        }
        return edl
    }

    /**
     * Starts pricing and polling: reading every rendition's tables, holding the
     * buffer on disk ahead of mpv's reader, and switching when the connection
     * says to.
     *
     * Separate from [begin] because a surface may hold a timeline it is not
     * playing. The feed loads one for every card in its window and plays one of
     * them; pricing the rest would spend the request budget on cards nobody is
     * watching. The player plays the one it loads, so it follows straight away.
     *
     * The pricing pass runs once per timeline and carries on from scratch if it
     * was stopped part way; the poll runs for as long as this is followed.
     */
    fun follow() {
        if (!tail.isActive) return
        if (!indexDone && indexJob?.isActive != true) {
            val started = generation
            indexJob = scope.launch(Dispatchers.IO) { indexRenditions(started) }
        }
        if (pollJob?.isActive != true) {
            pollJob = scope.launch(Dispatchers.IO) { poll() }
        }
    }

    /** Stops what [follow] started, keeping the timeline itself. */
    fun unfollow() {
        indexJob?.cancel()
        indexJob = null
        pollJob?.cancel()
        pollJob = null
    }

    /**
     * Ends this timeline: its work, its parts and its prices.
     *
     * Leaves mpv's options alone. The next [begin] resets them as a load
     * starts, which is the moment they matter, and a stop also happens when a
     * player or card is going away - where a blocking write into mpv buys
     * nothing and can wait on a demuxer stuck in network I/O.
     */
    fun stop() {
        generation++
        unfollow()
        indexDone = false
        // Only this timeline's own fetches: the server holds others' too.
        tail.parts.forEach { (_, url) -> MediaProxyServer.cancelFetchAhead(url) }
        tail.reset()
        // The content keys outlive the registrations, so the candidates have to
        // go too, or the next timeline starts with this one's renditions.
        adaptive.reset()
        playing = null
        renditions = emptyList()
    }

    /**
     * Ends any timeline and puts mpv's instance-wide state back, for a load
     * that is about to start.
     *
     * These options stick across loads, so a plain file after a timeline would
     * otherwise inherit the last one's decoder bounds and shortened cache. A
     * surface that knows a load will not be a timeline at all - a pair, in the
     * feed - calls this instead of [begin].
     */
    fun reset(
        // AM (MANUAL_QUALITY_PINS): as for [begin].
        item: Any,
    ) {
        enterItem(item)
        stop()
        setProperty("vd-lavc-o", "")
        holdDepthOnDisk(false)
    }

    /**
     * Switches to [rendition] by replacing the timeline's tail - the one
     * implementation of that, see TimelineTail.replace.
     *
     * False only when this load is not a timeline at all, which is the one case
     * the caller should fall back to reloading. A timeline that cannot carry
     * out the switch returns true regardless: see TimelineTail.replace for why
     * a failed switch must not become a reload.
     */
    suspend fun replace(
        rendition: TimelineRendition,
        leadSeconds: Double = TimelineTail.MIN_LEAD_SECONDS,
    ): Boolean {
        if (!tail.isActive) {
            logcat(LogPriority.INFO) { "AdaptiveTimeline: not a timeline load, falling back" }
            return false
        }
        val url = register(rendition, false)
        if (url == null) {
            logcat(LogPriority.WARN) {
                "AdaptiveTimeline: cannot switch, ${rendition.video.videoTitle} would not proxy"
            }
            return true
        }
        logcat(LogPriority.INFO) { "AdaptiveTimeline: switching to ${rendition.video.videoTitle}" }
        videoOfUrl[url] = rendition.video
        return tail.replace(url, leadSeconds)
    }

    /**
     * The video par's track id while this is a timeline, for the surface's own
     * track selection - or null when nothing about the tracks is this class's.
     */
    fun videoTrackId(): Int? =
        RenditionTimeline.trackIdOf(RenditionTimeline.VIDEO_PAR).takeIf { tail.isActive }

    /**
     * Reads every rendition's sample tables up front, off the switch path.
     *
     * The first switch to a rendition was paying for its moov - measured at
     * 700ms on 720p - between deciding the boundary and issuing the command,
     * and the reader moved through the boundary while it waited. It also meant
     * the first switch to a rendition was the one switch that could not be
     * snapped to a keyframe, because there was nothing to snap against yet.
     *
     * Registered throttled: these are speculative, and must never be the reason
     * the thing being watched is waiting for bandwidth. One at a time, after
     * playback has had a moment, for the same reason.
     *
     * Published after each rendition rather than at the end, so a selection
     * made while this is still running chooses among what is ready instead of
     * among nothing.
     */
    private suspend fun indexRenditions(started: Int) {
        val playing = playing ?: return
        val renditions = renditions
        val ranks = RenditionTimeline.orderedByQuality(
            items = renditions,
            label = { it.videoTitle },
            resolution = { it.resolution },
            bitrate = { it.bitrate },
        ).withIndex().associate { (rank, entry) -> entry.index to rank }

        val priceable = mutableListOf<AdaptiveQuality.Candidate<TimelineRendition>>()
        fun publish(rendition: TimelineRendition, contentKey: String) {
            val candidate = candidateOf(rendition, contentKey, ranks) ?: return
            priceable += candidate
            adaptive.candidates = priceable.sortedBy { it.rank }
        }

        // The playing rendition first and without waiting: its moov is at the
        // head of the file, which playback has just read, so this is a local
        // read - and nothing can hold a buffer for the part now playing until
        // its tables are known.
        val playingUrl = tail.parts.lastOrNull()?.second ?: return
        val playingKey = MediaProxyServer.contentKeyOf(playingUrl)
        val playingIndexed = Mp4Index.index(url = playingUrl, client = client, contentKey = playingKey)
        coroutineContext.ensureActive()
        if (playingIndexed == null || playingKey == null) {
            // Nothing here can hold a buffer for a part it cannot address, and
            // a timeline whose parts cannot be addressed is not a timeline: no
            // boundary can be snapped to a keyframe, no switch can be priced,
            // and nothing can be fetched towards one. Stood down rather than
            // left half-armed, so the poll stops and mpv's own cache - never
            // shortened - stays the buffer. The load itself keeps playing.
            logcat(LogPriority.INFO) {
                "AdaptiveTimeline: \"${playing.video.videoTitle}\" has no readable tables, " +
                    "standing the timeline down and leaving the " +
                    "${playerPreferences.networkBufferSeconds.get()}s buffer with mpv"
            }
            if (generation == started) {
                pollJob?.cancel()
                tail.reset()
                adaptive.reset()
            }
            return
        }
        // AM (PLAYABLE_ON_THIS_DEVICE): what its tables say, for everything
        // else that asks. Published whatever they say: it is playing, which it
        // only is when nothing playable was left to choose.
        PlayableRenditions.record(playing.video.videoUrl, playingIndexed.format)
        publish(playing, playingKey)

        // AM (A_NO_DEPTH_GIVEN_UP_BEFORE_IT_IS_REPLACED): the handover, at the
        // one point where the thing taking the depth over is demonstrably able
        // to. holdAhead can address this rendition's bytes from here, so mpv can
        // stop holding them. Not before: where the tables cannot be read,
        // holdAhead fetches nothing on every poll, and a cache shortened at
        // setup would have left the viewer's whole buffer at six seconds.
        //
        // Only for the timeline it was started for: a stop in between means the
        // instance may already be loading something else.
        if (generation == started && tail.isActive) holdDepthOnDisk(true)

        delay(AdaptiveQuality.INDEX_DELAY_MS)
        for ((videoIndex, video) in renditions.withIndex()) {
            if (videoIndex == playing.videoIndex) continue
            if (!video.videoUrl.startsWith("http")) continue
            // AM (PLAYABLE_ON_THIS_DEVICE): not worth a fetch when the label
            // already says this device cannot play it.
            if (PlayableRenditions.isUnplayable(video)) continue
            if (!tail.isActive) return
            val rendition = TimelineRendition(video, playing.hosterIndex, videoIndex)
            val url = register(rendition, true) ?: continue
            val contentKey = MediaProxyServer.contentKeyOf(url) ?: continue
            val index = Mp4Index.index(url = url, client = client, contentKey = contentKey) ?: continue
            // AM (PLAYABLE_ON_THIS_DEVICE): and not a candidate when its tables
            // say so - adaptive never goes where this device cannot follow.
            PlayableRenditions.record(video.videoUrl, index.format)
            if (PlayableRenditions.isUnplayable(video)) {
                logcat(LogPriority.INFO) {
                    "AdaptiveQuality: ${video.videoTitle} left out, ${index.format} is beyond this device's decoders"
                }
                continue
            }
            publish(rendition, contentKey)
        }
        indexDone = true
        logcat(LogPriority.INFO) {
            "AdaptiveQuality: priceable renditions " +
                adaptive.candidates.joinToString { "#${it.rank} ${it.name}(${it.height}p)" }
        }
    }

    private fun candidateOf(
        rendition: TimelineRendition,
        contentKey: String,
        ranks: Map<Int, Int>,
    ): AdaptiveQuality.Candidate<TimelineRendition>? {
        val video = rendition.video
        val height = RenditionTimeline.heightOf(video.videoTitle, video.resolution)
        if (height == null) {
            // Every rendition the decoder is sized for has a height, so one
            // without is one the decoder could not take - which is the whole
            // reason a quality a source offers would never appear here.
            logcat(LogPriority.WARN) {
                "AdaptiveQuality: no height in \"${video.videoTitle}\", left out of the candidates"
            }
            return null
        }
        val rank = ranks[rendition.videoIndex] ?: return null
        return AdaptiveQuality.Candidate(
            contentKey = contentKey,
            height = height,
            rank = rank,
            name = video.videoTitle,
            payload = rendition,
        )
    }

    /**
     * Keeps the viewer's buffer on local storage, ahead of mpv's reader, and
     * asks whether to switch.
     *
     * mpv is holding [TimelineTail.MPV_CACHE_SECONDS] so a switch can land soon;
     * this is what makes that safe. It walks the parts mpv was told about,
     * works out which rendition covers each stretch of the span it wants held,
     * and has the proxy fetch the bytes for it - so a network stall has the
     * same number of seconds to recover in as it did when mpv held them all.
     */
    private suspend fun poll() {
        while (tail.isActive) {
            delay(AdaptiveQuality.POLL_MS)
            if (!tail.isActive || !isReading()) continue
            val reader = property("demuxer-cache-time") ?: positionSeconds() ?: continue
            val depth = playerPreferences.networkBufferSeconds.get().toDouble()
            if (depth <= TimelineTail.MPV_CACHE_SECONDS) continue
            tail.holdAhead(from = reader, to = reader + depth)
            adaptive.applyPending(reader)
        }
    }

    companion object {
        /**
         * What mpv holds once the depth is on disk: enough to switch inside,
         * or the viewer's whole buffer where that is shallower - the poll holds
         * nothing on disk for such a buffer, so mpv's is the only one there is.
         */
        fun mpvHeldSeconds(bufferSeconds: Int): Double =
            minOf(bufferSeconds.toDouble(), TimelineTail.MPV_CACHE_SECONDS)
    }
}
// <-- AM (ONE_ADAPTIVE_TIMELINE)
