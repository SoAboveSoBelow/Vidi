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

    /** First and last selected row, which is the range a long press covers. */
    private val selectedPositions: Array<Int> = arrayOf(-1, -1)

    init {
        viewModelScope.launchIO { trashManager.purgeExpired() }

        trashRepository.getAllAsFlow()
            .onEach { items ->
                val groups = items.groupIntoEntries()
                _state.update { state ->
                    state.copy(
                        items = groups,
                        // A row that left while it was selected - restored or
                        // purged from an entry's episode list, or swept by the
                        // retention job - must not stay in the selection and
                        // take the next bulk action with it.
                        selectedIds = state.selectedIds.retainingPresent(groups),
                    )
                }
            }
            .launchIn(viewModelScope)

        trashPreferences.scope.changes()
            .onEach { scope -> _state.update { it.copy(scope = scope) } }
            .launchIn(viewModelScope)

        trashPreferences.retention.changes()
            .onEach { retention -> _state.update { it.copy(retention = retention) } }
            .launchIn(viewModelScope)
    }

    fun onRestoreFailedShown() {
        _state.update { it.copy(restoreFailed = false) }
    }

    /**
     * Restores the selection, one row at a time.
     *
     * Each row restores on its own, so one that cannot take its name back
     * leaves the rest restored and raises the message a failed restore has
     * always raised - a selection of twenty is not worth abandoning over the
     * one copy a re-download replaced.
     *
     * AM (REDOWNLOAD): false from a restore means a newer copy holds the name
     * a superseded one would have to take back; that row stays, and the only
     * thing left to do with it is delete it.
     */
    fun restoreSelected() {
        val items = _state.value.selected
        if (items.isEmpty()) return
        toggleAllSelection(false)
        viewModelScope.launchIO {
            val failed = items.count { !trashManager.restore(it) }
            if (failed > 0) {
                _state.update { it.copy(restoreFailed = true) }
            }
        }
    }

    fun purgeSelected(items: List<TrashedItem>) {
        if (items.isEmpty()) return
        toggleAllSelection(false)
        viewModelScope.launchIO { items.forEach { trashManager.purge(it) } }
    }

    /**
     * Toggles one row, extending the selection to cover everything between it
     * and the selection's edge when the gesture was a long press - the range
     * select every other list in the app does, over the rows as they read
     * rather than per entry block.
     */
    fun toggleSelection(item: TrashedItem, selected: Boolean, fromLongPress: Boolean = false) {
        val state = _state.value
        val rows = state.rows
        val index = rows.indexOfFirst { it.id == item.id }
        if (index < 0) return
        if ((item.id in state.selectedIds) == selected) return

        val firstSelection = state.selectedIds.isEmpty()
        val newSelection = state.selectedIds.toHashSet()
        if (selected) newSelection.add(item.id) else newSelection.remove(item.id)

        if (selected && fromLongPress) {
            if (firstSelection) {
                selectedPositions[0] = index
                selectedPositions[1] = index
            } else {
                val range: IntRange
                if (index < selectedPositions[0]) {
                    range = index + 1..<selectedPositions[0]
                    selectedPositions[0] = index
                } else if (index > selectedPositions[1]) {
                    range = (selectedPositions[1] + 1)..<index
                    selectedPositions[1] = index
                } else {
                    range = IntRange.EMPTY
                }
                range.forEach { newSelection.add(rows[it].id) }
            }
        } else if (!fromLongPress) {
            if (!selected) {
                if (index == selectedPositions[0]) {
                    selectedPositions[0] = rows.indexOfFirst { it.id in newSelection }
                } else if (index == selectedPositions[1]) {
                    selectedPositions[1] = rows.indexOfLast { it.id in newSelection }
                }
            } else {
                if (index < selectedPositions[0]) {
                    selectedPositions[0] = index
                } else if (index > selectedPositions[1]) {
                    selectedPositions[1] = index
                }
            }
        }

        _state.update { it.copy(selectedIds = newSelection) }
    }

    fun toggleAllSelection(selected: Boolean) {
        selectedPositions[0] = -1
        selectedPositions[1] = -1
        _state.update { state ->
            state.copy(
                selectedIds = if (selected) state.rows.mapTo(HashSet()) { it.id } else emptySet(),
            )
        }
    }

    fun invertSelection() {
        selectedPositions[0] = -1
        selectedPositions[1] = -1
        _state.update { state ->
            state.copy(
                selectedIds = state.rows.filterNot { it.id in state.selectedIds }
                    .mapTo(HashSet()) { it.id },
            )
        }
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

    /** The one confirmation the selection needs, carrying what it will delete. */
    fun showConfirmDeleteSelection() {
        val items = _state.value.selected
        if (items.isEmpty()) return
        showDialog(Dialog.ConfirmDeleteSelection(items))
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
        val selectedIds: Set<Long> = emptySet(),
    ) {
        val isEmpty: Boolean get() = items.isEmpty()

        val totalSize: Long get() = items.sumOf { group -> group.items.sumOf { it.size } }

        /**
         * Every row in the order it is drawn, which is what a range selection
         * spans - a long press reaches across entry blocks for the same reason
         * it reaches across date headers in the updates list.
         */
        val rows: List<TrashedItem> = items.flatMap { it.items }

        val selected: List<TrashedItem> = rows.filter { it.id in selectedIds }

        val selectionMode: Boolean get() = selectedIds.isNotEmpty()
    }

    sealed interface Dialog {
        /** The settings, which are two values and therefore a sheet, not a screen. */
        data object Settings : Dialog

        /**
         * Confirmation for the selection - deleting from the trash is the end
         * of the line. The rows are carried here rather than read back off the
         * state: the selection is cleared when the action runs, and a dialog
         * that asked about twenty rows has to delete those twenty.
         */
        data class ConfirmDeleteSelection(val items: List<TrashedItem>) : Dialog

        data object ConfirmDeleteAll : Dialog
    }
}

/** [TrashViewModel.State.selectedIds] minus anything no longer in [groups]. */
private fun Set<Long>.retainingPresent(groups: List<TrashGroup>): Set<Long> {
    if (isEmpty()) return this
    val present = groups.flatMapTo(HashSet()) { group -> group.items.map { it.id } }
    return filterTo(HashSet()) { it in present }
}

/** One entry's block of the trash. */
data class TrashGroup(
    val animeId: Long,
    val title: String,
    val items: List<TrashedItem>,
)
// <-- AM (TRASH)
