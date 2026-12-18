// AM (A_A_SWITCHING_QUALITY_IS_CONFIRMED_ONCE) -->
package eu.kanade.presentation.anime.components

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import eu.kanade.presentation.components.AlertDialog
import tachiyomi.i18n.MR
import tachiyomi.i18n.animiru.AMMR
import tachiyomi.presentation.core.i18n.stringResource

/**
 * Asks before replacing a copy that is already here with another quality.
 *
 * The hold that opens the quality list is a hold on something downloaded, so a
 * pick in that list is a pick to re-fetch an episode the device already has -
 * minutes of transfer, and the copy in hand given up at the end of it. That is
 * worth one yes, and exactly one: the download runs unattended afterwards.
 *
 * [current] is the quality on disk where the record names one. Without it the
 * question is still the same question - this is a replacement either way - so
 * the dialog asks it without naming what is being replaced rather than not
 * asking.
 */
@Composable
fun ConfirmQualitySwitchDialog(
    replacement: String,
    current: String?,
    onConfirm: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(text = stringResource(AMMR.strings.am_confirm_quality_switch, replacement)) },
        text = {
            Text(
                text = if (current != null) {
                    stringResource(AMMR.strings.am_confirm_quality_switch_from, current)
                } else {
                    stringResource(AMMR.strings.am_confirm_quality_switch_body)
                },
            )
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(text = stringResource(MR.strings.action_ok))
            }
        },
    )
}
// <-- AM (A_A_SWITCHING_QUALITY_IS_CONFIRMED_ONCE)
