package aniyomi.ui.browse.scroller

import eu.kanade.tachiyomi.ui.player.RecentPositionManager
import eu.kanade.tachiyomi.ui.player.mpv.MPVPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// AM (BROWSE_SCROLLER) -->
/**
 * A fixed set of mpv instances, lent to whichever cards are near the one being
 * looked at.
 *
 * Fixed, and never destroyed while the feed is open, for a reason worth
 * recording. `MPV.close()` cancels a session scope that runs on
 * Dispatchers.Default and then calls nativeDestroy(), which frees the native
 * context - and cancellation is cooperative, so a session coroutine already
 * inside a native call keeps going while the context it is using is freed.
 * That is a use-after-free, and it shows up as "pthread_mutex_lock called on a
 * destroyed mutex" and a null SIGSEGV on Dispatchers.Default or on mpv's own
 * event threads.
 *
 * The app's real player never meets it because it builds one instance and
 * keeps it. An earlier version of this pool created and destroyed an instance
 * per card as the feed scrolled, which met it constantly. Instances are
 * created once here and reassigned by loading a different file into them,
 * which is an ordinary loadfile and touches none of that teardown path; they
 * are destroyed once, when the feed itself goes away.
 *
 * The proper fix belongs in mpv-android-vidi - joining the session scope
 * before nativeDestroy, and keeping the native context alive for the duration
 * of any call into it. Until then this keeps the churn out of the crash.
 *
 * Multiple instances are themselves fine: `is.xyz.mpv.MPV` keeps its
 * mpv_handle in a per-object field and dispatches events per instance, with
 * only the JavaVM pointer genuinely process-global (read from
 * mpv-android-vidi's mpv_context.cpp and globals.h).
 */
// AM (FEEDS_SHARE_THEIR_PLAYERS) -->
// One pool for every feed, where each had its own: see ScrollerSession.pool. A
// feed borrows through its [Feed], and up to [CAPACITY] at once as before.
//
// And none is built on the main thread. Each slot is two instances of mpv -
// config files written, mpv initialised, every option set - and they were built
// inside the call of the card that needed them, which is while the feed was
// being scrolled. They are built one at a time off it, ahead of being asked for
// ([Feed.prepare]), and a card that gets there first waits without holding
// anything up. Everything else here is the main thread's.
class ScrollerPlayerPool(
    private val factory: MPVPlayer.Factory,
    val videoOutput: String,
    // AM (SESSION_KEYED_TEMP_POSITIONS): handed to each instance it builds -
    // see ScrollerPlayer's own parameter.
    private val positions: RecentPositionManager,
) {

    /** A slot holds one instance for the life of the pool. */
    private class Slot(val player: ScrollerPlayer) {
        /** Who has it, and for which of its cards. Both null while it is free. */
        var feed: Feed? = null
        var cardId: Long? = null

        /**
         * AM (BROWSE_SCROLLER_RETENTION): the card gave this instance back but
         * its file is still loaded, so coming back to the card is a resume
         * rather than a reload. A retained slot is invisible to [Feed.get] - its
         * card must not draw a surface it no longer owns - and is reclaimed
         * before any slot a card is actually using.
         */
        var retained: Boolean = false

        /** Bumped on every assignment, so the least recently used is findable. */
        var lastUsed: Long = 0

        fun free() {
            feed = null
            cardId = null
            retained = false
            player.reset()
        }
    }

    private val slots = mutableListOf<Slot>()
    private var useCounter = 0L

    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private val builder = Dispatchers.IO.limitedParallelism(1)

    /** Slots being built, and cards waiting for one. */
    private var building = 0
    private var waiting = 0

    /** Bumped when a waiting card should look again. */
    private val changes = MutableStateFlow(0)
    private var isDestroyed = false

    /** Has [count] slots free or on their way, as far as [MAX_SLOTS] goes. */
    private fun build(count: Int) {
        val missing = count - building - slots.count { it.feed == null }
        repeat(minOf(missing, MAX_SLOTS - slots.size - building)) {
            building++
            scope.launch {
                val player = withContext(builder) {
                    ScrollerPlayer(
                        factory.create(videoOutput, audioOnly = false),
                        // AM (A_COMPANION_IS_ONLY_A_SOUND): the slot's companion.
                        factory.create(videoOutput, audioOnly = true),
                        positions,
                    )
                }
                building--
                // It cannot be stopped part way, so one that lands late goes then.
                if (isDestroyed) player.release() else slots += Slot(player)
                changes.value++
            }
        }
    }

    /** The one place instances are actually destroyed: the feeds closing. */
    fun destroy() {
        isDestroyed = true
        slots.forEach { it.player.release() }
        slots.clear()
        changes.value++
    }

    /**
     * One feed's hold on the pool, by its own card ids, which mean nothing in
     * another feed.
     *
     * [onEvict] names the card whose slot was taken, so the feed can drop
     * whatever it was holding for it (its frame state, its retention timer,
     * its cache registration). A reassignment is that card's instance ending,
     * and the only place it can be observed.
     */
    inner class Feed(private val onEvict: (Long) -> Unit) {

        private fun held(): List<Slot> = slots.filter { it.feed === this }

        private fun slotFor(cardId: Long): Slot? = slots.firstOrNull { it.feed === this && it.cardId == cardId }

        fun get(cardId: Long): ScrollerPlayer? = slotFor(cardId)?.takeIf { !it.retained }?.player

        // AM (BROWSE_SCROLLER_RETENTION) -->
        /**
         * Keeps [cardId]'s file loaded while no card is drawing it.
         *
         * Nothing is stopped: the instance stays open, paused, on the frame it
         * reached, so the card returning to it resumes rather than reloads. The
         * slot is still reclaimable - [acquire] takes a retained slot before it
         * takes one from a card on screen - so a feed being scrolled is never
         * starved by what it left behind.
         */
        fun retain(cardId: Long) {
            val slot = slotFor(cardId) ?: return
            slot.retained = true
            slot.player.pause()
        }
        // <-- AM (BROWSE_SCROLLER_RETENTION)

        /** Has instances built ahead of need, for a feed about to hold [count] of them. */
        fun prepare(count: Int) = build(minOf(count, CAPACITY) - held().size)

        /**
         * Lends [cardId] an instance, waiting for one to be built where there is
         * none to give. Null once the pool is destroyed.
         *
         * A feed holding all it may gives up its least recently used, which
         * means a different file loaded into an instance that stays alive.
         */
        suspend fun acquire(cardId: Long): ScrollerPlayer? {
            while (!isDestroyed) {
                // AM (BROWSE_SCROLLER_RETENTION): a retained slot is this card's
                // own, still loaded - taking it back is the whole point.
                val slot = slotFor(cardId) ?: takeSlot()
                if (slot != null) {
                    slot.feed = this
                    slot.cardId = cardId
                    slot.retained = false
                    slot.lastUsed = ++useCounter
                    return slot.player
                }
                val seen = changes.value
                waiting++
                try {
                    build(waiting)
                    changes.first { it != seen }
                } finally {
                    waiting--
                }
            }
            return null
        }

        /**
         * A slot with nothing in it, or null while one is still to come.
         *
         * A free slot before a used one, always. Taking the least recently
         * used without that distinction meant a card still on screen could
         * have its instance taken by a card entering the window - and since
         * the card scrolled back to is the one used longest ago, it was
         * reliably the victim. It then had no instance and nothing asked it to
         * load again.
         */
        private fun takeSlot(): Slot? {
            val held = held()
            val from = if (held.size < CAPACITY) {
                slots.firstOrNull { it.feed == null }?.let { return it }
                if (building > 0 || slots.size < MAX_SLOTS) return null
                // All there may be are out: what any feed has left behind, then.
                slots
            } else {
                held
            }
            // AM (BROWSE_SCROLLER_RETENTION): retained slots first, oldest
            // of them, and only then one a card is still using.
            val victim = from.filter { it.retained }.minByOrNull { it.lastUsed }
                ?: held.ifEmpty { from }.minBy { it.lastUsed }
            // The feed that has it lets go of it, which frees it - see [release].
            victim.cardId?.let { victim.feed?.onEvict?.invoke(it) }
            if (victim.feed != null) victim.free()
            return victim
        }

        /**
         * Hands [cardId]'s instance back, stopping it but keeping it alive for
         * the next card that needs one, in this feed or another.
         */
        fun release(cardId: Long) {
            slotFor(cardId)?.free() ?: return
            if (waiting > 0) changes.value++
        }

        /**
         * Every instance a card is currently drawing.
         *
         * AM (BROWSE_SCROLLER_RETENTION): retained slots are left out - they are
         * paused and belong to no card, so play state and audio focus are not
         * theirs to be given.
         */
        fun forEach(action: (Long, ScrollerPlayer) -> Unit) =
            held().forEach { slot -> if (!slot.retained) slot.cardId?.let { action(it, slot.player) } }

        fun ids(): Set<Long> = held().mapNotNull { it.cardId }.toSet()
    }

    companion object {
        /**
         * Slots one feed may hold at once.
         *
         * One more than the window needs (the card being looked at, one
         * behind, two ahead). The spare matters: as the window moves, the card
         * entering it can ask for an instance before the card leaving has
         * given one back, and at exactly window size that request has to take
         * one from a card still on screen.
         *
         * The ceiling is hardware - MediaCodec instances are finite and fewer
         * at high resolutions - so this is the knob to turn down if a card
         * stops being able to open its file at all.
         */
        // AM (A_WINDOW_IS_WHAT_THE_POOL_IS_SIZED_FOR): the scroller's window
        // (WINDOW_BEHIND..WINDOW_AHEAD in BrowseSourceScroller) plus one spare,
        // so a step forward has somewhere to go without evicting a card still
        // in the window. Five cards either side inclusive, so six.
        //
        // Each slot is TWO mpv instances - video and its audio companion - so
        // this is the ceiling on live cores. What those cores cost is set by
        // their tier, not by this number: the two outermost cards sit on Far,
        // which is 8MiB forward and 8MiB back. Lower the limits before lowering
        // this, because a card outside the pool does not exist at all.
        const val CAPACITY = 6

        /**
         * Slots there may be for all feeds: the one being looked at, and the one
         * it was opened from, still loaded for coming back to. A third takes
         * over what the first left behind.
         */
        private const val MAX_SLOTS = CAPACITY * 2
    }
}
// <-- AM (FEEDS_SHARE_THEIR_PLAYERS)
// <-- AM (BROWSE_SCROLLER)
