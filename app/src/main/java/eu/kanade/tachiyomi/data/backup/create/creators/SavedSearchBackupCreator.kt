// AM (KOMIKKU_BROWSE) -->
package eu.kanade.tachiyomi.data.backup.create.creators

import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.data.backup.models.BackupSavedSearch
import eu.kanade.tachiyomi.data.backup.models.backupSavedSearchMapper
import tachiyomi.domain.source.repository.SavedSearchRepository

@Inject
class SavedSearchBackupCreator(
    private val savedSearchRepository: SavedSearchRepository,
) {
    suspend operator fun invoke(): List<BackupSavedSearch> {
        return savedSearchRepository.getAll().filterNot { it.feedOnly }.map(backupSavedSearchMapper)
    }
}
// <-- AM (KOMIKKU_BROWSE)
