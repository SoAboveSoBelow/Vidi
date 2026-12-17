package eu.kanade.tachiyomi.ui.browse.migration.sources

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import eu.kanade.domain.source.interactor.GetSourcesWithLibraryCount
import eu.kanade.domain.source.interactor.SetMigrateSorting
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.ui.browse.source.sourceSearchMatches
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import logcat.LogPriority
import tachiyomi.core.common.preference.getAndSet
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.source.model.Source
import kotlin.time.Duration.Companion.seconds

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class MigrateSourceViewModel(
    private val preferences: SourcePreferences,
    private val getSourcesWithLibraryCount: GetSourcesWithLibraryCount,
    // AM (KOMIKKU_BROWSE)
    private val extensionManager: ExtensionManager,
) : ViewModel() {

    // AM (KOMIKKU_BROWSE)
    private val searchQuery = MutableStateFlow<String?>(null)

    private val _channel = Channel<Event>(Int.MAX_VALUE)
    val channel = _channel.receiveAsFlow()

    val state: StateFlow<State> = combine(
        getSourcesWithLibraryCount.subscribe()
            .catch {
                logcat(LogPriority.ERROR, it)
                _channel.send(Event.FailedFetchingSourcesWithCount)
            },
        preferences.migrationSortingMode.changes(),
        preferences.migrationSortingDirection.changes(),
        // AM (KOMIKKU_BROWSE)
        searchQuery,
    ) { sources, sortingMode, sortingDirection, searchQuery ->
        // AM (KOMIKKU_BROWSE) -->
        val extensions = sources.associate { (source, _) ->
            source.id to extensionManager.getInstalledExtension(source.id)
        }
        // <-- AM (KOMIKKU_BROWSE)
        State(
            isLoading = false,
            // AM (KOMIKKU_BROWSE)
            items = sources.filter { (source, _) -> sourceSearchMatches(searchQuery, source, extensions[source.id]) },
            sortingMode = sortingMode,
            sortingDirection = sortingDirection,
            // AM (KOMIKKU_BROWSE) -->
            searchQuery = searchQuery,
            obsoleteSourceIds = extensions.filterValues { it?.isObsolete == true }.keys,
            // <-- AM (KOMIKKU_BROWSE)
        )
    }
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5.seconds), State())

    // AM (KOMIKKU_BROWSE) -->
    fun search(query: String?) {
        searchQuery.update { query?.takeIf { it.isNotEmpty() } }
    }
    // <-- AM (KOMIKKU_BROWSE)

    fun toggleSortingMode() {
        preferences.migrationSortingMode.getAndSet { mode ->
            when (mode) {
                SetMigrateSorting.Mode.ALPHABETICAL -> SetMigrateSorting.Mode.TOTAL
                SetMigrateSorting.Mode.TOTAL -> SetMigrateSorting.Mode.ALPHABETICAL
            }
        }
    }

    fun toggleSortingDirection() {
        preferences.migrationSortingDirection.getAndSet { direction ->
            when (direction) {
                SetMigrateSorting.Direction.ASCENDING -> SetMigrateSorting.Direction.DESCENDING
                SetMigrateSorting.Direction.DESCENDING -> SetMigrateSorting.Direction.ASCENDING
            }
        }
    }

    @Immutable
    data class State(
        val isLoading: Boolean = true,
        val items: List<Pair<Source, Long>> = listOf(),
        val sortingMode: SetMigrateSorting.Mode = SetMigrateSorting.Mode.ALPHABETICAL,
        val sortingDirection: SetMigrateSorting.Direction = SetMigrateSorting.Direction.ASCENDING,
        // AM (KOMIKKU_BROWSE) -->
        val searchQuery: String? = null,
        val obsoleteSourceIds: Set<Long> = emptySet(),
        // <-- AM (KOMIKKU_BROWSE)
    ) {
        val isEmpty = items.isEmpty()
    }

    sealed interface Event {
        data object FailedFetchingSourcesWithCount : Event
    }
}
