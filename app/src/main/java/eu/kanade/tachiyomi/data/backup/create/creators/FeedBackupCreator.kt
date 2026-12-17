// AM (KOMIKKU_BROWSE) -->
package eu.kanade.tachiyomi.data.backup.create.creators

import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.data.backup.models.BackupFeed
import eu.kanade.tachiyomi.data.backup.models.backupSavedSearchMapper
import tachiyomi.domain.source.repository.FeedSavedSearchRepository
import tachiyomi.domain.source.repository.SavedSearchRepository

@Inject
class FeedBackupCreator(
    private val feedSavedSearchRepository: FeedSavedSearchRepository,
    private val savedSearchRepository: SavedSearchRepository,
) {
    suspend operator fun invoke(): List<BackupFeed> {
        val savedSearches = savedSearchRepository.getAll().associateBy { it.id }
        return feedSavedSearchRepository.getAll().mapNotNull { feed ->
            val savedSearch = feed.savedSearch?.let { id -> savedSearches[id] ?: return@mapNotNull null }
            BackupFeed(
                source = feed.source,
                global = feed.global,
                savedSearch = savedSearch?.let(backupSavedSearchMapper),
            )
        }
    }
}
// <-- AM (KOMIKKU_BROWSE)
