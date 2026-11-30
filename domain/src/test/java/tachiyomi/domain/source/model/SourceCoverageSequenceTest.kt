package tachiyomi.domain.source.model

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode

/**
 * AM (A_A_SEQUENCE_IS_CONTENT_NOT_PAGES)
 *
 * Every case here is a way skipping or folding was observed to go wrong, kept
 * so it cannot go wrong the same way twice. The names say which promise is
 * being held.
 */
@Execution(ExecutionMode.CONCURRENT)
class SourceCoverageSequenceTest {

    private val pageLength = 24

    private fun sequence(
        headUrl: String = "/h/1",
        entryCount: Int = pageLength * 10,
        // Fully viewed unless a test says otherwise, so a case about folding or
        // finding does not have to restate the threshold it is not testing.
        viewedCount: Int = entryCount,
        headAnchors: List<String> = (1..12).map { "/h/$it" },
        tailAnchors: List<String> = (1..12).map { "/t/$it" },
    ) = SourceCoverageSequence(
        sourceId = 1L,
        listingKey = "popular|",
        headUrl = headUrl,
        headAnchors = headAnchors,
        tailAnchors = tailAnchors,
        entryCount = entryCount,
        viewedCount = viewedCount,
        viewedBits = viewedBits,
        drift = drift,
        pageLength = pageLength,
        updatedAt = 0L,
    )

    private fun located(
        sequence: SourceCoverageSequence,
        firstIndex: Long,
    ) = LocatedSequence(sequence = sequence, firstIndex = firstIndex)

    private fun observation(
        firstIndex: Long,
        entryCount: Int = pageLength,
        viewed: List<Boolean> = List(entryCount) { true },
        urls: List<String> = (1..entryCount).map { "/p/$it" },
    ) = PageObservation(
        firstIndex = firstIndex,
        entryCount = entryCount,
        viewed = viewed,
        pageLength = pageLength,
        urls = urls,
    )

    // AM (A_A_SEQUENCE_IS_CONTENT_NOT_PAGES) -->

    @Test
    fun `a sequence ending on the page that found it skips nothing`() {
        sequence(entryCount = pageLength)
            .skipFrom(page = 5, headOffset = 0, pageLength = pageLength, coveredFraction = 0.85f) shouldBe null
    }

    // AM (A_A_JUMP_STOPS_AT_THE_EARLIEST_THE_SEQUENCE_COULD_END)

    @Test
    fun `a drifted sequence is not jumped past its earliest possible end`() {
        // 72 recorded with 4 gone from somewhere, so the real end is anywhere
        // from entry 68 on. The jump stops on the page holding entry 68 rather
        // than past entry 72, and the tail is looked for from there.
        val drifted = sequence(entryCount = 72, drift = 4, viewedBits = EntryBits.of(72) { true })
        drifted.skipFrom(page = 5, headOffset = 0, pageLength = pageLength, coveredFraction = 0.5f) shouldBe
            SequenceSkip(nextPage = 7, tailEntriesOnLanding = 20)
    }

    @Test
    fun `drift of a whole page or more leaves nothing a span can vouch for`() {
        // Every entry of a page could be the misaligned one, so no threshold
        // above zero is met and the region is walked rather than crossed.
        val adrift = sequence(entryCount = 72, drift = pageLength, viewedBits = EntryBits.of(72) { true })
        adrift.skipFrom(page = 5, headOffset = 0, pageLength = pageLength, coveredFraction = 0.5f) shouldBe null
    }

    // AM (A_EVERY_JUMP_LANDS_SOMEWHERE_IT_CAN_BE_CHECKED)

    @Test
    fun `a sequence ending on a page boundary lands on its last page, to be checked there`() {
        // 72 entries from the top of page 5: pages 5, 6 and 7 are all sequence.
        // Landing on page 8 would hold none of it, so the jump stops at 7,
        // where the whole page is the tail.
        sequence(entryCount = pageLength * 3)
            .skipFrom(page = 5, headOffset = 0, pageLength = pageLength, coveredFraction = 0.85f) shouldBe
            SequenceSkip(nextPage = 7, tailEntriesOnLanding = pageLength)
    }

    @Test
    fun `a sequence of two pages leaves nothing to skip but is still checked`() {
        // Pages 5 and 6 are the whole of it, so landing one short is page 6 -
        // the page the walk would fetch anyway, now with the tail on it.
        sequence(entryCount = pageLength * 2)
            .skipFrom(page = 5, headOffset = 0, pageLength = pageLength, coveredFraction = 0.85f) shouldBe
            SequenceSkip(nextPage = 6, tailEntriesOnLanding = pageLength)
    }

    @Test
    fun `a sequence ending mid page lands on that page, where its tail can be checked`() {
        sequence(entryCount = pageLength * 2 + 2)
            .skipFrom(page = 5, headOffset = 0, pageLength = pageLength, coveredFraction = 0.85f) shouldBe
            SequenceSkip(nextPage = 7, tailEntriesOnLanding = 2)
    }

    @Test
    fun `entries added above a sequence shorten what it covers on its first page`() {
        // Seven new entries at the top of the page, so seven fewer of the
        // sequence sit on it and the tail lands seven entries later.
        sequence(entryCount = pageLength * 2)
            .skipFrom(page = 5, headOffset = 7, pageLength = pageLength, coveredFraction = 0.85f) shouldBe
            SequenceSkip(nextPage = 7, tailEntriesOnLanding = 7)
    }

    @Test
    fun `a head that began on the previous page counts the part that fell before it`() {
        // Three of its entries were on page 4, so the 72 run out 21 entries
        // into page 7 rather than at the end of it.
        sequence(entryCount = pageLength * 3)
            .skipFrom(page = 5, headOffset = -3, pageLength = pageLength, coveredFraction = 0.85f) shouldBe
            SequenceSkip(nextPage = 7, tailEntriesOnLanding = 21)
    }

    @Test
    fun `a sequence that ends on the very next page leaves nothing to skip`() {
        // Nothing is crossed, so there is no skip to make and no tail to check:
        // the walk fetches that page as it would have anyway.
        sequence(entryCount = pageLength * 2)
            .skipFrom(page = 5, headOffset = -3, pageLength = pageLength, coveredFraction = 0.85f) shouldBe null
    }

    @Test
    fun `a page length that was never measured skips nothing`() {
        sequence().skipFrom(page = 1, headOffset = 0, pageLength = 0, coveredFraction = 0.85f) shouldBe null
    }

    // AM (A_A_PAGE_IS_JUDGED_ON_ITS_OWN_ENTRIES)

    @Test
    fun `at one hundred percent only pages whose every entry was viewed are crossed`() {
        // 100 entries from the top of page 5, with entry 60 unviewed. Page 7
        // holds the gap, so the jump stops on it - and it is wholly inside the
        // sequence, so there is no tail on it to check.
        val gapAt60 = sequence(entryCount = 100, viewedBits = EntryBits.of(100) { it != 60 })
        gapAt60.skipFrom(page = 5, headOffset = 0, pageLength = pageLength, coveredFraction = 1.0f) shouldBe
            SequenceSkip(nextPage = 7, tailEntriesOnLanding = 0)
    }

    @Test
    fun `at one hundred percent a sequence with an early gap skips nothing`() {
        val gapAt30 = sequence(entryCount = 100, viewedBits = EntryBits.of(100) { it != 30 })
        gapAt30.skipFrom(page = 5, headOffset = 0, pageLength = pageLength, coveredFraction = 1.0f) shouldBe null
    }

    @Test
    fun `a page below the threshold is fetched even where the region averages above it`() {
        // 48 entries, the second page of them only half viewed: the region
        // averages 0.75 but the page the skip would cross does not clear 0.85.
        val weakSecondPage = sequence(
            entryCount = 48,
            viewedBits = EntryBits.of(48) { it < 24 || it % 2 == 0 },
        )
        weakSecondPage.skipFrom(page = 5, headOffset = 0, pageLength = pageLength, coveredFraction = 0.85f) shouldBe
            null
    }

    // AM (A_DRIFT_IS_A_COUNT_NOT_A_CORRECTION)

    @Test
    fun `a drift takes the earliest viewed bits out, shifting the rest back`() {
        // Unviewed at 0 and 5; two entries have since been removed from
        // somewhere inside, and what a listing drops is something that was
        // there long enough to be watched - so the two earliest viewed bits go.
        val bits = EntryBits.of(8) { it != 0 && it != 5 }
        val aligned = bits.droppingFirstViewed(2)
        aligned.size shouldBe 6
        // What was [F,T,T,T,T,F,T,T] reads back as [F,T,T,F,T,T].
        (0 until aligned.size).map { aligned[it] } shouldBe
            listOf(false, true, true, false, true, true)
    }

    // AM (A_UNPLACED_DRIFT_IS_DISCOUNTED_NOT_PLACED)

    @Test
    fun `unplaced drift is counted against a span, not reasoned away`() {
        // A page whose 24 entries are all recorded viewed, in a sequence with
        // two entries missing from somewhere. The alignment could have put
        // another region's bits here, so two of them are not to be trusted.
        val whole = sequence(entryCount = 100)
        val drifted = sequence(entryCount = 98, drift = 2)
        whole.spanClears(24, 48, 1.0f) shouldBe true
        // At 1.0 there is no slack to cover the two, so nothing is skipped
        // until the drift is resolved.
        drifted.spanClears(24, 48, 1.0f) shouldBe false
        // 22 of 24 is 0.917, which clears 0.85 and misses 0.95.
        drifted.spanClears(24, 48, 0.85f) shouldBe true
        drifted.spanClears(24, 48, 0.95f) shouldBe false
    }

    @Test
    fun `a drifted sequence is still judged per page, through the aligned bits`() {
        // Entries 30 and 31 unviewed. Undrifted, the page holding them is read
        // directly; drifted by two, the two earliest viewed bits come out and
        // the gap reads two places earlier.
        val bits = EntryBits.of(100) { it != 30 && it != 31 }
        val settled = sequence(entryCount = 100, viewedBits = bits)
        val drifted = sequence(entryCount = 98, viewedBits = bits, drift = 2)
        settled.spanClears(24, 48, 1.0f) shouldBe false
        drifted.spanClears(24, 48, 1.0f) shouldBe false
        // A page clear of the gap is still read on its own entries rather than
        // on an average - 24 of 24 viewed, less the two the drift makes
        // uncertain, so it clears a threshold with that much slack.
        drifted.spanClears(48, 72, 0.9f) shouldBe true
    }

    // AM (A_DRIFT_IS_RESOLVED_BY_COMPARING_WHAT_IS_THERE)

    @Test
    fun `a page says how far it moved, because a viewed entry cannot un-view`() {
        // Recorded: entries 0-7, with 2 and 5 unviewed. Two entries have since
        // been removed from above this page, so what now sits at index 2 is
        // what was recorded at 4.
        val bits = EntryBits.of(8) { it != 2 && it != 5 }
        // The page now at index 2, holding what was recorded at 4 onwards.
        val actual = listOf(true, false, true, true)
        bits.shiftsFor(from = 2, maxShift = 3, actual = actual) shouldBe listOf(2)
    }

    @Test
    fun `an offset claiming a viewed entry that is now unviewed is ruled out`() {
        // Every recorded entry viewed, but the page in hand has an unviewed one
        // - impossible at any offset, since history is never taken away.
        val bits = EntryBits.of(8) { true }
        bits.shiftsFor(from = 0, maxShift = 4, actual = listOf(true, false)) shouldBe emptyList()
    }

    @Test
    fun `entries watched since the record was written do not rule an offset out`() {
        val bits = EntryBits.of(8) { it != 3 }
        // Index 3 has since been watched, so the page reads all viewed.
        bits.shiftsFor(from = 0, maxShift = 0, actual = List(8) { true }) shouldBe listOf(0)
    }

    // AM (A_ONLY_A_UNIQUE_FIT_IS_EVIDENCE)

    @Test
    fun `a page that is entirely viewed now proves nothing about where it sits`() {
        // Each recorded 0 could have been watched since, so every offset is
        // consistent - which is why the caller writes nothing on this.
        val bits = EntryBits.of(8) { it != 1 && it != 4 }
        bits.shiftsFor(from = 0, maxShift = 3, actual = List(5) { true }) shouldBe listOf(0, 1, 2, 3)
    }

    @Test
    fun `an unviewed entry landing on a recorded one narrows but need not settle it`() {
        // Unviewed at 2 and 4 recorded; the page has one unviewed in the middle,
        // which fits either of them.
        val bits = EntryBits.of(8) { it != 2 && it != 4 }
        bits.shiftsFor(from = 0, maxShift = 2, actual = listOf(true, true, false)) shouldBe listOf(0, 2)
    }

    // AM (A_AN_UNVIEWED_BIT_IS_ONLY_DROPPED_WHEN_IT_HAS_TO_BE)

    @Test
    fun `closing a gap takes viewed bits first`() {
        val bits = EntryBits.of(5) { it != 0 && it != 3 }
        val closed = bits.droppingFirstViewed(1)
        (0 until closed.size).map { closed[it] } shouldBe listOf(false, true, false, true)
    }

    @Test
    fun `an unviewed bit goes only when the viewed ones have run out`() {
        // Two viewed in the record and three entries gone: the third has
        // nowhere else to have come from.
        val bits = EntryBits.of(5) { it == 1 || it == 3 }
        val closed = bits.droppingFirstViewed(3)
        closed.size shouldBe 2
        closed.viewedCount shouldBe 0
    }

    @Test
    fun `a page rewritten where it actually sits puts those bits back`() {
        val bits = EntryBits.of(48) { true }
        val rewritten = bits.withPageAt(24, List(24) { it != 5 })
        rewritten.viewedIn(0, 24) shouldBe 24
        rewritten.viewedIn(24, 48) shouldBe 23
        rewritten[29] shouldBe false
    }

    // AM (A_A_PARTIAL_BITMAP_IS_NOT_A_BITMAP)

    @Test
    fun `a bitmap that covers only part of the sequence is read as none at all`() {
        // The live fault: 1176 entries recorded before the bitmap existed, with
        // bits for the one page folded onto it since. Read as a bitmap, every
        // span past those 24 bits holds nothing and the region stops being
        // skippable one page in.
        val partial = sequence(
            entryCount = 1176,
            viewedCount = 1150,
            viewedBits = EntryBits.of(24) { true },
        )
        partial.hasFullBitmap shouldBe false
        // 1150 of 1176 is 0.978, so the region is still crossed as it was
        // before the bitmap existed.
        partial.spanClears(48, 72, 0.95f) shouldBe true
        partial.spanClears(1100, 1124, 0.95f) shouldBe true
    }

    @Test
    fun `a bitmap covering the sequence is read per page`() {
        val full = sequence(entryCount = 48, viewedBits = EntryBits.of(48) { it < 24 })
        full.hasFullBitmap shouldBe true
        full.spanClears(0, 24, 1.0f) shouldBe true
        full.spanClears(24, 48, 0.5f) shouldBe false
    }

    @Test
    fun `a record with no bitmap falls back to the whole-sequence average`() {
        val legacy = sequence(
            entryCount = pageLength * 3,
            viewedCount = (pageLength * 3 * 0.9f).toInt(),
            viewedBits = EntryBits.EMPTY,
        )
        legacy.spanClears(0, pageLength, 0.85f) shouldBe true
        legacy.spanClears(0, pageLength, 1.0f) shouldBe false
    }

    // <-- AM (A_A_SEQUENCE_IS_CONTENT_NOT_PAGES)

    // Folding, where adjacency is in entries and never in pages.

    @Test
    fun `a page after a sequence extends it and replaces the tail it grew past`() {
        val before = located(sequence(entryCount = 48), firstIndex = 0)
        val write = listOf(before).foldPage(1L, "popular|", observation(firstIndex = 48), now = 5L)
        write shouldBe SequenceWrite.Save(
            sequence = sequence(entryCount = 72)
                .copy(tailAnchors = (1..pageLength).map { "/p/$it" }, updatedAt = 5L),
            firstIndex = 0,
        )
    }

    @Test
    fun `a page between two sequences joins them and retires the second row`() {
        val before = located(sequence(headUrl = "/h/1", entryCount = 48), firstIndex = 0)
        val after = located(
            sequence(headUrl = "/x/1", entryCount = 24, headAnchors = listOf("/x/1", "/x/2"))
                .copy(tailAnchors = listOf("/z/1")),
            firstIndex = 72,
        )
        val write = listOf(before, after).foldPage(1L, "popular|", observation(firstIndex = 48), now = 5L)
        write shouldBe SequenceWrite.Save(
            sequence = sequence(entryCount = 96).copy(
                tailAnchors = listOf("/z/1"),
                updatedAt = 5L,
            ),
            firstIndex = 0,
            dropHeads = listOf("/x/1"),
        )
    }

    @Test
    fun `a page above a sequence moves its head, which is its key`() {
        val after = located(sequence(headUrl = "/h/1", entryCount = 48), firstIndex = 24)
        val write = listOf(after).foldPage(1L, "popular|", observation(firstIndex = 0), now = 5L)
        val saved = (write as SequenceWrite.Save)
        saved.sequence.headUrl shouldBe "/p/1"
        saved.sequence.entryCount shouldBe 72
        saved.sequence.tailAnchors shouldBe (1..12).map { "/t/$it" }
        saved.firstIndex shouldBe 0L
        saved.dropHeads shouldBe listOf("/h/1")
    }

    @Test
    fun `a page already inside a sequence is never counted twice`() {
        val inside = located(sequence(entryCount = 48), firstIndex = 0)
        listOf(inside).foldPage(1L, "popular|", observation(firstIndex = 24), now = 5L) shouldBe SequenceWrite.None
    }

    @Test
    fun `a page with no neighbours starts its own sequence`() {
        val elsewhere = located(sequence(headUrl = "/h/1", entryCount = 24), firstIndex = 480)
        val write = listOf(elsewhere).foldPage(1L, "popular|", observation(firstIndex = 0), now = 5L)
        val saved = (write as SequenceWrite.Save)
        saved.sequence.headUrl shouldBe "/p/1"
        saved.sequence.entryCount shouldBe pageLength
        saved.firstIndex shouldBe 0L
        saved.dropHeads shouldBe emptyList()
    }

    @Test
    fun `applying a merge leaves one located sequence where there were two`() {
        val before = located(sequence(headUrl = "/h/1", entryCount = 48), firstIndex = 0)
        val after = located(sequence(headUrl = "/x/1", entryCount = 24), firstIndex = 72)
        val merged = sequence(headUrl = "/h/1", entryCount = 96)
        val write = SequenceWrite.Save(sequence = merged, firstIndex = 0, dropHeads = listOf("/x/1"))
        listOf(before, after).applied(write) shouldBe listOf(located(merged, firstIndex = 0))
    }

    // AM (A_A_SEQUENCE_IS_CONTENT_NOT_PAGES): finding a head, and what a page
    // that holds it but disagrees about what follows means. The gate is how
    // much of the block agrees - see MIN_ANCHOR_RUN and ANCHOR_ACCURACY.

    private val head = (1..12).map { "/a/$it" }

    @Test
    fun `a head still at the top of its page is found at offset zero`() {
        matchHead(head, emptyList(), head + listOf("/b/1")) shouldBe HeadMatch.Found(0)
    }

    @Test
    fun `a head with entries added above it is found further along`() {
        matchHead(head, emptyList(), listOf("/n/1", "/n/2") + head) shouldBe HeadMatch.Found(2)
    }

    @Test
    fun `an entry gone from the end of the head block still finds it, and counts what went`() {
        val changedDeep = head.take(11) + "/moved"
        matchHead(head, emptyList(), changedDeep) shouldBe HeadMatch.Found(offset = 0, missing = 1)
    }

    // AM (A_AN_END_IS_MATCHED_ON_ACCURACY_NOT_IDENTITY) -->
    @Test
    fun `an entry removed from the middle of the head shifts the rest and is still a position`() {
        // Every anchor after the fourth now sits one place earlier, which an
        // index-against-index comparison reads as a total mismatch.
        val removed = head.take(4) + head.drop(5) + "/new/1"
        matchHead(head, emptyList(), removed) shouldBe HeadMatch.Found(offset = 0, missing = 1)
    }

    @Test
    fun `one entry replaced inside the head is drift, not a changed sequence`() {
        val broken = head.take(4) + "/moved" + head.drop(5)
        matchHead(head, emptyList(), broken) shouldBe HeadMatch.Found(offset = 0, missing = 1)
    }

    @Test
    fun `too little of the block agreeing is a changed sequence, not a position`() {
        val broken = listOf(head[0]) + (1..11).map { "/moved/$it" }
        matchHead(head, emptyList(), broken) shouldBe HeadMatch.Changed(0)
    }

    @Test
    fun `anchors in the wrong order are not a position, however many of them there are`() {
        matchHead(head, emptyList(), head.reversed()) shouldBe HeadMatch.Absent
    }

    // AM (A_A_POSITION_IS_SOUGHT_WHERE_IT_COULD_BE)
    @Test
    fun `a head whose own first entry is gone begins at the first one that survived`() {
        val page = listOf("/n/1") + head.drop(1) + listOf("/b/1")
        matchHead(head, emptyList(), page) shouldBe HeadMatch.Found(offset = 1, missing = 1)
    }
    // <-- AM (A_AN_END_IS_MATCHED_ON_ACCURACY_NOT_IDENTITY)

    @Test
    fun `a head that began on the previous page is found at a negative offset`() {
        matchHead(
            anchors = head,
            carry = listOf("/x/1") + head.take(4),
            page = head.drop(4) + listOf("/b/1"),
        ) shouldBe HeadMatch.Found(-4)
    }

    @Test
    fun `a head too close to the end of the page is left for the next one`() {
        matchHead(head, emptyList(), listOf("/n/1") + head.take(5)) shouldBe HeadMatch.Absent
    }

    @Test
    fun `a head that is not on the page at all is absent`() {
        matchHead(head, emptyList(), (1..12).map { "/z/$it" }) shouldBe HeadMatch.Absent
    }

    @Test
    fun `anchors that were never recorded match nothing`() {
        matchHead(emptyList(), emptyList(), listOf("/a")) shouldBe HeadMatch.Absent
    }

    // AM (A_A_TAIL_IS_MEASURED_NOT_ASSERTED)

    private val tail = (1..12).map { "/t/$it" }

    @Test
    fun `a tail where the count said it would be has no drift`() {
        val page = tail + listOf("/new/1")
        matchTail(tail, page, expected = 12) shouldBe TailMatch.Found(entries = 12, expected = 12)
        (matchTail(tail, page, expected = 12) as TailMatch.Found).drift shouldBe 0
    }

    @Test
    fun `a tail that lands early means entries inside were removed`() {
        // Recorded as ending 15 entries in; it ends at 12, so three are gone.
        val found = matchTail(tail, tail + listOf("/new/1"), expected = 15) as TailMatch.Found
        found.entries shouldBe 12
        found.drift shouldBe -3
    }

    @Test
    fun `a tail that lands late means entries were added inside it`() {
        val found = matchTail(tail, listOf("/added/1", "/added/2") + tail, expected = 12) as TailMatch.Found
        found.entries shouldBe 14
        found.drift shouldBe 2
    }

    // AM (A_AN_END_IS_MATCHED_ON_ACCURACY_NOT_IDENTITY) -->
    @Test
    fun `an entry removed from inside the tail block does not abandon the sequence`() {
        val page = tail.take(5) + tail.drop(6) + listOf("/new/1", "/new/2")
        val found = matchTail(tail, page, expected = 12) as TailMatch.Found
        // Eleven of the block survive, and they end where the twelfth used to.
        found.entries shouldBe 11
        found.drift shouldBe -1
    }

    @Test
    fun `a tail with an entry replaced inside it is still measured where it ends`() {
        val page = tail.take(5) + "/moved" + tail.drop(6) + listOf("/new/1")
        val found = matchTail(tail, page, expected = 12) as TailMatch.Found
        found.entries shouldBe 12
        found.drift shouldBe 0
    }

    @Test
    fun `a tail moved by one is found where it moved to, not where it was recorded`() {
        val found = matchTail(tail, tail.drop(1) + listOf("/new/1", "/new/2"), expected = 12) as TailMatch.Found
        found.entries shouldBe 11
        found.drift shouldBe -1
    }

    @Test
    fun `the same urls in a different order are not a tail`() {
        matchTail(tail, tail.reversed(), expected = 12) shouldBe TailMatch.Absent
    }
    // <-- AM (A_AN_END_IS_MATCHED_ON_ACCURACY_NOT_IDENTITY)

    @Test
    fun `a tail that is not on the landing page at all is absent`() {
        matchTail(tail, (1..12).map { "/z/$it" }, expected = 12) shouldBe TailMatch.Absent
    }

    @Test
    fun `a tail that ends exactly on a page boundary is never looked for`() {
        matchTail(tail, tail, expected = 0) shouldBe TailMatch.Absent
    }

    // AM (A_TWO_SEQUENCES_THAT_MEET_ARE_ONE)

    @Test
    fun `two sequences that overlap become one, counting the overlap once`() {
        val first = located(sequence(headUrl = "/h/1", entryCount = 100), firstIndex = 0)
        val second = located(sequence(headUrl = "/x/1", entryCount = 100), firstIndex = 80)
        val write = first.mergedWith(second, now = 5L)!!
        write.sequence.headUrl shouldBe "/h/1"
        // 0..99 and 80..179 is one region of 180, not 200.
        write.sequence.entryCount shouldBe 180
        write.sequence.tailAnchors shouldBe second.sequence.tailAnchors
        write.firstIndex shouldBe 0L
        write.dropHeads shouldBe listOf("/x/1")
    }

    @Test
    fun `two sequences that abut become one with nothing double counted`() {
        val first = located(sequence(headUrl = "/h/1", entryCount = 48), firstIndex = 0)
        val second = located(sequence(headUrl = "/x/1", entryCount = 24), firstIndex = 48)
        val write = first.mergedWith(second, now = 5L)!!
        write.sequence.entryCount shouldBe 72
        write.sequence.viewedCount shouldBe 72
    }

    @Test
    fun `a sequence wholly inside another leaves the larger one unchanged`() {
        val outer = located(sequence(headUrl = "/h/1", entryCount = 100), firstIndex = 0)
        val inner = located(sequence(headUrl = "/x/1", entryCount = 10), firstIndex = 40)
        val write = outer.mergedWith(inner, now = 5L)!!
        write.sequence.entryCount shouldBe 100
        write.sequence.tailAnchors shouldBe outer.sequence.tailAnchors
        write.dropHeads shouldBe listOf("/x/1")
    }

    @Test
    fun `sequences with a gap between them are left alone`() {
        val first = located(sequence(headUrl = "/h/1", entryCount = 48), firstIndex = 0)
        val second = located(sequence(headUrl = "/x/1", entryCount = 24), firstIndex = 72)
        first.mergedWith(second, now = 5L) shouldBe null
    }

    @Test
    fun `merging is the same join whichever side it is asked from`() {
        val first = located(sequence(headUrl = "/h/1", entryCount = 48), firstIndex = 0)
        val second = located(sequence(headUrl = "/x/1", entryCount = 24), firstIndex = 48)
        second.mergedWith(first, now = 5L) shouldBe first.mergedWith(second, now = 5L)
    }
}
