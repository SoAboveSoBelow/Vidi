// AM (KOMIKKU_BROWSE) -->
package eu.kanade.tachiyomi.data.backup.restore.restorers

import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.data.backup.models.BackupSavedSearch
import tachiyomi.domain.source.model.SavedSearch
import tachiyomi.domain.source.repository.SavedSearchRepository

@Inject
class SavedSearchRestorer(
    private val savedSearchRepository: SavedSearchRepository,
) {
    /**
     * Adds the backup's saved searches that are not already present. A search counts as present
     * when the same source already has one with the same name, query and filters, so restoring
     * the same backup twice does not double every search.
     */
    suspend operator fun invoke(backupSavedSearches: List<BackupSavedSearch>) {
        if (backupSavedSearches.isEmpty()) return

        val existing = savedSearchRepository.getAll()
            .filterNot { it.feedOnly }
            .map { Identity(it.source, it.name, it.query.orEmpty(), it.filtersJson.orEmpty()) }
            .toMutableSet()

        backupSavedSearches.forEach { backup ->
            if (backup.feedOnly) return@forEach
            val identity = Identity(backup.source, backup.name, backup.query, backup.filtersJson)
            if (!existing.add(identity)) return@forEach
            savedSearchRepository.insert(
                SavedSearch(
                    id = -1,
                    source = backup.source,
                    name = backup.name,
                    query = backup.query.ifEmpty { null },
                    filtersJson = backup.filtersJson.ifEmpty { null },
                ),
            )
        }
    }

    private data class Identity(val source: Long, val name: String, val query: String, val filtersJson: String)
}
// <-- AM (KOMIKKU_BROWSE)
