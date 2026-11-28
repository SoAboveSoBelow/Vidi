// AM (TRASH) -->
package eu.kanade.tachiyomi.ui.download

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import animiru.domain.trash.model.TrashedItem
import animiru.domain.trash.repository.TrashRepository
import animiru.domain.trash.service.TrashPreferences
import animiru.domain.trash.service.TrashRetention
import animiru.domain.trash.service.TrashScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import eu.kanade.tachiyomi.data.trash.TrashManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import tachiyomi.core.common.util.lang.launchIO

/**
 * The trash: what has been deleted and is still recoverable.
 *
 * Observed rather than loaded, so a restore or a delete redraws the list
 * without this screen reloading anything, and the retention sweep is run once
 * when the screen opens - the scheduled job is the normal way expired content
 * goes, and this is the backstop for the case where the device was asleep or
 * the app was never running when it was due.
 */
@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class)
class TrashViewModel(
    private val trashRepository: TrashRepository,
    private val trashManager: TrashManager,
    private val trashPreferences: TrashPreferences,
) : ViewModel() {

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    init {
        viewModelScope.launchIO { trashManager.purgeExpired() }

        trashRepository.getAllAsFlow()
            .onEach { items -> _state.update { it.copy(items = items.groupIntoEntries()) } }
            .launchIn(viewModelScope)

        trashPreferences.scope.changes()
            .onEach { scope -> _state.update { it.copy(scope = scope) } }
            .launchIn(viewModelScope)

        trashPreferences.retention.changes()
            .onEach { retention -> _state.update { it.copy(retention = retention) } }
            .launchIn(viewModelScope)
    }

    fun restore(item: TrashedItem) {
        viewModelScope.launchIO {
            // AM (REDOWNLOAD): false means a newer copy holds the name a
            // superseded one would have to take back - the row stays, and the
            // only thing left to do with it is delete it.
            if (!trashManager.restore(item)) {
                _state.update { it.copy(restoreFailed = true) }
            }
        }
    }

    fun onRestoreFailedShown() {
        _state.update { it.copy(restoreFailed = false) }
    }

    fun purge(item: TrashedItem) {
        viewModelScope.launchIO { trashManager.purge(item) }
    }

    fun purgeAll() {
        viewModelScope.launchIO { trashManager.purgeAll() }
    }

    fun setScope(scope: TrashScope) {
        trashPreferences.scope.set(scope)
    }

    /**
     * A shorter retention can make something already overdue, and a longer one
     * moves the sweep out, so the setting is followed by a sweep and a
     * reschedule rather than waiting for whatever was booked under the old one.
     */
    fun setRetention(retention: TrashRetention) {
        trashPreferences.retention.set(retention)
        viewModelScope.launchIO {
            trashManager.purgeExpired()
            trashManager.scheduleSweep()
        }
    }

    fun showDialog(dialog: Dialog) {
        _state.update { it.copy(dialog = dialog) }
    }

    fun dismissDialog() {
        _state.update { it.copy(dialog = null) }
    }

    /**
     * Grouped by the entry each row came from, which is how the user thinks of
     * what they deleted - several episodes of one thing is one block, not a run
     * of rows whose titles happen to match. Ordered by the most recent deletion
     * in each group, so the last thing deleted is at the top whichever group it
     * landed in.
     */
    private fun List<TrashedItem>.groupIntoEntries(): List<TrashGroup> {
        return groupBy { it.animeId to it.title }
            .map { (key, items) ->
                TrashGroup(
                    animeId = key.first,
                    title = key.second,
                    items = items.sortedByDescending { it.dateTrashed },
                )
            }
            .sortedByDescending { group -> group.items.first().dateTrashed }
    }

    data class State(
        val items: List<TrashGroup> = emptyList(),
        val scope: TrashScope = TrashScope.Local,
        val retention: TrashRetention = TrashRetention.OneMonth,
        val dialog: Dialog? = null,
        // AM (REDOWNLOAD): a restore that could not take its name back.
        val restoreFailed: Boolean = false,
    ) {
        val isEmpty: Boolean get() = items.isEmpty()

        val totalSize: Long get() = items.sumOf { group -> group.items.sumOf { it.size } }
    }

    sealed interface Dialog {
        /** The settings, which are two values and therefore a sheet, not a screen. */
        data object Settings : Dialog

        /** Confirmation for one row - deleting from the trash is the end of the line. */
        data class ConfirmDelete(val item: TrashedItem) : Dialog

        data object ConfirmDeleteAll : Dialog
    }
}

/** One entry's block of the trash. */
data class TrashGroup(
    val animeId: Long,
    val title: String,
    val items: List<TrashedItem>,
)
// <-- AM (TRASH)
