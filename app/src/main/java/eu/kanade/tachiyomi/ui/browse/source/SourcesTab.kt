// AM (KOMIKKU_BROWSE) -->
package eu.kanade.tachiyomi.ui.browse.source

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material.icons.outlined._18UpRating
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.browse.SourceCategoriesDialog
import eu.kanade.presentation.browse.SourceOptionsDialog
import eu.kanade.presentation.browse.SourcesScreen
import eu.kanade.presentation.components.AdultContentDialog
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.TabContent
import eu.kanade.tachiyomi.ui.browse.extension.details.ExtensionDetailsScreen
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreen
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceViewModel.Listing
import eu.kanade.tachiyomi.ui.browse.source.feed.SourceFeedScreen
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalSearchScreen
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import tachiyomi.i18n.MR
import tachiyomi.i18n.animiru.AMMR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.source.local.isLocal

/** Komikku's Sources tab: the source list, with global search, NSFW-only and filter in the toolbar. */
@Composable
fun sourcesTab(): TabContent {
    val navigator = LocalNavigator.currentOrThrow
    val viewModel = metroViewModel<SourcesViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()

    return TabContent(
        titleRes = MR.strings.label_sources,
        actions = listOf(
            AppBar.Action(
                title = stringResource(MR.strings.action_global_search),
                icon = Icons.Outlined.TravelExplore,
                onClick = { navigator.push(GlobalSearchScreen()) },
            ),
            AppBar.Action(
                title = stringResource(AMMR.strings.am_action_toggle_nsfw_only),
                icon = Icons.Outlined._18UpRating,
                iconTint = MaterialTheme.colorScheme.error.takeIf { state.nsfwOnly },
                onClick = viewModel::toggleNsfwOnly,
            ),
            AppBar.Action(
                title = stringResource(MR.strings.action_filter),
                icon = Icons.Outlined.FilterList,
                onClick = { navigator.push(SourcesFilterScreen()) },
            ),
        ),
        content = { contentPadding, snackbarHostState ->
            SourcesScreen(
                state = state,
                contentPadding = contentPadding,
                onClickItem = { source, listing ->
                    val screen = when {
                        listing == Listing.Popular && state.useNewSourceNavigation -> SourceFeedScreen(source.id)
                        else -> BrowseSourceScreen(source.id, listing.query)
                    }
                    navigator.push(screen)
                },
                onClickPin = viewModel::togglePin,
                onLongClickItem = viewModel::showSourceDialog,
                onChangeSearchQuery = viewModel::search,
            )

            when (val dialog = state.dialog) {
                is SourcesViewModel.Dialog.SourceLongClick -> {
                    val source = dialog.source
                    val extension = dialog.extension
                    SourceOptionsDialog(
                        source = source,
                        onClickPin = {
                            viewModel.togglePin(source)
                            viewModel.closeDialog()
                        },
                        onClickDisable = {
                            viewModel.toggleSource(source)
                            viewModel.closeDialog()
                        },
                        onClickSetCategories = {
                            viewModel.showSourceCategoriesDialog(source)
                        }.takeIf { state.categories.isNotEmpty() },
                        onClickExtensionInfo = extension
                            ?.takeIf { !source.isLocal() }
                            ?.let { ext ->
                                {
                                    navigator.push(ExtensionDetailsScreen(ext.pkgName))
                                    viewModel.closeDialog()
                                }
                            },
                        // AM (ADULT_NOTIFICATIONS): a local source has no extension
                        // flag and its entries are the user's own files.
                        onClickAdultContent = {
                            viewModel.showSourceAdultContentDialog(source)
                        }.takeIf { !source.isLocal() },
                        onClickUninstall = extension?.let { ext ->
                            {
                                viewModel.uninstallExtension(ext)
                                viewModel.closeDialog()
                            }
                        },
                        onDismiss = viewModel::closeDialog,
                    )
                }
                is SourcesViewModel.Dialog.SourceCategories -> {
                    val source = dialog.source
                    SourceCategoriesDialog(
                        source = source,
                        categories = state.categories,
                        onClickCategories = { categories ->
                            viewModel.setSourceCategories(source, categories)
                            viewModel.closeDialog()
                        },
                        onDismissRequest = viewModel::closeDialog,
                    )
                }
                // AM (ADULT_NOTIFICATIONS) -->
                is SourcesViewModel.Dialog.SourceAdultContent -> {
                    AdultContentDialog(
                        title = dialog.source.visualName,
                        summary = stringResource(AMMR.strings.am_adult_content_source_summary),
                        override = dialog.override,
                        automatic = dialog.automatic,
                        onSelected = {
                            viewModel.setSourceAdultContentOverride(dialog.source, it)
                            viewModel.closeDialog()
                        },
                        onDismissRequest = viewModel::closeDialog,
                    )
                }
                // <-- AM (ADULT_NOTIFICATIONS)
                null -> Unit
            }

            val internalErrString = stringResource(MR.strings.internal_error)
            LaunchedEffect(Unit) {
                viewModel.events.collectLatest { event ->
                    when (event) {
                        SourcesViewModel.Event.FailedFetchingSources -> {
                            launch { snackbarHostState.showSnackbar(internalErrString) }
                        }
                    }
                }
            }
        },
    )
}
// <-- AM (KOMIKKU_BROWSE)
