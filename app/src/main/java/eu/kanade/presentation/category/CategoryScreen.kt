package eu.kanade.presentation.category

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Modifier
import eu.kanade.presentation.category.components.CategoryFloatingActionButton
import eu.kanade.presentation.category.components.CategoryListItem
import eu.kanade.presentation.components.AppBar
import eu.kanade.tachiyomi.ui.category.CategoryScreenState
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import tachiyomi.domain.category.model.Category
import tachiyomi.i18n.MR
import tachiyomi.i18n.animiru.AMMR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.components.material.topSmallPaddingValues
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.util.plus

@Composable
fun CategoryScreen(
    state: CategoryScreenState.Success,
    onClickCreate: () -> Unit,
    onClickRename: (Category) -> Unit,
    // AY -->
    onClickHide: (Category) -> Unit,
    // <-- AY
    onClickDelete: (Category) -> Unit,
    onChangeOrder: (Category, Int) -> Unit,
    // AM (DEFAULT_CATEGORIES) -->
    onClickDefaultMode: () -> Unit,
    onToggleDefault: (Category) -> Unit,
    // <-- AM (DEFAULT_CATEGORIES)
    navigateUp: () -> Unit,
) {
    val lazyListState = rememberLazyListState()
    Scaffold(
        topBar = { scrollBehavior ->
            AppBar(
                // AM (DEFAULT_CATEGORIES): the bar says which of the two things
                // the list is doing, because the rows look different in each.
                title = if (state.defaultMode) {
                    stringResource(AMMR.strings.am_action_select_default_categories)
                } else {
                    stringResource(MR.strings.action_edit_categories)
                },
                navigateUp = navigateUp,
                // AM (DEFAULT_CATEGORIES): a labelled button rather than an
                // icon - "Default" is a word with no obvious glyph, and an
                // unlabelled one here would be guesswork.
                actions = {
                    TextButton(onClick = onClickDefaultMode) {
                        Text(
                            text = if (state.defaultMode) {
                                stringResource(AMMR.strings.am_action_done)
                            } else {
                                stringResource(MR.strings.label_default)
                            },
                        )
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
        floatingActionButton = {
            // AM (DEFAULT_CATEGORIES): creating a category mid-selection would
            // cover the list with a dialog about something else.
            if (!state.defaultMode) {
                CategoryFloatingActionButton(
                    lazyListState = lazyListState,
                    onCreate = onClickCreate,
                )
            }
        },
    ) { paddingValues ->
        if (state.isEmpty) {
            EmptyScreen(
                stringRes = MR.strings.information_empty_category,
                modifier = Modifier.padding(paddingValues),
            )
            return@Scaffold
        }

        CategoryContent(
            categories = state.categories,
            lazyListState = lazyListState,
            paddingValues = paddingValues,
            onClickRename = onClickRename,
            // AY -->
            onClickHide = onClickHide,
            // <-- AY
            onClickDelete = onClickDelete,
            onChangeOrder = onChangeOrder,
            // AM (DEFAULT_CATEGORIES) -->
            defaultMode = state.defaultMode,
            defaultCategoryIds = state.defaultCategoryIds,
            onToggleDefault = onToggleDefault,
            // <-- AM (DEFAULT_CATEGORIES)
        )
    }
}

@Composable
private fun CategoryContent(
    categories: List<Category>,
    lazyListState: LazyListState,
    paddingValues: PaddingValues,
    onClickRename: (Category) -> Unit,
    // AY -->
    onClickHide: (Category) -> Unit,
    // <-- AY
    onClickDelete: (Category) -> Unit,
    onChangeOrder: (Category, Int) -> Unit,
    // AM (DEFAULT_CATEGORIES) -->
    defaultMode: Boolean,
    defaultCategoryIds: Set<Long>,
    onToggleDefault: (Category) -> Unit,
    // <-- AM (DEFAULT_CATEGORIES)
) {
    val categoriesState = remember { categories.toMutableStateList() }
    val reorderableState = rememberReorderableLazyListState(lazyListState, paddingValues) { from, to ->
        val item = categoriesState.removeAt(from.index)
        categoriesState.add(to.index, item)
        onChangeOrder(item, to.index)
    }

    LaunchedEffect(categories) {
        if (!reorderableState.isAnyItemDragging) {
            categoriesState.clear()
            categoriesState.addAll(categories)
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        state = lazyListState,
        contentPadding = paddingValues +
            topSmallPaddingValues +
            PaddingValues(horizontal = MaterialTheme.padding.medium),
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
    ) {
        items(
            items = categoriesState,
            key = { category -> category.key },
        ) { category ->
            ReorderableItem(reorderableState, category.key) {
                CategoryListItem(
                    modifier = Modifier.animateItem(),
                    category = category,
                    onRename = { onClickRename(category) },
                    // AY -->
                    onHide = { onClickHide(category) },
                    // <-- AY
                    onDelete = { onClickDelete(category) },
                    // AM (DEFAULT_CATEGORIES) -->
                    defaultMode = defaultMode,
                    isDefault = category.id in defaultCategoryIds,
                    onToggleDefault = { onToggleDefault(category) },
                    // <-- AM (DEFAULT_CATEGORIES)
                )
            }
        }
    }
}

private val Category.key inline get() = "category-$id"
