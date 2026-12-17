// AM (KOMIKKU_BROWSE) -->
package eu.kanade.tachiyomi.data.backup.restore.restorers

import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.data.backup.models.BackupFeed
import tachiyomi.domain.source.model.SavedSearch
import tachiyomi.domain.source.repository.FeedSavedSearchRepository
import tachiyomi.domain.source.repository.SavedSearchRepository

@Inject
class FeedRestorer(
    private val feedSavedSearchRepository: FeedSavedSearchRepository,
    private val savedSearchRepository: SavedSearchRepository,
) {
    /**
     * Adds the backup's feed rows that are not already present, in backup order. Each row's saved
     * search is matched to one already on the device by source, name, query and filters, and
     * added when there is none.
     */
    suspend operator fun invoke(backupFeeds: List<BackupFeed>) {
        if (backupFeeds.isEmpty()) return

        val savedSearchIds = savedSearchRepository.getAll()
            .associateBy(
                { SearchIdentity(it.source, it.name, it.query.orEmpty(), it.filtersJson.orEmpty(), it.feedOnly) },
                { it.id },
            )
            .toMutableMap()
        val existingRows = feedSavedSearchRepository.getAll()
            .mapTo(mutableSetOf()) { RowIdentity(it.source, it.global, it.savedSearch) }

        backupFeeds.forEach { feed ->
            val savedSearchId = feed.savedSearch?.let { search ->
                val identity =
                    SearchIdentity(search.source, search.name, search.query, search.filtersJson, search.feedOnly)
                savedSearchIds.getOrPut(identity) {
                    savedSearchRepository.insert(
                        SavedSearch(
                            id = -1,
                            source = search.source,
                            name = search.name,
                            query = search.query.ifEmpty { null },
                            filtersJson = search.filtersJson.ifEmpty { null },
                            feedOnly = search.feedOnly,
                        ),
                    )
                }
            }
            if (!existingRows.add(RowIdentity(feed.source, feed.global, savedSearchId))) return@forEach
            feedSavedSearchRepository.insert(sourceId = feed.source, savedSearch = savedSearchId, global = feed.global)
        }
    }

    private data class SearchIdentity(
        val source: Long,
        val name: String,
        val query: String,
        val filtersJson: String,
        val feedOnly: Boolean,
    )

    private data class RowIdentity(val source: Long, val global: Boolean, val savedSearch: Long?)
}
// <-- AM (KOMIKKU_BROWSE)
