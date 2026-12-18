// AM (A_A_THE_LIBRARY_CAN_BE_FILTERED_BY_QUALITY) -->
package eu.kanade.presentation.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow

/**
 * A drop-down field whose options are checked off rather than chosen between.
 *
 * The sibling of player/components/ExposedTextDropDownMenu, which this is
 * shaped after so the two read as one control: the same ExposedDropdownMenuBox,
 * the same read-only field, the same trailing chevron. The difference is the
 * whole reason it exists - that one takes a value and closes on a pick, and a
 * selection of several cannot be made one dismissal at a time.
 *
 * So the menu stays open while items are ticked, and the field summarises what
 * is ticked rather than naming one value. [emptyLabel] is what the field reads
 * when nothing is, which for a filter is the state that filters nothing.
 */
@Composable
fun ExposedMultiSelectDropDownMenu(
    options: List<String>,
    selected: Set<String>,
    label: String,
    emptyLabel: String,
    onToggle: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }

    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = !expanded },
        modifier = modifier,
    ) {
        OutlinedTextField(
            readOnly = true,
            // In the order the options are given, not the order they were
            // ticked: the field is a reading of the menu above it, and a
            // selection that reorders itself as it is made is a selection the
            // user has to re-read every time.
            value = options.filter { it in selected }.joinToString().ifEmpty { emptyLabel },
            onValueChange = {},
            label = { Text(text = label) },
            singleLine = true,
            maxLines = 1,
            trailingIcon = {
                ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded)
            },
            colors = OutlinedTextFieldDefaults.colors(),
            modifier = Modifier
                .menuAnchor(MenuAnchorType.PrimaryEditable)
                .fillMaxWidth(),
        )

        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = {
                        Text(
                            text = option,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    // Not onCheckedChange: the row is what is clickable, and a
                    // checkbox that handled its own clicks would leave the rest
                    // of the row dead.
                    leadingIcon = {
                        Checkbox(
                            checked = option in selected,
                            onCheckedChange = null,
                        )
                    },
                    // Deliberately not closing. Ticking one option is rarely the
                    // whole of what someone opening this wants to say.
                    onClick = { onToggle(option) },
                )
            }
        }
    }
}
// <-- AM (A_A_THE_LIBRARY_CAN_BE_FILTERED_BY_QUALITY)
