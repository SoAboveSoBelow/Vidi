package eu.kanade.tachiyomi.ui.browse.source

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import eu.kanade.domain.anime.interactor.IsAdultContent
import eu.kanade.domain.source.interactor.GetEnabledSources
import eu.kanade.domain.source.interactor.GetSourceCategories
import eu.kanade.domain.source.interactor.SetSourceCategories
import eu.kanade.domain.source.interactor.ToggleSource
import eu.kanade.domain.source.interactor.ToggleSourcePin
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.presentation.browse.SourceUiModel
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.model.Extension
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
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.source.model.Pin
import tachiyomi.domain.source.model.Source
import java.util.TreeMap
import kotlin.time.Duration.Companion.seconds

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class SourcesViewModel(
    private val getEnabledSources: GetEnabledSources,
    private val toggleSource: ToggleSource,
    private val toggleSourcePin: ToggleSourcePin,
    // AM (BROWSE) -->
    private val extensionManager: ExtensionManager,
    internal val sourcePreferences: SourcePreferences,
    // <-- AM (BROWSE)
    // AM (KOMIKKU_BROWSE) -->
    getSourceCategories: GetSourceCategories,
    private val setSourceCategories: SetSourceCategories,
    // <-- AM (KOMIKKU_BROWSE)
    // AM (ADULT_NOTIFICATIONS) -->
    private val isAdultContent: IsAdultContent,
    private val securityPreferences: SecurityPreferences,
    // <-- AM (ADULT_NOTIFICATIONS)
) : ViewModel() {

    private val _events = Channel<Event>(Int.MAX_VALUE)
    val events = _events.receiveAsFlow()

    private val dialog = MutableStateFlow<Dialog?>(null)

    // AM (KOMIKKU_BROWSE) -->
    // Filtered in memory on every change, without a debounce: the list is the installed
    // sources, small enough that recomputing per keystroke is cheaper than a delay that
    // would also hold back the first emission.
    private val searchQuery = MutableStateFlow<String?>(null)
    private val nsfwOnly = MutableStateFlow(false)
    // <-- AM (KOMIKKU_BROWSE)

    private val enabledSources = getEnabledSources.subscribe()
        .catch {
            logcat(LogPriority.ERROR, it)
            _events.send(Event.FailedFetchingSources)
        }

    val state: StateFlow<State> = combine(
        enabledSources,
        // AM (KOMIKKU_BROWSE) -->
        combine(searchQuery, nsfwOnly) { query, nsfw -> Filters(query, nsfw) },
        getSourceCategories.subscribe(),
        sourcePreferences.useNewSourceNavigation.changes(),
        // <-- AM (KOMIKKU_BROWSE)
        dialog,
    ) { sources, filters, categories, useNewSourceNavigation, dialog ->
        State(
            dialog = dialog,
            isLoading = false,
            items = toSourceUiModels(sources.filter(filters.predicate())),
            // AM (KOMIKKU_BROWSE) -->
            categories = categories,
            searchQuery = filters.query,
            nsfwOnly = filters.nsfwOnly,
            useNewSourceNavigation = useNewSourceNavigation,
            // <-- AM (KOMIKKU_BROWSE)
        )
    }
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5.seconds), State())

    // AM (KOMIKKU_BROWSE) -->
    private data class Filters(val query: String?, val nsfwOnly: Boolean)

    /** The search terms, and NSFW-only keeping sources whose extension is NSFW. */
    private fun Filters.predicate(): (Source) -> Boolean = predicate@{ source ->
        val extension = extensionManager.getInstalledExtension(source.id)
        if (nsfwOnly && extension?.isNsfw != true) return@predicate false
        sourceSearchMatches(query, source, extension)
    }
    // <-- AM (KOMIKKU_BROWSE)

    private fun toSourceUiModels(sources: List<Source>): List<SourceUiModel> {
        val map = TreeMap<String, MutableList<Source>> { d1, d2 ->
            // Sources without a lang defined will be placed at the end
            when {
                d1 == LAST_USED_KEY && d2 != LAST_USED_KEY -> -1
                d2 == LAST_USED_KEY && d1 != LAST_USED_KEY -> 1
                d1 == PINNED_KEY && d2 != PINNED_KEY -> -1
                d2 == PINNED_KEY && d1 != PINNED_KEY -> 1
                // AM (KOMIKKU_BROWSE) -->
                d1.startsWith(CATEGORY_KEY_PREFIX) && !d2.startsWith(CATEGORY_KEY_PREFIX) -> -1
                d2.startsWith(CATEGORY_KEY_PREFIX) && !d1.startsWith(CATEGORY_KEY_PREFIX) -> 1
                // <-- AM (KOMIKKU_BROWSE)
                d1 == "" && d2 != "" -> 1
                d2 == "" && d1 != "" -> -1
                else -> d1.compareTo(d2)
            }
        }
        val byLang = sources.groupByTo(map) {
            when {
                // AM (KOMIKKU_BROWSE)
                it.category != null -> "$CATEGORY_KEY_PREFIX${it.category}"
                it.isUsedLast -> LAST_USED_KEY
                Pin.Actual in it.pin -> PINNED_KEY
                else -> it.lang
            }
        }

        return byLang.flatMap {
            listOf(
                // AM (KOMIKKU_BROWSE)
                SourceUiModel.Header(
                    language = it.key.removePrefix(CATEGORY_KEY_PREFIX),
                    isCategory = it.key.startsWith(CATEGORY_KEY_PREFIX),
                ),
                *it.value.map { source ->
                    SourceUiModel.Item(
                        source,
                        // AM (BROWSE) -->
                        extensionManager.getInstalledExtension(source.id),
                        // <-- AM (BROWSE)
                    )
                }.toTypedArray(),
            )
        }
    }

    fun toggleSource(source: Source) {
        toggleSource.await(source)
    }

    fun togglePin(source: Source) {
        toggleSourcePin.await(source)
    }

    fun showSourceDialog(source: Source) {
        dialog.update {
            Dialog.SourceLongClick(
                source,
                // AM (BROWSE) -->
                extensionManager.getInstalledExtension(source.id),
                // <-- AM (BROWSE)
            )
        }
    }

    // AM (KOMIKKU_BROWSE) -->
    fun showSourceCategoriesDialog(source: Source) {
        dialog.update { Dialog.SourceCategories(source) }
    }

    fun setSourceCategories(source: Source, categories: List<String>) {
        setSourceCategories.await(source, categories)
    }

    // AM (ADULT_NOTIFICATIONS) -->
    fun showSourceAdultContentDialog(source: Source) {
        viewModelScope.launchIO {
            val automatic = isAdultContent.isNsfwExtension(source.id)
            val override = securityPreferences.adultSourceOverrideMap()[source.id]
            dialog.update { Dialog.SourceAdultContent(source, override = override, automatic = automatic) }
        }
    }

    fun setSourceAdultContentOverride(source: Source, adult: Boolean?) {
        securityPreferences.setAdultSourceOverride(source.id, adult)
    }
    // <-- AM (ADULT_NOTIFICATIONS)

    fun search(query: String?) {
        searchQuery.update { query?.takeIf { it.isNotEmpty() } }
    }

    fun toggleNsfwOnly() {
        nsfwOnly.update { !it }
    }
    // <-- AM (KOMIKKU_BROWSE)

    fun closeDialog() {
        dialog.update { null }
    }

    // AM (BROWSE) -->
    fun uninstallExtension(extension: Extension.Installed) {
        viewModelScope.launchIO {
            extensionManager.uninstallExtension(extension)
        }
    }
    // <-- AM (BROWSE)

    sealed interface Event {
        data object FailedFetchingSources : Event
    }

    // AM (KOMIKKU_BROWSE): a sealed hierarchy now that the long-press menu can open a second dialog.
    sealed interface Dialog {
        val source: Source

        data class SourceLongClick(
            override val source: Source,
            // AM (BROWSE) -->
            val extension: Extension.Installed?,
            // <-- AM (BROWSE)
        ) : Dialog

        data class SourceCategories(override val source: Source) : Dialog

        // AM (ADULT_NOTIFICATIONS): the source's 18+ override, and the extension's own flag.
        data class SourceAdultContent(
            override val source: Source,
            val override: Boolean?,
            val automatic: Boolean,
        ) : Dialog
    }

    @Immutable
    data class State(
        val dialog: Dialog? = null,
        val isLoading: Boolean = true,
        val items: List<SourceUiModel> = listOf(),
        // AM (KOMIKKU_BROWSE) -->
        val categories: List<String> = listOf(),
        val searchQuery: String? = null,
        val nsfwOnly: Boolean = false,
        val useNewSourceNavigation: Boolean = true,
        // <-- AM (KOMIKKU_BROWSE)
    ) {
        val isEmpty = items.isEmpty()
    }

    companion object {
        const val PINNED_KEY = "pinned"
        const val LAST_USED_KEY = "last_used"

        // AM (KOMIKKU_BROWSE) -->
        const val CATEGORY_KEY_PREFIX = "category-"
        // <-- AM (KOMIKKU_BROWSE)
    }
}
