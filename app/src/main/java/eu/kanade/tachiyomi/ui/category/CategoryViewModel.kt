package eu.kanade.tachiyomi.ui.category

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.icerock.moko.resources.StringResource
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tachiyomi.domain.category.interactor.CreateCategoryWithName
import tachiyomi.domain.category.interactor.DeleteCategory
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.GetVisibleCategories
import tachiyomi.domain.category.interactor.HideCategory
import tachiyomi.domain.category.interactor.RenameCategory
import tachiyomi.domain.category.interactor.ReorderCategory
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.i18n.MR
import kotlin.time.Duration.Companion.seconds

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class CategoryViewModel(
    private val getCategories: GetCategories,
    private val createCategoryWithName: CreateCategoryWithName,
    private val deleteCategory: DeleteCategory,
    private val reorderCategory: ReorderCategory,
    private val renameCategory: RenameCategory,
    // AY -->
    private val getVisibleCategories: GetVisibleCategories,
    private val hideCategory: HideCategory,
    private val libraryPreferences: LibraryPreferences,
    // <-- AY
) : ViewModel() {

    private val _events: Channel<CategoryEvent> = Channel()
    val events = _events.receiveAsFlow()

    private val dialog = MutableStateFlow<CategoryDialog?>(null)

    // AM (DEFAULT_CATEGORIES)
    private val defaultMode = MutableStateFlow(false)

    /**
     * AM (DEFAULT_CATEGORIES): the screen's own modal state, combined
     * separately - combine is typed only up to five flows, and this screen is
     * past that now. Grouping the three that describe what the screen is
     * currently doing keeps the outer combine's arguments meaningful.
     */
    private val screenMode = combine(
        dialog,
        defaultMode,
        libraryPreferences.defaultCategories.changes(),
    ) { dialog, defaultMode, defaultIds ->
        ScreenMode(
            dialog = dialog,
            defaultMode = defaultMode,
            defaultCategoryIds = defaultIds.mapNotNullTo(mutableSetOf(), String::toLongOrNull),
        )
    }

    val state: StateFlow<CategoryScreenState> = combine(
        // AY -->
        libraryPreferences.hideHiddenCategoriesSettings.changes(),
        getVisibleCategories.subscribe(),
        // <-- AY
        getCategories.subscribe(),
        screenMode,
    ) { hideHidden, visible, categories, mode ->
        CategoryScreenState.Success(
            categories = (if (hideHidden) visible else categories).filterNot(Category::isSystemCategory),
            dialog = mode.dialog,
            // AM (DEFAULT_CATEGORIES) -->
            defaultMode = mode.defaultMode,
            defaultCategoryIds = mode.defaultCategoryIds,
            // <-- AM (DEFAULT_CATEGORIES)
        )
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5.seconds), CategoryScreenState.Loading)

    // AM (DEFAULT_CATEGORIES) -->
    fun toggleDefaultMode() {
        defaultMode.update { !it }
    }

    /**
     * Adds or removes [category] from the default selection.
     *
     * Written straight through to the preference rather than held as pending
     * state with a confirm button: there is nothing to validate, any number of
     * categories is a legal answer including none, and the ticks the user is
     * looking at are then the stored value rather than a copy of it.
     */
    fun toggleDefaultCategory(category: Category) {
        val id = category.id.toString()
        val current = libraryPreferences.defaultCategories.get()
        libraryPreferences.defaultCategories.set(
            if (id in current) current - id else current + id,
        )
    }
    // <-- AM (DEFAULT_CATEGORIES)

    fun createCategory(name: String) {
        viewModelScope.launch {
            when (createCategoryWithName.await(name)) {
                is CreateCategoryWithName.Result.InternalError -> _events.send(CategoryEvent.InternalError)
                else -> {}
            }
        }
    }

    // AY -->
    fun hideCategory(category: Category) {
        viewModelScope.launch {
            when (hideCategory.await(category)) {
                is HideCategory.Result.InternalError -> _events.send(
                    CategoryEvent.InternalError,
                )
                else -> {}
            }
        }
    }
    // <-- AY

    fun deleteCategory(categoryId: Long) {
        viewModelScope.launch {
            when (deleteCategory.await(categoryId = categoryId)) {
                is DeleteCategory.Result.InternalError -> _events.send(CategoryEvent.InternalError)
                else -> {}
            }
        }
    }

    fun changeOrder(category: Category, newIndex: Int) {
        viewModelScope.launch {
            when (reorderCategory.await(category, newIndex)) {
                is ReorderCategory.Result.InternalError -> _events.send(CategoryEvent.InternalError)
                else -> {}
            }
        }
    }

    fun renameCategory(category: Category, name: String) {
        viewModelScope.launch {
            when (renameCategory.await(category, name)) {
                is RenameCategory.Result.InternalError -> _events.send(CategoryEvent.InternalError)
                else -> {}
            }
        }
    }

    fun showDialog(dialog: CategoryDialog) {
        this.dialog.update { dialog }
    }

    fun dismissDialog() {
        dialog.update { null }
    }
}

// AM (DEFAULT_CATEGORIES)
private data class ScreenMode(
    val dialog: CategoryDialog?,
    val defaultMode: Boolean,
    val defaultCategoryIds: Set<Long>,
)

sealed interface CategoryDialog {
    data object Create : CategoryDialog
    data class Rename(val category: Category) : CategoryDialog
    data class Delete(val category: Category) : CategoryDialog
}

sealed interface CategoryEvent {
    sealed class LocalizedMessage(val stringRes: StringResource) : CategoryEvent
    data object InternalError : LocalizedMessage(MR.strings.internal_error)
}

sealed interface CategoryScreenState {

    @Immutable
    data object Loading : CategoryScreenState

    @Immutable
    data class Success(
        val categories: List<Category>,
        val dialog: CategoryDialog? = null,
        // AM (DEFAULT_CATEGORIES) -->
        /** Whether the list is currently picking the default categories. */
        val defaultMode: Boolean = false,
        val defaultCategoryIds: Set<Long> = emptySet(),
        // <-- AM (DEFAULT_CATEGORIES)
    ) : CategoryScreenState {

        val isEmpty: Boolean
            get() = categories.isEmpty()
    }
}
