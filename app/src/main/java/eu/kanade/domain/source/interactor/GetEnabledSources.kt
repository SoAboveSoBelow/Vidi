package eu.kanade.domain.source.interactor

import dev.zacsweers.metro.Inject
import eu.kanade.domain.source.service.SourcePreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import tachiyomi.domain.source.model.Pin
import tachiyomi.domain.source.model.Pins
import tachiyomi.domain.source.model.Source
import tachiyomi.domain.source.repository.SourceRepository
import tachiyomi.source.local.isLocal

@Inject
class GetEnabledSources(
    private val repository: SourceRepository,
    private val preferences: SourcePreferences,
) {

    fun subscribe(): Flow<List<Source>> {
        return combine(
            preferences.pinnedSources.changes(),
            combine(
                preferences.enabledLanguages.changes(),
                preferences.disabledSources.changes(),
                preferences.lastUsedSource.changes(),
            ) { a, b, c -> Triple(a, b, c) },
            // AM (KOMIKKU_BROWSE) -->
            preferences.sourcesTabSourcesInCategories.changes(),
            preferences.sourcesTabCategoriesFilter.changes(),
            // <-- AM (KOMIKKU_BROWSE)
            repository.getSources(),
        ) {
                pinnedSourceIds,
                (enabledLanguages, disabledSources, lastUsedSource),
                sourcesInCategories,
                categoriesFilter,
                sources,
            ->
            // AM (KOMIKKU_BROWSE) -->
            val categoriesBySource: Map<Long, Set<String>> = sourcesInCategories
                .mapNotNull { entry ->
                    val separator = entry.indexOf('|')
                    if (separator == -1) return@mapNotNull null
                    val sourceId = entry.substring(0, separator).toLongOrNull() ?: return@mapNotNull null
                    sourceId to entry.substring(separator + 1)
                }
                .groupBy({ it.first }, { it.second })
                .mapValues { it.value.toSet() }
            // <-- AM (KOMIKKU_BROWSE)
            sources
                .filter { it.lang in enabledLanguages || it.isLocal() }
                .filterNot { it.id.toString() in disabledSources }
                .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
                .flatMap {
                    val flag = if ("${it.id}" in pinnedSourceIds) Pins.pinned else Pins.unpinned
                    // AM (KOMIKKU_BROWSE)
                    val categories = categoriesBySource[it.id].orEmpty()
                    val source = it.copy(pin = flag, categories = categories)
                    val toFlatten = mutableListOf(source)
                    if (source.id == lastUsedSource) {
                        toFlatten.add(source.copy(isUsedLast = true, pin = source.pin - Pin.Actual))
                    }
                    // AM (KOMIKKU_BROWSE) -->
                    categories.forEach { category ->
                        toFlatten.add(source.copy(category = category, pin = source.pin - Pin.Actual))
                    }
                    // With the filter on, a categorised source is listed only under its
                    // categories. A pinned one keeps its plain entry, which is what puts it
                    // under Pinned.
                    if (categoriesFilter && categories.isNotEmpty() && Pin.Actual !in source.pin) {
                        toFlatten.remove(source)
                    }
                    // <-- AM (KOMIKKU_BROWSE)
                    toFlatten
                }
        }
            .distinctUntilChanged()
    }
}
