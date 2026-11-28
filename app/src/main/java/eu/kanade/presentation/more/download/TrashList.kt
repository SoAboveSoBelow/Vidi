// AM (TRASH) -->
package eu.kanade.presentation.more.download

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import animiru.domain.trash.model.TrashedItem
import dev.icerock.moko.resources.StringResource
import eu.kanade.presentation.anime.components.AnimeEpisodeListItem
import eu.kanade.presentation.components.relativeDateText
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.ui.download.TrashGroup
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.i18n.animiru.AMMR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource

/**
 * What is in the trash, grouped by the entry it came from.
 *
 * The same rows as the queue and hold lists, with the same long-press menu, so
 * the three tabs of this area read alike - only the two actions differ. Every
 * row shows as not-downloaded, because as far as the rest of the app is
 * concerned that is what being here means, even though the file is still there.
 */
@Composable
fun TrashList(
    groups: List<TrashGroup>,
    contentPadding: PaddingValues,
    onRestore: (TrashedItem) -> Unit,
    onDelete: (TrashedItem) -> Unit,
    onOpenEntry: (TrashedItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = contentPadding,
    ) {
        groups.forEach { group ->
            item(key = "trash-entry-${group.animeId}-${group.title}") {
                Text(
                    text = group.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            horizontal = MaterialTheme.padding.medium,
                            vertical = MaterialTheme.padding.small,
                        ),
                )
            }

            items(items = group.items, key = { "trash-item-${it.id}" }) { item ->
                TrashRow(
                    item = item,
                    // A whole entry has no episode name to show, and its own
                    // title is already the group header above it - so the row
                    // says what it is instead of repeating that.
                    title = item.subtitle ?: stringResource(AMMR.strings.am_trash_whole_entry),
                    onRestore = { onRestore(item) },
                    onDelete = { onDelete(item) },
                    onOpenEntry = { onOpenEntry(item) },
                )
            }
        }
    }
}

@Composable
private fun TrashRow(
    item: TrashedItem,
    title: String,
    onRestore: () -> Unit,
    onDelete: () -> Unit,
    onOpenEntry: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Box {
        AnimeEpisodeListItem(
            title = title,
            // When it was deleted, in the same relative form the updates
            // list dates its rows with.
            date = relativeDateText(item.dateTrashed),
            watchProgress = null,
            scanlator = null,
            summary = null,
            previewUrl = item.thumbnailUrl,
            seen = false,
            bookmark = false,
            fillermark = false,
            selected = false,
            isAnyEpisodeSelected = false,
            // Nothing here is downloadable from this screen: the copy is on the
            // device already, and what it needs is restoring, not fetching.
            downloadIndicatorEnabled = false,
            downloadStateProvider = { Download.State.NOT_DOWNLOADED },
            downloadProgressProvider = { 0 },
            episodeSwipeStartAction = LibraryPreferences.EpisodeSwipeAction.Disabled,
            episodeSwipeEndAction = LibraryPreferences.EpisodeSwipeAction.Disabled,
            onLongClick = { menuExpanded = true },
            onClick = onOpenEntry,
            onDownloadClick = null,
            onEpisodeSwipe = {},
            fileSize = item.size,
            minimalView = true,
        )

        DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
            TrashMenuItem(AMMR.strings.am_action_restore, { menuExpanded = false }, onRestore)
            TrashMenuItem(AMMR.strings.am_action_delete_permanently, { menuExpanded = false }, onDelete)
        }
    }
}

@Composable
private fun TrashMenuItem(
    label: StringResource,
    onDismissMenu: () -> Unit,
    onClick: () -> Unit,
) {
    DropdownMenuItem(
        text = { Text(stringResource(label)) },
        onClick = {
            onDismissMenu()
            onClick()
        },
    )
}
// <-- AM (TRASH)
