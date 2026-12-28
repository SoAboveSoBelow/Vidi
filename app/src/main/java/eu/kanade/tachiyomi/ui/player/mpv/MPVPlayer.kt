package eu.kanade.tachiyomi.ui.player.mpv

import android.content.Context
import android.content.Context.AUDIO_SERVICE
import android.graphics.SurfaceTexture
import android.media.AudioManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.Surface
import androidx.media.AudioAttributesCompat
import androidx.media.AudioFocusRequestCompat
import androidx.media.AudioManagerCompat
import animiru.domain.player.model.Debanding
import animiru.domain.player.model.VideoFilters
import animiru.domain.player.service.AdvancedPlayerPreferences
import animiru.domain.player.service.AudioPreferences
import animiru.domain.player.service.DecoderPreferences
import animiru.domain.player.service.PlayerPreferences
import animiru.domain.player.service.SubtitleAssOverride
import animiru.domain.player.service.SubtitlePreferences
import animiru.feature.mpvfiles.MpvConfig
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
// AM (SCROLLER_ONE_DEPTH_HOLDER)
import eu.kanade.tachiyomi.data.media.AdaptiveTimeline
import eu.kanade.tachiyomi.network.NetworkPreferences
import eu.kanade.tachiyomi.ui.player.controls.components.panels.toColorHexString
import `is`.xyz.mpv.KeyMapping
import `is`.xyz.mpv.MPV
import `is`.xyz.mpv.MPVNode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import logcat.LogPriority
import logcat.logcat
import java.util.concurrent.Executors

@AssistedInject
class MPVPlayer(
    @Assisted videoOutput: String,
    // AM (A_COMPANION_IS_ONLY_A_SOUND) -->
    /**
     * Whether this instance will only ever play the separate audio of a pair.
     *
     * Decided at construction because what it switches off is only reachable
     * then: mpv loads scripts while it initialises, so a write after this
     * constructor would be too late to keep them from running.
     */
    @Assisted audioOnly: Boolean,
    // <-- AM (A_COMPANION_IS_ONLY_A_SOUND)
    context: Context,
    private val playerPreferences: PlayerPreferences,
    // AM (ADOPTED_SURFACE_KEEPS_HWDEC): held rather than read once in init, so
    // [preferredHwdec] answers with the current setting at each load.
    private val decoderPreferences: DecoderPreferences,
    networkPreferences: NetworkPreferences,
    advancedPreferences: AdvancedPlayerPreferences,
    private val subtitlePreferences: SubtitlePreferences,
    private val audioPreferences: AudioPreferences,
) : MPV.EventObserver, MPV.LogObserver, AudioManager.OnAudioFocusChangeListener {

    @AssistedFactory
    fun interface Factory {
        // AM (A_COMPANION_IS_ONLY_A_SOUND): [audioOnly] for a pair's companion.
        fun create(videoOutput: String, audioOnly: Boolean): MPVPlayer
    }

    val mpv: MPV
    private val handler = Handler(context.mainLooper)

    private val audioManager by lazy { context.getSystemService(AUDIO_SERVICE) as AudioManager }
    private var restoreAudioFocus: () -> Unit = {}
    private var audioFocusRequest: AudioFocusRequestCompat? = null

    // AM (ISEXITING_SPLIT_FIX) -->
    // isExiting used to mean three different things: a permanent one-way
    // teardown latch (release()), a resettable foreground/background toggle
    // (PlayerViewModel.setPlayerExiting(), driven by onPause()/onResume()),
    // and a transient reset on mpv's own MPV_EVENT_PLAYBACK_RESTART. Since
    // onPause() always runs before onDestroy(), the foreground toggle
    // poisoned release()'s own guard on every genuine close, silently
    // skipping mpv.close()/surface release - the same leak class
    // NATIVE_PLAYER_LEAK_FIX already fixed once, through a different call
    // path (see PlayerMediaHolder.release()). Split into the two fields
    // below so neither meaning can interfere with the other; the
    // PLAYBACK_RESTART reset matched neither and was removed (see that
    // handler's own note).
    @Volatile
    var isReleased = false
        private set

    var isForegroundSuspended = false

    // <-- AM (ISEXITING_SPLIT_FIX)

    // AM (ONE_STATS_PAGE) -->
    /**
     * The statistics page this instance is showing, 0 for none.
     *
     * Per instance because the overlay is: toggling and paging are bindings of
     * each mpv's own stats script, so whether a toggle is due depends on what
     * THIS instance shows, not on what the preference said before it changed.
     * Reading the preference's old value for that is what left the overlay on:
     * the feed pools instances, each applied the page once when it was built,
     * and switching the overlay off from one card toggled that card's instance
     * alone - every other one kept whatever it had.
     */
    var statisticsPage = 0
        private set

    /**
     * Follows the preference for as long as the instance lives, so every
     * instance shows the same page whichever screen changed it - the
     * preference is the only thing that says what the page is.
     */
    private val statisticsScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private fun showStatisticsPage(page: Int) {
        if (page == statisticsPage) return
        if ((page == 0) xor (statisticsPage == 0)) {
            mpv.command("script-binding", "stats/display-stats-toggle")
        }
        if (page != 0) mpv.command("script-binding", "stats/display-page-$page")
        statisticsPage = page
    }
    // <-- AM (ONE_STATS_PAGE)
    private var httpError: String? = null

    // AM (HWDEC_REATTACH_FIX) -->

    /**
     * Tracks whether a real UI Surface has ever been attached to this MPVPlayer
     * instance, across every MpvSurface Composable that's ever wrapped it - not
     * scoped to any single Composable/Activity instance. This used to live as a
     * local var inside MpvSurface's factory closure, which meant it reset to false
     * whenever a fresh Composable/AndroidView got created for the same underlying
     * player (e.g. during the notification-reopen flow), even though the actual
     * decode session was continuing, not starting fresh. That falsely-first-attach
     * state caused hwdec to get re-set on what was really just a reattach - forcing
     * MediaCodec to tear down and reinitialize its decoder mid-stream, which can get
     * stuck waiting for a keyframe that never arrives ("buffers indefinitely").
     * Living here instead, on the object that actually persists across all of that,
     * fixes it regardless of how many Composable/Activity instances come and go.
     */
    var hasAttachedSurfaceBefore = false
    // <-- AM (HWDEC_REATTACH_FIX)

    // AM (ADOPTED_SURFACE_KEEPS_HWDEC) -->

    /**
     * What hwdec should be whenever there is a surface to decode into.
     *
     * The guard turns hardware decoding off for a load with no surface, and
     * nothing turned it back on: an instance that was ever loaded surface-less
     * stayed on software decoding for the rest of its life. This is the value
     * the next load restores - at a file boundary, which is the only safe point
     * to change it (see HWDEC_REATTACH_FIX above).
     *
     * AM (ONE_DECODE_POLICY): one value, for every consumer. There was briefly a
     * copyBack variant selecting `mediacodec-copy` for clips, on the theory that
     * a pooled instance adopting someone else's SurfaceTexture wanted frames
     * routed through mpv rather than rendered straight into the surface. It
     * decoded in hardware and then handed the saving straight back: copy-back
     * runs hwdownload plus a per-frame format conversion on the CPU, which at
     * 1080p tops out around 12-15fps.
     *
     * Measured on-device (2026-11-07) with the same 1920x1080 59.94fps file in
     * both paths: the fullscreen player on `mediacodec` held vodrop=0 and
     * avsync=0.00, while a feed card on `mediacodec-copy` shed roughly 45 frames
     * a second with decdrop=0 and a full demuxer cache - so the decoder and the
     * network were both fine and every lost frame was lost after decoding. The
     * 24fps and 30fps cards beside it were clean, which is what a fixed
     * throughput ceiling looks like. `display-fps` was null in both, so it was
     * never a display-clock difference either.
     *
     * Clips therefore take exactly what the player takes. If the short-file
     * first-frame case the old ClipPlayback comment described turns out to be
     * real, it gets its own narrow handling rather than a second decode policy.
     */

    fun preferredHwdec(): String = if (decoderPreferences.tryHWDecoding.get()) "mediacodec" else "no"
    // <-- AM (ADOPTED_SURFACE_KEEPS_HWDEC)

    // AM (PERSISTENT_SURFACE_ARCHITECTURE) -->

    /**
     * The single SurfaceTexture mpv is ever attached to (via wid) for this player's
     * entire lifetime, regardless of how many Activity/Composable instances come
     * and go. Root cause this exists to fix, confirmed via a native mpv diagnostic
     * (mp_option_change_callback logging co='wid'/co='vo' with UPDATE_VO flags
     * immediately preceding every single hr-seek observed on reopen, across many
     * captures): finish()-based backgrounding destroys the whole View hierarchy,
     * so MpvSurface's TextureView creates a genuinely NEW SurfaceTexture on every
     * reopen, and a new wid is - correctly, per mpv's own design - never a no-op:
     * it always costs a full VO reconfigure and refresh-seek. That's inherent to
     * ANY new SurfaceTexture, not fixable by guarding redundant property sets the
     * way vo/hwdec/vid already are elsewhere in this file, because the wid value
     * genuinely does change every time - there's nothing false to detect.
     *
     * The actual fix: don't let a new SurfaceTexture ever get created after the
     * first one. This is claimed once, on the very first real attach, and handed
     * to every subsequent TextureView via TextureView.setSurfaceTexture() (see
     * MpvSurface.kt) instead of letting each new TextureView create its own -
     * this is Android's own documented pattern for preserving a SurfaceTexture
     * across Activity recreation (AOSP's "Grafika Double Decode" sample;
     * source.android.com/docs/core/graphics/arch-tv). mpv keeps rendering into
     * the exact same target the entire time, whether or not anything is
     * currently displaying it - wid never changes again after this is first set,
     * for the life of this player object.
     */
    var persistentSurfaceTexture: SurfaceTexture? = null
    // <-- AM (PERSISTENT_SURFACE_ARCHITECTURE)

    private val _eventFlow = MutableSharedFlow<Event>(
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val eventFlow = _eventFlow.asSharedFlow()

    private val optionNameRegex = Regex("""^(?:--)?([\w-]+)(?:=|$)""", RegexOption.MULTILINE)
    private var mpvOptionNames = emptySet<String>()

    /** Set an option unless the user's mpv.conf explicitly owns it. */
    private fun setSafeOptionString(name: String, value: String) {
        if (name in mpvOptionNames) return
        mpv.setOptionString(name, value)
    }

    // AM (SCROLLER_PRELOAD_TIERS) -->

    /**
     * How much of an entry this instance may pull, by how close it is to being
     * watched.
     *
     * Three tiers rather than the preloading/not-preloading pair this replaces,
     * following the ladder Media3's own `DefaultPreloadManager` guide sets out
     * for a short-form feed: the items either side of the playing one get a
     * real range load, the ones beyond them get only enough to be ready, and
     * the rest get nothing. The pair meant an entry being approached held two
     * seconds however long the user had sat on the one before it, so arriving
     * at a thirty-second clip was still a cold fetch - the whole of which
     * takes under three seconds on any connection the feed is usable on.
     *
     * The budget that actually binds is bytes, not seconds. A duration target
     * is the honest way to express "enough to play through", but it is
     * unbounded on a high-bitrate file, so each tier pairs its seconds with the
     * ceiling that stops the cache turning into an unbounded heap allocation -
     * the same trade NETWORK_BUFFER_SECONDS records for playback. Worst case
     * across the feed's five slots is 64 + 16 + 16 + 8 MiB, inside the 128MiB
     * ceiling Media3's guide puts on all preloading sources together.
     */
    enum class CacheTier {
        /** The entry being watched: the app's full playback buffer. */
        Playing,

        // Either side of it: enough to play through a short clip whole.
        Near,

        // Beyond that: open, tracks known, a moment of content, no more.
        Far,
    }

    // AM (A_UNCHANGED_TIER_NEEDS_NO_ROUND_TRIP) -->

    /**
     * The (tier, buffer seconds, whether the proxy holds the depth) this
     * instance's options were last set to.
     *
     * Null until they have been set once. Per instance, so a freshly created
     * player starts with nothing applied; these are mpv CORE options rather
     * than per-file ones, so they survive a loadfile and the memo stays true
     * across the files one pooled instance plays.
     */
    @Volatile
    private var appliedCacheTier: Triple<CacheTier, String, Boolean>? = null

    // AM (A_THE_UI_THREAD_DOES_NOT_WAIT_ON_MPV) -->

    /**
     * Where this instance's cache writes run, one at a time, off the UI thread.
     *
     * mpv_set_option_string is a blocking call: it takes the mpv core lock, and
     * cache-secs and the demuxer byte limits have to reach the demuxer, so it
     * waits on a demuxer thread that may itself be waiting on the network. On
     * the main thread that is an ANR, and it was one - main thread in
     * pthread_cond_wait under setScrollerCache, "Input dispatching timed out
     * ... Waited 10003ms for MotionEvent".
     *
     * A single thread rather than a pool, because order matters: the tiers are
     * a sequence of states and the last one written has to be the one that
     * sticks. An executor rather than a dispatcher so this needs no
     * opt-in to experimental coroutine API in a file that has none.
     */
    private val cacheWrites = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "mpv-scroller-cache")
    }

    /**
     * Guards the validity of the native handle, NOT anything inside mpv.
     *
     * Held across the whole of a queued write and across the teardown in
     * [release], so a write either completes before the handle is closed or
     * sees [nativeClosed] and does nothing. A flag on its own would not do:
     * checking it and then calling into mpv leaves a window where the handle
     * is freed in between, which is a native crash rather than an ANR - strictly
     * worse than the problem being fixed.
     *
     * The cost is that [release] waits out one in-flight write, which can be
     * the same multi-second wait described above. That is a bounded block on
     * teardown instead of an unbounded one on every card change, and it cannot
     * be avoided while the handle is freed synchronously: nothing may free a
     * handle another thread is inside.
     */
    private val nativeLock = Any()

    /** Set under [nativeLock] before the handle is closed; read there too. */
    private var nativeClosed = false

    private fun postCacheWrite(block: () -> Unit) {
        val queued = runCatching {
            cacheWrites.execute {
                synchronized(nativeLock) {
                    if (!nativeClosed) {
                        runCatching(block).onFailure { error ->
                            logcat(TAG, LogPriority.WARN) { "scroller cache write failed: $error" }
                        }
                    }
                }
            }
        }
        // Rejected once the executor is shut down, which only happens in
        // release(); there is nothing left to configure at that point.
        if (queued.isFailure) {
            logcat(TAG, LogPriority.DEBUG) { "scroller cache write dropped after release" }
        }
    }
    // <-- AM (A_THE_UI_THREAD_DOES_NOT_WAIT_ON_MPV)
    // <-- AM (A_UNCHANGED_TIER_NEEDS_NO_ROUND_TRIP)

    /**
     * Queues the feed's cache policy for [tier]; see [applyScrollerCache] for
     * the writes themselves and A_THE_UI_THREAD_DOES_NOT_WAIT_ON_MPV for why
     * they are not made here. Cache duration and byte limits must change
     * together: setting only readahead leaves mpv's real cache governed by its
     * previous duration limit.
     *
     * AM (A_THE_BACK_BUFFER_IS_WHAT_PRELOADING_KEEPS): back bytes mirror the
     * forward limit at every tier, and that is not slack to be reclaimed.
     * Sizing them by "only the playing card can be seeked" was tried and
     * reverted: the back buffer holds what the decoder has already CONSUMED,
     * the preload path decodes a moment of content before pausing, and a card
     * is promoted by seeking to its range start - which is behind that
     * position. With no back buffer the promotion re-reads everything the
     * preload had fetched, so every card arrived at reloads from the network.
     * Clips are ranges inside a larger file (see MAX_SEEK_RANGES), so range
     * changes are backward seeks too and pay the same cost.
     *
     * The ceiling this leaves is real - 224 MiB across a full pool, doubled
     * when audio is a separate instance - but it is the price of preloading
     * working, and the way to lower it is fewer live instances, not a smaller
     * memory per instance.
     */
    fun setScrollerCache(
        tier: CacheTier,
        // AM (SCROLLER_ONE_DEPTH_HOLDER) -->
        /**
         * Whether the proxy is holding this instance's depth on disk, ahead of
         * mpv's reader - a timeline card being watched, once its playing
         * rendition's tables have been read (AdaptiveTimeline's
         * holdDepthOnDisk). mpv then holds only enough to switch inside,
         * exactly as the player's own timeline does.
         */
        proxyHoldsDepth: Boolean = false,
        // <-- AM (SCROLLER_ONE_DEPTH_HOLDER)
    ) {
        val bufferSecs = playerPreferences.networkBufferSeconds.get().toString()
        // AM (A_UNCHANGED_TIER_NEEDS_NO_ROUND_TRIP) -->
        // Nothing to do when the options already say this, and "nothing to do"
        // is worth a guard because each set below is a blocking call into mpv:
        // mpv_set_option_string takes the core lock, and cache-secs and the
        // demuxer byte limits have to reach the demuxer, so one of them can
        // wait on a demuxer thread that is itself stuck on network I/O.
        //
        // ScrollerPlaybackState.applyPlayState calls play() on the active
        // player and pause() on every other one on EVERY card change, and both
        // paths reach here through ClipPlayback.applyPlaybackBuffer - twice per
        // playback, since video and audio are separate instances. At a pool
        // capacity of 5 that was up to 70 of these calls per card change, of
        // which only the instances whose tier actually changed needed any.
        //
        // Measured consequence of not having this guard: an ANR, main thread in
        // pthread_cond_wait under mpv_set_option_string via setScrollerCache,
        // "Input dispatching timed out ... Waited 10003ms for MotionEvent".
        //
        // Assigned only after every set below has run, so a throw part way
        // through does not record a state the options are not actually in.
        val desired = Triple(tier, bufferSecs, proxyHoldsDepth)
        if (appliedCacheTier == desired) return
        // <-- AM (A_UNCHANGED_TIER_NEEDS_NO_ROUND_TRIP)
        // AM (A_THE_UI_THREAD_DOES_NOT_WAIT_ON_MPV): queued, not called. The
        // caller is ScrollerPlaybackState.applyPlayState on the main thread.
        postCacheWrite { applyScrollerCache(tier, bufferSecs, proxyHoldsDepth, desired) }
    }

    // AM (A_THE_UI_THREAD_DOES_NOT_WAIT_ON_MPV): runs on the cache-write
    // thread, under nativeLock. [desired] is recorded here rather than by the
    // caller so a write that throws part way leaves the memo unset and the next
    // call retries, instead of recording a state the options are not in.
    private fun applyScrollerCache(
        tier: CacheTier,
        bufferSecs: String,
        // AM (SCROLLER_ONE_DEPTH_HOLDER)
        proxyHoldsDepth: Boolean,
        desired: Triple<CacheTier, String, Boolean>,
    ) {
        setSafeOptionString("cache", "yes")
        setSafeOptionString("cache-pause", "yes")
        setSafeOptionString("cache-pause-initial", "yes")
        when (tier) {
            // AM (SCROLLER_ONE_DEPTH_HOLDER) -->
            // With the depth on disk, mpv holds what the player's does - see
            // AdaptiveTimeline.mpvHeldSeconds. Both durations, because with the cache
            // on mpv reads ahead by the LARGER of cache-secs and
            // demuxer-readahead-secs - shortening cache-secs under the twenty
            // seconds of readahead below would change nothing.
            CacheTier.Playing -> if (proxyHoldsDepth) {
                val held = AdaptiveTimeline.mpvHeldSeconds(bufferSecs.toInt()).toString()
                setSafeOptionString("cache-secs", held)
                setSafeOptionString("demuxer-max-bytes", "64MiB")
                setSafeOptionString("demuxer-max-back-bytes", "64MiB")
                setSafeOptionString("demuxer-readahead-secs", held)
            } else {
                setSafeOptionString("cache-secs", bufferSecs)
                setSafeOptionString("demuxer-max-bytes", "64MiB")
                setSafeOptionString("demuxer-max-back-bytes", "64MiB")
                setSafeOptionString("demuxer-readahead-secs", "20")
            }
            // <-- AM (SCROLLER_ONE_DEPTH_HOLDER)
            // The same seconds the watched entry gets, against a quarter of the
            // bytes: a feed clip fits whole, an episode-length entry stops at
            // the ceiling, and neither needs a second number to be kept in step
            // with the user's own buffer setting.
            CacheTier.Near -> {
                setSafeOptionString("cache-secs", bufferSecs)
                setSafeOptionString("demuxer-max-bytes", "16MiB")
                setSafeOptionString("demuxer-max-back-bytes", "16MiB")
                setSafeOptionString("demuxer-readahead-secs", "20")
            }
            CacheTier.Far -> {
                setSafeOptionString("cache-secs", "2")
                setSafeOptionString("demuxer-max-bytes", "8MiB")
                setSafeOptionString("demuxer-max-back-bytes", "8MiB")
                setSafeOptionString("demuxer-readahead-secs", "2")
            }
        }
        // AM (A_UNCHANGED_TIER_NEEDS_NO_ROUND_TRIP)
        appliedCacheTier = desired
    }
    // <-- AM (SCROLLER_PRELOAD_TIERS)

    init {
        val cachePath: String = context.cacheDir.path

        // AM (COMPANION_BUILT_AHEAD) -->
        // One instance at a time from here to the end of mpv's own init. Each
        // creation rewrites the config files that mpv then reads while it
        // initialises, and a companion is now built off the main thread while
        // another instance may be built on it: unserialised, one could read
        // mpv.conf in the middle of the other truncating it and start with
        // none of the user's settings.
        mpv = synchronized(CREATION_LOCK) {
            val mpvDir = UniFile.fromFile(context.filesDir)!!.createDirectory(MPV_DIR)!!

            val mpvConfFile = mpvDir.createFile("mpv.conf")!!
            advancedPreferences.mpvConf.get().let { mpvConfFile.writeText(it) }
            val mpvInputFile = mpvDir.createFile("input.conf")!!
            advancedPreferences.mpvInput.get().let { mpvInputFile.writeText(it) }

            MPV(context) {
                it.setOptionString("config", "yes")
                it.setOptionString("config-dir", context.filesDir.resolve(MPV_DIR).toString())
                it.setOptionString("gpu-shader-cache-dir", cachePath)
                it.setOptionString("icc-cache-dir", cachePath)
                it.setOptionString("keep-open", "yes")
                // AM (A_COMPANION_IS_ONLY_A_SOUND) -->
                // A companion plays one direct audio stream and has no window, no
                // input and no UI, so none of the scripts mpv would start for it
                // have anything to do there: the scripts folder (aniyomi.lua, the
                // custom-buttons script, the user's own) and every built-in one.
                // Each was a Lua VM and a set of load hooks per companion - the
                // ytdl and auto-profiles hooks ran on every one of its loads. What
                // they would have done to its sound reaches it another way: the
                // pair's audio settings are mirrored from the instance they are
                // actually written to (ClipPlayback.followAudioSettings), and
                // config=yes still applies mpv.conf to it directly.
                if (audioOnly) {
                    for (option in AUDIO_ONLY_DISABLED_SCRIPT_OPTIONS) it.setOptionString(option, "no")
                }
                // <-- AM (A_COMPANION_IS_ONLY_A_SOUND)
            }
        }
        // <-- AM (COMPANION_BUILT_AHEAD)

        mpvOptionNames = optionNameRegex.findAll(advancedPreferences.mpvConf.get()).map {
            it.groupValues[1].removePrefix("no-")
        }.toSet()

        mpv.setOptionString("vo", videoOutput)
        setSafeOptionString("profile", "fast")
        // AM (HWDEC_MEDIACODEC_COPY_REMOVED) -->
        // Was "mediacodec,mediacodec-copy". mediacodec-copy (the AImageReader/
        // EGL-gated path, video/out/hwdec/hwdec_aimagereader.c in mpv's own
        // source) requires a live EGL context at the exact init moment
        // (eglGetCurrentContext() check, fails immediately if none exists) - on
        // reopen after backgrounding, this consistently lost the race against
        // vo=gpu's own EGL context still being re-established, failing with
        // "Both surface and native_window are NULL" and forcing a costly
        // decoder reinit + seek before mpv fell through to plain mediacodec
        // (which only needs the app-provided surface directly, no separate EGL
        // requirement). Removing mediacodec-copy from consideration avoids that
        // failure path entirely - plain mediacodec has been reliable across
        // everything tested.
        setSafeOptionString("hwdec", if (decoderPreferences.tryHWDecoding.get()) "mediacodec" else "no")
        // <-- AM (HWDEC_MEDIACODEC_COPY_REMOVED)
        if (decoderPreferences.useYUV420P.get()) {
            mpv.setOptionString("vf", "format=yuv420p")
        }

        setSafeOptionString("msg-level", "all=" + if (networkPreferences.verboseLogging.get()) "v" else "warn")
        mpv.setPropertyBoolean("input-default-bindings", true)
        mpv.setOptionString("idle", "yes")
        mpv.setOptionString("ytdl", "no")
        setSafeOptionString("tls-verify", "yes")
        setSafeOptionString("tls-ca-file", "${context.filesDir.path}/${MpvConfig.MPV_DIR}/cacert.pem")

        // Selection is handled in viewmodel
        mpv.setOptionString("sid", "no")
        mpv.setOptionString("aid", "no")

        // Limit demuxer cache since the defaults are too high for mobile devices
        // AM (NETWORK_BUFFER_SECONDS) -->
        // These two are now a MEMORY GUARD, not the buffer policy. They were the
        // only limit that actually bound before: cache defaults to auto (on for
        // network streams), cache-secs defaults to a deliberately huge value, and
        // demuxer-readahead-secs is mostly ignored once the cache is active - so
        // how far ahead the player buffered was 64MB divided by the bitrate.
        // That is backwards: the buffer came out smallest (~7s on an 80 Mbps 4K
        // file, ~13s at 40 Mbps) exactly where a dropout hurts most, and ran to
        // several minutes on a low-bitrate stream that never needed it.
        //
        // cache-secs below makes the target a duration; this stays as the ceiling
        // that stops a high-bitrate file from turning that duration into an
        // unbounded heap allocation. It clips the 30s target above roughly
        // 17 Mbps, which is the intended trade on a phone - RAM is the scarcer
        // resource, and mpv's cache is in memory unless cache-on-disk is set.
        // <-- AM (NETWORK_BUFFER_SECONDS)
        // cache=auto is only a heuristic. A proxied stream can miss it, which
        // silently disables cache-secs and cache-pause as well: the UI then
        // reports demuxer readahead that is not the configured playback cache.
        // Enable the real cache explicitly so its duration, underrun handling
        // and rebuffer threshold all apply to the same playback path.
        setSafeOptionString("cache", "yes")
        setSafeOptionString("cache-pause", "yes")
        setSafeOptionString("cache-pause-initial", "yes")
        val cacheMegs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) 64 else 32
        setSafeOptionString("demuxer-max-bytes", "${cacheMegs * 1024 * 1024}")
        setSafeOptionString("demuxer-max-back-bytes", "${cacheMegs * 1024 * 1024}")

        // AM (NETWORK_BUFFER_SECONDS) -->
        // How far ahead to buffer, in seconds, for network streams. Has no effect
        // on downloaded or local playback: cache=auto only turns the cache on for
        // streams, and cache-secs only applies while the cache is active.
        //
        // The back buffer deliberately has no counterpart here - mpv has no
        // seconds-based control for it, so it stays byte-bound at the value above.
        setSafeOptionString("cache-secs", playerPreferences.networkBufferSeconds.get().toString())

        // How much has to be re-buffered before playback resumes after an
        // underrun. This was set to 3s to stop the resume-stall-resume loop on a
        // weak connection, on the assumption that refilling is fast relative to
        // playback. On-device logs showed what happens when it is not: a 4K stream
        // arriving at a fraction of its bitrate took 67 seconds to reach the 3s
        // mark, so the setting converted a series of short stalls into one long
        // freeze - and then stalled again seven seconds later anyway, because 3s
        // of buffer does not survive a connection that far behind.
        //
        // 1.5s keeps some of the anti-loop margin over mpv's own 1s default while
        // keeping the worst case proportionate. The real answer for a connection
        // that cannot sustain the bitrate is a lower quality, not a longer wait.
        setSafeOptionString("cache-pause-wait", "1.5")
        // <-- AM (NETWORK_BUFFER_SECONDS)

        val screenshotDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES).also {
            it.mkdirs()
        }
        mpv.setOptionString("screenshot-directory", screenshotDir.path)

        VideoFilters.entries.forEach {
            setSafeOptionString(it.mpvProperty, it.preference(decoderPreferences).get().toString())
        }

        mpv.setOptionString("speed", playerPreferences.playerSpeed.get().toString())
        // workaround for <https://github.com/mpv-player/mpv/issues/14651>
        setSafeOptionString("vd-lavc-film-grain", "cpu")

        when (decoderPreferences.debanding.get()) {
            Debanding.None -> {}
            Debanding.CPU -> mpv.setOptionString("vf", "gradfun=radius=12")
            Debanding.GPU -> mpv.setOptionString("deband", "yes")
        }

        // AM (ONE_STATS_PAGE): applied now, with the rest of the options, and
        // then kept in step with the preference - see statisticsPage.
        showStatisticsPage(advancedPreferences.playerStatisticsPage.get())
        statisticsScope.launch {
            advancedPreferences.playerStatisticsPage.changes().collect { page ->
                if (!isReleased) showStatisticsPage(page)
            }
        }

        mpv.setPropertyString("user-data/aniyomi/auto_play", playerPreferences.autoplayEnabled.get().toString())

        mpv.addObserver(this)
        mpv.addLogObserver(this)

        setupSubtitlesOptions()
        setupAudio()

        mapOf(
            "eof-reached" to MPV.mpvFormat.MPV_FORMAT_FLAG,
            // AM (MEDIASESSION_EVENT_DRIVEN_FIX) -->
            // Added so pause/resume becomes a genuine, immediate mpv event
            // (Event.PauseChanged below) instead of something callers had to poll
            // for or infer from their own state copies.
            "pause" to MPV.mpvFormat.MPV_FORMAT_FLAG,
            // <-- AM (MEDIASESSION_EVENT_DRIVEN_FIX)
            // AM (ONE_ENTRY_RULE): a file wrapping on a finite loop-file count -
            // see Event.RemainingFileLoops.
            "remaining-file-loops" to MPV.mpvFormat.MPV_FORMAT_INT64,

            "user-data/aniyomi/show_text" to MPV.mpvFormat.MPV_FORMAT_STRING,
            "user-data/aniyomi/control_action" to MPV.mpvFormat.MPV_FORMAT_STRING,
            "user-data/aniyomi/toggle_ui" to MPV.mpvFormat.MPV_FORMAT_STRING,
            "user-data/aniyomi/show_panel" to MPV.mpvFormat.MPV_FORMAT_STRING,
            "user-data/aniyomi/software_keyboard" to MPV.mpvFormat.MPV_FORMAT_STRING,
            "user-data/aniyomi/set_button_title" to MPV.mpvFormat.MPV_FORMAT_STRING,
            "user-data/aniyomi/set_button_toggle" to MPV.mpvFormat.MPV_FORMAT_STRING,
            "user-data/aniyomi/reset_button_title" to MPV.mpvFormat.MPV_FORMAT_STRING,
            "user-data/aniyomi/toggle_button" to MPV.mpvFormat.MPV_FORMAT_STRING,
            "user-data/aniyomi/switch_episode" to MPV.mpvFormat.MPV_FORMAT_STRING,
            "user-data/aniyomi/pause" to MPV.mpvFormat.MPV_FORMAT_STRING,
            "user-data/aniyomi/seek_by" to MPV.mpvFormat.MPV_FORMAT_STRING,
            "user-data/aniyomi/seek_to" to MPV.mpvFormat.MPV_FORMAT_STRING,
            "user-data/aniyomi/seek_by_with_text" to MPV.mpvFormat.MPV_FORMAT_STRING,
            "user-data/aniyomi/seek_to_with_text" to MPV.mpvFormat.MPV_FORMAT_STRING,
            "user-data/aniyomi/launch_int_picker" to MPV.mpvFormat.MPV_FORMAT_STRING,
            "user-data/aniyomi/show_seek_text" to MPV.mpvFormat.MPV_FORMAT_STRING,
        ).forEach { (name, format) ->
            mpv.observeProperty(name, format)
        }
    }

    private fun UniFile.writeText(text: String) {
        this.openOutputStream().use {
            it.write(text.toByteArray())
        }
    }

    private fun setupAudio() {
        mpv.setOptionString("alang", audioPreferences.preferredAudioLanguages.get())
        mpv.setOptionString("audio-delay", (audioPreferences.audioDelay.get() / 1000.0).toString())
        mpv.setOptionString("audio-pitch-correction", audioPreferences.enablePitchCorrection.get().toString())
        mpv.setOptionString("volume-max", (audioPreferences.volumeBoostCap.get() + 100).toString())
        // AM (AUDIO_UNDERRUN_ON_VO_RECONFIG_FIX) -->
        // mpv's default audio-buffer (~0.2s) is small enough that any transient
        // scheduling hiccup can starve it - confirmed via full logcat captures that
        // this happens on EVERY vo surface swap (both PlayerActivity finishing and
        // reopening), not just a specific reattach path: mpv logs its own internal
        // "event: playback-restart" -> "starting audio playback" -> immediately
        // "Audio device underrun detected." every single time, including on a
        // genuinely fresh cold start with no prior session at all. This is a known,
        // still-open upstream mpv/libplacebo behavior (see mpv-player/mpv#13676 -
        // same "vo=gpu-next" + backgrounding trigger, same underrun signature, no
        // upstream fix landed) rather than anything specific to this app's surface-
        // reattach logic - HWDEC_REATTACH_FIX/VO_REATTACH_FIX/VO_REATTACH_FIX above
        // already eliminate every REDUNDANT reconfigure; this is the one genuine,
        // first-time vo reconfigure per attach, which mpv itself always treats as a
        // playback-restart. A larger buffer doesn't stop mpv from restarting the
        // audio device, but the restart has a bigger cushion to refill from before
        // audibly running dry - mpv-player/mpv#13189 reports this working well for
        // an analogous underrun class. Needs on-device confirmation: does this
        // reduce/eliminate the underrun audibly, and does 1 second introduce any
        // perceptible added latency on seeks/track switches.
        mpv.setOptionString("audio-buffer", "1.0")
        // <-- AM (AUDIO_UNDERRUN_ON_VO_RECONFIG_FIX)
        // Keep the audio stream open while a seek drains and refills it. Without
        // this, Android can close and reopen the output, producing a physical
        // connect/disconnect click rather than a discontinuity in the content.
        mpv.setOptionString("audio-stream-silence", "yes")

        audioPreferences.audioChannels.get().let {
            mpv.setPropertyString(it.property, it.value)
        }
    }

    // AM (AUDIO_FOCUS_ORPHAN_FIX) -->

    /**
     * Deliberately NOT called automatically from init{} (unlike the rest of
     * setupAudio() above, which is - those are just mpv option config, harmless
     * even for a player that turns out to be an immediately-discarded orphan).
     * Requesting audio focus is different: it's a live, OS-visible claim, and
     * every MPVPlayer construction used to make one unconditionally at
     * construction time - including for a player that PlayerMediaHolder.adopt()
     * is about to determine is an orphan (a duplicate ViewModel's own player,
     * discarded in favor of an already-adopted canonical one). The Service's own
     * bind is asynchronous, so there's a real gap between "orphan is constructed
     * and requests focus" and "orphan is identified and released" - during which
     * the actually-playing canonical player receives a live AUDIOFOCUS_LOSS
     * notification from the OS (since it's this same app requesting focus again),
     * forcing onAudioFocusChange() to pause it. A plausible match for reported
     * audio "flickering in and out" right around a PIP re-entry attempt, since
     * that's exactly the kind of moment a fresh ViewModel/player construction can
     * occur. PlayerViewModel.bindToService() calls this explicitly now, only once
     * it's confirmed (via PlayerMediaHolder.hasAdoptedPlayer, checked before
     * calling adopt()) that this is a genuinely first-ever adoption - an
     * already-canonical player from a prior session already holds focus from when
     * it was originally constructed and never needs to re-request it.
     */
    fun requestAudioFocus(): Boolean {
        val request = AudioFocusRequestCompat.Builder(AudioManagerCompat.AUDIOFOCUS_GAIN).also {
            it.setAudioAttributes(
                AudioAttributesCompat.Builder().setUsage(AudioAttributesCompat.USAGE_MEDIA)
                    .setContentType(AudioAttributesCompat.CONTENT_TYPE_MUSIC).build(),
            )
            it.setOnAudioFocusChangeListener(this)
        }.build()
        val result = AudioManagerCompat.requestAudioFocus(audioManager, request)
        if (result == AudioManager.AUDIOFOCUS_REQUEST_FAILED) return false
        audioFocusRequest = request
        return true
    }
    // <-- AM (AUDIO_FOCUS_ORPHAN_FIX)

    private fun setupSubtitlesOptions() {
        mpv.setOptionString("sub-delay", (subtitlePreferences.subtitlesDelay.get() / 1000.0).toString())
        mpv.setOptionString("sub-speed", subtitlePreferences.subtitlesSpeed.get().toString())
        mpv.setOptionString(
            "secondary-sub-delay",
            (subtitlePreferences.subtitlesSecondaryDelay.get() / 1000.0).toString(),
        )

        mpv.setOptionString("sub-font", subtitlePreferences.subtitleFont.get())
        subtitlePreferences.overrideSubsASS.get().let {
            mpv.setOptionString("sub-ass-override", it.value)
            if (it != SubtitleAssOverride.No) {
                mpv.setOptionString("sub-ass-justify", "yes")
            }
        }
        mpv.setOptionString("sub-font-size", subtitlePreferences.subtitleFontSize.get().toString())
        mpv.setOptionString("sub-bold", if (subtitlePreferences.boldSubtitles.get()) "yes" else "no")
        mpv.setOptionString("sub-italic", if (subtitlePreferences.italicSubtitles.get()) "yes" else "no")
        mpv.setOptionString("sub-justify", subtitlePreferences.subtitleJustification.get().value)
        mpv.setOptionString("sub-color", subtitlePreferences.textColorSubtitles.get().toColorHexString())
        mpv.setOptionString(
            "sub-back-color",
            subtitlePreferences.backgroundColorSubtitles.get().toColorHexString(),
        )
        mpv.setOptionString("sub-outline-color", subtitlePreferences.borderColorSubtitles.get().toColorHexString())
        mpv.setOptionString("sub-outline-size", subtitlePreferences.subtitleBorderSize.get().toString())
        mpv.setOptionString("sub-border-style", subtitlePreferences.borderStyleSubtitles.get().value)
        mpv.setOptionString("sub-shadow-offset", subtitlePreferences.shadowOffsetSubtitles.get().toString())
        mpv.setOptionString("sub-pos", subtitlePreferences.subtitlePos.get().toString())
        mpv.setOptionString("sub-scale", subtitlePreferences.subtitleFontScale.get().toString())

        val showBlackBars = if (subtitlePreferences.subtitleBlackBars.get()) "yes" else "no"
        mpv.setOptionString("sub-ass-force-margins", showBlackBars)
        mpv.setOptionString("sub-use-margins", showBlackBars)
    }

    override fun eventProperty(property: String) {
        handler.post {
            if (isReleased) return@post
        }
    }

    override fun eventProperty(property: String, value: Long) {
        handler.post {
            if (isReleased) return@post
            // AM (ONE_ENTRY_RULE)
            if (property == "remaining-file-loops") _eventFlow.tryEmit(Event.RemainingFileLoops(value))
        }
    }

    override fun eventProperty(property: String, value: Boolean) {
        handler.post {
            if (isReleased) return@post
            when (property) {
                "eof-reached" -> _eventFlow.tryEmit(Event.EOF(value))
                // AM (MEDIASESSION_EVENT_DRIVEN_FIX) -->
                // A genuine mpv property-change event, not a copy of some other
                // component's own state - fires exactly once per real pause/resume
                // toggle, whatever the source (UI tap, MediaSession callback, an
                // internal freeze-pause around an episode switch). Consumers that
                // only care about genuine user-facing pause/resume (as opposed to
                // internal transitional pauses) can filter on their own context if
                // that distinction matters to them - this event just reports what
                // mpv itself actually did, honestly.
                // <-- AM (MEDIASESSION_EVENT_DRIVEN_FIX)
                "pause" -> _eventFlow.tryEmit(Event.PauseChanged(value))
            }
        }
    }

    override fun eventProperty(property: String, value: String) {
        handler.post {
            if (isReleased) return@post
            when (property.substringBeforeLast("/")) {
                "user-data/aniyomi" -> _eventFlow.tryEmit(Event.LuaEvent(property, value))
            }
        }
    }

    override fun eventProperty(property: String, value: Double) {
        handler.post {
            if (isReleased) return@post
        }
    }

    override fun eventProperty(property: String, value: MPVNode) {
        handler.post {
            if (isReleased) return@post
        }
    }

    override fun event(eventId: Int, data: MPVNode) {
        handler.post {
            if (isReleased) return@post
            when (eventId) {
                MPV.mpvEvent.MPV_EVENT_FILE_LOADED -> _eventFlow.tryEmit(Event.FileLoaded)
                MPV.mpvEvent.MPV_EVENT_PLAYBACK_RESTART -> {
                    // AM (MEDIASESSION_EVENT_DRIVEN_FIX) -->
                    // mpv fires this on every playback discontinuity - overwhelmingly
                    // a user seek, also after unpausing in some cases. This was
                    // already being received (for an isExiting reset - removed, see
                    // ISEXITING_SPLIT_FIX below) but silently discarded otherwise -
                    // nothing downstream could react to a seek actually happening.
                    // PlaybackState's speed+timestamp lets the OS interpolate the seek
                    // bar during ordinary steady playback, but a seek is exactly the
                    // one case interpolation can't predict - the position just jumped.
                    // This is the signal to push a corrected position immediately
                    // instead of waiting for a periodic backstop to eventually catch
                    // up.
                    // <-- AM (MEDIASESSION_EVENT_DRIVEN_FIX)
                    // AM (ISEXITING_SPLIT_FIX) -->
                    // Used to also reset isExiting = false here - removed. Matched
                    // neither replacement field's meaning; see their declaration
                    // near the top of this class for why.
                    // <-- AM (ISEXITING_SPLIT_FIX)
                    _eventFlow.tryEmit(Event.PlaybackRestart)
                }
                MPV.mpvEvent.MPV_EVENT_END_FILE -> _eventFlow.tryEmit(Event.EndFile(data))
            }
        }
    }

    override fun logMessage(prefix: String, level: Int, text: String) {
        if (level == MPV.mpvLogLevel.MPV_LOG_LEVEL_ERROR) {
            if (text.startsWith(TRACK_LOAD_FAILURE)) {
                val url = text.removePrefix(TRACK_LOAD_FAILURE).substringBeforeLast(".")
                _eventFlow.tryEmit(Event.TrackLoadFailure(url))
            }
        }

        val logPriority = when (level) {
            MPV.mpvLogLevel.MPV_LOG_LEVEL_FATAL, MPV.mpvLogLevel.MPV_LOG_LEVEL_ERROR -> LogPriority.ERROR
            MPV.mpvLogLevel.MPV_LOG_LEVEL_WARN -> LogPriority.WARN
            MPV.mpvLogLevel.MPV_LOG_LEVEL_INFO -> LogPriority.INFO
            else -> LogPriority.VERBOSE
        }
        if (text.contains("HTTP error")) httpError = text.removePrefix("http: ")
        logcat("$TAG/$prefix", logPriority) { text }
    }

    override fun onAudioFocusChange(focusChange: Int) {
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                val oldRestore = restoreAudioFocus
                val wasPlayerPaused = mpv.getPropertyBoolean("pause") ?: true
                mpv.setPropertyBoolean("pause", true)
                restoreAudioFocus = {
                    oldRestore()
                    if (!wasPlayerPaused) mpv.setPropertyBoolean("pause", false)
                }
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                mpv.command("multiply", "volume", "0.5")
                restoreAudioFocus = {
                    mpv.command("multiply", "volume", "2")
                }
            }

            AudioManager.AUDIOFOCUS_GAIN -> {
                restoreAudioFocus()
                restoreAudioFocus = {}
            }

            AudioManager.AUDIOFOCUS_REQUEST_FAILED -> {
                logcat(TAG, LogPriority.DEBUG) { "didn't get audio focus" }
            }
        }
    }

    fun onKey(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_MULTIPLE || KeyEvent.isModifierKey(event.keyCode)) {
            return false
        }

        var mapped = KeyMapping[event.keyCode]
        if (mapped == null) {
            // Fallback to produced glyph
            if (!event.isPrintingKey) {
                if (event.repeatCount == 0) {
                    logcat(TAG, LogPriority.DEBUG) { "Unmapped non-printable key ${event.keyCode}" }
                }
                return false
            }

            val ch = event.unicodeChar
            if (ch.and(KeyCharacterMap.COMBINING_ACCENT) != 0) {
                return false // dead key
            }
            mapped = ch.toChar().toString()
        }

        if (event.repeatCount > 0) {
            return true // eat event but ignore it, mpv has its own key repeat
        }

        val mod: MutableList<String> = mutableListOf()
        event.isShiftPressed && mod.add("shift")
        event.isCtrlPressed && mod.add("ctrl")
        event.isAltPressed && mod.add("alt")
        event.isMetaPressed && mod.add("meta")

        val action = if (event.action == KeyEvent.ACTION_DOWN) "keydown" else "keyup"
        mod.add(mapped)
        mpv.command(action, mod.joinToString("+"))

        return true
    }

    // ===== End events =====

    fun getHttpError(): String? {
        return httpError
    }

    fun resetHttpError() {
        httpError = null
    }

    fun release() {
        if (isReleased) return
        isReleased = true
        // AM (ONE_STATS_PAGE)
        statisticsScope.cancel()

        audioFocusRequest?.let {
            AudioManagerCompat.abandonAudioFocusRequest(audioManager, it)
        }
        audioFocusRequest = null

        handler.removeCallbacksAndMessages(null)
        mpv.removeObserver(this)
        mpv.removeLogObserver(this)
        // AM (RELEASE_SURFACE_DETACH_FIX) -->
        // Explicitly detach before close(), not left to whatever surfaceDestroyed()
        // callback may or may not still be pending. This matters most for the
        // orphan-dedup path in PlayerViewModel.bindToService(): the orphaned
        // player's mpv can still have a real, live Android Surface attached to it
        // from MpvSurface's first, pre-bind Compose composition - that Surface only
        // gets properly torn down later, reactively, once playerReady flips and
        // Compose rebuilds away from this player, which happens strictly after
        // release() already ran here. Without this, close() tears down the native
        // mpv/EGL context while a real hardware Surface is still attached to it -
        // an abrupt teardown, not a clean one, and a plausible source of a wedged
        // GPU/decoder driver state that can affect the very next Surface attached
        // moments later (the canonical player's own reattach) - matching a
        // permanent "buffers indefinitely" stall on reopen that a fresh episode
        // load (which gets a fresh decoder session) sidesteps. Safe to call
        // unconditionally: detaching an already-detached/never-attached surface is
        // the same no-op MpvSurface's own surfaceDestroyed() already relies on.
        // AM (A_THE_UI_THREAD_DOES_NOT_WAIT_ON_MPV) -->
        // Pending cache writes are discarded and the handle is marked closed
        // before anything frees it. shutdownNow only drops what has not started
        // - a write already inside mpv cannot be interrupted out of a JNI call -
        // so nativeLock below is what actually waits for it.
        cacheWrites.shutdownNow()
        synchronized(nativeLock) {
            nativeClosed = true
        }
        // <-- AM (A_THE_UI_THREAD_DOES_NOT_WAIT_ON_MPV)
        mpv.detachSurface()
        // <-- AM (RELEASE_SURFACE_DETACH_FIX)
        mpv.close()
        // AM (PERSISTENT_SURFACE_ARCHITECTURE) -->
        // The one place the persistent SurfaceTexture actually gets released -
        // release() is only ever called when the player itself is being
        // permanently torn down, not on ordinary backgrounding (which never
        // touches the surface at all - see persistentSurfaceTexture's own doc
        // comment).
        persistentSurfaceTexture?.release()
        persistentSurfaceTexture = null
        // <-- AM (PERSISTENT_SURFACE_ARCHITECTURE)
    }

    sealed interface Event {
        data object FileLoaded : Event
        data class EOF(val value: Boolean) : Event
        data class TrackLoadFailure(val url: String) : Event
        data class EndFile(val node: MPVNode) : Event
        data class LuaEvent(val property: String, val value: String) : Event

        // AM (ONE_ENTRY_RULE) -->
        /**
         * mpv's own count of the loops the open file has left.
         *
         * mpv lowers it by exactly one at the moment a file wraps on a FINITE
         * loop-file count (player/playloop.c, handle_loop_file); `inf` is never
         * counted down, so it reports nothing. Everything else that changes it
         * SETS it to the loop-file option's value rather than lowering it:
         * writing loop-file (player/command.c) and loading a file
         * (player/loadfile.c). A seek or a pause does not touch it. So within one
         * file, a drop of exactly one is a wrap.
         */
        data class RemainingFileLoops(val value: Long) : Event
        // <-- AM (ONE_ENTRY_RULE)

        // AM (MEDIASESSION_EVENT_DRIVEN_FIX) -->
        data class PauseChanged(val paused: Boolean) : Event
        data object PlaybackRestart : Event
        // <-- AM (MEDIASESSION_EVENT_DRIVEN_FIX)
    }

    companion object {
        // AM (COMPANION_BUILT_AHEAD): see the creation block in init.
        private val CREATION_LOCK = Any()

        private const val TAG = "mpv"
        private const val MPV_DIR = "mpv"
        const val TRACK_LOAD_FAILURE = "Can not open external file "

        // AM (A_COMPANION_IS_ONLY_A_SOUND): load-scripts for the scripts folder,
        // the rest for mpv's built-in scripts - option names as in mpv's
        // options/options.c.
        private val AUDIO_ONLY_DISABLED_SCRIPT_OPTIONS = listOf(
            "load-scripts",
            "osc",
            "ytdl",
            "load-stats-overlay",
            "load-console",
            "load-auto-profiles",
            "load-select",
            "load-positioning",
            "load-commands",
            "load-context-menu",
        )
    }
}
