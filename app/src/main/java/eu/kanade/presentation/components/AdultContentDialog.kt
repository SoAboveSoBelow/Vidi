// AM (ADULT_NOTIFICATIONS) -->
package eu.kanade.presentation.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import tachiyomi.i18n.MR
import tachiyomi.i18n.animiru.AMMR
import tachiyomi.presentation.core.i18n.stringResource

/**
 * Chooses the user's 18+ override for an entry or a source: Automatic (null),
 * 18+ (true) or Not 18+ (false). [automatic] is what Automatic currently
 * resolves to, shown on that option so the user can see whether an override
 * is needed at all.
 */
@Composable
fun AdultContentDialog(
    title: String,
    summary: String,
    override: Boolean?,
    automatic: Boolean,
    onSelected: (Boolean?) -> Unit,
    onDismissRequest: () -> Unit,
) {
    val adultLabel = stringResource(AMMR.strings.am_adult_content_adult)
    val notAdultLabel = stringResource(AMMR.strings.am_adult_content_not_adult)
    val entries = listOf(
        null to stringResource(
            AMMR.strings.am_adult_content_automatic,
            if (automatic) adultLabel else notAdultLabel,
        ),
        true to adultLabel,
        false to notAdultLabel,
    )

    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(text = title) },
        text = {
            Column {
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
                entries.forEach { (value, label) ->
                    val isSelected = value == override
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(MaterialTheme.shapes.small)
                            .selectable(
                                selected = isSelected,
                                onClick = { onSelected(value) },
                            )
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize(),
                    ) {
                        RadioButton(selected = isSelected, onClick = null)
                        Text(
                            text = label,
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.padding(start = 24.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
    )
}
// <-- AM (ADULT_NOTIFICATIONS)
