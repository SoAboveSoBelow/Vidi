package tachiyomi.data.source

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.data.Database
import tachiyomi.data.awaitList
// AM (A_WHICH_ENTRIES_WERE_VIEWED_IS_A_BITMAP)
import tachiyomi.domain.source.model.EntryBits
// AM (A_RECORDED_SEQUENCES_CAN_BE_DUMPED)
import tachiyomi.domain.source.model.SequenceWrite
import tachiyomi.domain.source.model.SourceCoverageSequence
import tachiyomi.domain.source.model.SourceCoverageUsage
import tachiyomi.domain.source.model.SourceListingHealth
import tachiyomi.domain.source.repository.SourceCoverageRepository
import kotlin.time.Clock

// AM (A_COVERAGE_IS_A_SEQUENCE_NOT_A_PAGE)
@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class SourceCoverageRepositoryImpl(
    private val database: Database,
) : SourceCoverageRepository {

    override suspend fun viewedAmong(animeIds: List<Long>): Set<Long> {
        if (animeIds.isEmpty()) return emptySet()
        return database.historyQueries
            .getViewedAnimeIdsAmong(animeIds)
            .awaitList()
            .toHashSet()
    }

    override suspend fun getByListing(sourceId: Long, listingKey: String): List<SourceCoverageSequence> {
        return database.source_sequenceQueries
            .getByListing(sourceId, listingKey) {
                    source,
                    key,
                    headUrl,
                    headAnchors,
                    tailAnchors,
                    entryCount,
                    viewedCount,
                    viewedBits,
                    drift,
                    pageLength,
                    updatedAt,
                ->
                SourceCoverageSequence(
                    sourceId = source,
                    listingKey = key,
                    headUrl = headUrl,
                    headAnchors = headAnchors.toAnchors(),
                    tailAnchors = tailAnchors.toAnchors(),
                    entryCount = entryCount.toInt(),
                    viewedCount = viewedCount.toInt(),
                    // AM (A_WHICH_ENTRIES_WERE_VIEWED_IS_A_BITMAP): the blob
                    // carries no length of its own, and the entry count is the
                    // length - a row written before the column existed has an
                    // empty blob and reads back as no detail at all.
                    viewedBits = viewedBits
                        ?.let { EntryBits.from(it, entryCount.toInt() + drift.toInt()) }
                        ?: EntryBits.EMPTY,
                    // AM (A_DRIFT_IS_A_COUNT_NOT_A_CORRECTION)
                    drift = drift.toInt(),
                    pageLength = pageLength.toInt(),
                    updatedAt = updatedAt,
                )
            }
            .awaitList()
    }

    override suspend fun commit(write: SequenceWrite.Save) {
        val sequence = write.sequence
        // AM (A_QUERY_RUNS_WHERE_THE_DATABASE_LIVES): a bulk write, and the
        // whole transaction on one IO thread rather than each statement on the
        // caller's - nothing inside suspends at a dispatch point, so the body
        // does not move between threads mid-transaction.
        withIOContext {
            database.transaction {
                database.source_sequenceQueries.upsert(
                    source = sequence.sourceId,
                    listingKey = sequence.listingKey,
                    headUrl = sequence.headUrl,
                    headAnchors = sequence.headAnchors.asAnchorText(),
                    tailAnchors = sequence.tailAnchors.asAnchorText(),
                    entryCount = sequence.entryCount.toLong(),
                    viewedCount = sequence.viewedCount.toLong(),
                    // AM (A_WHICH_ENTRIES_WERE_VIEWED_IS_A_BITMAP)
                    viewedBits = sequence.viewedBits.takeIf { it.size > 0 }?.toByteArray(),
                    // AM (A_DRIFT_IS_A_COUNT_NOT_A_CORRECTION)
                    drift = sequence.drift.toLong(),
                    pageLength = sequence.pageLength.toLong(),
                    updatedAt = sequence.updatedAt,
                )
                write.dropHeads.forEach { headUrl ->
                    // The absorbed sequence's row, or the key a fold above a
                    // sequence moved off - and never the row just written,
                    // which the fold cannot name because it is the one it
                    // produced.
                    if (headUrl != sequence.headUrl) {
                        database.source_sequenceQueries.deleteByHead(
                            source = sequence.sourceId,
                            listingKey = sequence.listingKey,
                            headUrl = headUrl,
                        )
                    }
                }
            }
        }
    }

    // AM (A_A_SEQUENCE_CHANGED_INSIDE_IS_THE_ONE_WORTH_DROPPING)
    override suspend fun deleteSequence(sourceId: Long, listingKey: String, headUrl: String) {
        // AM (A_QUERY_RUNS_WHERE_THE_DATABASE_LIVES): a write, off the caller's thread.
        withIOContext {
            database.source_sequenceQueries.deleteByHead(sourceId, listingKey, headUrl)
        }
    }

    // AM (A_AN_UNSTABLE_LISTING_STOPS_BEING_TRACKED) -->
    override suspend fun health(sourceId: Long, listingKey: String): SourceListingHealth? {
        return database.source_listing_healthQueries
            .get(sourceId, listingKey) { source, key, failures, updatedAt ->
                SourceListingHealth(
                    sourceId = source,
                    listingKey = key,
                    failures = failures.toInt(),
                    updatedAt = updatedAt,
                )
            }
            .awaitList()
            .firstOrNull()
    }

    override suspend fun noteShift(sourceId: Long, listingKey: String) {
        // AM (A_QUERY_RUNS_WHERE_THE_DATABASE_LIVES): a write, off the caller's thread.
        withIOContext {
            database.source_listing_healthQueries.noteShift(
                source = sourceId,
                listingKey = listingKey,
                updatedAt = Clock.System.now().toEpochMilliseconds(),
            )
        }
    }

    override suspend fun noteStable(sourceId: Long, listingKey: String) {
        // AM (A_QUERY_RUNS_WHERE_THE_DATABASE_LIVES): a write, off the caller's thread.
        withIOContext {
            database.source_listing_healthQueries.clear(sourceId, listingKey)
        }
    }
    // <-- AM (A_AN_UNSTABLE_LISTING_STOPS_BEING_TRACKED)

    override suspend fun deleteByListing(sourceId: Long, listingKey: String) {
        // AM (A_QUERY_RUNS_WHERE_THE_DATABASE_LIVES): a write, off the caller's thread.
        withIOContext {
            database.source_sequenceQueries.deleteByListing(sourceId, listingKey)
        }
    }

    override suspend fun deleteAll() {
        // AM (A_QUERY_RUNS_WHERE_THE_DATABASE_LIVES): a write, off the caller's thread.
        withIOContext {
            database.source_sequenceQueries.deleteAll()
        }
    }

    // AM (A_RECORDED_SEQUENCES_CAN_BE_DUMPED) -->
    override suspend fun getRecordedUsage(): List<SourceCoverageUsage> {
        return withIOContext {
            database.source_sequenceQueries
                .getRecordedUsage { source, pageCount, listingCount, estimatedBytes ->
                    SourceCoverageUsage(
                        sourceId = source,
                        // SUM over an aggregate SQLDelight types as nullable,
                        // because it is null for an empty group - which GROUP BY
                        // cannot produce here, so the row always has a figure.
                        pageCount = pageCount ?: 0L,
                        listingCount = listingCount,
                        estimatedBytes = estimatedBytes ?: 0L,
                    )
                }
                .awaitList()
        }
    }

    override suspend fun deleteBySource(sourceId: Long) {
        // AM (A_QUERY_RUNS_WHERE_THE_DATABASE_LIVES): a write, off the caller's thread.
        withIOContext {
            database.source_sequenceQueries.deleteBySource(sourceId)
        }
    }
    // <-- AM (A_RECORDED_SEQUENCES_CAN_BE_DUMPED)
}

// AM (A_COVERAGE_IS_A_SEQUENCE_NOT_A_PAGE) -->
// Anchors are stored as one newline-separated text column rather than as rows of
// their own: they are read and written only as a whole, and a url cannot contain
// a newline. An empty column is no anchors, which anchorsHold() treats as
// unverifiable rather than as a match.
private const val ANCHOR_SEPARATOR = "\n"

private fun String.toAnchors(): List<String> =
    if (isEmpty()) emptyList() else split(ANCHOR_SEPARATOR)

private fun List<String>.asAnchorText(): String = joinToString(ANCHOR_SEPARATOR)
// <-- AM (A_COVERAGE_IS_A_SEQUENCE_NOT_A_PAGE)
