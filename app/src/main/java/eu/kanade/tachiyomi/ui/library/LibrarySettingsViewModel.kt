package eu.kanade.tachiyomi.ui.library

import androidx.compose.runtime.getValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import eu.kanade.core.preference.asState
import eu.kanade.domain.base.BasePreferences
// AM (A_A_THE_LIBRARY_CAN_BE_FILTERED_BY_QUALITY) -->
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.media.RenditionTimeline
// <-- AM (A_A_THE_LIBRARY_CAN_BE_FILTERED_BY_QUALITY)
import eu.kanade.tachiyomi.data.track.TrackerManager
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.TriState
import tachiyomi.core.common.preference.getAndSet
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.domain.category.interactor.SetDisplayMode
import tachiyomi.domain.category.interactor.SetSortModeForCategory
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.library.model.LibraryDisplayMode
import tachiyomi.domain.library.model.LibrarySort
import tachiyomi.domain.library.service.LibraryPreferences
import kotlin.time.Duration.Companion.seconds

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class)
class LibrarySettingsViewModel(
    val preferences: BasePreferences,
    val libraryPreferences: LibraryPreferences,
    private val setDisplayMode: SetDisplayMode,
    private val setSortModeForCategory: SetSortModeForCategory,
    trackerManager: TrackerManager,
    // AM (A_A_THE_LIBRARY_CAN_BE_FILTERED_BY_QUALITY)
    private val downloadCache: DownloadCache,
) : ViewModel() {

    // AM (A_A_THE_LIBRARY_CAN_BE_FILTERED_BY_QUALITY) -->
    /**
     * The qualities the filter can offer - what the download index actually
     * holds, not a fixed list of heights.
     *
     * Re-read on every change to the index, since downloading, deleting or
     * reindexing all change the answer. DownloadCache.changes is shared with a
     * replay of one, so subscribing is enough to get the current answer and
     * there is nothing to prime here.
     *
     * Sorted by the height in the label rather than alphabetically, which would
     * put 1080p above 720p, and so the menu does not reshuffle between
     * openings.
     */
    val recordedQualities: StateFlow<List<String>> = downloadCache.changes
        .map { orderedQualities() }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5.seconds.inWholeMilliseconds),
            // Not computed here: the filter sheet may never be opened, and this
            // would walk the index on every library open to answer a question
            // nobody asked.
            initialValue = emptyList(),
        )

    private fun orderedQualities(): List<String> =
        downloadCache.recordedQualities()
            .sortedWith(compareByDescending<String> { RenditionTimeline.heightOf(it, null) ?: 0 }.thenBy { it })

    /** Adds or removes [quality] from the selection the library is narrowed to. */
    fun toggleQualityFilter(quality: String) {
        libraryPreferences.filterDownloadedQualities.getAndSet { selected ->
            if (quality in selected) selected - quality else selected + quality
        }
    }
    // <-- AM (A_A_THE_LIBRARY_CAN_BE_FILTERED_BY_QUALITY)

    val trackersFlow = trackerManager.loggedInTrackersFlow()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5.seconds.inWholeMilliseconds),
            initialValue = trackerManager.loggedInTrackers(),
        )

    // AM (GROUPING) -->
    val grouping by libraryPreferences.groupLibraryBy.asState(viewModelScope)
    // <-- AM (GROUPING)

    fun toggleFilter(preference: (LibraryPreferences) -> Preference<TriState>) {
        preference(libraryPreferences).getAndSet {
            it.next()
        }
    }

    fun toggleTracker(id: Int) {
        toggleFilter { libraryPreferences.filterTracking(id) }
    }

    fun setDisplayMode(mode: LibraryDisplayMode) {
        setDisplayMode.await(mode)
    }

    fun setSort(category: Category?, mode: LibrarySort.Type, direction: LibrarySort.Direction) {
        viewModelScope.launchIO {
            setSortModeForCategory.await(category, mode, direction)
        }
    }

    // AM (GROUPING) -->
    fun setGrouping(grouping: Int) {
        viewModelScope.launchIO { libraryPreferences.groupLibraryBy.set(grouping) }
    }
    // <-- AM (GROUPING)
}
