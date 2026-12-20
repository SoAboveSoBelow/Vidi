// AM (BROWSE_PAGE_COUNTER) -->
package eu.kanade.presentation.browse.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.components.AlertDialog
import tachiyomi.i18n.MR
import tachiyomi.i18n.animiru.AMMR
import tachiyomi.presentation.core.i18n.stringResource

/**
 * The page the browse listing is on, as a bare number at the end of the
 * listing row - after Popular, Latest, Filter and the saved searches. Tapping
 * it asks for a page to go to.
 *
 * No outline round the digits any more: that was for reading the number over
 * covers, and the bar has a plain background of its own.
 */
@Composable
fun BrowsePageCounter(
    page: Long,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val description = stringResource(AMMR.strings.am_page_counter_description, page)
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(CircleShape)
            .clickable(onClick = onClick)
            .semantics { contentDescription = description }
            .defaultMinSize(minWidth = TOUCH_TARGET, minHeight = TOUCH_TARGET)
            .padding(horizontal = 8.dp),
    ) {
        Text(
            text = page.toString(),
            // The off-white the row's own chip labels use - everything that
            // is not a title is drawn in it, and onSurface made the number
            // read as one.
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            textAlign = TextAlign.Center,
        )
    }
}

/** The minimum touch target, so a single digit is still easy to hit. */
private val TOUCH_TARGET = 48.dp

/**
 * Asks for the page the listing should start again at.
 *
 * Digits only, and nothing below page one: the source's pages are numbered
 * from one, and a field that cannot hold anything else needs no error state.
 * The current page is the placeholder, so an empty field still says where the
 * listing is.
 */
@Composable
fun GoToPageDialog(
    currentPage: Long,
    onDismissRequest: () -> Unit,
    onGoToPage: (Long) -> Unit,
) {
    var text by rememberSaveable { mutableStateOf("") }
    val page = text.toLongOrNull()?.takeIf { it >= 1 }
    val focusRequester = remember { FocusRequester() }

    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = {
            TextButton(
                enabled = page != null,
                onClick = { page?.let(onGoToPage) },
            ) {
                Text(text = stringResource(MR.strings.action_ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
        title = {
            Text(text = stringResource(AMMR.strings.am_go_to_page))
        },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { input -> text = input.filter(Char::isDigit).take(MAX_PAGE_DIGITS) },
                label = {
                    Text(text = stringResource(AMMR.strings.am_go_to_page_hint))
                },
                placeholder = {
                    Text(text = currentPage.toString())
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Number,
                    imeAction = ImeAction.Go,
                ),
                keyboardActions = KeyboardActions(onGo = { page?.let(onGoToPage) }),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester),
            )
        },
    )

    LaunchedEffect(focusRequester) {
        focusRequester.requestFocus()
    }
}

/**
 * Nine digits keeps a typed page inside an Int, which is what a source is
 * finally asked for (see BaseSourcePagingSource.requestNextPage).
 */
private const val MAX_PAGE_DIGITS = 9
// <-- AM (BROWSE_PAGE_COUNTER)
