package tachiyomi.domain.source.model

// AM (A_WHICH_ENTRIES_WERE_VIEWED_IS_A_BITMAP) -->
/**
 * Which entries of a sequence had been viewed when it passed over them, one bit
 * each.
 *
 * Exists because a single count cannot answer the question the skip threshold
 * asks. The setting is about a PAGE - how much of one must already have been
 * viewed before it is passed over instead of fetched - and a count for the
 * whole sequence says nothing about any page in it: at 1.0 one unviewed entry
 * in a thousand makes the entire region unskippable, and at 0.85 a region
 * averaging 0.90 will skip a page that is half unviewed. The bits are what let
 * each page be judged on its own entries.
 *
 * Indexed from the sequence's own head rather than from a page boundary, which
 * is what makes them survive the listing moving. Per-page counts would be tied
 * to the alignment they were recorded under, and a single entry added above the
 * sequence puts every one of those boundaries in the wrong place; a bit belongs
 * to an entry, and the entry is still the same entry.
 *
 * One bit per entry: 141 bytes for a thousand entries, against the 8 KB a
 * boxed set of ids would take. Immutable - [withPage] and [or] return new
 * instances - so a sequence read once can be shared for the length of a walk.
 */
class EntryBits private constructor(
    private val words: LongArray,
    /** Entries this describes, which is not words.size * 64. */
    val size: Int,
) {

    operator fun get(index: Int): Boolean {
        if (index < 0 || index >= size) return false
        return words[index ushr 6] and (1L shl (index and 63)) != 0L
    }

    /** How many of the entries in [from] until [until] were viewed. */
    fun viewedIn(from: Int, until: Int): Int {
        val start = from.coerceAtLeast(0)
        val end = until.coerceAtMost(size)
        if (start >= end) return 0
        var viewed = 0
        for (index in start until end) {
            if (get(index)) viewed++
        }
        return viewed
    }

    val viewedCount: Int
        get() = viewedIn(0, size)

    /** These bits with [page]'s flags appended, in order. */
    fun withPage(page: List<Boolean>): EntryBits {
        val merged = of(size + page.size) { index ->
            if (index < size) get(index) else page[index - size]
        }
        return merged
    }

    /** These bits with [other]'s laid over them at [offset], viewed winning. */
    fun or(other: EntryBits, offset: Int): EntryBits {
        val span = maxOf(size, offset + other.size)
        return of(span) { index ->
            // Viewed never becomes unviewed, so where the two describe the same
            // entry the answer is either saying yes - which is also why an
            // overlap needs no arithmetic to avoid counting twice.
            get(index) || other[index - offset]
        }
    }

    /**
     * These bits with [page]'s flags written over the span starting at [from].
     *
     * AM (A_DRIFT_IS_A_COUNT_NOT_A_CORRECTION): how a drifted bitmap is put
     * right. A page the walk loads inside a sequence says exactly which of its
     * entries are viewed, and exactly where they sit now, so those bits can be
     * replaced where they actually are rather than guessed at. Grows the bitmap
     * if the page reaches past its end.
     */
    fun withPageAt(from: Int, page: List<Boolean>): EntryBits {
        if (from < 0) return this
        val span = maxOf(size, from + page.size)
        return of(span) { index ->
            if (index >= from && index < from + page.size) page[index - from] else get(index)
        }
    }

    /**
     * Every offset between [from] and [from] + [maxShift] at which [actual]
     * could sit in these bits.
     *
     * AM (A_ONLY_A_UNIQUE_FIT_IS_EVIDENCE): a page in hand can say where it
     * really belongs in a bitmap that has lost its alignment - but only when
     * one offset survives. The caller resolves nothing on a list of two.
     *
     * What rules an offset out: viewed never becomes unviewed. History is only
     * ever added to, and the one thing that takes it away - clearing it - drops
     * every sequence with it. So an offset where the bitmap claims an entry was
     * viewed that is not viewed now is impossible. Entries watched since the
     * record was written turn 0s into 1s, which is expected and rules nothing
     * out.
     *
     * Which is why the unviewed positions are what carry the proof, and why a
     * page that is entirely viewed now proves nothing at all: every offset is
     * consistent with it. Below a threshold of 1.0 that cuts deeper than it
     * looks - a skip leaves unviewed entries inside the pages it crosses, so an
     * unviewed entry showing up where the bitmap has one is as easily the
     * entry that was never shown as the sign of a removal. Returned in
     * ascending order.
     */
    fun shiftsFor(from: Int, maxShift: Int, actual: List<Boolean>): List<Int> {
        if (actual.isEmpty() || from < 0) return emptyList()
        val fits = ArrayList<Int>()
        for (shift in 0..maxShift) {
            val start = from + shift
            // Compared over what the two have in common: the last page of a
            // sequence runs past its end, and a bitmap that has had a gap
            // closed is shorter than the page reaches.
            val span = minOf(actual.size, size - start)
            if (span <= 0) break
            var admissible = true
            for (index in 0 until span) {
                if (get(start + index) && !actual[index]) {
                    admissible = false
                    break
                }
            }
            if (admissible) fits.add(shift)
        }
        return fits
    }

    /**
     * These bits with [count] entries taken out of the front, viewed first.
     *
     * AM (A_DRIFT_IS_A_COUNT_NOT_A_CORRECTION): the working assumption for a
     * bitmap that has lost its alignment. A tail landing early says how many
     * entries were removed and not where, and the entries a listing drops are
     * ones that were there long enough to have been watched - so the earliest
     * viewed bits are taken first.
     *
     * AM (A_AN_UNVIEWED_BIT_IS_ONLY_DROPPED_WHEN_IT_HAS_TO_BE): viewed first
     * and not viewed only, because dropping a 0 makes a region read as more
     * covered than it is, which is the direction that hides what nobody saw.
     * They are dropped only when the viewed bits run out before the count does,
     * where arithmetic leaves no alternative: that many entries are gone and
     * there is nothing else left for them to have been.
     *
     * Where the bits actually went only affects what the bitmap says about
     * entries already behind the walk - anything below a matched page shifts by
     * the same amount whichever bits went - and [SourceCoverageSequence.spanClears]
     * discounts the count from every span until it is placed.
     */
    fun droppingFirstViewed(count: Int): EntryBits {
        if (count <= 0) return this
        val viewedToDrop = minOf(count, viewedCount)
        val unviewedToDrop = count - viewedToDrop
        var droppedViewed = 0
        var droppedUnviewed = 0
        val keep = ArrayList<Boolean>(size)
        for (index in 0 until size) {
            val viewed = get(index)
            if (viewed && droppedViewed < viewedToDrop) {
                droppedViewed++
                continue
            }
            if (!viewed && droppedUnviewed < unviewedToDrop) {
                droppedUnviewed++
                continue
            }
            keep.add(viewed)
        }
        return of(keep)
    }

    /** The raw words, for storage. */
    fun toByteArray(): ByteArray {
        val bytes = ByteArray((size + 7) / 8)
        for (index in 0 until size) {
            if (get(index)) {
                bytes[index / 8] = (bytes[index / 8].toInt() or (1 shl (index % 8))).toByte()
            }
        }
        return bytes
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is EntryBits || other.size != size) return false
        for (index in 0 until size) {
            if (get(index) != other[index]) return false
        }
        return true
    }

    override fun hashCode(): Int {
        var result = size
        for (index in 0 until size) {
            result = 31 * result + if (get(index)) 1 else 0
        }
        return result
    }

    override fun toString(): String = "EntryBits(size=$size, viewed=$viewedCount)"

    companion object {
        val EMPTY = EntryBits(LongArray(0), 0)

        fun of(size: Int, viewed: (Int) -> Boolean): EntryBits {
            if (size <= 0) return EMPTY
            val words = LongArray((size + 63) / 64)
            for (index in 0 until size) {
                if (viewed(index)) {
                    words[index ushr 6] = words[index ushr 6] or (1L shl (index and 63))
                }
            }
            return EntryBits(words, size)
        }

        fun of(flags: List<Boolean>): EntryBits = of(flags.size) { flags[it] }

        /** Reads back [toByteArray], which stores no length of its own. */
        fun from(bytes: ByteArray, size: Int): EntryBits = of(size) { index ->
            val byte = index / 8
            byte < bytes.size && bytes[byte].toInt() and (1 shl (index % 8)) != 0
        }
    }
}
// <-- AM (A_WHICH_ENTRIES_WERE_VIEWED_IS_A_BITMAP)
