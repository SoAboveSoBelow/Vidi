package tachiyomi.domain.source.model

// AM (A_A_SEQUENCE_IS_CONTENT_NOT_PAGES) -->
/**
 * One contiguous run of a listing the user has already walked past.
 *
 * WHAT A SEQUENCE IS. Its head, how many entries follow it, and its tail. No
 * page numbers, anywhere, and that is the whole design rather than an economy:
 * a page number is a statement about where content sat at one moment, and a
 * listing that has had anything added to the top of it has moved every entry in
 * it. Storing pages meant correcting them, and correcting them meant treating
 * ordinary new content as a reason to throw a sequence away.
 *
 * Entries are what the record is made of instead. The head urls say where the
 * sequence begins, [entryCount] says how far it goes, and the page length is
 * MEASURED on the page that found the head - because it cannot be assumed:
 * sources differ (23 entries per page on one source's popular listing, 24 on
 * its filtered one) and an extension can change its own structure between
 * releases. So the pages to pass over are derived at the moment of passing
 * them, from a length just observed, and nothing in the record goes stale.
 *
 * WHAT IT COSTS TO KEEP. Two anchor lists and three integers, whatever the
 * sequence's length - and the anchors that stop being at an end are dropped as
 * it grows. Two sequences that meet become one row and the two anchor lists
 * between them go; a page folded onto the end replaces the tail it extended
 * past. So the record shrinks as the region it describes gets bigger, which is
 * the opposite of the row-per-page coverage this replaced: that kept a row per
 * page reached forever, and two regions that became adjacent had no way to
 * recognise each other, because each row only described its own page.
 *
 * SEVERAL PER LISTING IS NORMAL. A walk leaves one sequence where the user
 * stopped; the next walk leaves another further down; a page whose parser
 * crashed leaves a gap between two. None of that is a fault, and the only thing
 * that was ever missing is the join when they meet - see [foldPage].
 *
 * ONE RUN MEANS ONE PROMISE: the user went past all of it. A page joins a
 * sequence only once the walk has seen the user reach a LATER page (see
 * [PageObservation]), so a sequence never includes the page they stopped on.
 */
data class SourceCoverageSequence(
    val sourceId: Long,
    val listingKey: String,
    /**
     * The sequence's first entry url, and its identity.
     *
     * The key a row is stored under, because it is the one thing about a
     * sequence that does not move: entries get added above it, the pages
     * renumber themselves around it, and this still names the same entry.
     */
    val headUrl: String,
    /** The first [ANCHOR_SPAN] urls of the sequence, [headUrl] included. */
    val headAnchors: List<String>,
    /** The last [ANCHOR_SPAN] urls of the sequence. */
    val tailAnchors: List<String>,
    /** Entries in the sequence, head and tail included. */
    val entryCount: Int,
    /**
     * How many of those had been viewed, for records written before
     * [viewedBits] existed.
     *
     * Authoritative only when [viewedBits] is empty. Otherwise it is the
     * bitmap's own count, and a page is judged on its own entries rather than
     * on this average - see [EntryBits].
     */
    val viewedCount: Int,
    // AM (A_WHICH_ENTRIES_WERE_VIEWED_IS_A_BITMAP)
    /** Which entries were viewed, indexed from this sequence's head. */
    val viewedBits: EntryBits = EntryBits.EMPTY,
    // AM (A_DRIFT_IS_A_COUNT_NOT_A_CORRECTION)
    /**
     * Entries removed from inside this sequence whose position is unknown.
     *
     * A tail landing early says HOW MANY entries went missing and nothing about
     * where, so from somewhere onwards every bit in [viewedBits] describes its
     * neighbour's entry. That is a thing to record rather than to guess at:
     * truncating the bitmap from the end would be asserting the removal
     * happened last, which is one possibility out of the whole sequence.
     *
     * Above zero, the bitmap is read through [alignedBits], which takes out the
     * first [drift] viewed entries on the assumption that what a listing drops
     * is something that had been there long enough to be watched. A guess, with
     * its error bounded by the count.
     *
     * AM (A_DRIFT_IS_RESOLVED_BY_COMPARING_WHAT_IS_THERE): and it is corrected
     * by travelling rather than by anything else stored here. A page the walk
     * loads is compared against the bitmap to find how far it has moved, the
     * gap above it is closed, and this count comes down by what that accounted
     * for - so where the drift lives is worked out from the record and the
     * pages in hand, not remembered beside it.
     *
     * AM (A_UNPLACED_DRIFT_IS_DISCOUNTED_NOT_PLACED): until it is, this many
     * entries of any span read from the bitmap are counted as unviewed - see
     * [spanClears]. The assumption about which bits moved is not load-bearing
     * for what gets skipped; only for what the bitmap says about entries the
     * walk has already gone past.
     */
    val drift: Int = 0,
    /**
     * Entries per full page when this sequence was last written.
     *
     * Kept for the usage screen, which counts in pages because that is what a
     * person browsing counts in. NOTHING decides anything on it - the length
     * used to work out what to skip is always the one measured this walk.
     */
    val pageLength: Int,
    val updatedAt: Long,
) {

    // AM (A_DRIFT_IS_A_COUNT_NOT_A_CORRECTION)
    /**
     * [viewedBits] shifted by the best assumption about where [drift] removed
     * entries from - see EntryBits.droppingFirstViewed.
     *
     * Computed once per read of the record rather than per page, since a span
     * check asks for it for every page a skip would cross.
     */
    val alignedBits: EntryBits by lazy(LazyThreadSafetyMode.NONE) {
        if (drift > 0) viewedBits.droppingFirstViewed(drift) else viewedBits
    }

    // AM (A_A_PARTIAL_BITMAP_IS_NOT_A_BITMAP) -->
    /**
     * Whether [viewedBits] describes the whole sequence.
     *
     * It may not. A record written before the bitmap existed carries only a
     * count, and folding a page onto one gives it bits for THAT page and
     * nothing else - two dozen bits against a thousand entries. The bitmap is
     * then not a bitmap of the sequence, and reading a span out of it is
     * reading past its end, where there are no bits and so nothing reads as
     * viewed.
     *
     * That was a live fault rather than a hypothetical: a 1176-entry region
     * with 24 bits on it stopped being skippable one page in, and the walk
     * fetched the rest of it a page at a time into the request budget.
     */
    val hasFullBitmap: Boolean
        get() = viewedBits.size >= entryCount
    // <-- AM (A_A_PARTIAL_BITMAP_IS_NOT_A_BITMAP)

    val viewedFraction: Float
        get() = if (entryCount == 0) {
            0f
        } else if (hasFullBitmap) {
            // Clamped because a bitmap can still hold bits of entries that have
            // since been removed, so its count can exceed what the sequence now
            // holds.
            ((alignedBits.viewedCount - drift).coerceAtLeast(0).toFloat() / entryCount).coerceAtMost(1f)
        } else {
            (viewedCount - drift).coerceAtLeast(0).toFloat() / entryCount
        }

    // AM (A_A_PAGE_IS_JUDGED_ON_ITS_OWN_ENTRIES) -->
    /**
     * Whether the entries from [from] until [until] of this sequence clear
     * [coveredFraction].
     *
     * The threshold is the user's tolerance for missing entries they went past
     * without the player ever recording them, not a measure of whether the
     * region was covered - the pass evidence already settled that. A card held
     * under PlayerPreferences.historyThresholdSeconds writes no history row, so
     * a sequence scrolled through end to end still reads around 0.71 viewed at
     * the median, which is why this is a setting and not 1.0.
     *
     * Asked of a PAGE's worth of entries, because that is what the setting is
     * about: at 1.0 only a page whose every entry was viewed may be passed
     * over, which is impossible to answer from a count for the whole sequence -
     * one unviewed entry in a thousand would make the whole region unskippable.
     * A span is given in entries rather than pages since the pages a span falls
     * on depend on where the listing has moved to.
     *
     * Falls back to the whole-sequence fraction for records written before the
     * bitmap existed, which is the old behaviour and no worse than it was.
     */
    fun spanClears(from: Int, until: Int, coveredFraction: Float): Boolean {
        val entries = (until.coerceAtMost(entryCount) - from.coerceAtLeast(0))
        if (entries <= 0) return false
        // AM (A_A_PARTIAL_BITMAP_IS_NOT_A_BITMAP): with no bits for this
        // sequence, or not enough of them to cover it, the average is what
        // there is - which is the behaviour these records had before the bitmap
        // existed, and no worse than it was.
        if (!hasFullBitmap) return viewedFraction >= coveredFraction
        // AM (A_DRIFT_IS_A_COUNT_NOT_A_CORRECTION): read through the aligned
        // bitmap, so a sequence that has lost entries is still judged per page
        // rather than falling back to an average that would skip a page with a
        // gap in it - or, at a strict threshold, skip nothing at all.
        val viewed = alignedBits.viewedIn(from, until)
        // AM (A_UNPLACED_DRIFT_IS_DISCOUNTED_NOT_PLACED) -->
        // The alignment is a working assumption, so the span may hold bits
        // belonging to entries further down, and that error runs BOTH ways: a
        // span can read more viewed than it is, which is the direction that
        // hides something nobody saw.
        //
        // It cannot be reasoned away from the bitmap either. Below 1.0 the skip
        // leaves unviewed entries inside the pages it crosses - at 0.95, up to
        // one in twenty of a page it never loaded - so the 0s in a drifted
        // region are not all where the bitmap says, and which side the
        // misalignment falls on is not knowable from the record.
        //
        // So the uncertainty is discounted rather than placed: up to [drift]
        // entries of this span could be misaligned, and they count as unviewed.
        // At 1.0 that stops a drifted sequence being skipped at all until the
        // drift is resolved, which is the only honest answer there; lower
        // thresholds skip wherever their own slack covers the count.
        val certain = (viewed - minOf(drift, entries)).coerceAtLeast(0)
        // <-- AM (A_UNPLACED_DRIFT_IS_DISCOUNTED_NOT_PLACED)
        return certain.toFloat() / entries >= coveredFraction
    }
    // <-- AM (A_A_PAGE_IS_JUDGED_ON_ITS_OWN_ENTRIES)

    companion object {
        /**
         * How much of a sequence must have been viewed before it may be
         * skipped, by default - the value SourcePreferences.browsePageSkipThreshold
         * starts at, and what a caller with no setting to read falls back to.
         *
         * 0.85 is measured rather than chosen: one 9-page walk of a heavily
         * viewed listing came in at 0.71 viewed at the median and 0.88 at the
         * maximum, so 0.90 and 1.00 would both have skipped nothing at all. The
         * cost of lowering it is the part that matters - at 0.85 a skipped
         * 24-entry page can pass over 3 entries that were never recorded, which
         * is the price of the trim reaching new entries sooner.
         */
        const val COVERED_FRACTION = 0.85f

        /**
         * Entry urls kept at each end of a sequence.
         *
         * Twenty-five rather than a handful because the page length is not
         * known when they are written: twenty-five entries is more than one
         * page of some sources and less of others, so a tail of this size is
         * read as a count of entries that may land anywhere in a page or span
         * two of them. Matching uses whatever part of it the page in hand can
         * hold.
         *
         * They are also what makes a match a position rather than a yes or no:
         * twenty-five consecutive urls found at an offset say how far the
         * listing has moved, where one url can only match or fail.
         */
        const val ANCHOR_SPAN = 25

        /**
         * Anchors that must line up before a sequence counts as found.
         *
         * A sequence IS its entries, and the anchors are the only part of them
         * worth storing: a string of viewed bits says nothing about where it
         * belongs, so some of the entries themselves have to be kept or there
         * is no way to recognise the region again. Ten is the threshold for
         * believing a position - one url can appear twice in a listing, ten of
         * them in the recorded order at one place cannot be a coincidence.
         *
         * Ten rather than the whole [ANCHOR_SPAN], because requiring all of it
         * would make a single entry removed anywhere in the anchors enough to
         * make the sequence unfindable forever.
         */
        const val MIN_ANCHOR_RUN = 10

        // AM (A_AN_END_IS_MATCHED_ON_ACCURACY_NOT_IDENTITY) -->
        /**
         * How much of the anchors compared at a position must line up for that
         * position to be the sequence's.
         *
         * Drift is not polite enough to happen between the anchors. An entry
         * removed inside the head block or inside the tail block is as ordinary
         * as one removed in the middle, and under an exact match either one
         * makes the whole block unmatchable: the end is declared absent, the
         * record is dropped, and a region the user has already walked is
         * rebuilt from nothing. Matching on accuracy is what stops a sequence
         * being abandoned over the one thing it keeps a drift count for.
         *
         * Four in five, which on [ANCHOR_SPAN] leaves room for five entries to
         * have gone from an end before the position stops being provable - far
         * past the one or two a listing loses in practice, and still far too
         * much agreement to arrive by chance. [MIN_ANCHOR_RUN] holds the floor
         * underneath it, so a short block compared near a page boundary cannot
         * satisfy the fraction with two urls.
         */
        const val ANCHOR_ACCURACY = 0.8f
        // <-- AM (A_AN_END_IS_MATCHED_ON_ACCURACY_NOT_IDENTITY)
    }
}

// AM (A_AN_END_IS_MATCHED_ON_ACCURACY_NOT_IDENTITY) -->
/**
 * How many of [recorded] appear in [actual], in the recorded order.
 *
 * The longest common subsequence, which is the measure the ends need and a
 * position-by-position comparison is not: an entry removed from the middle of a
 * block shifts everything after it, so comparing index against index scores a
 * single removal as a total mismatch while this scores it as one entry gone.
 * Order is kept, so it cannot be satisfied by the same urls in a different
 * arrangement - which is what makes a high score a position rather than a
 * resemblance.
 *
 * Both sides are at most [SourceCoverageSequence.ANCHOR_SPAN] long, so the
 * table this fills is small enough to run for every candidate position on a
 * page.
 */
internal fun anchorOverlap(recorded: List<String>, actual: List<String>): Int {
    if (recorded.isEmpty() || actual.isEmpty()) return 0
    var previous = IntArray(actual.size + 1)
    var current = IntArray(actual.size + 1)
    for (i in recorded.indices) {
        for (j in actual.indices) {
            current[j + 1] = if (recorded[i] == actual[j]) {
                previous[j] + 1
            } else {
                maxOf(previous[j + 1], current[j])
            }
        }
        val swap = previous
        previous = current
        current = swap
        current.fill(0)
    }
    return previous[actual.size]
}

/** The score a block of [span] entries has to reach to be believed. */
internal fun anchorsNeeded(span: Int): Int {
    val fraction = kotlin.math.ceil(span * SourceCoverageSequence.ANCHOR_ACCURACY).toInt()
    return minOf(span, maxOf(fraction, SourceCoverageSequence.MIN_ANCHOR_RUN))
}
// <-- AM (A_AN_END_IS_MATCHED_ON_ACCURACY_NOT_IDENTITY)

/**
 * A sequence found in the listing as it stands now.
 *
 * [firstIndex] is how many entries lie above its head, counted from the top of
 * the listing on this walk. It is walk-local by nature - it is what the record
 * deliberately does not store - and everything the walk decides is worked out
 * from it.
 */
data class LocatedSequence(
    val sequence: SourceCoverageSequence,
    val firstIndex: Long,
) {
    /** Entries above the sequence's last entry, counted from the top of the listing. */
    val lastIndex: Long
        get() = firstIndex + sequence.entryCount - 1
}

/** What a walk should do about the pages a located sequence covers. */
data class SequenceSkip(
    /** The page to continue at, which is always a page that will be loaded. */
    val nextPage: Long,
    /**
     * Entries of the sequence that sit at the start of [nextPage], which is
     * what the tail is checked against there.
     *
     * Zero only where the landing page is wholly inside the sequence and was
     * stopped at for the threshold: it holds unviewed entries rather than the
     * tail, and there is nothing of the record on it to verify.
     *
     * AM (A_EVERY_JUMP_LANDS_SOMEWHERE_IT_CAN_BE_CHECKED): a sequence ending on
     * a page boundary lands on its own last page, where this is the whole page.
     */
    val tailEntriesOnLanding: Int,
)

/**
 * How far a walk may skip from [page], given where this sequence's head was
 * found and which of its entries were viewed.
 *
 * [headOffset] is where the head sits in the page in hand, and may be negative
 * when the sequence began further up (see [matchHead]). [pageLength] is
 * measured, never assumed - that is why this takes it as an argument rather
 * than reading it off the record.
 *
 * Advances a page at a time, stopping at the first page that has to be fetched,
 * which is any of three things: a page holding entries past the sequence's end
 * (new content), the page the sequence ends inside (where the tail is checked),
 * or a page whose own entries do not clear [coveredFraction]. That last one is
 * what makes the threshold mean what the setting says: at 1.0 only a page whose
 * every entry was viewed is passed over, and a region of a thousand entries
 * with a handful unviewed is crossed in several hops instead of not at all.
 *
 * Null when there is nothing to skip, which includes the case of the very next
 * page failing the threshold.
 */
fun SourceCoverageSequence.skipFrom(
    page: Long,
    headOffset: Int,
    pageLength: Int,
    coveredFraction: Float,
): SequenceSkip? {
    if (pageLength <= 0) return null
    // AM (A_A_JUMP_STOPS_AT_THE_EARLIEST_THE_SEQUENCE_COULD_END): the record
    // says how long the sequence was and the drift says how many entries have
    // gone from inside it without saying where, so its end is anywhere from
    // here to the count. Jumping to the recorded end would land PAST the real
    // one, which is how the tail came to be looked for on a page that no longer
    // holds it - and then dropped for being absent.
    val earliestEnd = (entryCount - drift).coerceAtLeast(0)
    var pagesOn = 1
    while (true) {
        // Where the page [pagesOn] pages after this one begins, counted from
        // the sequence's head.
        val from = -headOffset + pagesOn * pageLength
        if (from >= earliestEnd) break
        if (from + pageLength > earliestEnd) break
        if (!spanClears(from, from + pageLength, coveredFraction)) break
        pagesOn++
    }
    if (pagesOn == 1) return null
    val landingFrom = -headOffset + pagesOn * pageLength
    return when {
        // AM (A_EVERY_JUMP_LANDS_SOMEWHERE_IT_CAN_BE_CHECKED): the sequence
        // ended exactly on the previous page's boundary, so the page after it
        // holds none of it and a jump there rests on the head match alone -
        // forty-seven pages crossed on one check at the start and none at the
        // end. So the jump lands one page SHORT, on the sequence's own last
        // page, where the whole page is its tail and the anchors can be matched.
        // One request, and it buys the far end of every jump.
        landingFrom >= earliestEnd -> SequenceSkip(
            nextPage = page + pagesOn - 1,
            tailEntriesOnLanding = pageLength,
        )
        // The sequence ends inside the landing page, so the tail is already
        // there to be checked and the page has to be fetched for the new
        // entries below it either way.
        landingFrom + pageLength > earliestEnd -> SequenceSkip(
            nextPage = page + pagesOn,
            tailEntriesOnLanding = (earliestEnd - landingFrom).coerceAtLeast(0),
        )
        // The landing page is wholly inside the sequence and failed the
        // threshold: it is fetched for the unviewed entries on it, and holds no
        // part of the tail to check.
        else -> SequenceSkip(nextPage = page + pagesOn, tailEntriesOnLanding = 0)
    }
}

/**
 * One loaded page, held by the walk until the user is seen to go past it.
 *
 * [viewedCount] is sampled when the page is folded in rather than when it was
 * loaded, and that is deliberate: the cards watched while the page sat on
 * screen are exactly the ones a load-time sample misses, and they are most of
 * the difference between a page reading 0.71 covered and reading covered.
 */
data class PageObservation(
    /** Entries above this page's first entry, counted from the top of the listing. */
    val firstIndex: Long,
    val entryCount: Int,
    // AM (A_WHICH_ENTRIES_WERE_VIEWED_IS_A_BITMAP)
    /** Which of this page's entries were viewed, in page order. */
    val viewed: List<Boolean>,
    val pageLength: Int,
    /** The page's entry urls, in order. */
    val urls: List<String>,
) {
    val lastIndex: Long
        get() = firstIndex + entryCount - 1

    val viewedCount: Int
        get() = viewed.count { it }
}

/** What folding a page into a listing's sequences comes to. */
sealed interface SequenceWrite {

    /** The page is already inside a sequence, so nothing is written. */
    data object None : SequenceWrite

    /**
     * Save [sequence], then delete the rows keyed by [dropHeads].
     *
     * Two sequences become one row, and a page folded above a sequence moves
     * its head, which is its key - so a write can leave a row behind that has
     * to go with it. Ordered: the save first, so a failure between the two
     * leaves a duplicate region rather than a hole, and a duplicate is
     * re-merged by the next page that lands on it.
     */
    data class Save(
        val sequence: SourceCoverageSequence,
        /**
         * Where the saved sequence now begins, counted in entries from the top
         * of the listing.
         *
         * Walk-local, like [LocatedSequence.firstIndex], and carried here
         * because a merge or a fold above a sequence moves its start - a walk
         * that kept the old position would fold the next page against a
         * sequence that is not where it thinks it is.
         */
        val firstIndex: Long,
        val dropHeads: List<String> = emptyList(),
    ) : SequenceWrite
}

/**
 * Folds one passed page into the sequences around it.
 *
 * Adjacency is in ENTRIES, not pages: a page sits against a sequence when its
 * first entry is the one after that sequence's last, which is a fact about
 * content and stays true however the listing renumbers itself.
 *
 * The four cases are every way a page can sit relative to its neighbours, and
 * the merge is the one this model exists for - a page landing between two
 * sequences joins them, and the anchors that stop being at an end are dropped,
 * so the record gets smaller as the region it covers gets bigger.
 *
 * The gap that produces two sequences in the first place is real rather than
 * theoretical: a page whose parser crashed is skipped with an empty result (see
 * BaseSourcePagingSource), so a walk can leave a hole and the join waits for a
 * walk on which that page parses.
 *
 * Interior pages are never re-counted - a page already inside a sequence
 * contributes nothing - so [SourceCoverageSequence.entryCount] stays a count of
 * distinct entries however many walks pass over it.
 */
fun List<LocatedSequence>.foldPage(
    sourceId: Long,
    listingKey: String,
    observation: PageObservation,
    now: Long,
): SequenceWrite {
    if (any { observation.firstIndex in it.firstIndex..it.lastIndex }) return SequenceWrite.None

    val before = firstOrNull { it.lastIndex == observation.firstIndex - 1 }
    val after = firstOrNull { it.firstIndex == observation.lastIndex + 1 }

    val headAnchors = observation.urls.take(SourceCoverageSequence.ANCHOR_SPAN)
    val tailAnchors = observation.urls.takeLast(SourceCoverageSequence.ANCHOR_SPAN)
    val base = SourceCoverageSequence(
        sourceId = sourceId,
        listingKey = listingKey,
        headUrl = observation.urls.firstOrNull().orEmpty(),
        headAnchors = headAnchors,
        tailAnchors = tailAnchors,
        entryCount = observation.entryCount,
        viewedCount = observation.viewedCount,
        // AM (A_WHICH_ENTRIES_WERE_VIEWED_IS_A_BITMAP)
        viewedBits = EntryBits.of(observation.viewed),
        pageLength = observation.pageLength,
        updatedAt = now,
    )

    return when {
        before != null && after != null -> SequenceWrite.Save(
            firstIndex = before.firstIndex,
            sequence = base.copy(
                headUrl = before.sequence.headUrl,
                headAnchors = before.sequence.headAnchors,
                tailAnchors = after.sequence.tailAnchors,
                entryCount = before.sequence.entryCount + observation.entryCount + after.sequence.entryCount,
                viewedCount = before.sequence.viewedCount + observation.viewedCount + after.sequence.viewedCount,
                // AM (A_WHICH_ENTRIES_WERE_VIEWED_IS_A_BITMAP): the three laid
                // end to end, in listing order, since that is what the indices
                // mean.
                viewedBits = before.sequence.viewedBits
                    .withPage(observation.viewed)
                    .or(after.sequence.viewedBits, before.sequence.entryCount + observation.entryCount),
            ),
            // The absorbed sequence's row, whose head is no longer a head.
            dropHeads = listOf(after.sequence.headUrl),
        )
        before != null -> SequenceWrite.Save(
            firstIndex = before.firstIndex,
            sequence = base.copy(
                headUrl = before.sequence.headUrl,
                headAnchors = before.sequence.headAnchors,
                entryCount = before.sequence.entryCount + observation.entryCount,
                viewedCount = before.sequence.viewedCount + observation.viewedCount,
                // AM (A_WHICH_ENTRIES_WERE_VIEWED_IS_A_BITMAP)
                viewedBits = before.sequence.viewedBits.withPage(observation.viewed),
            ),
        )
        after != null -> SequenceWrite.Save(
            firstIndex = observation.firstIndex,
            sequence = base.copy(
                tailAnchors = after.sequence.tailAnchors,
                entryCount = observation.entryCount + after.sequence.entryCount,
                viewedCount = observation.viewedCount + after.sequence.viewedCount,
                // AM (A_WHICH_ENTRIES_WERE_VIEWED_IS_A_BITMAP): this page's
                // bits first, since the head moved to it.
                viewedBits = EntryBits.of(observation.viewed)
                    .or(after.sequence.viewedBits, observation.entryCount),
            ),
            // The head moved to this page, and the head is the key.
            dropHeads = listOf(after.sequence.headUrl),
        )
        else -> SequenceWrite.Save(sequence = base, firstIndex = observation.firstIndex)
    }
}

/**
 * These located sequences with [write] applied, so a walk's view of the listing
 * stays the same as the table's.
 *
 * The position comes from the write rather than from the old entry: a merge or
 * a fold above a sequence changes where the surviving one begins.
 */
fun List<LocatedSequence>.applied(write: SequenceWrite.Save): List<LocatedSequence> {
    val head = write.sequence.headUrl
    return filterNot { it.sequence.headUrl == head || it.sequence.headUrl in write.dropHeads } +
        LocatedSequence(sequence = write.sequence, firstIndex = write.firstIndex)
}

/** What a page says about a sequence's head. */
sealed interface HeadMatch {

    /**
     * The head is here, this many entries into the page - negative if it began
     * in the page before.
     *
     * [missing] is how many of the recorded anchors were not in the listing at
     * that position: entries removed from inside the head block since the
     * record was written. Zero is the ordinary reading; anything above it is
     * drift the walk can see without travelling for it.
     */
    data class Found(val offset: Int, val missing: Int = 0) : HeadMatch

    /**
     * The head's first entry is here, and too little of what follows it is what
     * was recorded.
     *
     * Reported only where the page in hand could have held enough of the
     * anchors to judge them, so it is a disagreement rather than a sequence
     * that merely continues past the end of this page.
     * The sequence's content changed at its head, which makes the record
     * unusable AND unfindable - nothing else will ever match it - so this is
     * what stops a stale row from being searched for on every walk forever.
     */
    data class Changed(val offset: Int) : HeadMatch

    /** Not on this page. It may be further down, or not in the listing any more. */
    data object Absent : HeadMatch
}

/**
 * What [page] says about a sequence whose head is [anchors].
 *
 * A sequence is FOUND rather than looked up, which is what lets a listing gain
 * entries at the top without any of its records becoming wrong: the walk
 * searches the pages it is fetching anyway, and wherever the head turns up is
 * where the sequence now begins. Nothing is skipped until a head has been seen
 * this way - see [SourceCoverageSequence.MIN_ANCHOR_RUN] for how much of it has
 * to line up first.
 *
 * [carry] is the previous page's last entries, and its only job is the
 * boundary: anchors that begin near the end of one page continue into the next,
 * and a search of one page alone cannot see them whole. With a carry of
 * ANCHOR_SPAN every occurrence is found exactly once - a head beginning in the
 * last entries of THIS page is not matched here and is matched on the next
 * page, whose carry then holds its beginning. Which is why a found offset can
 * be negative: the head is that many entries back.
 */
fun matchHead(anchors: List<String>, carry: List<String>, page: List<String>): HeadMatch {
    if (anchors.isEmpty() || page.isEmpty()) return HeadMatch.Absent
    val window = carry + page
    val floor = minOf(anchors.size, SourceCoverageSequence.MIN_ANCHOR_RUN)
    // AM (A_A_POSITION_IS_SOUGHT_WHERE_IT_COULD_BE) -->
    // Most pages hold no part of most sequences, and that is settled by how
    // many of the anchors are on the page at all - counted once, against no
    // position in particular. Below the floor no position can reach the bar, so
    // the scoring is not run for any of them. The search still goes on, because
    // a head whose block was rewritten is exactly the row worth noticing, and
    // noticing it costs a comparison against one url.
    val anchorSet = anchors.toHashSet()
    val reachable = window.count { it in anchorSet } >= floor
    // <-- AM (A_A_POSITION_IS_SOUGHT_WHERE_IT_COULD_BE)
    var best: HeadMatch.Found? = null
    var bestScore = 0
    var changed: HeadMatch.Changed? = null
    for (start in window.indices) {
        val span = minOf(anchors.size, window.size - start)
        // Too little of the window left to judge this position. Every position
        // past it is shorter still, and the next page's carry will hold their
        // beginnings and measure them in full.
        if (span < floor) break
        // AM (A_A_POSITION_IS_SOUGHT_WHERE_IT_COULD_BE): where the head begins
        // is one of its own entries, whichever of them survived. An entry that
        // is not an anchor at all cannot be the first one, and scoring the
        // block from there would read a position one place off the real head as
        // almost as good as the head.
        if (window[start] !in anchorSet) continue
        // AM (A_AN_END_IS_MATCHED_ON_ACCURACY_NOT_IDENTITY): the head is a
        // block of entries that mostly survived, not a string that has to be
        // intact. An entry removed inside it shifts the rest, so what is asked
        // of the position is how much of the block is there in order.
        val score = if (reachable) {
            anchorOverlap(anchors.subList(0, span), window.subList(start, start + span))
        } else {
            0
        }
        if (score >= anchorsNeeded(span)) {
            // The nearest reading wins ties, so an unmoved head is preferred
            // to an equally good one further down the page.
            if (score > bestScore) {
                bestScore = score
                best = HeadMatch.Found(offset = start - carry.size, missing = span - score)
            }
            continue
        }
        // The recorded first entry is here and the block behind it is not, with
        // room on the page to have seen it whole: the head itself changed.
        if (changed == null && window[start] == anchors[0]) {
            changed = HeadMatch.Changed(start - carry.size)
        }
    }
    return best ?: changed ?: HeadMatch.Absent
}

// AM (A_A_TAIL_IS_MEASURED_NOT_ASSERTED) -->
/** What a landing page says about where a sequence actually ends. */
sealed interface TailMatch {

    /**
     * The tail ends [entries] into the landing page, against the [expected] the
     * entry count predicted.
     *
     * [drift] is the difference, and its sign is the whole point. Negative
     * means the tail arrived EARLY - entries inside the sequence have been
     * removed since it was recorded - and the count can simply be corrected,
     * because nothing the user has not seen appeared in the region. Positive
     * means entries were ADDED inside it, and those are entries the skip just
     * passed over without showing anyone, which is the one case a corrected
     * count must not paper over.
     */
    data class Found(val entries: Int, val expected: Int) : TailMatch {
        val drift: Int get() = entries - expected
    }

    /** Not where the count said, and not anywhere else on the landing page. */
    data object Absent : TailMatch
}

/**
 * Where [recorded]'s tail actually ends in [page], given that the entry count
 * predicted [expected] entries of it there.
 *
 * Measured rather than asserted, which is what the tail is stored for. A tail
 * that lands early says entries inside the sequence were removed, and that is
 * ordinary - a listing loses entries as well as gaining them - so the sequence
 * is corrected rather than discarded. Only [TailMatch.Absent] and a positive
 * drift mean the record cannot be trusted.
 *
 * Judged on accuracy rather than identity, for the reason the drift count
 * exists: an entry removed from inside the tail block is as ordinary as one
 * removed anywhere else in the sequence, and demanding the block back intact
 * reads that as a sequence that has ceased to exist. See
 * AM (A_AN_END_IS_MATCHED_ON_ACCURACY_NOT_IDENTITY).
 *
 * The best-agreeing position wins, and the nearest to what the count predicted
 * breaks a tie. That ordering matters both ways: a tail that really has moved
 * by one scores perfectly one entry over and imperfectly where it was, so drift
 * is found rather than rounded away, while a listing that repeats a url settles
 * on the reading the count was about.
 */
fun matchTail(recorded: List<String>, page: List<String>, expected: Int): TailMatch {
    if (recorded.isEmpty() || page.isEmpty() || expected <= 0) return TailMatch.Absent
    var best: Int? = null
    var bestScore = 0
    var bestEnds = false
    val floor = minOf(recorded.size, SourceCoverageSequence.MIN_ANCHOR_RUN)
    // AM (A_A_POSITION_IS_SOUGHT_WHERE_IT_COULD_BE): the same two gates as the
    // head. The last entry of a reading is inside the tail block by
    // construction, so a reading that ends on an entry the block never held is
    // not a reading of this tail, and a page holding too few of the anchors
    // holds no reading at all.
    val anchorSet = recorded.toHashSet()
    if (page.count { it in anchorSet } < floor) return TailMatch.Absent
    for (entries in (0..page.size).sortedBy { kotlin.math.abs(it - expected) }) {
        if (entries <= 0) continue
        if (page[entries - 1] !in anchorSet) continue
        val span = minOf(recorded.size, entries)
        // Too little of the block on this page to be a position rather than a
        // coincidence - one url at the right place is not an end.
        if (span < floor) continue
        val score = anchorOverlap(
            recorded.subList(recorded.size - span, recorded.size),
            page.subList(entries - span, entries),
        )
        if (score < anchorsNeeded(span)) continue
        // The last entry is the one the whole reading is about - it is where
        // the sequence ends - so a position that has it outranks a position
        // that merely agrees as much without it.
        val ends = page[entries - 1] == recorded.last()
        if (best == null || (ends && !bestEnds) || (ends == bestEnds && score > bestScore)) {
            best = entries
            bestScore = score
            bestEnds = ends
        }
    }
    return best?.let { TailMatch.Found(entries = it, expected = expected) } ?: TailMatch.Absent
}
// <-- AM (A_A_TAIL_IS_MEASURED_NOT_ASSERTED)

// AM (A_TWO_SEQUENCES_THAT_MEET_ARE_ONE) -->
/**
 * The write that joins this sequence to [other], or null if they do not meet.
 *
 * The case this exists for is two walks: one leaves a sequence, a later one
 * leaves another that reaches back into it, and nothing ever folded a page
 * between them because there is no gap to fold. Both are located by their own
 * head anchors, so where they sit is known in entries, and overlapping or
 * abutting ranges are the same region described twice.
 *
 * Which is also what the tail anchors are for beyond verification: when one
 * sequence's end falls inside another, the overlap is the part they both claim,
 * and the anchors at that end are what said where it really was.
 *
 * The viewed count of the absorbed part is pro-rated over the entries it
 * actually contributes, since what was counted of the overlap is already
 * counted once. An approximation, and the only one in the record: the exact
 * answer would need the viewed state of every entry, which is the per-entry
 * structure this model exists to not keep.
 */
fun LocatedSequence.mergedWith(other: LocatedSequence, now: Long): SequenceWrite.Save? {
    val first = if (firstIndex <= other.firstIndex) this else other
    val second = if (first === this) other else this
    if (second.firstIndex > first.lastIndex + 1) return null
    val lastIndex = maxOf(first.lastIndex, second.lastIndex)
    val entryCount = (lastIndex - first.firstIndex + 1).toInt()
    // Entries both claim. Clamped in Long and narrowed after, because the
    // indices are positions in a listing and the count is a size of one row.
    val overlap = (first.lastIndex - second.firstIndex + 1)
        .coerceIn(0L, second.sequence.entryCount.toLong())
        .toInt()
    val contributed = second.sequence.entryCount - overlap
    val contributedViewed = if (second.sequence.entryCount == 0) {
        0
    } else {
        (second.sequence.viewedCount.toLong() * contributed / second.sequence.entryCount).toInt()
    }
    // AM (A_WHICH_ENTRIES_WERE_VIEWED_IS_A_BITMAP): laid over each other at the
    // offset between their heads, viewed winning. Which also settles the
    // overlap exactly rather than by the pro-rata below: an entry both describe
    // gets one bit, so nothing is counted twice and nothing is estimated. The
    // pro-rata is kept only for records written before the bitmap existed.
    val mergedBits = first.sequence.viewedBits.or(
        second.sequence.viewedBits,
        (second.firstIndex - first.firstIndex).toInt(),
    )
    return SequenceWrite.Save(
        sequence = first.sequence.copy(
            entryCount = entryCount,
            viewedCount = (first.sequence.viewedCount + contributedViewed).coerceAtMost(entryCount),
            viewedBits = mergedBits,
            tailAnchors = if (second.lastIndex >= first.lastIndex) {
                second.sequence.tailAnchors
            } else {
                first.sequence.tailAnchors
            },
            updatedAt = now,
        ),
        firstIndex = first.firstIndex,
        dropHeads = listOf(second.sequence.headUrl),
    )
}
// <-- AM (A_TWO_SEQUENCES_THAT_MEET_ARE_ONE)
