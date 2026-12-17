// AM (KOMIKKU_BROWSE) -->
package eu.kanade.presentation.browse.components

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.SuggestionChipDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.components.AlertDialog
import eu.kanade.tachiyomi.util.system.toast
import tachiyomi.domain.source.model.SavedSearch
import tachiyomi.i18n.MR
import tachiyomi.i18n.animiru.AMMR
import tachiyomi.presentation.core.components.SettingsItemsPaddings
import tachiyomi.presentation.core.i18n.stringResource

/**
 * Komikku's saved searches block at the top of the filter sheet: tap one to open it, hold one to
 * delete it. Shows nothing when the source has none.
 */
@Composable
fun SavedSearchItem(
    savedSearches: List<SavedSearch>,
    onSavedSearch: (SavedSearch) -> Unit,
    onSavedSearchLongClick: (SavedSearch) -> Unit,
    // What holding a search does differs by screen (delete here, add to feed in a source feed).
    label: String? = null,
) {
    if (savedSearches.isEmpty()) return
    Column(
        Modifier
            .fillMaxWidth()
            .padding(
                horizontal = SettingsItemsPaddings.Horizontal,
                vertical = SettingsItemsPaddings.Vertical,
            ),
    ) {
        Text(
            text = label ?: stringResource(AMMR.strings.am_saved_searches_delete),
            style = MaterialTheme.typography.bodySmall,
        )
        FlowRow(
            modifier = Modifier.padding(end = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            savedSearches.forEach { savedSearch ->
                LongClickSuggestionChip(
                    label = savedSearch.name,
                    onClick = { onSavedSearch(savedSearch) },
                    onLongClick = { onSavedSearchLongClick(savedSearch) },
                )
            }
        }
    }
}

/**
 * A suggestion chip that also takes a long press. Material 3's chip has no long-click, and
 * Komikku carries a 700-line copy of its internals to add one; this draws the same chip
 * (shape, height, padding, Komikku's container and label colours) on a Surface instead.
 */
@Composable
private fun LongClickSuggestionChip(
    label: String,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    Surface(
        shape = SuggestionChipDefaults.shape,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.padding(vertical = 4.dp),
    ) {
        Box(
            modifier = Modifier
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .defaultMinSize(minHeight = SuggestionChipDefaults.Height)
                .padding(horizontal = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun SavedSearchCreateDialog(
    onDismissRequest: () -> Unit,
    currentSavedSearches: List<String>,
    saveSearch: (String) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf("") }
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(text = stringResource(AMMR.strings.am_save_search)) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                placeholder = {
                    Text(text = stringResource(AMMR.strings.am_save_search_hint))
                },
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val searchName = name.trim()
                    if (searchName.isNotBlank() && searchName !in currentSavedSearches) {
                        saveSearch(searchName)
                        onDismissRequest()
                    } else {
                        context.toast(AMMR.strings.am_save_search_invalid_name)
                    }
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

@Composable
fun SavedSearchDeleteDialog(
    onDismissRequest: () -> Unit,
    name: String,
    deleteSavedSearch: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    deleteSavedSearch()
                    onDismissRequest()
                },
            ) {
                Text(text = stringResource(MR.strings.action_ok))
            }
        },
        title = {
            Text(text = stringResource(AMMR.strings.am_save_search_delete))
        },
        text = {
            Text(text = stringResource(AMMR.strings.am_save_search_delete_message, name))
        },
    )
}
// <-- AM (KOMIKKU_BROWSE)
