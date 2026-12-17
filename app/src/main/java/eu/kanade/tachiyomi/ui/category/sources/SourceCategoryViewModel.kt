// AM (KOMIKKU_BROWSE) -->
package eu.kanade.tachiyomi.ui.category.sources

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.icerock.moko.resources.StringResource
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import eu.kanade.domain.source.interactor.CreateSourceCategory
import eu.kanade.domain.source.interactor.DeleteSourceCategory
import eu.kanade.domain.source.interactor.GetSourceCategories
import eu.kanade.domain.source.interactor.RenameSourceCategory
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
import tachiyomi.i18n.animiru.AMMR
import kotlin.time.Duration.Companion.seconds

/** Komikku's source category editor: create, rename and delete the categories sources are grouped in. */
@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class SourceCategoryViewModel(
    getSourceCategories: GetSourceCategories,
    private val createSourceCategory: CreateSourceCategory,
    private val renameSourceCategory: RenameSourceCategory,
    private val deleteSourceCategory: DeleteSourceCategory,
) : ViewModel() {

    private val _events = Channel<SourceCategoryEvent>(Int.MAX_VALUE)
    val events = _events.receiveAsFlow()

    private val dialog = MutableStateFlow<SourceCategoryDialog?>(null)

    val state: StateFlow<SourceCategoryScreenState> = combine(
        getSourceCategories.subscribe(),
        dialog,
    ) { categories, dialog ->
        SourceCategoryScreenState.Success(categories = categories, dialog = dialog)
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5.seconds), SourceCategoryScreenState.Loading)

    fun createCategory(name: String) {
        if (createSourceCategory.await(name) is CreateSourceCategory.Result.InvalidName) {
            viewModelScope.launch { _events.send(SourceCategoryEvent.InvalidName) }
        }
    }

    fun renameCategory(categoryOld: String, categoryNew: String) {
        if (renameSourceCategory.await(categoryOld, categoryNew) is CreateSourceCategory.Result.InvalidName) {
            viewModelScope.launch { _events.send(SourceCategoryEvent.InvalidName) }
        }
    }

    fun deleteCategory(category: String) {
        deleteSourceCategory.await(category)
    }

    fun showDialog(dialog: SourceCategoryDialog) {
        this.dialog.update { dialog }
    }

    fun dismissDialog() {
        dialog.update { null }
    }
}

sealed interface SourceCategoryEvent {
    sealed class LocalizedMessage(val stringRes: StringResource) : SourceCategoryEvent
    data object InvalidName : LocalizedMessage(AMMR.strings.am_invalid_category_name)
}

sealed interface SourceCategoryDialog {
    data object Create : SourceCategoryDialog
    data class Rename(val category: String) : SourceCategoryDialog
    data class Delete(val category: String) : SourceCategoryDialog
}

sealed interface SourceCategoryScreenState {

    @Immutable
    data object Loading : SourceCategoryScreenState

    @Immutable
    data class Success(
        val categories: List<String>,
        val dialog: SourceCategoryDialog? = null,
    ) : SourceCategoryScreenState {

        val isEmpty: Boolean
            get() = categories.isEmpty()
    }
}
// <-- AM (KOMIKKU_BROWSE)
