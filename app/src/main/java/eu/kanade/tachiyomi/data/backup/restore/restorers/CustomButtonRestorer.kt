// AY -->
package eu.kanade.tachiyomi.data.backup.restore.restorers

import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.data.backup.models.BackupCustomButtons
import tachiyomi.data.Database
import tachiyomi.domain.custombutton.interactor.GetCustomButtons

@Inject
class CustomButtonRestorer(
    private val database: Database,
    private val getCustomButtons: GetCustomButtons,
) {
    suspend operator fun invoke(
        backupCustomButtons: List<BackupCustomButtons>,
    ) {
        if (backupCustomButtons.isEmpty()) return

        // AM -->
        // One transaction, which is what puts these writes on the driver's writer connection.
        // The inserts used to be INSERT ... RETURNING run on their own: SQLDelight treats that as
        // a query, and the driver runs a query outside a transaction on a reader connection,
        // outside the writer mutex. This step is launched beside the entry restore, whose
        // transactions hold the write lock, so those inserts were contending for it rather than
        // queueing behind it. The returned id was never used, so the plain insert is used now.
        // Reading the existing buttons in the same transaction also keeps the name check and the
        // sort indices consistent with what is inserted.
        database.transaction {
            val dbCustomButtons = getCustomButtons.getAll()
            val dbCustomButtonNames = dbCustomButtons.mapTo(mutableSetOf()) { it.name }
            var nextSortIndex = dbCustomButtons.maxOfOrNull { it.sortIndex }?.plus(1) ?: 0
            val dbHasFavorite = dbCustomButtons.any { it.isFavorite }

            backupCustomButtons
                .sortedBy { it.sortIndex }
                .filterNot { it.name in dbCustomButtonNames }
                .forEach {
                    database.custom_buttonsQueries.insert(
                        it.name,
                        it.isFavorite && !dbHasFavorite,
                        nextSortIndex++,
                        it.content,
                        it.doubleTapContent,
                        it.longPressContent,
                        it.onStartup,
                        it.icon,
                        it.isToggle,
                    )
                }
        }
        // <-- AM
    }
}
// <-- AY
