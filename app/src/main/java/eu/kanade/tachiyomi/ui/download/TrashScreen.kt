// AM (TRASH) -->
package eu.kanade.tachiyomi.ui.download

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FlipToBack
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.presentation.more.download.TrashBottomActionBar
import eu.kanade.presentation.more.download.TrashConfirmDeleteDialog
import eu.kanade.presentation.more.download.TrashList
import eu.kanade.presentation.more.download.TrashSettingsDialog
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.ui.anime.AnimeScreen
import eu.kanade.tachiyomi.util.storage.toSize
import tachiyomi.i18n.MR
import tachiyomi.i18n.animiru.AMMR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen

/**
 * What has been deleted and is still on the device.
 *
 * A pushed screen off the downloads header rather than a third tab beside the
 * queue and the hold list: those two are about work the downloader is doing or
 * has been asked to do, and this is about content that is already here. It sits
 * in that header because "things on this device" is what the downloads area is,
 * and the trash has nowhere else it belongs.
 */
object TrashScreen : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val viewModel = metroViewModel<TrashViewModel>()
        val state by viewModel.state.collectAsStateWithLifecycle()

        // AM (REDOWNLOAD): the one failure a restore can have, reported where
        // the tap was rather than silently leaving the row where it is.
        val snackbarHostState = remember { SnackbarHostState() }
        val restoreFailedMessage = stringResource(AMMR.strings.am_trash_restore_failed)
        LaunchedEffect(state.restoreFailed) {
            if (state.restoreFailed) {
                snackbarHostState.showSnackbar(restoreFailedMessage)
                viewModel.onRestoreFailedShown()
            }
        }

        BackHandler(enabled = state.selectionMode) {
            viewModel.toggleAllSelection(false)
        }

        Scaffold(
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            bottomBar = {
                TrashBottomActionBar(
                    selected = state.selected,
                    onRestore = viewModel::restoreSelected,
                    onDelete = viewModel::showConfirmDeleteSelection,
                )
            },
            topBar = { scrollBehavior ->
                AppBar(
                    title = stringResource(AMMR.strings.am_label_trash),
                    // The size is the reason anyone opens this, so it is the
                    // subtitle rather than something to work out from the rows.
                    subtitle = state.totalSize.takeIf { it > 0 }?.toSize(),
                    navigateUp = navigator::pop,
                    actionModeCounter = state.selected.size,
                    onCancelActionMode = { viewModel.toggleAllSelection(false) },
                    actionModeActions = {
                        AppBarActions(
                            listOf(
                                AppBar.Action(
                                    title = stringResource(MR.strings.action_select_all),
                                    icon = Icons.Outlined.SelectAll,
                                    onClick = { viewModel.toggleAllSelection(true) },
                                ),
                                AppBar.Action(
                                    title = stringResource(MR.strings.action_select_inverse),
                                    icon = Icons.Outlined.FlipToBack,
                                    onClick = viewModel::invertSelection,
                                ),
                            ),
                        )
                    },
                    actions = {
                        AppBarActions(
                            buildList<AppBar.AppBarAction> {
                                add(
                                    AppBar.Action(
                                        title = stringResource(AMMR.strings.am_trash_settings),
                                        icon = Icons.Outlined.Settings,
                                        onClick = { viewModel.showDialog(TrashViewModel.Dialog.Settings) },
                                    ),
                                )
                                if (!state.isEmpty) {
                                    add(
                                        AppBar.OverflowAction(
                                            title = stringResource(AMMR.strings.am_action_empty_trash),
                                            onClick = {
                                                viewModel.showDialog(TrashViewModel.Dialog.ConfirmDeleteAll)
                                            },
                                        ),
                                    )
                                }
                            },
                        )
                    },
                    scrollBehavior = scrollBehavior,
                )
            },
        ) { contentPadding ->
            if (state.isEmpty) {
                EmptyScreen(
                    stringRes = AMMR.strings.am_trash_empty,
                    modifier = Modifier.padding(contentPadding),
                )
            } else {
                TrashList(
                    groups = state.items,
                    selectedIds = state.selectedIds,
                    selectionMode = state.selectionMode,
                    contentPadding = contentPadding,
                    onItemSelected = viewModel::toggleSelection,
                    onOpenEntry = { navigator.push(AnimeScreen(it.animeId)) },
                )
            }
        }

        when (val dialog = state.dialog) {
            null -> {}
            TrashViewModel.Dialog.Settings -> {
                TrashSettingsDialog(
                    scope = state.scope,
                    retention = state.retention,
                    onScopeChange = viewModel::setScope,
                    onRetentionChange = viewModel::setRetention,
                    onDismissRequest = viewModel::dismissDialog,
                )
            }
            // Confirmed because this is the one deletion in the app with
            // nothing behind it: everything else that deletes content can land
            // here, and what leaves here is gone.
            is TrashViewModel.Dialog.ConfirmDeleteSelection -> {
                TrashConfirmDeleteDialog(
                    count = dialog.items.size,
                    onConfirm = { viewModel.purgeSelected(dialog.items) },
                    onDismissRequest = viewModel::dismissDialog,
                )
            }
            TrashViewModel.Dialog.ConfirmDeleteAll -> {
                TrashConfirmDeleteDialog(
                    onConfirm = viewModel::purgeAll,
                    onDismissRequest = viewModel::dismissDialog,
                )
            }
        }
    }
}
// <-- AM (TRASH)
