// AM (TRASH) -->
package eu.kanade.presentation.more.download

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import tachiyomi.i18n.MR
import tachiyomi.i18n.animiru.AMMR
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource

/**
 * The confirmation in front of every permanent delete from the trash.
 *
 * One dialog for all three places that offer it - the trash screen, an entry's
 * episode list and the updates list - because it is the same promise each
 * time, and three copies of it would be three chances for one of them to stop
 * asking.
 *
 * [name] is what is about to go: an episode or an entry. [count] takes its
 * place for a selection, which has no one name to give. Neither means the
 * whole trash is being emptied.
 */
@Composable
fun TrashConfirmDeleteDialog(
    onConfirm: () -> Unit,
    onDismissRequest: () -> Unit,
    name: String? = null,
    count: Int? = null,
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(text = stringResource(AMMR.strings.am_trash_delete_confirm_title)) },
        text = {
            Text(
                text = when {
                    name != null -> stringResource(AMMR.strings.am_trash_delete_confirm, name)
                    count != null -> pluralStringResource(
                        AMMR.plurals.am_trash_delete_selection_confirm,
                        count,
                        count,
                    )
                    else -> stringResource(AMMR.strings.am_trash_delete_all_confirm)
                },
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onConfirm()
                    onDismissRequest()
                },
            ) {
                Text(text = stringResource(MR.strings.action_ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
    )
}
// <-- AM (TRASH)
