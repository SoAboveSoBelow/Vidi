package tachiyomi.domain.source.repository

// AM (A_RECORDED_SEQUENCES_CAN_BE_DUMPED)
import tachiyomi.domain.source.model.SequenceWrite
import tachiyomi.domain.source.model.SourceCoverageSequence
import tachiyomi.domain.source.model.SourceCoverageUsage
import tachiyomi.domain.source.model.SourceListingHealth

// AM (A_COVERAGE_IS_A_SEQUENCE_NOT_A_PAGE) -->
/**
 * Records the runs of a listing the user has walked past, and reads them back.
 *
 * BaseSourcePagingSource both writes these and reads them: it folds in each
 * page the user is seen to go past, and uses the runs an earlier walk left to
 * jump a region it can prove is already covered. See
 * A_COVERED_PAGE_NEED_NOT_BE_FETCHED there for what "prove" means, which is the
 * whole of the design.
 */
interface SourceCoverageRepository {

    /**
     * Which of [animeIds] have been viewed - opened in the player or played as
     * a card in the feed.
     *
     * Exposed rather than folded into a record call because the walk needs it
     * at two moments for the same page: when the page is folded into a run, to
     * count what the run covers, and when the page is loaded with the trim on,
     * to drop the entries the user has already seen. One query answers both.
     */
    suspend fun viewedAmong(animeIds: List<Long>): Set<Long>

    suspend fun getByListing(sourceId: Long, listingKey: String): List<SourceCoverageSequence>

    /**
     * Applies one fold - see [tachiyomi.domain.source.model.foldPage].
     *
     * The save and the deletions go together because they are one change: a
     * merge writes the joined sequence and drops the one it absorbed, and a
     * page folded above a sequence moves its head, which is its key.
     */
    suspend fun commit(write: SequenceWrite.Save)

    // AM (A_A_SEQUENCE_CHANGED_INSIDE_IS_THE_ONE_WORTH_DROPPING)
    /**
     * Forgets one sequence, because its tail was not where its entry count said
     * it would be - so something was inserted or removed inside it.
     *
     * One sequence, not the listing: each is identified by its own content, so
     * a sequence whose interior changed says nothing about the others.
     */
    suspend fun deleteSequence(sourceId: Long, listingKey: String, headUrl: String)

    /**
     * This listing's ordering-stability record, or null if it has never failed.
     *
     * Checked before coverage is read OR written: see [SourceListingHealth].
     */
    suspend fun health(sourceId: Long, listingKey: String): SourceListingHealth?

    /** Counts one ordering shift against this listing. */
    suspend fun noteShift(sourceId: Long, listingKey: String)

    /**
     * Forgets this listing's failures, because a walk just verified it.
     *
     * Reset rather than decremented: a clean verification is direct evidence
     * about the listing as it behaves now, which is the only thing the count is
     * trying to answer.
     */
    suspend fun noteStable(sourceId: Long, listingKey: String)

    /**
     * Forgets one listing's coverage entirely.
     *
     * Kept for the callers that void a listing wholesale rather than one
     * sequence - see RemoveHistory. A sequence that disagrees with itself takes
     * only itself, which is what [deleteSequence] is for.
     */
    suspend fun deleteByListing(sourceId: Long, listingKey: String)

    /** Coverage assumes viewed never regresses, so a history clear voids all of it. */
    suspend fun deleteAll()

    // AM (A_RECORDED_SEQUENCES_CAN_BE_DUMPED) -->
    /**
     * What every source has recorded, for showing and dropping per source -
     * see [SourceCoverageUsage].
     *
     * A one-shot read, not a flow: this is read when a screen that exists to
     * clear these rows is opened, and the only thing that changes them while it
     * is open is that screen itself.
     */
    suspend fun getRecordedUsage(): List<SourceCoverageUsage>

    /**
     * Forgets everything recorded for one source, across all its listings.
     *
     * Nothing is lost that cannot be re-learned: the rows are observations of
     * ordinary browsing and are recorded again as a side effect of the next
     * walk. What it costs is the requests that walk no longer gets to skip.
     *
     * The source's listing-health rows are deliberately left alone - see
     * source_sequence.sq's deleteBySource for why.
     */
    suspend fun deleteBySource(sourceId: Long)
    // <-- AM (A_RECORDED_SEQUENCES_CAN_BE_DUMPED)
}
// <-- AM (A_COVERAGE_IS_A_SEQUENCE_NOT_A_PAGE)
